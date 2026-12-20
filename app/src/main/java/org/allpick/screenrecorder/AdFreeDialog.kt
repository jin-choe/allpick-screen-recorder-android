package org.allpick.screenrecorder

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Clean Material subscription dialog for removing all banner & interstitial ads.
 */
object AdFreeDialog {

    fun show(activity: Activity, onStatusChanged: (() -> Unit)? = null) {
        if (activity.isFinishing || activity.isDestroyed) return

        AdFreeBillingManager.initialize(activity)
        val isAdFree = AdFreeBillingManager.isAdFree(activity)
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val scrollView = ScrollView(activity).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(8))
        }

        val subtitleTv = TextView(activity).apply {
            text = activity.getString(R.string.adfree_dialog_subtitle)
            setTextColor(Color.parseColor("#475569"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setPadding(0, 0, 0, dp(12))
        }
        root.addView(subtitleTv)

        if (isAdFree) {
            val activeBadge = TextView(activity).apply {
                text = activity.getString(R.string.adfree_active_badge)
                setTextColor(Color.parseColor("#065F46"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    setColor(Color.parseColor("#D1FAE5"))
                    setStroke(dp(1), Color.parseColor("#10B981"))
                }
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(12)
                }
            }
            root.addView(activeBadge)
        }

        val monthlyCard = buildPlanCard(
            activity = activity,
            title = activity.getString(R.string.adfree_plan_monthly_title),
            price = AdFreeBillingManager.getMonthlyPriceText(activity),
            desc = activity.getString(R.string.adfree_plan_monthly_desc),
            badgeText = null,
            highlighted = false,
            enabled = !isAdFree,
            dp = ::dp
        ) {
            if (AdFreeBillingManager.isAdFree(activity)) return@buildPlanCard
            AdFreeBillingManager.launchSubscription(
                activity,
                AdFreeBillingManager.BASE_PLAN_MONTHLY
            ) { msg ->
                if (!activity.isFinishing && !activity.isDestroyed) {
                    Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                    onStatusChanged?.invoke()
                }
            }
        }
        root.addView(monthlyCard)

        val yearlyCard = buildPlanCard(
            activity = activity,
            title = activity.getString(R.string.adfree_plan_yearly_title),
            price = AdFreeBillingManager.getYearlyPriceText(activity),
            desc = activity.getString(R.string.adfree_plan_yearly_desc),
            badgeText = activity.getString(R.string.adfree_yearly_badge),
            highlighted = true,
            enabled = !isAdFree,
            dp = ::dp
        ) {
            if (AdFreeBillingManager.isAdFree(activity)) return@buildPlanCard
            AdFreeBillingManager.launchSubscription(
                activity,
                AdFreeBillingManager.BASE_PLAN_YEARLY
            ) { msg ->
                if (!activity.isFinishing && !activity.isDestroyed) {
                    Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                    onStatusChanged?.invoke()
                }
            }
        }
        root.addView(yearlyCard)

        val noteTv = TextView(activity).apply {
            text = activity.getString(R.string.adfree_footer_note)
            setTextColor(Color.parseColor("#64748B"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(0, dp(4), 0, dp(4))
        }
        root.addView(noteTv)

        scrollView.addView(root)

        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.adfree_dialog_title)
            .setView(scrollView)
            .setNeutralButton(R.string.adfree_btn_restore) { _, _ ->
                AdFreeBillingManager.refreshPurchases(activity) { active ->
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        val msgRes = if (active) {
                            R.string.billing_restore_active
                        } else {
                            R.string.billing_restore_none
                        }
                        Toast.makeText(activity, msgRes, Toast.LENGTH_LONG).show()
                        onStatusChanged?.invoke()
                    }
                }
            }
            .setPositiveButton(R.string.adfree_btn_close, null)
            .create()

        val purchaseListener: (Boolean) -> Unit = { nowAdFree ->
            if (nowAdFree && !isAdFree && dialog.isShowing && !activity.isFinishing && !activity.isDestroyed) {
                onStatusChanged?.invoke()
                dialog.dismiss()
            }
        }
        AdFreeBillingManager.addListener(purchaseListener)
        dialog.setOnDismissListener {
            AdFreeBillingManager.removeListener(purchaseListener)
        }
        dialog.show()
    }

    private fun buildPlanCard(
        activity: Activity,
        title: String,
        price: String,
        desc: String,
        badgeText: String?,
        highlighted: Boolean,
        enabled: Boolean,
        dp: (Int) -> Int,
        onSubscribeClick: () -> Unit
    ): LinearLayout {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            alpha = if (enabled) 1f else 0.55f
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(if (highlighted) Color.parseColor("#FFF1F2") else Color.parseColor("#F8FAFC"))
                setStroke(
                    dp(if (highlighted) 2 else 1),
                    Color.parseColor(if (highlighted) "#E11D48" else "#CBD5E1")
                )
            }
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(10)
            }
        }

        if (!badgeText.isNullOrBlank()) {
            val badgeTv = TextView(activity).apply {
                text = badgeText
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTypeface(typeface, Typeface.BOLD)
                background = GradientDrawable().apply {
                    cornerRadius = dp(99).toFloat()
                    setColor(Color.parseColor("#E11D48"))
                }
                setPadding(dp(10), dp(3), dp(10), dp(3))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(6)
                }
            }
            card.addView(badgeTv)
        }

        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val titleTv = TextView(activity).apply {
            text = title
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val priceTv = TextView(activity).apply {
            text = price
            setTextColor(Color.parseColor(if (highlighted) "#BE123C" else "#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(typeface, Typeface.BOLD)
        }

        headerRow.addView(titleTv)
        headerRow.addView(priceTv)
        card.addView(headerRow)

        val descTv = TextView(activity).apply {
            text = desc
            setTextColor(Color.parseColor("#475569"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(4), 0, dp(10))
        }
        card.addView(descTv)

        val subBtn = MaterialButton(activity).apply {
            text = activity.getString(R.string.adfree_btn_subscribe)
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(Color.WHITE)
            backgroundTintList = ColorStateList.valueOf(
                Color.parseColor(if (highlighted) "#E11D48" else "#0F172A")
            )
            cornerRadius = dp(10)
            insetTop = 0
            insetBottom = 0
            minHeight = dp(42)
            includeFontPadding = false
            setPadding(dp(12), dp(8), dp(12), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            isEnabled = enabled
            isClickable = enabled
            if (enabled) {
                setOnClickListener { onSubscribeClick() }
            }
        }
        card.addView(subBtn)

        return card
    }
}
