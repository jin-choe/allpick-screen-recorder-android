package org.allpick.screenrecorder

import android.app.Application
import com.google.android.gms.ads.MobileAds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AllpickRecorderApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        AdFreeBillingManager.initialize(this)
        appScope.launch {
            try {
                MobileAds.initialize(this@AllpickRecorderApp) {
                    if (!AdFreeBillingManager.isAdFree(this@AllpickRecorderApp)) {
                        AdManager.preloadInterstitial(this@AllpickRecorderApp)
                    }
                }
            } catch (_: Throwable) {
                // Never crash app startup if Play Services / WebView is temporarily unavailable
            }
        }
    }
}
