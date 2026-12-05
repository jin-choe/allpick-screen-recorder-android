package org.allpick.screenrecorder

import android.content.Context
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class ResolutionPreset(val shortSidePx: Int, val label: String) {
    HD_720(720, "720p HD"),
    FHD_1080(1080, "1080p FHD"),
    NATIVE(1440, "Original HD");

    companion object {
        fun fromName(name: String?): ResolutionPreset =
            entries.firstOrNull { it.name == name } ?: FHD_1080
    }
}

enum class AudioMode(val label: String, val needsMicPermission: Boolean, val needsInternalAudio: Boolean) {
    MUTE("Mute", false, false),
    MIC("Mic", true, false),
    INTERNAL("Internal Audio", true, true),
    INTERNAL_AND_MIC("Internal + Mic", true, true);

    companion object {
        fun fromName(name: String?): AudioMode =
            entries.firstOrNull { it.name == name } ?: MIC
    }
}

data class RecorderConfig(
    val resolution: ResolutionPreset = ResolutionPreset.FHD_1080,
    val fps: Int = 30,
    val bitrateMbps: Int = 8,
    val audioMode: AudioMode = AudioMode.MIC,
    val countdownSec: Int = 3,
    val showFloatingBubble: Boolean = true,
    val shakeToStop: Boolean = false,
    val stopOnScreenOff: Boolean = true,
    val captureFullScreen: Boolean = true
)

object RecorderPrefs {
    private const val PREF_NAME = "allpick_screen_recorder_prefs"
    private const val KEY_RES = "resolution"
    private const val KEY_FPS = "fps"
    private const val KEY_BITRATE = "bitrate_mbps"
    private const val KEY_AUDIO = "audio_mode"
    private const val KEY_COUNTDOWN = "countdown_sec"
    private const val KEY_FLOATING = "show_floating_bubble"
    private const val KEY_SHAKE = "shake_to_stop"
    private const val KEY_SCREEN_OFF = "stop_on_screen_off"
    private const val KEY_FULL_SCREEN = "capture_full_screen"

    val ALLOWED_FPS = listOf(24, 30, 60)
    val ALLOWED_BITRATE_MBPS = listOf(4, 8, 12, 16)
    val ALLOWED_COUNTDOWN = listOf(0, 3, 5)

    fun load(context: Context): RecorderConfig {
        val p = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val fps = p.getInt(KEY_FPS, 30).let { if (it in ALLOWED_FPS) it else 30 }
        val bitrate = p.getInt(KEY_BITRATE, 8).let { if (it in ALLOWED_BITRATE_MBPS) it else 8 }
        val countdown = p.getInt(KEY_COUNTDOWN, 3).let { if (it in ALLOWED_COUNTDOWN) it else 3 }
        return RecorderConfig(
            resolution = ResolutionPreset.fromName(p.getString(KEY_RES, ResolutionPreset.FHD_1080.name)),
            fps = fps,
            bitrateMbps = bitrate,
            audioMode = AudioMode.fromName(p.getString(KEY_AUDIO, AudioMode.MIC.name)),
            countdownSec = countdown,
            showFloatingBubble = p.getBoolean(KEY_FLOATING, true),
            shakeToStop = p.getBoolean(KEY_SHAKE, false),
            stopOnScreenOff = p.getBoolean(KEY_SCREEN_OFF, true),
            captureFullScreen = p.getBoolean(KEY_FULL_SCREEN, true)
        )
    }

    fun save(context: Context, config: RecorderConfig) {
        val safeFps = if (config.fps in ALLOWED_FPS) config.fps else 30
        val safeBitrate = if (config.bitrateMbps in ALLOWED_BITRATE_MBPS) config.bitrateMbps else 8
        val safeCountdown = if (config.countdownSec in ALLOWED_COUNTDOWN) config.countdownSec else 3
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_RES, config.resolution.name)
            .putInt(KEY_FPS, safeFps)
            .putInt(KEY_BITRATE, safeBitrate)
            .putString(KEY_AUDIO, config.audioMode.name)
            .putInt(KEY_COUNTDOWN, safeCountdown)
            .putBoolean(KEY_FLOATING, config.showFloatingBubble)
            .putBoolean(KEY_SHAKE, config.shakeToStop)
            .putBoolean(KEY_SCREEN_OFF, config.stopOnScreenOff)
            .putBoolean(KEY_FULL_SCREEN, config.captureFullScreen)
            .apply()
    }

    /**
     * Computes hardware-encoder-safe (16px-aligned) recording dimensions preserving
     * display aspect ratio without upscaling past actual screen pixels.
     */
    fun computeAlignedSize(
        screenWidth: Int,
        screenHeight: Int,
        preset: ResolutionPreset
    ): Pair<Int, Int> {
        val safeW = max(320, screenWidth)
        val safeH = max(320, screenHeight)
        val shortSide = min(safeW, safeH)
        val targetShort = min(shortSide, preset.shortSidePx)
        val scale = targetShort.toDouble() / shortSide.toDouble()

        val rawW = (safeW * scale).roundToInt()
        val rawH = (safeH * scale).roundToInt()

        val alignedW = max(16, (rawW / 16) * 16)
        val alignedH = max(16, (rawH / 16) * 16)
        return alignedW to alignedH
    }
}
