package org.allpick.screenrecorder

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages AdMob Interstitial Ads with strict UX, Ad-Free subscription & AdMob policy safeguards:
 * - Skips ALL ads immediately when the user has an active Ad-Free subscription.
 * - NEVER shows an ad during countdown, active recording, or paused recording.
 * - NEVER launches an out-of-app interstitial over other apps when recording stops in background.
 * - Supports pre-use interstitial inside MainActivity before starting a new recording (0 cooldown
 *   on first use, 60s cooldown afterwards, up to 2200ms load wait so it never hangs).
 * - Supports post-recording interstitial strictly in-app when the user returns to MainActivity (90s cooldown).
 */
object AdManager {
    private const val COOLDOWN_MS = 90_000L
    private const val PRE_USE_COOLDOWN_MS = 60_000L
    private const val PRE_USE_WAIT_TIMEOUT_MS = 2_200L

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var interstitialAd: InterstitialAd? = null

    @Volatile
    private var isLoading = false

    @Volatile
    private var lastShownElapsedMs = 0L

    @Volatile
    private var retryCount = 0

    @Volatile
    private var pendingPostRecordingInAppAd = false

    private var pendingPreUseWaiter: ((InterstitialAd?) -> Unit)? = null

    private fun isRobolectric(): Boolean =
        Build.FINGERPRINT.contains("robolectric", ignoreCase = true)

    private fun isRecordingBusy(): Boolean =
        ScreenRecordService.state.value.phase != RecordingPhase.IDLE

    fun clearCachedAd() {
        pendingPostRecordingInAppAd = false
        mainHandler.post {
            interstitialAd = null
            val waiter = pendingPreUseWaiter
            pendingPreUseWaiter = null
            waiter?.invoke(null)
        }
    }

    fun preloadInterstitial(context: Context) {
        val appCtx = context.applicationContext
        if (isRobolectric()) return
        if (AdFreeBillingManager.isAdFree(appCtx)) {
            clearCachedAd()
            return
        }
        if (BuildConfig.ADMOB_INTERSTITIAL_ID.isBlank()) return

        mainHandler.post {
            if (AdFreeBillingManager.isAdFree(appCtx)) {
                interstitialAd = null
                val waiter = pendingPreUseWaiter
                pendingPreUseWaiter = null
                waiter?.invoke(null)
                return@post
            }
            val existing = interstitialAd
            if (existing != null) {
                val waiter = pendingPreUseWaiter
                pendingPreUseWaiter = null
                waiter?.invoke(existing)
                return@post
            }
            if (isLoading) return@post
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
                            if (AdFreeBillingManager.isAdFree(appCtx)) {
                                interstitialAd = null
                                val waiter = pendingPreUseWaiter
                                pendingPreUseWaiter = null
                                waiter?.invoke(null)
                                return
                            }
                            interstitialAd = ad
                            val waiter = pendingPreUseWaiter
                            pendingPreUseWaiter = null
                            waiter?.invoke(ad)
                        }

                        override fun onAdFailedToLoad(error: LoadAdError) {
                            isLoading = false
                            interstitialAd = null
                            val waiter = pendingPreUseWaiter
                            pendingPreUseWaiter = null
                            waiter?.invoke(null)
                            if (!AdFreeBillingManager.isAdFree(appCtx) && retryCount < 3) {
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
                val waiter = pendingPreUseWaiter
                pendingPreUseWaiter = null
                waiter?.invoke(null)
            }
        }
    }

    fun isReadyToShow(context: Context): Boolean {
        if (isRobolectric()) return false
        if (AdFreeBillingManager.isAdFree(context)) return false
        if (isRecordingBusy()) return false
        if (interstitialAd == null) return false
        val now = SystemClock.elapsedRealtime()
        if (lastShownElapsedMs != 0L && (now - lastShownElapsedMs) < COOLDOWN_MS) {
            return false
        }
        return true
    }

    /**
     * Unified pre-use interstitial flow before starting a user action (e.g. starting screen recording).
     * - First use (lastShownElapsedMs == 0L) has 0 cooldown.
     * - Subsequent uses respect PRE_USE_COOLDOWN_MS (30s).
     * - Waits up to 2200ms if ad is not yet cached, then proceeds cleanly so UI never hangs.
     */
    fun showBeforeAction(activity: Activity, onProceed: () -> Unit) {
        val runOnMain = Runnable {
            val proceeded = AtomicBoolean(false)
            fun proceedOnce() {
                if (proceeded.compareAndSet(false, true)) {
                    onProceed()
                }
            }

            if (isRobolectric() ||
                AdFreeBillingManager.isAdFree(activity) ||
                isRecordingBusy() ||
                activity.isFinishing ||
                activity.isDestroyed ||
                BuildConfig.ADMOB_INTERSTITIAL_ID.isBlank()
            ) {
                proceedOnce()
                return@Runnable
            }

            val now = SystemClock.elapsedRealtime()
            if (lastShownElapsedMs != 0L && (now - lastShownElapsedMs) < PRE_USE_COOLDOWN_MS) {
                preloadInterstitial(activity.applicationContext)
                proceedOnce()
                return@Runnable
            }

            val cachedAd = interstitialAd
            if (cachedAd != null) {
                interstitialAd = null
                presentInterstitial(activity, cachedAd, ::proceedOnce)
                return@Runnable
            }

            // Not yet loaded: trigger preload and wait up to PRE_USE_WAIT_TIMEOUT_MS
            var waiter: ((InterstitialAd?) -> Unit)? = null
            val timeoutRunnable = Runnable {
                if (waiter != null && pendingPreUseWaiter === waiter) {
                    pendingPreUseWaiter = null
                }
                proceedOnce()
            }

            waiter = { loadedAd ->
                mainHandler.removeCallbacks(timeoutRunnable)
                if (!proceeded.get()) {
                    if (loadedAd != null &&
                        !activity.isFinishing &&
                        !activity.isDestroyed &&
                        !isRecordingBusy() &&
                        !AdFreeBillingManager.isAdFree(activity)
                    ) {
                        if (interstitialAd === loadedAd) {
                            interstitialAd = null
                        }
                        presentInterstitial(activity, loadedAd, ::proceedOnce)
                    } else {
                        proceedOnce()
                    }
                }
            }

            // Release any stale waiter safely before installing the new one
            pendingPreUseWaiter?.invoke(null)
            pendingPreUseWaiter = waiter
            mainHandler.postDelayed(timeoutRunnable, PRE_USE_WAIT_TIMEOUT_MS)
            preloadInterstitial(activity.applicationContext)
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            runOnMain.run()
        } else {
            mainHandler.post(runOnMain)
        }
    }

    /**
     * Policy-safe post-recording handler: NEVER launches an out-of-app Activity over other apps.
     * Instead, marks a pending in-app flag and preloads an interstitial so it only shows cleanly
     * inside MainActivity when the user returns to our app (respecting cooldown).
     */
    fun triggerAfterRecordingSaved(context: Context) {
        val appCtx = context.applicationContext
        if (isRobolectric() || AdFreeBillingManager.isAdFree(appCtx)) {
            pendingPostRecordingInAppAd = false
            return
        }
        pendingPostRecordingInAppAd = true
        preloadInterstitial(appCtx)
    }

    /**
     * Shows a pending post-recording interstitial strictly inside MainActivity (never out-of-app).
     */
    fun showPendingPostRecordingIfInApp(activity: Activity) {
        if (!pendingPostRecordingInAppAd) return
        pendingPostRecordingInAppAd = false
        if (isRobolectric() ||
            AdFreeBillingManager.isAdFree(activity) ||
            isRecordingBusy() ||
            activity.isFinishing ||
            activity.isDestroyed
        ) {
            return
        }
        if (!isReadyToShow(activity)) {
            preloadInterstitial(activity.applicationContext)
            return
        }
        showInActivity(activity) {}
    }

    fun showInActivity(activity: Activity, onFinished: () -> Unit) {
        val finished = AtomicBoolean(false)
        fun finishOnce() {
            if (finished.compareAndSet(false, true)) {
                onFinished()
            }
        }

        if (isRobolectric() ||
            AdFreeBillingManager.isAdFree(activity) ||
            isRecordingBusy() ||
            activity.isFinishing ||
            activity.isDestroyed
        ) {
            finishOnce()
            return
        }
        val ad = interstitialAd
        if (ad == null) {
            preloadInterstitial(activity)
            finishOnce()
            return
        }

        interstitialAd = null
        presentInterstitial(activity, ad, ::finishOnce)
    }

    private fun presentInterstitial(
        activity: Activity,
        ad: InterstitialAd,
        onDone: () -> Unit
    ) {
        lastShownElapsedMs = SystemClock.elapsedRealtime()
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                preloadInterstitial(activity.applicationContext)
                onDone()
            }

            override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                preloadInterstitial(activity.applicationContext)
                onDone()
            }
        }
        try {
            ad.show(activity)
        } catch (_: Throwable) {
            preloadInterstitial(activity.applicationContext)
            onDone()
        }
    }
}
