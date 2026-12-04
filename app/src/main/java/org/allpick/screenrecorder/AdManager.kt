package org.allpick.screenrecorder

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback

/**
 * Manages AdMob Interstitial Ads with strict UX & AdMob policy safeguards:
 * - NEVER shows an ad during countdown, active recording, or paused recording.
 * - Shows politely only AFTER a screen recording has stopped & saved, with a cooldown.
 */
object AdManager {
    private const val COOLDOWN_MS = 45_000L

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var interstitialAd: InterstitialAd? = null

    @Volatile
    private var isLoading = false

    @Volatile
    private var lastShownElapsedMs = 0L

    @Volatile
    private var retryCount = 0

    private fun isRecordingBusy(): Boolean =
        ScreenRecordService.state.value.phase != RecordingPhase.IDLE

    fun preloadInterstitial(context: Context) {
        if (BuildConfig.ADMOB_INTERSTITIAL_ID.isBlank()) return
        val appCtx = context.applicationContext
        mainHandler.post {
            if (isLoading || interstitialAd != null) return@post
            isLoading = true

            try {
                val request = AdRequest.Builder().build()
                InterstitialAd.load(
                    appCtx,
                    BuildConfig.ADMOB_INTERSTITIAL_ID,
                    request,
                    object : InterstitialAdLoadCallback() {
                        override fun onAdLoaded(ad: InterstitialAd) {
                            isLoading = false
                            retryCount = 0
                            interstitialAd = ad
                        }

                        override fun onAdFailedToLoad(error: LoadAdError) {
                            isLoading = false
                            interstitialAd = null
                            if (retryCount < 3) {
                                retryCount++
                                val delayMs = 15_000L * retryCount
                                mainHandler.postDelayed({ preloadInterstitial(appCtx) }, delayMs)
                            }
                        }
                    }
                )
            } catch (_: Throwable) {
                isLoading = false
                interstitialAd = null
            }
        }
    }

    fun isReadyToShow(): Boolean {
        if (isRecordingBusy()) return false
        if (interstitialAd == null) return false
        val now = SystemClock.elapsedRealtime()
        if (lastShownElapsedMs != 0L && (now - lastShownElapsedMs) < COOLDOWN_MS) {
            return false
        }
        return true
    }

    fun triggerAfterRecordingSaved(context: Context) {
        val appCtx = context.applicationContext
        mainHandler.postDelayed({
            if (isRecordingBusy()) return@postDelayed
            if (!isReadyToShow()) {
                preloadInterstitial(appCtx)
                return@postDelayed
            }
            try {
                val intent = Intent(appCtx, InterstitialAdActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                }
                appCtx.startActivity(intent)
            } catch (_: Exception) {
                // Ignore if background activity launch is restricted on specific OEM ROMs
            }
        }, 450L)
    }

    fun showInActivity(activity: Activity, onFinished: () -> Unit) {
        if (isRecordingBusy()) {
            onFinished()
            return
        }
        val ad = interstitialAd
        if (ad == null) {
            preloadInterstitial(activity)
            onFinished()
            return
        }

        interstitialAd = null
        lastShownElapsedMs = SystemClock.elapsedRealtime()

        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                preloadInterstitial(activity.applicationContext)
                onFinished()
            }

            override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                preloadInterstitial(activity.applicationContext)
                onFinished()
            }
        }
        try {
            ad.show(activity)
        } catch (_: Throwable) {
            preloadInterstitial(activity.applicationContext)
            onFinished()
        }
    }
}
