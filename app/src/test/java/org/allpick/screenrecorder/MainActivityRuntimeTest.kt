package org.allpick.screenrecorder

import android.content.pm.PackageManager
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = AllpickRecorderApp::class, qualifiers = "w360dp-h800dp-xhdpi")
class MainActivityRuntimeTest {

    @Test
    fun manifestContainsValidAdMobApplicationId() {
        val ctx = ApplicationProvider.getApplicationContext<AllpickRecorderApp>()
        val appInfo = ctx.packageManager.getApplicationInfo(
            ctx.packageName,
            PackageManager.GET_META_DATA
        )
        val appId = appInfo.metaData?.getString("com.google.android.gms.ads.APPLICATION_ID")
        assertNotNull("APPLICATION_ID metadata must not be null", appId)
        assertTrue(
            "APPLICATION_ID must start with ca-app-pub-, got: '$appId'",
            appId!!.startsWith("ca-app-pub-")
        )
        assertTrue(
            "BuildConfig.ADMOB_BANNER_ID must start with ca-app-pub-",
            BuildConfig.ADMOB_BANNER_ID.startsWith("ca-app-pub-")
        )
        assertTrue(
            "BuildConfig.ADMOB_INTERSTITIAL_ID must start with ca-app-pub-",
            BuildConfig.ADMOB_INTERSTITIAL_ID.startsWith("ca-app-pub-")
        )
    }

    @Test
    fun manifestDeclaresMediaProjectionForegroundServiceAndPermissions() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val pkgInfo = ctx.packageManager.getPackageInfo(
            ctx.packageName,
            PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES
        )
        val perms = pkgInfo.requestedPermissions?.toSet().orEmpty()
        assertTrue(perms.contains("android.permission.INTERNET"))
        assertTrue(perms.contains("com.google.android.gms.permission.AD_ID"))
        assertTrue(perms.contains("android.permission.FOREGROUND_SERVICE"))
        assertTrue(perms.contains("android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION"))
        assertTrue(perms.contains("android.permission.FOREGROUND_SERVICE_MICROPHONE"))
        assertTrue(perms.contains("android.permission.RECORD_AUDIO"))
        assertTrue(perms.contains("android.permission.POST_NOTIFICATIONS"))

        val services = pkgInfo.services?.map { it.name }.orEmpty()
        assertTrue(
            "ScreenRecordService must be registered in manifest",
            services.any { it.endsWith("ScreenRecordService") }
        )
    }

    @Test
    fun mainActivityLaunchesPersistsControlsAndNoButtonClipsAtLargeFontScale() {
        RuntimeEnvironment.setFontScale(1.3f)
        val controller = Robolectric.buildActivity(MainActivity::class.java)
            .create()
            .start()
            .resume()
            .visible()
        val activity = controller.get()

        val btnRecord = activity.findViewById<Button>(R.id.btnRecordToggle)
        val btnRes720 = activity.findViewById<Button>(R.id.btnRes720)
        val btnFps60 = activity.findViewById<Button>(R.id.btnFps60)
        val btnBit12 = activity.findViewById<Button>(R.id.btnBit12)
        val btnAudioBoth = activity.findViewById<Button>(R.id.btnAudioBoth)
        val btnCd5 = activity.findViewById<Button>(R.id.btnCd5)

        assertNotNull(btnRecord)
        assertNotNull(btnRes720)
        assertNotNull(btnFps60)
        assertNotNull(btnBit12)
        assertNotNull(btnAudioBoth)
        assertNotNull(btnCd5)
        assertNotNull(activity.findViewById(R.id.adBannerContainer))
        assertNotNull(activity.findViewById(R.id.tvPrivacyLink))

        btnRes720.performClick()
        btnFps60.performClick()
        btnBit12.performClick()
        btnAudioBoth.performClick()
        btnCd5.performClick()

        val saved = RecorderPrefs.load(activity)
        assertEquals(ResolutionPreset.HD_720, saved.resolution)
        assertEquals(60, saved.fps)
        assertEquals(12, saved.bitrateMbps)
        assertEquals(AudioMode.INTERNAL_AND_MIC, saved.audioMode)
        assertEquals(5, saved.countdownSec)

        // Measure & layout at narrow 360dp phone width with 1.3x font scale
        val root = activity.findViewById<ViewGroup>(android.R.id.content)
        val widthSpec = View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(2800, View.MeasureSpec.EXACTLY)
        root.measure(widthSpec, heightSpec)
        root.layout(0, 0, 720, 2800)

        val allButtons = mutableListOf<Button>()
        collectButtons(root, allButtons)
        assertTrue("Expected at least 18 buttons in MainActivity", allButtons.size >= 18)

        for (btn in allButtons) {
            if (btn.visibility != View.VISIBLE) continue
            assertEquals(
                "Button '${btn.text}' must use WRAP_CONTENT height to prevent clipping",
                ViewGroup.LayoutParams.WRAP_CONTENT,
                btn.layoutParams.height
            )
            val layout = btn.layout
            if (layout != null) {
                val needed = layout.height + btn.totalPaddingTop + btn.totalPaddingBottom
                assertTrue(
                    "Button '${btn.text}' clipped vertically! measured=${btn.measuredHeight} < needed=$needed",
                    btn.measuredHeight >= needed
                )
            }
        }

        controller.pause().stop().destroy()
    }

    @Test
    fun alignedSizeMathAlwaysProduces16pxAlignedDimensionsWithoutUpscaling() {
        val cases = listOf(
            Triple(1080, 2340, ResolutionPreset.HD_720),
            Triple(1080, 2340, ResolutionPreset.FHD_1080),
            Triple(1440, 3120, ResolutionPreset.NATIVE),
            Triple(2400, 1080, ResolutionPreset.FHD_1080),
            Triple(720, 1600, ResolutionPreset.FHD_1080)
        )
        for ((w, h, preset) in cases) {
            val (outW, outH) = RecorderPrefs.computeAlignedSize(w, h, preset)
            assertEquals("Width $outW must be divisible by 16", 0, outW % 16)
            assertEquals("Height $outH must be divisible by 16", 0, outH % 16)
            assertTrue("Must not upscale width ($outW > $w)", outW <= w)
            assertTrue("Must not upscale height ($outH > $h)", outH <= h)
            assertTrue("Width must be positive", outW >= 320)
            assertTrue("Height must be positive", outH >= 320)
        }
    }

    @Test
    fun formattingHelpersProduceCleanReadableStrings() {
        assertEquals("00:00", RecordingsRepository.formatDuration(0L))
        assertEquals("01:05", RecordingsRepository.formatDuration(65_000L))
        assertEquals("1:02:03", RecordingsRepository.formatDuration(3723_000L))
        assertFalse(RecordingsRepository.formatFileSize(15_728_640L).isBlank())
    }

    private fun collectButtons(parent: ViewGroup, out: MutableList<Button>) {
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (child is Button) {
                out.add(child)
            } else if (child is ViewGroup) {
                collectButtons(child, out)
            }
        }
    }
}
