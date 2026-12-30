package org.allpick.screenrecorder

import android.app.Activity
import android.graphics.Color
import android.os.Build
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Configures Android 15/16 Edge-to-Edge rendering and applies WindowInsets padding
 * (status bar, navigation bar, display cutout) safely without compounding on repeated dispatches.
 */
object SystemBarsHelper {

    fun enableEdgeToEdge(
        activity: Activity,
        isLightStatusBarBackground: Boolean = false,
        isLightNavBarBackground: Boolean = true
    ) {
        val window = activity.window
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        run {
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = isLightStatusBarBackground
        controller.isAppearanceLightNavigationBars = isLightNavBarBackground
    }

    fun applySystemBarPadding(
        view: View,
        applyLeft: Boolean = true,
        applyTop: Boolean = false,
        applyRight: Boolean = true,
        applyBottom: Boolean = false
    ) {
        val baseLeft = view.paddingLeft
        val baseTop = view.paddingTop
        val baseRight = view.paddingRight
        val baseBottom = view.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(view) { v, windowInsets ->
            val bars = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(
                if (applyLeft) baseLeft + bars.left else baseLeft,
                if (applyTop) baseTop + bars.top else baseTop,
                if (applyRight) baseRight + bars.right else baseRight,
                if (applyBottom) baseBottom + bars.bottom else baseBottom
            )
            windowInsets
        }

        requestApplyInsetsWhenAttached(view)
    }

    /**
     * Applies side insets to scrollable content and dynamically moves bottom system-bar / IME
     * padding onto the content whenever [bottomBar] is null or GONE (e.g., ad-free subscribers).
     */
    fun applyContentSystemBarPadding(
        view: View,
        bottomBar: View? = null,
        applyLeft: Boolean = true,
        applyRight: Boolean = true
    ) {
        val baseLeft = view.paddingLeft
        val baseTop = view.paddingTop
        val baseRight = view.paddingRight
        val baseBottom = view.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(view) { v, windowInsets ->
            val bars = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = windowInsets.getInsets(WindowInsetsCompat.Type.ime())
            val bottomBarVisible = bottomBar != null && bottomBar.visibility != View.GONE
            val extraBottom = if (!bottomBarVisible) {
                maxOf(bars.bottom, ime.bottom)
            } else {
                maxOf(0, ime.bottom - bars.bottom)
            }
            v.setPadding(
                if (applyLeft) baseLeft + bars.left else baseLeft,
                baseTop,
                if (applyRight) baseRight + bars.right else baseRight,
                baseBottom + extraBottom
            )
            windowInsets
        }

        requestApplyInsetsWhenAttached(view)
    }

    private fun requestApplyInsetsWhenAttached(view: View) {
        if (view.isAttachedToWindow) {
            ViewCompat.requestApplyInsets(view)
        } else {
            view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    v.removeOnAttachStateChangeListener(this)
                    ViewCompat.requestApplyInsets(v)
                }

                override fun onViewDetachedFromWindow(v: View) = Unit
            })
        }
    }
}
