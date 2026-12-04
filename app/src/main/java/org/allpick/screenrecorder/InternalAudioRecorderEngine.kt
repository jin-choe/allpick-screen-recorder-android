package org.allpick.screenrecorder

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import android.view.Surface
import androidx.annotation.RequiresApi
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.min

/**
 * Hardware H.264 + AAC screen recorder supporting Android 10+ Internal Audio
 * (AudioPlaybackCapture) and optional real-time PCM mixing with Microphone audio.
 */
@RequiresApi(Build.VERSION_CODES.Q)
class InternalAudioRecorderEngine(
    private val width: Int,
    private val height: Int,
    private val fps: Int,
    private val videoBitrate: Int,
    private val includeMic: Boolean,
    private val mediaProjection: MediaProjection,
    private val outputFd: FileDescriptor
) {
    private val sampleRate = 48000
    private val channelCount = 2
    private val audioBitrate = 128_000

    private var videoEncoder: MediaCodec? = null
    private var audioEncoder: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var inputSurface: Surface? = null

    private var internalAudioRecord: AudioRecord? = null
    private var micAudioRecord: AudioRecord? = null

    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)

    private val muxerLock = Any()
    private var videoTrackIndex = -1
    private var audioTrackIndex = -1
    private var muxerStarted = false

    private var pauseStartUs = 0L
    private var totalPausedUs = 0L
    private var lastVideoPtsUs = -1L
    private var lastAudioPtsUs = -1L

    private var videoThread: Thread? = null
    private var audioCaptureThread: Thread? = null
    private var audioDrainThread: Thread? = null

    @SuppressLint("MissingPermission")
    fun prepare(): Surface {
        val videoFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, videoBitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        }
        val vEnc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        vEnc.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = vEnc.createInputSurface()
        vEnc.start()
        videoEncoder = vEnc
        inputSurface = surface

        val audioFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channelCount).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, audioBitrate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        val aEnc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        aEnc.configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        aEnc.start()
        audioEncoder = aEnc

        muxer = MediaMuxer(outputFd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(8192)

        val captureConfig = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()

        val pcmFormat = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()

        internalAudioRecord = AudioRecord.Builder()
            .setAudioFormat(pcmFormat)
            .setBufferSizeInBytes(minBuf * 2)
            .setAudioPlaybackCaptureConfig(captureConfig)
            .build()

        if (includeMic) {
            val micMinBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)
            micAudioRecord = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                micMinBuf * 2
            )
        }

        return surface
    }

    fun start() {
        running.set(true)
        paused.set(false)
        totalPausedUs = 0L
        lastVideoPtsUs = -1L
        lastAudioPtsUs = -1L

        internalAudioRecord?.startRecording()
        micAudioRecord?.startRecording()

        videoThread = thread(name = "AllpickVideoDrain") { drainVideoLoop() }
        audioCaptureThread = thread(name = "AllpickAudioCapture") { captureAudioLoop() }
        audioDrainThread = thread(name = "AllpickAudioDrain") { drainAudioLoop() }
    }

    fun pause() {
        if (paused.compareAndSet(false, true)) {
            pauseStartUs = System.nanoTime() / 1000L
        }
    }

    fun resume() {
        if (paused.compareAndSet(true, false)) {
            val nowUs = System.nanoTime() / 1000L
            if (pauseStartUs > 0L && nowUs > pauseStartUs) {
                totalPausedUs += (nowUs - pauseStartUs)
            }
            pauseStartUs = 0L
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        paused.set(false)

        try {
            videoEncoder?.signalEndOfInputStream()
        } catch (_: Exception) {}

        try {
            audioCaptureThread?.join(1500)
        } catch (_: Exception) {}
        try {
            audioDrainThread?.join(1500)
        } catch (_: Exception) {}
        try {
            videoThread?.join(2000)
        } catch (_: Exception) {}

        releaseResources()
    }

    private fun startMuxerIfReady() {
        synchronized(muxerLock) {
            if (!muxerStarted && videoTrackIndex >= 0 && audioTrackIndex >= 0) {
                muxer?.start()
                muxerStarted = true
            }
        }
    }

    private fun drainVideoLoop() {
        val encoder = videoEncoder ?: return
        val bufferInfo = MediaCodec.BufferInfo()
        val startTimeUs = System.nanoTime() / 1000L
        while (true) {
            val index = try {
                encoder.dequeueOutputBuffer(bufferInfo, 10_000L)
            } catch (_: Exception) {
                break
            }
            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    synchronized(muxerLock) {
                        if (videoTrackIndex < 0) {
                            videoTrackIndex = muxer?.addTrack(encoder.outputFormat) ?: -1
                            startMuxerIfReady()
                        }
                    }
                }
                index >= 0 -> {
                    val outBuf = encoder.getOutputBuffer(index)
                    if (outBuf != null && (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && bufferInfo.size > 0) {
                        if (!paused.get()) {
                            synchronized(muxerLock) {
                                if (muxerStarted) {
                                    val nowRelUs = ((System.nanoTime() / 1000L) - startTimeUs - totalPausedUs).coerceAtLeast(0L)
                                    val ptsUs = if (nowRelUs <= lastVideoPtsUs) lastVideoPtsUs + 1000L else nowRelUs
                                    lastVideoPtsUs = ptsUs
                                    bufferInfo.presentationTimeUs = ptsUs
                                    outBuf.position(bufferInfo.offset)
                                    outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                    try {
                                        muxer?.writeSampleData(videoTrackIndex, outBuf, bufferInfo)
                                    } catch (_: Exception) {}
                                }
                            }
                        }
                    }
                    encoder.releaseOutputBuffer(index, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        break
                    }
                }
                !running.get() -> {
                    // Waiting for EOS
                }
            }
        }
    }

    private fun captureAudioLoop() {
        val encoder = audioEncoder ?: return
        val internalRec = internalAudioRecord ?: return
        val micRec = micAudioRecord

        val samplesPerChunk = 1024 // frames per AAC packet
        val stereoBytes = samplesPerChunk * channelCount * 2 // 4096 bytes
        val monoBytes = samplesPerChunk * 2 // 2048 bytes

        val internalBuf = ByteArray(stereoBytes)
        val micBuf = ByteArray(monoBytes)
        val mixBuf = ByteArray(stereoBytes)

        var totalAudioFramesEncoded = 0L

        while (running.get()) {
            val readInternal = internalRec.read(internalBuf, 0, internalBuf.size)
            val readMic = if (micRec != null) micRec.read(micBuf, 0, micBuf.size) else 0

            if (readInternal <= 0 && readMic <= 0) continue
            if (paused.get()) continue

            val frameCount = if (readInternal > 0) readInternal / 4 else readMic / 2
            val bytesToSend = frameCount * 4
            if (bytesToSend <= 0) continue

            val outArray = if (micRec != null && readMic > 0) {
                val intShorts = ByteBuffer.wrap(internalBuf).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                val micShorts = ByteBuffer.wrap(micBuf).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                val outShorts = ByteBuffer.wrap(mixBuf).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                val micFrames = readMic / 2
                val intFrames = if (readInternal > 0) readInternal / 4 else 0
                for (i in 0 until frameCount) {
                    val iL = if (i < intFrames) intShorts.get(i * 2).toInt() else 0
                    val iR = if (i < intFrames) intShorts.get(i * 2 + 1).toInt() else 0
                    val m = if (i < micFrames) micShorts.get(i).toInt() else 0
                    val mixedL = (iL + m).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                    val mixedR = (iR + m).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                    outShorts.put(i * 2, mixedL)
                    outShorts.put(i * 2 + 1, mixedR)
                }
                mixBuf
            } else {
                internalBuf
            }

            val inputIdx = try {
                encoder.dequeueInputBuffer(10_000L)
            } catch (_: Exception) {
                break
            }
            if (inputIdx >= 0) {
                val inBuf = encoder.getInputBuffer(inputIdx)
                if (inBuf != null) {
                    inBuf.clear()
                    val copyLen = min(inBuf.capacity(), bytesToSend)
                    inBuf.put(outArray, 0, copyLen)
                    val ptsUs = (totalAudioFramesEncoded * 1_000_000L) / sampleRate
                    totalAudioFramesEncoded += (copyLen / 4)
                    try {
                        encoder.queueInputBuffer(inputIdx, 0, copyLen, ptsUs, 0)
                    } catch (_: Exception) {
                        break
                    }
                }
            }
        }

        // Send EOS to audio encoder
        try {
            val idx = encoder.dequeueInputBuffer(20_000L)
            if (idx >= 0) {
                val ptsUs = (totalAudioFramesEncoded * 1_000_000L) / sampleRate
                encoder.queueInputBuffer(idx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
        } catch (_: Exception) {}
    }

    private fun drainAudioLoop() {
        val encoder = audioEncoder ?: return
        val bufferInfo = MediaCodec.BufferInfo()
        while (true) {
            val index = try {
                encoder.dequeueOutputBuffer(bufferInfo, 10_000L)
            } catch (_: Exception) {
                break
            }
            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    synchronized(muxerLock) {
                        if (audioTrackIndex < 0) {
                            audioTrackIndex = muxer?.addTrack(encoder.outputFormat) ?: -1
                            startMuxerIfReady()
                        }
                    }
                }
                index >= 0 -> {
                    val outBuf = encoder.getOutputBuffer(index)
                    if (outBuf != null && (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && bufferInfo.size > 0) {
                        synchronized(muxerLock) {
                            if (muxerStarted) {
                                val ptsUs = if (bufferInfo.presentationTimeUs <= lastAudioPtsUs) {
                                    lastAudioPtsUs + 1000L
                                } else {
                                    bufferInfo.presentationTimeUs
                                }
                                lastAudioPtsUs = ptsUs
                                bufferInfo.presentationTimeUs = ptsUs
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                try {
                                    muxer?.writeSampleData(audioTrackIndex, outBuf, bufferInfo)
                                } catch (_: Exception) {}
                            }
                        }
                    }
                    encoder.releaseOutputBuffer(index, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        break
                    }
                }
                !running.get() -> {
                    // Waiting for EOS
                }
            }
        }
    }

    private fun releaseResources() {
        try { internalAudioRecord?.stop() } catch (_: Exception) {}
        try { internalAudioRecord?.release() } catch (_: Exception) {}
        internalAudioRecord = null

        try { micAudioRecord?.stop() } catch (_: Exception) {}
        try { micAudioRecord?.release() } catch (_: Exception) {}
        micAudioRecord = null

        try { videoEncoder?.stop() } catch (_: Exception) {}
        try { videoEncoder?.release() } catch (_: Exception) {}
        videoEncoder = null

        try { audioEncoder?.stop() } catch (_: Exception) {}
        try { audioEncoder?.release() } catch (_: Exception) {}
        audioEncoder = null

        try { inputSurface?.release() } catch (_: Exception) {}
        inputSurface = null

        synchronized(muxerLock) {
            if (muxerStarted) {
                try { muxer?.stop() } catch (_: Exception) {}
            }
            try { muxer?.release() } catch (_: Exception) {}
            muxer = null
            muxerStarted = false
        }
    }
}
