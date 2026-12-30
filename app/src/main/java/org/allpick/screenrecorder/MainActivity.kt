package org.allpick.screenrecorder

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.material.button.MaterialButton
import com.google.android.material.switchmaterial.SwitchMaterial
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var headerContainer: LinearLayout
    private lateinit var mainScrollView: View
    private lateinit var btnLanguage: MaterialButton
    private lateinit var btnRemoveAds: MaterialButton

    private lateinit var tvStatusBadge: TextView
    private lateinit var tvTimer: TextView
    private lateinit var tvStatusHint: TextView
    private lateinit var btnRecordToggle: MaterialButton
    private lateinit var btnPauseToggle: MaterialButton
    private lateinit var btnOverlayPermission: MaterialButton

    private lateinit var btnRes720: MaterialButton
    private lateinit var btnRes1080: MaterialButton
    private lateinit var btnResNative: MaterialButton

    private lateinit var btnFps24: MaterialButton
    private lateinit var btnFps30: MaterialButton
    private lateinit var btnFps60: MaterialButton

    private lateinit var btnBit4: MaterialButton
    private lateinit var btnBit8: MaterialButton
    private lateinit var btnBit12: MaterialButton
    private lateinit var btnBit16: MaterialButton

    private lateinit var btnAudioMute: MaterialButton
    private lateinit var btnAudioMic: MaterialButton
    private lateinit var btnAudioInternal: MaterialButton
    private lateinit var btnAudioBoth: MaterialButton

    private lateinit var btnCd0: MaterialButton
    private lateinit var btnCd3: MaterialButton
    private lateinit var btnCd5: MaterialButton

    private lateinit var swFloatingBubble: SwitchMaterial
    private lateinit var swFullScreenCapture: SwitchMaterial
    private lateinit var swShakeStop: SwitchMaterial
    private lateinit var swScreenOffStop: SwitchMaterial

    private lateinit var tvRecordingsTitle: TextView
    private lateinit var tvEmptyRecordings: TextView
    private lateinit var btnRefreshList: MaterialButton
    private lateinit var recordingsContainer: LinearLayout
    private lateinit var tvFooterInfo: TextView
    private lateinit var tvPrivacyLink: TextView
    private lateinit var crossPromoContainer: LinearLayout
    private lateinit var adBannerContainer: FrameLayout
    private var bannerAdView: AdView? = null

    private var config: RecorderConfig = RecorderConfig()
    private var pendingStartAfterPermissions = false
    private var pendingStartRecordAd = false

    private val adFreeListener: (Boolean) -> Unit = { isAdFree ->
        if (!isFinishing && !isDestroyed) {
            applyAdFreeUi(isAdFree)
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        if (pendingStartAfterPermissions) {
            pendingStartAfterPermissions = false
            launchScreenCapturePrompt()
        } else {
            refreshRecordings()
        }
    }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            val svcIntent = Intent(this, ScreenRecordService::class.java).apply {
                action = ScreenRecordService.ACTION_START
                putExtra(ScreenRecordService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenRecordService.EXTRA_RESULT_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, svcIntent)
            // Send app to background smoothly when countdown starts so user is on target screen
            if (config.countdownSec > 0) {
                moveTaskToBack(true)
            }
        } else {
            Toast.makeText(this, R.string.toast_capture_cancelled, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SystemBarsHelper.enableEdgeToEdge(
            activity = this,
            isLightStatusBarBackground = false,
            isLightNavBarBackground = true
        )
        setContentView(R.layout.activity_main)

        bindViews()
        applyWindowInsets()
        tvFooterInfo.text = getString(R.string.footer_info_format, BuildConfig.VERSION_NAME)
        updateLanguageButtonLabel()
        config = RecorderPrefs.load(this)
        applyConfigToUi()
        wireControls()
        observeServiceState()
        refreshRecordings()
        AdFreeBillingManager.initialize(this)
        AdFreeBillingManager.addListener(adFreeListener)
        applyAdFreeUi(AdFreeBillingManager.isAdFree(this))
        AdManager.preloadInterstitial(this)
    }

    override fun onResume() {
        super.onResume()
        AdFreeBillingManager.refreshPurchases(this)
        val adFree = AdFreeBillingManager.isAdFree(this)
        applyAdFreeUi(adFree)
        if (!adFree) {
            bannerAdView?.resume()
        }
        updateLanguageButtonLabel()
        updateOverlayPermissionBanner()
        refreshRecordings()
        AdManager.showPendingPostRecordingIfInApp(this)
    }

    override fun onPause() {
        bannerAdView?.pause()
        super.onPause()
    }

    override fun onDestroy() {
        AdFreeBillingManager.removeListener(adFreeListener)
        bannerAdView?.destroy()
        bannerAdView = null
        super.onDestroy()
    }

    private fun bindViews() {
        headerContainer = findViewById(R.id.headerContainer)
        mainScrollView = findViewById(R.id.mainScrollView)
        btnLanguage = findViewById(R.id.btnLanguage)
        btnRemoveAds = findViewById(R.id.btnRemoveAds)

        tvStatusBadge = findViewById(R.id.tvStatusBadge)
        tvTimer = findViewById(R.id.tvTimer)
        tvStatusHint = findViewById(R.id.tvStatusHint)
        btnRecordToggle = findViewById(R.id.btnRecordToggle)
        btnPauseToggle = findViewById(R.id.btnPauseToggle)
        btnOverlayPermission = findViewById(R.id.btnOverlayPermission)

        btnRes720 = findViewById(R.id.btnRes720)
        btnRes1080 = findViewById(R.id.btnRes1080)
        btnResNative = findViewById(R.id.btnResNative)

        btnFps24 = findViewById(R.id.btnFps24)
        btnFps30 = findViewById(R.id.btnFps30)
        btnFps60 = findViewById(R.id.btnFps60)

        btnBit4 = findViewById(R.id.btnBit4)
        btnBit8 = findViewById(R.id.btnBit8)
        btnBit12 = findViewById(R.id.btnBit12)
        btnBit16 = findViewById(R.id.btnBit16)

        btnAudioMute = findViewById(R.id.btnAudioMute)
        btnAudioMic = findViewById(R.id.btnAudioMic)
        btnAudioInternal = findViewById(R.id.btnAudioInternal)
        btnAudioBoth = findViewById(R.id.btnAudioBoth)

        btnCd0 = findViewById(R.id.btnCd0)
        btnCd3 = findViewById(R.id.btnCd3)
        btnCd5 = findViewById(R.id.btnCd5)

        swFloatingBubble = findViewById(R.id.swFloatingBubble)
        swFullScreenCapture = findViewById(R.id.swFullScreenCapture)
        swShakeStop = findViewById(R.id.swShakeStop)
        swScreenOffStop = findViewById(R.id.swScreenOffStop)

        tvRecordingsTitle = findViewById(R.id.tvRecordingsTitle)
        tvEmptyRecordings = findViewById(R.id.tvEmptyRecordings)
        btnRefreshList = findViewById(R.id.btnRefreshList)
        recordingsContainer = findViewById(R.id.recordingsContainer)
        tvFooterInfo = findViewById(R.id.tvFooterInfo)
        tvPrivacyLink = findViewById(R.id.tvPrivacyLink)
        crossPromoContainer = findViewById(R.id.crossPromoContainer)
        adBannerContainer = findViewById(R.id.adBannerContainer)
    }

    private fun applyWindowInsets() {
        SystemBarsHelper.applySystemBarPadding(
            view = headerContainer,
            applyLeft = true,
            applyTop = true,
            applyRight = true,
            applyBottom = false
        )
        SystemBarsHelper.applyContentSystemBarPadding(
            view = mainScrollView,
            bottomBar = adBannerContainer,
            applyLeft = true,
            applyRight = true
        )
        SystemBarsHelper.applySystemBarPadding(
            view = adBannerContainer,
            applyLeft = true,
            applyTop = false,
            applyRight = true,
            applyBottom = true
        )
    }

    private fun updateLanguageButtonLabel() {
        btnLanguage.text = LocaleHelper.formatButtonLabel(this)
    }

    private fun wireControls() {
        btnLanguage.setOnClickListener {
            LocaleHelper.showLanguagePicker(this) {
                updateLanguageButtonLabel()
            }
        }

        btnRemoveAds.setOnClickListener {
            AdFreeDialog.show(this) {
                applyAdFreeUi(AdFreeBillingManager.isAdFree(this))
            }
        }

        btnRecordToggle.setOnClickListener {
            val phase = ScreenRecordService.state.value.phase
            if (phase == RecordingPhase.IDLE) {
                if (pendingStartRecordAd) return@setOnClickListener
                pendingStartRecordAd = true
                AdManager.showBeforeAction(this) {
                    pendingStartRecordAd = false
                    if (!isFinishing && !isDestroyed && ScreenRecordService.state.value.phase == RecordingPhase.IDLE) {
                        requestPermissionsAndStart()
                    }
                }
            } else {
                startService(Intent(this, ScreenRecordService::class.java).setAction(ScreenRecordService.ACTION_STOP))
            }
        }

        btnPauseToggle.setOnClickListener {
            startService(Intent(this, ScreenRecordService::class.java).setAction(ScreenRecordService.ACTION_TOGGLE_PAUSE))
        }

        btnOverlayPermission.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            try {
                startActivity(intent)
            } catch (_: Exception) {
                Toast.makeText(this, R.string.toast_overlay_settings_hint, Toast.LENGTH_LONG).show()
            }
        }

        btnRes720.setOnClickListener { updateConfig(config.copy(resolution = ResolutionPreset.HD_720)) }
        btnRes1080.setOnClickListener { updateConfig(config.copy(resolution = ResolutionPreset.FHD_1080)) }
        btnResNative.setOnClickListener { updateConfig(config.copy(resolution = ResolutionPreset.NATIVE)) }

        btnFps24.setOnClickListener { updateConfig(config.copy(fps = 24)) }
        btnFps30.setOnClickListener { updateConfig(config.copy(fps = 30)) }
        btnFps60.setOnClickListener { updateConfig(config.copy(fps = 60)) }

        btnBit4.setOnClickListener { updateConfig(config.copy(bitrateMbps = 4)) }
        btnBit8.setOnClickListener { updateConfig(config.copy(bitrateMbps = 8)) }
        btnBit12.setOnClickListener { updateConfig(config.copy(bitrateMbps = 12)) }
        btnBit16.setOnClickListener { updateConfig(config.copy(bitrateMbps = 16)) }

        btnAudioMute.setOnClickListener { updateConfig(config.copy(audioMode = AudioMode.MUTE)) }
        btnAudioMic.setOnClickListener { updateConfig(config.copy(audioMode = AudioMode.MIC)) }
        btnAudioInternal.setOnClickListener {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                Toast.makeText(this, R.string.toast_internal_audio_requires_q, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            updateConfig(config.copy(audioMode = AudioMode.INTERNAL))
        }
        btnAudioBoth.setOnClickListener {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                Toast.makeText(this, R.string.toast_both_audio_requires_q, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            updateConfig(config.copy(audioMode = AudioMode.INTERNAL_AND_MIC))
        }

        btnCd0.setOnClickListener { updateConfig(config.copy(countdownSec = 0)) }
        btnCd3.setOnClickListener { updateConfig(config.copy(countdownSec = 3)) }
        btnCd5.setOnClickListener { updateConfig(config.copy(countdownSec = 5)) }

        swFloatingBubble.setOnCheckedChangeListener { _, isChecked ->
            updateConfig(config.copy(showFloatingBubble = isChecked))
            updateOverlayPermissionBanner()
        }
        swFullScreenCapture.setOnCheckedChangeListener { _, isChecked ->
            val changed = config.captureFullScreen != isChecked
            updateConfig(config.copy(captureFullScreen = isChecked))
            if (changed) {
                val msgRes = if (isChecked) {
                    R.string.toast_fullscreen_on
                } else {
                    R.string.toast_fullscreen_off
                }
                Toast.makeText(this, msgRes, Toast.LENGTH_SHORT).show()
            }
        }
        swShakeStop.setOnCheckedChangeListener { _, isChecked ->
            updateConfig(config.copy(shakeToStop = isChecked))
        }
        swScreenOffStop.setOnCheckedChangeListener { _, isChecked ->
            updateConfig(config.copy(stopOnScreenOff = isChecked))
        }

        btnRefreshList.setOnClickListener { refreshRecordings() }

        tvFooterInfo.setOnClickListener {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://tools.allpick.org/screen-recorder/")))
            } catch (_: Exception) {}
        }

        tvPrivacyLink.setOnClickListener {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://allpick.org/allpick-screen-recorder-privacy-policy/")))
            } catch (_: Exception) {}
        }
    }

    private fun applyAdFreeUi(isAdFree: Boolean) {
        if (isAdFree) {
            btnRemoveAds.text = getString(R.string.btn_ad_free_active)
            btnRemoveAds.setTextColor(Color.parseColor("#6EE7B7"))
            btnRemoveAds.strokeColor = ColorStateList.valueOf(Color.parseColor("#10B981"))
            bannerAdView?.destroy()
            bannerAdView = null
            adBannerContainer.removeAllViews()
            adBannerContainer.visibility = View.GONE
            crossPromoContainer.removeAllViews()
            crossPromoContainer.visibility = View.GONE
        } else {
            btnRemoveAds.text = getString(R.string.btn_remove_ads)
            btnRemoveAds.setTextColor(Color.parseColor("#FDE68A"))
            btnRemoveAds.strokeColor = ColorStateList.valueOf(Color.parseColor("#F59E0B"))
            adBannerContainer.visibility = View.VISIBLE
            if (bannerAdView == null) {
                setupBannerAd()
            }
            if (crossPromoContainer.childCount == 0) {
                AllpickCrossPromo.attach(this, crossPromoContainer)
            } else {
                crossPromoContainer.visibility = View.VISIBLE
            }
        }
        ViewCompat.requestApplyInsets(window.decorView)
    }

    private fun setupBannerAd() {
        if (AdFreeBillingManager.isAdFree(this) || BuildConfig.ADMOB_BANNER_ID.isBlank()) return
        try {
            val adView = AdView(this).apply {
                adUnitId = BuildConfig.ADMOB_BANNER_ID
                setAdSize(AdSize.BANNER)
            }
            adBannerContainer.removeAllViews()
            adBannerContainer.addView(adView)
            adView.loadAd(AdRequest.Builder().build())
            bannerAdView = adView
        } catch (_: Throwable) {
            // Keep UI usable even if AdMob/WebView fails on a restricted device
        }
    }

    private fun updateConfig(newConfig: RecorderConfig) {
        config = newConfig
        RecorderPrefs.save(this, config)
        applyConfigToUi()
    }

    private fun applyConfigToUi() {
        styleChoiceButton(btnRes720, config.resolution == ResolutionPreset.HD_720)
        styleChoiceButton(btnRes1080, config.resolution == ResolutionPreset.FHD_1080)
        styleChoiceButton(btnResNative, config.resolution == ResolutionPreset.NATIVE)

        styleChoiceButton(btnFps24, config.fps == 24)
        styleChoiceButton(btnFps30, config.fps == 30)
        styleChoiceButton(btnFps60, config.fps == 60)

        styleChoiceButton(btnBit4, config.bitrateMbps == 4)
        styleChoiceButton(btnBit8, config.bitrateMbps == 8)
        styleChoiceButton(btnBit12, config.bitrateMbps == 12)
        styleChoiceButton(btnBit16, config.bitrateMbps == 16)

        styleChoiceButton(btnAudioMute, config.audioMode == AudioMode.MUTE)
        styleChoiceButton(btnAudioMic, config.audioMode == AudioMode.MIC)
        styleChoiceButton(btnAudioInternal, config.audioMode == AudioMode.INTERNAL)
        styleChoiceButton(btnAudioBoth, config.audioMode == AudioMode.INTERNAL_AND_MIC)

        styleChoiceButton(btnCd0, config.countdownSec == 0)
        styleChoiceButton(btnCd3, config.countdownSec == 3)
        styleChoiceButton(btnCd5, config.countdownSec == 5)

        if (swFloatingBubble.isChecked != config.showFloatingBubble) {
            swFloatingBubble.isChecked = config.showFloatingBubble
        }
        if (swFullScreenCapture.isChecked != config.captureFullScreen) {
            swFullScreenCapture.isChecked = config.captureFullScreen
        }
        if (swShakeStop.isChecked != config.shakeToStop) {
            swShakeStop.isChecked = config.shakeToStop
        }
        if (swScreenOffStop.isChecked != config.stopOnScreenOff) {
            swScreenOffStop.isChecked = config.stopOnScreenOff
        }
        updateOverlayPermissionBanner()
    }

    private fun styleChoiceButton(btn: MaterialButton, selected: Boolean) {
        if (selected) {
            btn.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#0F172A"))
            btn.setTextColor(Color.WHITE)
            btn.strokeColor = ColorStateList.valueOf(Color.parseColor("#0F172A"))
        } else {
            btn.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#F8FAFC"))
            btn.setTextColor(Color.parseColor("#334155"))
            btn.strokeColor = ColorStateList.valueOf(Color.parseColor("#CBD5E1"))
        }
    }

    private fun updateOverlayPermissionBanner() {
        val needsOverlay = config.showFloatingBubble && !Settings.canDrawOverlays(this)
        btnOverlayPermission.visibility = if (needsOverlay) View.VISIBLE else View.GONE
    }

    private fun requestPermissionsAndStart() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (config.audioMode.needsMicPermission) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.RECORD_AUDIO)
            }
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }

        if (needed.isNotEmpty()) {
            pendingStartAfterPermissions = true
            permissionLauncher.launch(needed.toTypedArray())
        } else {
            launchScreenCapturePrompt()
        }
    }

    private fun launchScreenCapturePrompt() {
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && config.captureFullScreen) {
            // Android 14/15/16: explicitly request default display (Full Screen) so floating overlays & settings are captured!
            Toast.makeText(
                this,
                R.string.toast_fullscreen_prompt_notice,
                Toast.LENGTH_LONG
            ).show()
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        screenCaptureLauncher.launch(intent)
    }

    private fun observeServiceState() {
        lifecycleScope.launch {
            ScreenRecordService.state.collectLatest { st ->
                when (st.phase) {
                    RecordingPhase.IDLE -> {
                        tvStatusBadge.text = getString(R.string.status_idle)
                        tvStatusBadge.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                        tvTimer.text = "00:00"
                        btnRecordToggle.text = getString(R.string.btn_record_start)
                        btnRecordToggle.backgroundTintList = ColorStateList.valueOf(
                            ContextCompat.getColor(this@MainActivity, R.color.primary_red)
                        )
                        btnPauseToggle.visibility = View.GONE
                        if (st.lastSavedName != null) {
                            tvStatusHint.text = getString(R.string.status_hint_last_saved, st.lastSavedName)
                            refreshRecordings()
                        } else {
                            tvStatusHint.text = getString(R.string.status_hint_default)
                        }
                    }
                    RecordingPhase.COUNTDOWN -> {
                        tvStatusBadge.text = getString(R.string.status_countdown, st.countdownSec)
                        tvStatusBadge.setTextColor(Color.parseColor("#D97706"))
                        tvTimer.text = "00:0${st.countdownSec}"
                        btnRecordToggle.text = getString(R.string.btn_cancel_countdown)
                        btnRecordToggle.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#475569"))
                        btnPauseToggle.visibility = View.GONE
                    }
                    RecordingPhase.RECORDING -> {
                        tvStatusBadge.text = getString(R.string.status_recording)
                        tvStatusBadge.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.primary_red))
                        tvTimer.text = RecordingsRepository.formatDuration(st.elapsedMs)
                        btnRecordToggle.text = getString(R.string.btn_record_stop)
                        btnRecordToggle.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#0F172A"))
                        btnPauseToggle.visibility = View.VISIBLE
                        btnPauseToggle.text = getString(R.string.btn_pause)
                    }
                    RecordingPhase.PAUSED -> {
                        tvStatusBadge.text = getString(R.string.status_paused)
                        tvStatusBadge.setTextColor(Color.parseColor("#D97706"))
                        tvTimer.text = RecordingsRepository.formatDuration(st.elapsedMs)
                        btnRecordToggle.text = getString(R.string.btn_record_stop)
                        btnRecordToggle.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#0F172A"))
                        btnPauseToggle.visibility = View.VISIBLE
                        btnPauseToggle.text = getString(R.string.btn_resume)
                    }
                }
                if (st.errorMessage != null) {
                    Toast.makeText(this@MainActivity, st.errorMessage, Toast.LENGTH_LONG).show()
                    ScreenRecordService.clearTransientMessages()
                }
            }
        }
    }

    private fun refreshRecordings() {
        lifecycleScope.launch {
            val items = withContext(Dispatchers.IO) {
                RecordingsRepository.loadRecordings(this@MainActivity)
            }
            renderRecordingsList(items)
        }
    }

    private fun renderRecordingsList(items: List<RecordingItem>) {
        tvRecordingsTitle.text = getString(R.string.recordings_title_format, items.size)
        recordingsContainer.removeAllViews()
        tvEmptyRecordings.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE

        val density = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        for (item in items) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(Color.parseColor("#F8FAFC"))
                    setStroke(dp(1), Color.parseColor("#E2E8F0"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(8)
                }
            }

            val titleTv = TextView(this).apply {
                text = item.displayName
                textSize = 13.5f
                setTextColor(Color.parseColor("#0F172A"))
                setTypeface(null, android.graphics.Typeface.BOLD)
            }

            val metaParts = mutableListOf<String>()
            if (item.durationMs > 0L) metaParts.add(RecordingsRepository.formatDuration(item.durationMs))
            metaParts.add(RecordingsRepository.formatFileSize(item.sizeBytes))
            if (item.width > 0 && item.height > 0) metaParts.add("${item.width}×${item.height}")
            metaParts.add(RecordingsRepository.formatDate(item.dateAddedSec))

            val metaTv = TextView(this).apply {
                text = metaParts.joinToString(" · ")
                textSize = 12f
                setTextColor(Color.parseColor("#64748B"))
                setPadding(0, dp(2), 0, dp(8))
            }

            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val playBtn = makeItemButton(getString(R.string.btn_play), "#0F172A", Color.WHITE) {
                playRecording(item)
            }
            val shareBtn = makeItemButton(getString(R.string.btn_share), "#2563EB", Color.WHITE) {
                shareRecording(item)
            }
            val delBtn = makeItemButton(getString(R.string.btn_delete), "#FEE2E2", Color.parseColor("#B91C1C")) {
                confirmDelete(item)
            }

            btnRow.addView(playBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
            btnRow.addView(shareBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f).apply { marginEnd = dp(6) })
            btnRow.addView(delBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.8f))

            row.addView(titleTv)
            row.addView(metaTv)
            row.addView(btnRow)
            recordingsContainer.addView(row)
        }
    }

    private fun makeItemButton(label: String, bgHex: String, textColor: Int, onClick: () -> Unit): MaterialButton {
        val density = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()
        return MaterialButton(this).apply {
            text = label
            isAllCaps = false
            textSize = 12f
            setTextColor(textColor)
            backgroundTintList = ColorStateList.valueOf(Color.parseColor(bgHex))
            cornerRadius = dp(8)
            insetTop = 0
            insetBottom = 0
            minHeight = dp(38)
            minimumHeight = dp(38)
            includeFontPadding = false
            setPadding(dp(6), dp(6), dp(6), dp(6))
            setOnClickListener { onClick() }
        }
    }

    private fun playRecording(item: RecordingItem) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(item.uri, "video/mp4")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(Intent.createChooser(intent, getString(R.string.chooser_play_video)))
        } catch (_: Exception) {
            Toast.makeText(this, R.string.toast_no_video_player, Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareRecording(item: RecordingItem) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, item.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(Intent.createChooser(intent, getString(R.string.chooser_share_video)))
        } catch (_: Exception) {
            Toast.makeText(this, R.string.toast_no_share_app, Toast.LENGTH_SHORT).show()
        }
    }

    private fun confirmDelete(item: RecordingItem) {
        AlertDialog.Builder(this)
            .setTitle(R.string.dialog_delete_title)
            .setMessage(getString(R.string.dialog_delete_message, item.displayName))
            .setNegativeButton(R.string.btn_cancel, null)
            .setPositiveButton(R.string.btn_delete) { _, _ ->
                if (RecordingsRepository.deleteRecording(this, item)) {
                    Toast.makeText(this, R.string.toast_deleted, Toast.LENGTH_SHORT).show()
                    refreshRecordings()
                } else {
                    Toast.makeText(this, R.string.toast_delete_in_gallery, Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }
}
