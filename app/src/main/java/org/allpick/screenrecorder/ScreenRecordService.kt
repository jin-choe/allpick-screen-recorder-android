package org.allpick.screenrecorder

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.MediaScannerConnection
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

enum class RecordingPhase {
    IDLE,
    COUNTDOWN,
    RECORDING,
    PAUSED
}

data class RecordingState(
    val phase: RecordingPhase = RecordingPhase.IDLE,
    val countdownSec: Int = 0,
    val elapsedMs: Long = 0L,
    val lastSavedName: String? = null,
    val lastSavedUri: Uri? = null,
    val errorMessage: String? = null
)

class ScreenRecordService : Service(), SensorEventListener {

    companion object {
        const val ACTION_START = "org.allpick.screenrecorder.ACTION_START"
        const val ACTION_STOP = "org.allpick.screenrecorder.ACTION_STOP"
        const val ACTION_TOGGLE_PAUSE = "org.allpick.screenrecorder.ACTION_TOGGLE_PAUSE"

        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"

        private const val CHANNEL_ID = "allpick_screen_record_channel"
        private const val NOTIF_ID = 4101

        private val _state = MutableStateFlow(RecordingState())
        val state: StateFlow<RecordingState> = _state

        fun clearTransientMessages() {
            val cur = _state.value
            if (cur.errorMessage != null) {
                _state.value = cur.copy(errorMessage = null)
            }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var config: RecorderConfig = RecorderConfig()

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var mediaRecorder: MediaRecorder? = null
    private var internalEngine: InternalAudioRecorderEngine? = null
    private var outputPfd: ParcelFileDescriptor? = null
    private var currentOutputUri: Uri? = null
    private var currentOutputFile: File? = null
    private var currentFileName: String = ""

    private var windowManager: WindowManager? = null
    private var floatingView: View? = null
    private var floatingTimerTv: TextView? = null
    private var floatingPauseBtn: TextView? = null
    private var floatingExpandedGroup: LinearLayout? = null
    private var floatingCollapsedDot: TextView? = null
    private var countdownView: TextView? = null

    private var sensorManager: SensorManager? = null
    private var lastShakeTimeMs = 0L

    private var screenOffReceiver: BroadcastReceiver? = null

    private var recordStartEpochMs = 0L
    private var accumulatedMs = 0L
    private var isPaused = false
    private var isStopping = false

    private val timerRunnable = object : Runnable {
        override fun run() {
            val phase = _state.value.phase
            if (phase == RecordingPhase.RECORDING) {
                val elapsed = accumulatedMs + (System.currentTimeMillis() - recordStartEpochMs)
                _state.value = _state.value.copy(elapsedMs = elapsed)
                floatingTimerTv?.text = RecordingsRepository.formatDuration(elapsed)
                mainHandler.postDelayed(this, 500L)
            }
        }
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            mainHandler.post {
                if (!isStopping && _state.value.phase != RecordingPhase.IDLE) {
                    stopRecordingAndSelf(showToast = true)
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                if (_state.value.phase != RecordingPhase.IDLE) {
                    return START_NOT_STICKY
                }
                isStopping = false
                config = RecorderPrefs.load(this)
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }

                if (resultData == null) {
                    _state.value = RecordingState(errorMessage = getString(R.string.error_no_capture_permission_data))
                    stopSelf()
                    return START_NOT_STICKY
                }

                // CRITICAL Android 14/15/16 rule: startForeground MUST be called BEFORE getMediaProjection()!
                startForegroundWithTypes(
                    title = getString(R.string.notif_preparing_title),
                    text = getString(R.string.notif_preparing_text),
                    isRecording = false,
                    paused = false
                )

                try {
                    val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    val mp = mpm.getMediaProjection(resultCode, resultData)
                    if (mp == null) {
                        _state.value = RecordingState(errorMessage = getString(R.string.error_capture_session_failed))
                        stopSelf()
                        return START_NOT_STICKY
                    }
                    // CRITICAL Android 14+ rule: registerCallback BEFORE createVirtualDisplay()!
                    mp.registerCallback(projectionCallback, mainHandler)
                    mediaProjection = mp

                    beginCountdownOrRecord()
                } catch (e: Exception) {
                    _state.value = RecordingState(
                        errorMessage = getString(
                            R.string.error_start_failed,
                            e.message ?: getString(R.string.error_check_permissions)
                        )
                    )
                    cleanupAll()
                    stopSelf()
                }
            }
            ACTION_TOGGLE_PAUSE -> {
                togglePause()
            }
            ACTION_STOP -> {
                stopRecordingAndSelf(showToast = true)
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundWithTypes(title: String, text: String, isRecording: Boolean, paused: Boolean) {
        val notification = buildNotification(title, text, isRecording, paused)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val hasMicPerm = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            val needsMicType = config.audioMode != AudioMode.MUTE && hasMicPerm
            var serviceType = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            if (needsMicType && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                serviceType = serviceType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            startForeground(NOTIF_ID, notification, serviceType)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun beginCountdownOrRecord() {
        val sec = config.countdownSec
        if (sec <= 0) {
            startActualRecording()
            return
        }
        runCountdownStep(sec)
    }

    private fun runCountdownStep(remaining: Int) {
        if (isStopping || mediaProjection == null) return
        if (remaining <= 0) {
            removeCountdownOverlay()
            startActualRecording()
            return
        }
        _state.value = _state.value.copy(phase = RecordingPhase.COUNTDOWN, countdownSec = remaining, errorMessage = null)
        showCountdownOverlay(remaining)
        mainHandler.postDelayed({ runCountdownStep(remaining - 1) }, 1000L)
    }

    private fun startActualRecording() {
        val mp = mediaProjection ?: run {
            stopSelf()
            return
        }

        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager?.defaultDisplay?.getRealMetrics(metrics)
        val density = metrics.densityDpi.coerceAtLeast(160)
        val (width, height) = RecorderPrefs.computeAlignedSize(
            metrics.widthPixels,
            metrics.heightPixels,
            config.resolution
        )
        val fps = config.fps
        val bitrate = config.bitrateMbps * 1_000_000

        val hasAudioPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        val effectiveAudioMode = when {
            config.audioMode == AudioMode.MUTE -> AudioMode.MUTE
            !hasAudioPerm -> AudioMode.MUTE
            config.audioMode.needsInternalAudio && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q -> AudioMode.MIC
            else -> config.audioMode
        }

        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        currentFileName = "Allpick_Rec_$timestamp.mp4"

        try {
            val fd = prepareOutputFile(currentFileName)
            val surface: Surface = if (effectiveAudioMode.needsInternalAudio && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try {
                    val engine = InternalAudioRecorderEngine(
                        width = width,
                        height = height,
                        fps = fps,
                        videoBitrate = bitrate,
                        includeMic = (effectiveAudioMode == AudioMode.INTERNAL_AND_MIC),
                        mediaProjection = mp,
                        outputFd = fd
                    )
                    val s = engine.prepare()
                    internalEngine = engine
                    s
                } catch (_: Exception) {
                    // Graceful fallback to standard MediaRecorder if internal audio capture is unavailable
                    internalEngine = null
                    val fallbackAudio = if (effectiveAudioMode == AudioMode.INTERNAL_AND_MIC) AudioMode.MIC else AudioMode.MUTE
                    prepareStandardMediaRecorder(width, height, fps, bitrate, fallbackAudio, fd)
                }
            } else {
                prepareStandardMediaRecorder(width, height, fps, bitrate, effectiveAudioMode, fd)
            }

            virtualDisplay = mp.createVirtualDisplay(
                "AllpickScreenRecorder",
                width,
                height,
                density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                surface,
                null,
                mainHandler
            )

            if (internalEngine != null) {
                internalEngine?.start()
            } else {
                mediaRecorder?.start()
            }

            accumulatedMs = 0L
            recordStartEpochMs = System.currentTimeMillis()
            isPaused = false
            _state.value = RecordingState(
                phase = RecordingPhase.RECORDING,
                elapsedMs = 0L
            )

            updateNotification(
                title = getString(R.string.notif_recording_title_detail, width, height, fps),
                text = getString(R.string.notif_recording_text),
                isRecording = true,
                paused = false
            )

            if (config.showFloatingBubble && canDrawOverlays()) {
                showFloatingBubble()
            }
            if (config.shakeToStop) {
                registerShakeSensor()
            }
            if (config.stopOnScreenOff) {
                registerScreenOffReceiver()
            }

            mainHandler.post(timerRunnable)
        } catch (e: Exception) {
            deleteFailedOutput()
            _state.value = RecordingState(
                errorMessage = getString(
                    R.string.error_encoder_failed,
                    e.message ?: getString(R.string.error_retry_720p)
                )
            )
            cleanupAll()
            stopSelf()
        }
    }

    private fun prepareStandardMediaRecorder(
        width: Int,
        height: Int,
        fps: Int,
        bitrate: Int,
        audioMode: AudioMode,
        fd: java.io.FileDescriptor
    ): Surface {
        val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(this)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        try {
            configureRecorder(recorder, width, height, fps, bitrate, audioMode, fd)
            mediaRecorder = recorder
            return recorder.surface
        } catch (_: Exception) {
            // Safe hardware fallback: 720p @ 30fps, 6Mbps
            recorder.reset()
            val (safeW, safeH) = RecorderPrefs.computeAlignedSize(width, height, ResolutionPreset.HD_720)
            configureRecorder(recorder, safeW, safeH, 30, 6_000_000, audioMode, fd)
            mediaRecorder = recorder
            return recorder.surface
        }
    }

    private fun configureRecorder(
        recorder: MediaRecorder,
        width: Int,
        height: Int,
        fps: Int,
        bitrate: Int,
        audioMode: AudioMode,
        fd: java.io.FileDescriptor
    ) {
        if (audioMode == AudioMode.MIC) {
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
        }
        recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        recorder.setOutputFile(fd)
        recorder.setVideoSize(width, height)
        recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        recorder.setVideoEncodingBitRate(bitrate)
        recorder.setVideoFrameRate(fps)
        if (audioMode == AudioMode.MIC) {
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            recorder.setAudioEncodingBitRate(128_000)
            recorder.setAudioSamplingRate(48_000)
        }
        recorder.prepare()
    }

    private fun prepareOutputFile(fileName: String): java.io.FileDescriptor {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(
                    MediaStore.Video.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_MOVIES}/${RecordingsRepository.FOLDER_NAME}"
                )
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException(getString(R.string.error_mediastore_create_failed))
            currentOutputUri = uri
            val pfd = contentResolver.openFileDescriptor(uri, "rw")
                ?: throw IllegalStateException(getString(R.string.error_open_fd_failed))
            outputPfd = pfd
            return pfd.fileDescriptor
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                RecordingsRepository.FOLDER_NAME
            )
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, fileName)
            currentOutputFile = file
            val pfd = ParcelFileDescriptor.open(
                file,
                ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE
            )
            outputPfd = pfd
            return pfd.fileDescriptor
        }
    }

    private fun finalizeOutputFile(): Uri? {
        try {
            outputPfd?.close()
        } catch (_: Exception) {}
        outputPfd = null

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val uri = currentOutputUri ?: return null
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
            }
            try {
                contentResolver.update(uri, values, null, null)
            } catch (_: Exception) {}
            return uri
        } else {
            val file = currentOutputFile ?: return null
            MediaScannerConnection.scanFile(this, arrayOf(file.absolutePath), arrayOf("video/mp4"), null)
            return Uri.fromFile(file)
        }
    }

    private fun deleteFailedOutput() {
        try { outputPfd?.close() } catch (_: Exception) {}
        outputPfd = null
        currentOutputUri?.let {
            try { contentResolver.delete(it, null, null) } catch (_: Exception) {}
        }
        currentOutputUri = null
        currentOutputFile?.let {
            try { if (it.exists()) it.delete() } catch (_: Exception) {}
        }
        currentOutputFile = null
    }

    private fun togglePause() {
        val phase = _state.value.phase
        if (phase != RecordingPhase.RECORDING && phase != RecordingPhase.PAUSED) return
        try {
            if (!isPaused) {
                isPaused = true
                accumulatedMs += (System.currentTimeMillis() - recordStartEpochMs)
                mainHandler.removeCallbacks(timerRunnable)
                if (internalEngine != null) {
                    internalEngine?.pause()
                } else {
                    mediaRecorder?.pause()
                }
                _state.value = _state.value.copy(phase = RecordingPhase.PAUSED, elapsedMs = accumulatedMs)
                floatingPauseBtn?.text = "▶"
                floatingTimerTv?.setTextColor(Color.parseColor("#FDE047"))
                updateNotification(
                    title = getString(R.string.notif_paused_title, RecordingsRepository.formatDuration(accumulatedMs)),
                    text = getString(R.string.notif_paused_text),
                    isRecording = true,
                    paused = true
                )
            } else {
                isPaused = false
                recordStartEpochMs = System.currentTimeMillis()
                if (internalEngine != null) {
                    internalEngine?.resume()
                } else {
                    mediaRecorder?.resume()
                }
                _state.value = _state.value.copy(phase = RecordingPhase.RECORDING)
                floatingPauseBtn?.text = "⏸"
                floatingTimerTv?.setTextColor(Color.WHITE)
                mainHandler.post(timerRunnable)
                updateNotification(
                    title = getString(R.string.status_recording),
                    text = getString(R.string.notif_recording_text),
                    isRecording = true,
                    paused = false
                )
            }
        } catch (_: Exception) {}
    }

    private fun stopRecordingAndSelf(showToast: Boolean) {
        if (isStopping) return
        isStopping = true
        mainHandler.removeCallbacksAndMessages(null)

        val wasRecording = _state.value.phase == RecordingPhase.RECORDING || _state.value.phase == RecordingPhase.PAUSED
        var savedUri: Uri? = null

        try {
            if (internalEngine != null) {
                internalEngine?.stop()
                internalEngine = null
            } else {
                try {
                    mediaRecorder?.stop()
                } catch (_: Exception) {}
                try {
                    mediaRecorder?.release()
                } catch (_: Exception) {}
                mediaRecorder = null
            }
        } catch (_: Exception) {}

        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null

        try { mediaProjection?.unregisterCallback(projectionCallback) } catch (_: Exception) {}
        try { mediaProjection?.stop() } catch (_: Exception) {}
        mediaProjection = null

        if (wasRecording) {
            savedUri = finalizeOutputFile()
        } else {
            deleteFailedOutput()
        }

        removeCountdownOverlay()
        removeFloatingBubble()
        unregisterShakeSensor()
        unregisterScreenOffReceiver()

        _state.value = RecordingState(
            phase = RecordingPhase.IDLE,
            elapsedMs = 0L,
            lastSavedName = if (savedUri != null) currentFileName else null,
            lastSavedUri = savedUri
        )

        if (showToast && savedUri != null) {
            Toast.makeText(this, getString(R.string.toast_recording_saved, currentFileName), Toast.LENGTH_LONG).show()
        }

        if (wasRecording && savedUri != null) {
            AdManager.triggerAfterRecordingSaved(this)
        }

        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun cleanupAll() {
        mainHandler.removeCallbacksAndMessages(null)
        removeCountdownOverlay()
        removeFloatingBubble()
        unregisterShakeSensor()
        unregisterScreenOffReceiver()
        try { internalEngine?.stop() } catch (_: Exception) {}
        internalEngine = null
        try { mediaRecorder?.release() } catch (_: Exception) {}
        mediaRecorder = null
        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null
        try { mediaProjection?.unregisterCallback(projectionCallback) } catch (_: Exception) {}
        try { mediaProjection?.stop() } catch (_: Exception) {}
        mediaProjection = null
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    // ---- Floating Control Pill & Countdown Overlay ----

    private fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(this)

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun showCountdownOverlay(number: Int) {
        if (!canDrawOverlays()) {
            Toast.makeText(this, getString(R.string.toast_countdown, number), Toast.LENGTH_SHORT).show()
            return
        }
        val wm = windowManager ?: return
        if (countdownView == null) {
            val tv = TextView(this).apply {
                textSize = 64f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.argb(200, 15, 23, 42))
                    setStroke(dp(3), Color.parseColor("#E11D48"))
                }
            }
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            val lp = WindowManager.LayoutParams(
                dp(120),
                dp(120),
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.CENTER
            }
            try {
                wm.addView(tv, lp)
                countdownView = tv
            } catch (_: Exception) {
                return
            }
        }
        countdownView?.text = number.toString()
    }

    private fun removeCountdownOverlay() {
        countdownView?.let {
            try { windowManager?.removeView(it) } catch (_: Exception) {}
        }
        countdownView = null
    }

    private fun showFloatingBubble() {
        removeFloatingBubble()
        val wm = windowManager ?: return
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(12)
            y = dp(140)
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val expanded = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(8), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(Color.argb(218, 15, 23, 42))
                setStroke(dp(1), Color.argb(140, 225, 29, 72))
            }
        }

        val dot = TextView(this).apply {
            text = "●"
            textSize = 11f
            setTextColor(Color.parseColor("#F43F5E"))
            setPadding(0, 0, dp(5), 0)
        }

        val timerTv = TextView(this).apply {
            text = "00:00"
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.WHITE)
            setPadding(0, 0, dp(8), 0)
        }
        floatingTimerTv = timerTv

        val pauseBtn = makePillActionButton("⏸", "#334155") {
            togglePause()
        }
        floatingPauseBtn = pauseBtn

        val stopBtn = makePillActionButton("⏹", "#E11D48") {
            stopRecordingAndSelf(showToast = true)
        }

        val collapseBtn = makePillActionButton("−", "#1E293B") {
            floatingExpandedGroup?.visibility = View.GONE
            floatingCollapsedDot?.visibility = View.VISIBLE
        }

        expanded.addView(dot)
        expanded.addView(timerTv)
        expanded.addView(pauseBtn)
        expanded.addView(stopBtn)
        expanded.addView(collapseBtn)

        val miniDot = TextView(this).apply {
            text = "●"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#F43F5E"))
            alpha = 0.35f
            visibility = View.GONE
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(200, 15, 23, 42))
            }
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
            setOnClickListener {
                visibility = View.GONE
                floatingExpandedGroup?.visibility = View.VISIBLE
            }
        }

        floatingExpandedGroup = expanded
        floatingCollapsedDot = miniDot
        root.addView(expanded)
        root.addView(miniDot)

        // Allow dragging the floating pill cleanly
        var initX = 0
        var initY = 0
        var downX = 0f
        var downY = 0f
        var dragging = false
        val dragListener = View.OnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = lp.x
                    initY = lp.y
                    downX = event.rawX
                    downY = event.rawY
                    dragging = false
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (abs(dx) > dp(4) || abs(dy) > dp(4)) {
                        dragging = true
                        lp.x = initX + dx
                        lp.y = initY + dy
                        try { wm.updateViewLayout(root, lp) } catch (_: Exception) {}
                        true
                    } else {
                        false
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragging && v === miniDot) {
                        v.performClick()
                    }
                    dragging
                }
                else -> false
            }
        }
        expanded.setOnTouchListener(dragListener)
        miniDot.setOnTouchListener(dragListener)

        try {
            wm.addView(root, lp)
            floatingView = root
        } catch (_: Exception) {}
    }

    private fun makePillActionButton(symbol: String, bgHex: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = symbol
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(bgHex))
            }
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply {
                marginStart = dp(4)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun removeFloatingBubble() {
        floatingView?.let {
            try { windowManager?.removeView(it) } catch (_: Exception) {}
        }
        floatingView = null
        floatingTimerTv = null
        floatingPauseBtn = null
        floatingExpandedGroup = null
        floatingCollapsedDot = null
    }

    // ---- Shake-to-Stop Sensor ----

    private fun registerShakeSensor() {
        val sm = getSystemService(SENSOR_SERVICE) as? SensorManager ?: return
        val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        sensorManager = sm
        sm.registerListener(this, accel, SensorManager.SENSOR_DELAY_UI)
    }

    private fun unregisterShakeSensor() {
        sensorManager?.unregisterListener(this)
        sensorManager = null
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null || !config.shakeToStop) return
        val gX = event.values[0] / SensorManager.GRAVITY_EARTH
        val gY = event.values[1] / SensorManager.GRAVITY_EARTH
        val gZ = event.values[2] / SensorManager.GRAVITY_EARTH
        val gForce = sqrt(gX * gX + gY * gY + gZ * gZ)
        val now = System.currentTimeMillis()
        if (gForce > 2.7f && (now - lastShakeTimeMs) > 1500L) {
            lastShakeTimeMs = now
            stopRecordingAndSelf(showToast = true)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    // ---- Screen-Off Auto-Stop ----

    private fun registerScreenOffReceiver() {
        unregisterScreenOffReceiver()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                    stopRecordingAndSelf(showToast = false)
                }
            }
        }
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(receiver, filter)
        }
        screenOffReceiver = receiver
    }

    private fun unregisterScreenOffReceiver() {
        screenOffReceiver?.let {
            try { unregisterReceiver(it) } catch (_: Exception) {}
        }
        screenOffReceiver = null
    }

    // ---- Notification ----

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_desc)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(title: String, text: String, isRecording: Boolean, paused: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_rec_notif)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)

        if (isRecording) {
            val pausePi = PendingIntent.getService(
                this,
                1,
                Intent(this, ScreenRecordService::class.java).setAction(ACTION_TOGGLE_PAUSE),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val stopPi = PendingIntent.getService(
                this,
                2,
                Intent(this, ScreenRecordService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(
                0,
                if (paused) getString(R.string.notif_action_resume) else getString(R.string.btn_pause),
                pausePi
            )
            builder.addAction(0, getString(R.string.notif_action_stop), stopPi)
        }
        return builder.build()
    }

    private fun updateNotification(title: String, text: String, isRecording: Boolean, paused: Boolean) {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(title, text, isRecording, paused))
    }

    override fun onDestroy() {
        cleanupAll()
        super.onDestroy()
    }
}
