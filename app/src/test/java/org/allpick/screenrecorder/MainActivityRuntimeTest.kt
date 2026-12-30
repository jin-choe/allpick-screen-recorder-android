package org.allpick.screenrecorder

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.Purchase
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
import java.util.Locale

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
        assertTrue(perms.contains("com.android.vending.BILLING"))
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
        try {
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
            val btnLanguage = activity.findViewById<Button>(R.id.btnLanguage)
            val btnRemoveAds = activity.findViewById<Button>(R.id.btnRemoveAds)

            assertNotNull(btnRecord)
            assertNotNull(btnRes720)
            assertNotNull(btnFps60)
            assertNotNull(btnBit12)
            assertNotNull(btnAudioBoth)
            assertNotNull(btnCd5)
            assertNotNull(btnLanguage)
            assertNotNull(btnRemoveAds)
            assertEquals(View.VISIBLE, btnRemoveAds.visibility)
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
        } finally {
            RuntimeEnvironment.setFontScale(1.0f)
        }
    }

    @Test
    fun allTenLocalesLoadStringsAndLaunchMainActivityCleanly() {
        val expectedTags = listOf("en", "ko", "zh", "ja", "hi", "ru", "es", "pt", "vi", "th")
        assertEquals(expectedTags, LocaleHelper.SUPPORTED_LANGUAGES.map { it.tag })

        // Verify normalizeTag resolves all 10 languages including regional variants and falls back to en
        assertEquals("en", LocaleHelper.normalizeTag("en-US"))
        assertEquals("ko", LocaleHelper.normalizeTag("ko_KR"))
        assertEquals("zh", LocaleHelper.normalizeTag("zh-Hans-CN"))
        assertEquals("ja", LocaleHelper.normalizeTag("ja-JP"))
        assertEquals("hi", LocaleHelper.normalizeTag("hi-IN"))
        assertEquals("ru", LocaleHelper.normalizeTag("ru-RU"))
        assertEquals("es", LocaleHelper.normalizeTag("es-419"))
        assertEquals("pt", LocaleHelper.normalizeTag("pt-BR"))
        assertEquals("vi", LocaleHelper.normalizeTag("vi-VN"))
        assertEquals("th", LocaleHelper.normalizeTag("th-TH"))
        assertEquals("en", LocaleHelper.normalizeTag("fr-FR"))
        assertEquals("en", LocaleHelper.normalizeTag(null))

        val seenTitles = mutableSetOf<String>()
        val seenNotices = mutableSetOf<String>()
        val app = ApplicationProvider.getApplicationContext<AllpickRecorderApp>()

        try {
            for (lang in LocaleHelper.SUPPORTED_LANGUAGES) {
                // Verify resource configuration context for each locale formats every parameterized string cleanly
                val cfg = Configuration(app.resources.configuration).apply {
                    setLocale(Locale.forLanguageTag(lang.tag))
                }
                val localizedCtx = app.createConfigurationContext(cfg)
                val title = localizedCtx.getString(R.string.header_title)
                val notice = localizedCtx.getString(R.string.notice_single_app_capture)
                assertFalse("header_title blank for ${lang.tag}", title.isBlank())
                assertFalse("notice_single_app_capture blank for ${lang.tag}", notice.isBlank())
                seenTitles.add(title)
                seenNotices.add(notice)

                // Verify all formatted strings resolve cleanly without IllegalFormatException
                assertTrue(localizedCtx.getString(R.string.status_countdown, 3).contains("3"))
                assertTrue(localizedCtx.getString(R.string.status_hint_last_saved, "rec.mp4").contains("rec.mp4"))
                assertTrue(localizedCtx.getString(R.string.recordings_title_format, 4).contains("4"))
                val footer = localizedCtx.getString(R.string.footer_info_format, BuildConfig.VERSION_NAME)
                assertTrue("Footer must contain version for ${lang.tag}", footer.contains(BuildConfig.VERSION_NAME))
                assertTrue("Footer must contain 100% for ${lang.tag}", footer.contains("100%"))
                assertTrue(localizedCtx.getString(R.string.dialog_delete_message, "clip.mp4").contains("clip.mp4"))
                assertTrue(localizedCtx.getString(R.string.error_start_failed, "denied").contains("denied"))
                assertTrue(localizedCtx.getString(R.string.error_encoder_failed, "codec").contains("codec"))
                assertTrue(localizedCtx.getString(R.string.notif_recording_title_detail, 1080, 1920, 30).contains("1080"))
                assertTrue(localizedCtx.getString(R.string.notif_paused_title, "00:15").contains("00:15"))
                assertTrue(localizedCtx.getString(R.string.toast_recording_saved, "clip.mp4").contains("clip.mp4"))
                assertTrue(localizedCtx.getString(R.string.toast_countdown, 5).contains("5"))
                assertFalse(localizedCtx.getString(R.string.btn_remove_ads).isBlank())
                assertFalse(localizedCtx.getString(R.string.adfree_dialog_title).isBlank())
                assertFalse(localizedCtx.getString(R.string.billing_not_ready).isBlank())
                assertFalse(localizedCtx.getString(R.string.btn_manage_subscription).isBlank())
                assertTrue(localizedCtx.getString(R.string.adfree_price_monthly_format, "₩5,000").contains("₩5,000"))
                assertTrue(localizedCtx.getString(R.string.adfree_price_yearly_format, "₩30,000").contains("₩30,000"))

                // Launch MainActivity under this locale qualifier
                RuntimeEnvironment.setQualifiers("${lang.tag}-w360dp-h800dp-xhdpi")
                val controller = Robolectric.buildActivity(MainActivity::class.java)
                    .create()
                    .start()
                    .resume()
                    .visible()
                val activity = controller.get()

                val btnLanguage = activity.findViewById<Button>(R.id.btnLanguage)
                val tvHeaderTitle = activity.findViewById<TextView>(R.id.tvHeaderTitle)
                val tvSingleAppNotice = activity.findViewById<TextView>(R.id.tvSingleAppNotice)
                assertEquals("🌐 ${lang.shortLabel}", btnLanguage.text.toString())
                assertEquals(title, tvHeaderTitle.text.toString())
                assertEquals(notice, tvSingleAppNotice.text.toString())

                controller.pause().stop().destroy()
            }
        } finally {
            RuntimeEnvironment.setQualifiers("en-w360dp-h800dp-xhdpi")
        }

        assertEquals("All 10 locales must provide distinct header titles", 10, seenTitles.size)
        assertEquals("All 10 locales must provide distinct single-app notices", 10, seenNotices.size)
    }

    @Test
    fun windowInsetsPaddingAppliesWithoutCompounding() {
        val controller = Robolectric.buildActivity(MainActivity::class.java)
            .create()
            .start()
            .resume()
            .visible()
        val activity = controller.get()

        val header = activity.findViewById<View>(R.id.headerContainer)
        val scroll = activity.findViewById<View>(R.id.mainScrollView)
        val adBanner = activity.findViewById<View>(R.id.adBannerContainer)

        val baseHeaderLeft = header.paddingLeft
        val baseHeaderTop = header.paddingTop
        val baseHeaderRight = header.paddingRight
        val baseHeaderBottom = header.paddingBottom

        val baseScrollLeft = scroll.paddingLeft
        val baseScrollRight = scroll.paddingRight

        val baseBannerLeft = adBanner.paddingLeft
        val baseBannerTop = adBanner.paddingTop
        val baseBannerRight = adBanner.paddingRight
        val baseBannerBottom = adBanner.paddingBottom

        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(12, 84, 16, 72))
            .build()

        // First dispatch
        ViewCompat.dispatchApplyWindowInsets(header, insets)
        ViewCompat.dispatchApplyWindowInsets(scroll, insets)
        ViewCompat.dispatchApplyWindowInsets(adBanner, insets)

        assertEquals(baseHeaderLeft + 12, header.paddingLeft)
        assertEquals(baseHeaderTop + 84, header.paddingTop)
        assertEquals(baseHeaderRight + 16, header.paddingRight)
        assertEquals(baseHeaderBottom, header.paddingBottom)

        assertEquals(baseScrollLeft + 12, scroll.paddingLeft)
        assertEquals(baseScrollRight + 16, scroll.paddingRight)

        assertEquals(baseBannerLeft + 12, adBanner.paddingLeft)
        assertEquals(baseBannerTop, adBanner.paddingTop)
        assertEquals(baseBannerRight + 16, adBanner.paddingRight)
        assertEquals(baseBannerBottom + 72, adBanner.paddingBottom)

        // Second dispatch with identical insets must NOT compound padding
        ViewCompat.dispatchApplyWindowInsets(header, insets)
        ViewCompat.dispatchApplyWindowInsets(scroll, insets)
        ViewCompat.dispatchApplyWindowInsets(adBanner, insets)

        assertEquals(baseHeaderLeft + 12, header.paddingLeft)
        assertEquals(baseHeaderTop + 84, header.paddingTop)
        assertEquals(baseHeaderRight + 16, header.paddingRight)
        assertEquals(baseHeaderBottom, header.paddingBottom)

        assertEquals(baseScrollLeft + 12, scroll.paddingLeft)
        assertEquals(baseScrollRight + 16, scroll.paddingRight)

        assertEquals(baseBannerLeft + 12, adBanner.paddingLeft)
        assertEquals(baseBannerTop, adBanner.paddingTop)
        assertEquals(baseBannerRight + 16, adBanner.paddingRight)
        assertEquals(baseBannerBottom + 72, adBanner.paddingBottom)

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
    fun adFreeBillingConstantsPersistenceAndUiStateWork() {
        val ctx = ApplicationProvider.getApplicationContext<AllpickRecorderApp>()
        assertEquals("allpick_ad_free", AdFreeBillingManager.PRODUCT_ID_AD_FREE)
        assertEquals("monthly", AdFreeBillingManager.BASE_PLAN_MONTHLY)
        assertEquals("yearly", AdFreeBillingManager.BASE_PLAN_YEARLY)

        try {
            AdFreeBillingManager.setAdFreeForTest(ctx, false)
            assertFalse(AdFreeBillingManager.isAdFree(ctx))

            AdFreeBillingManager.setAdFreeForTest(ctx, true)
            assertTrue(AdFreeBillingManager.isAdFree(ctx))
            val prefs = ctx.getSharedPreferences("allpick_billing_prefs", Context.MODE_PRIVATE)
            assertTrue(prefs.getBoolean("is_ad_free", false))

            val controller = Robolectric.buildActivity(MainActivity::class.java)
                .create()
                .start()
                .resume()
                .visible()
            val activity = controller.get()

            val btnRemoveAds = activity.findViewById<Button>(R.id.btnRemoveAds)
            val adBannerContainer = activity.findViewById<View>(R.id.adBannerContainer)
            assertEquals(activity.getString(R.string.btn_ad_free_active), btnRemoveAds.text.toString())
            assertEquals(View.GONE, adBannerContainer.visibility)

            var proceeded = false
            AdManager.showBeforeAction(activity) { proceeded = true }
            assertTrue("showBeforeAction must invoke onProceed cleanly when ad-free / Robolectric", proceeded)
            assertFalse("Interstitial must not be ready when ad-free", AdManager.isReadyToShow(activity))

            controller.pause().stop().destroy()
        } finally {
            AdFreeBillingManager.setAdFreeForTest(ctx, false)
        }
    }

    @Test
    fun billing8_purchasePendingRevocationEdgeToEdgeAndDialogWorkEndToEnd() {
        val ctx = ApplicationProvider.getApplicationContext<AllpickRecorderApp>()
        val promoJson = """
            {
              "apps": [
                {"packageId": "org.allpick.qrgenerator", "name": "QR", "subtitle": "Free", "badge": "Allpick", "live": true}
              ]
            }
        """.trimIndent()
        ctx.getSharedPreferences("allpick_cross_promo", Context.MODE_PRIVATE)
            .edit().putString("catalog_json_v1", promoJson).commit()

        try {
            AdFreeBillingManager.setAdFreeForTest(ctx, false)
            val controller = Robolectric.buildActivity(MainActivity::class.java)
                .create()
                .start()
                .resume()
                .visible()
            val activity = controller.get()
            val banner = activity.findViewById<View>(R.id.adBannerContainer)
            val crossPromo = activity.findViewById<View>(R.id.crossPromoContainer)
            val mainScroll = activity.findViewById<View>(R.id.mainScrollView)
            assertEquals(View.VISIBLE, banner.visibility)
            assertEquals(View.VISIBLE, crossPromo.visibility)

            val zeroInsets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.NONE)
                .build()
            ViewCompat.dispatchApplyWindowInsets(mainScroll, zeroInsets)
            val baseScrollBottom = mainScroll.paddingBottom

            // 1. PENDING purchase JSON (purchaseState: 4) MUST NOT unlock Ad-Free
            val pendingPurchase = Purchase(
                """{"orderId":"GPA.0001","packageName":"org.allpick.screenrecorder","productId":"allpick_ad_free","productIds":["allpick_ad_free"],"purchaseTime":1700000000000,"purchaseState":4,"purchaseToken":"tok_pending","acknowledged":false}""",
                "sig"
            )
            var pendingMsg: String? = null
            AdFreeBillingManager.handlePurchasesUpdatedForTest(
                activity,
                BillingClient.BillingResponseCode.OK,
                listOf(pendingPurchase)
            ) { pendingMsg = it }
            assertFalse(AdFreeBillingManager.isAdFree(activity))
            assertEquals(activity.getString(R.string.billing_purchase_pending), pendingMsg)
            assertEquals(View.VISIBLE, banner.visibility)

            // 2. USER_CANCELED must stay silent (no error toast message)
            var cancelMsg: String? = null
            AdFreeBillingManager.handlePurchasesUpdatedForTest(
                activity,
                BillingClient.BillingResponseCode.USER_CANCELED,
                null
            ) { cancelMsg = it }
            assertEquals(null, cancelMsg)

            // 3. Dialog renders cleanly in FREE state (buttons enabled, no manage button)
            val freeDialog = AdFreeDialog.showDialog(activity)
            assertNotNull(freeDialog)
            val freeDecor = freeDialog!!.window!!.decorView
            assertTrue(freeDecor.findViewWithTag<View>(AdFreeDialog.TAG_MONTHLY_BTN).isEnabled)
            assertTrue(freeDecor.findViewWithTag<View>(AdFreeDialog.TAG_YEARLY_BTN).isEnabled)
            assertEquals(null, freeDecor.findViewWithTag<View>(AdFreeDialog.TAG_MANAGE_SUBSCRIPTION))
            freeDialog.dismiss()

            // 4. PURCHASED JSON (purchaseState: 0) unlocks Ad-Free, hides banner & cross-promo, moves bottom inset to scroll
            val activePurchase = Purchase(
                """{"orderId":"GPA.0002","packageName":"org.allpick.screenrecorder","productId":"allpick_ad_free","productIds":["allpick_ad_free"],"purchaseTime":1700000001000,"purchaseState":0,"purchaseToken":"tok_active","acknowledged":true}""",
                "sig"
            )
            var successMsg: String? = null
            AdFreeBillingManager.handlePurchasesUpdatedForTest(
                activity,
                BillingClient.BillingResponseCode.OK,
                listOf(activePurchase)
            ) { successMsg = it }
            assertTrue(AdFreeBillingManager.isAdFree(activity))
            assertEquals(activity.getString(R.string.billing_purchase_success), successMsg)
            assertEquals(View.GONE, banner.visibility)
            assertEquals(View.GONE, crossPromo.visibility)

            val navInsets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, 84, 0, 72))
                .build()
            ViewCompat.dispatchApplyWindowInsets(mainScroll, navInsets)
            assertEquals(baseScrollBottom + 72, mainScroll.paddingBottom)

            var preUseRan = false
            AdManager.showBeforeAction(activity) { preUseRan = true }
            assertTrue(preUseRan)
            AdManager.triggerAfterRecordingSaved(activity)
            AdManager.showPendingPostRecordingIfInApp(activity)
            assertFalse(AdManager.isReadyToShow(activity))

            // 5. Dialog renders cleanly in SUBSCRIBED state (buttons disabled, manage button visible)
            val activeDialog = AdFreeDialog.showDialog(activity)
            assertNotNull(activeDialog)
            val activeDecor = activeDialog!!.window!!.decorView
            assertFalse(activeDecor.findViewWithTag<View>(AdFreeDialog.TAG_MONTHLY_BTN).isEnabled)
            assertFalse(activeDecor.findViewWithTag<View>(AdFreeDialog.TAG_YEARLY_BTN).isEnabled)
            val manageBtn = activeDecor.findViewWithTag<Button>(AdFreeDialog.TAG_MANAGE_SUBSCRIPTION)
            assertNotNull(manageBtn)
            assertEquals(activity.getString(R.string.btn_manage_subscription), manageBtn.text.toString())
            activeDialog.dismiss()

            // 6. Query error (!OK) preserves cached true entitlement
            AdFreeBillingManager.applyQueriedPurchasesForTest(
                activity,
                BillingClient.BillingResponseCode.SERVICE_UNAVAILABLE,
                emptyList()
            )
            assertTrue(AdFreeBillingManager.isAdFree(activity))
            assertEquals(View.GONE, banner.visibility)

            // 7. Query OK with empty list revokes entitlement and restores banner + cross-promo
            AdFreeBillingManager.applyQueriedPurchasesForTest(
                activity,
                BillingClient.BillingResponseCode.OK,
                emptyList()
            )
            assertFalse(AdFreeBillingManager.isAdFree(activity))
            assertEquals(View.VISIBLE, banner.visibility)
            assertEquals(View.VISIBLE, crossPromo.visibility)

            controller.pause().stop().destroy()
        } finally {
            AdFreeBillingManager.setAdFreeForTest(ctx, false)
            ctx.getSharedPreferences("allpick_cross_promo", Context.MODE_PRIVATE).edit().clear().commit()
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
