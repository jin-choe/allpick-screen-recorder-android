package org.allpick.screenrecorder

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity

/**
 * Lightweight translucent host Activity that displays the preloaded AdMob Interstitial
 * strictly after screen recording has stopped & saved.
 */
class InterstitialAdActivity : AppCompatActivity() {

    private var showed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (AdFreeBillingManager.isAdFree(this) || ScreenRecordService.state.value.phase != RecordingPhase.IDLE) {
            finish()
            return
        }
    }

    override fun onResume() {
        super.onResume()
        if (showed) return
        showed = true

        AdManager.showInActivity(this) {
            if (!isFinishing && !isDestroyed) {
                finish()
                @Suppress("DEPRECATION")
                overridePendingTransition(0, 0)
            }
        }
    }
}
