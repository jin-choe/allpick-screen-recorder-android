package org.allpick.screenrecorder

import android.app.Activity
import android.content.DialogInterface
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Clean Material subscription dialog for removing all banner & interstitial ads.
 */
object AdFreeDialog {

    internal const val TAG_MANAGE_SUBSCRIPTION = "btn_manage_subscription"
    internal const val TAG_MONTHLY_BTN = "btn_subscribe_monthly"
    internal const val TAG_YEARLY_BTN = "btn_subscribe_yearly"

    private data class PlanCardViews(
        val card: LinearLayout,
        val priceView: TextView,
        val subscribeButton: MaterialButton
    )

    fun show(activity: Activity, onStatusChanged: (() -> Unit)? = null) {
        showDialog(activity, onStatusChanged)
    }

    internal fun showDialog(activity: Activity, onStatusChanged: (() -> Unit)? = null): AlertDialog? {
        if (activity.isFinishing || activity.isDestroyed) return null

        AdFreeBillingManager.initialize(activity)
        val initialAdFree = AdFreeBillingManager.isAdFree(activity)
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()
        var purchaseInFlight = false
        var restoreInFlight = false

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

        if (initialAdFree) {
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
                    bottomMargin = dp(8)
                }
            }
            root.addView(activeBadge)

            val manageBtn = MaterialButton(activity).apply {
                tag = TAG_MANAGE_SUBSCRIPTION
                text = activity.getString(R.string.btn_manage_subscription)
                isAllCaps = false
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(Color.parseColor("#065F46"))
                backgroundTintList = ColorStateList.valueOf(Color.WHITE)
                strokeColor = ColorStateList.valueOf(Color.parseColor("#10B981"))
                strokeWidth = dp(1)
                cornerRadius = dp(10)
                insetTop = 0
                insetBottom = 0
                minHeight = dp(40)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(12)
                }
                setOnClickListener { openManageSubscription(activity) }
            }
            root.addView(manageBtn)
        }

        lateinit var monthlyViews: PlanCardViews
        lateinit var yearlyViews: PlanCardViews

        fun syncCardStates() {
            val enabled = !AdFreeBillingManager.isAdFree(activity) && !purchaseInFlight && !restoreInFlight
            val alphaVal = if (enabled) 1f else 0.55f
            monthlyViews.card.alpha = alphaVal
            monthlyViews.subscribeButton.isEnabled = enabled
            monthlyViews.subscribeButton.isClickable = enabled
            yearlyViews.card.alpha = alphaVal
            yearlyViews.subscribeButton.isEnabled = enabled
            yearlyViews.subscribeButton.isClickable = enabled
        }

        fun launchPlan(basePlanId: String) {
            if (purchaseInFlight || restoreInFlight || AdFreeBillingManager.isAdFree(activity)) return
            purchaseInFlight = true
            syncCardStates()
            AdFreeBillingManager.launchSubscription(
                activity = activity,
                basePlanId = basePlanId,
                onMessage = { msg ->
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                        onStatusChanged?.invoke()
                    }
                },
                onFlowEnded = {
                    purchaseInFlight = false
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        syncCardStates()
                    }
                }
            )
        }

        monthlyViews = buildPlanCard(
            activity = activity,
            btnTag = TAG_MONTHLY_BTN,
            title = activity.getString(R.string.adfree_plan_monthly_title),
            price = AdFreeBillingManager.getMonthlyPriceText(activity),
            desc = activity.getString(R.string.adfree_plan_monthly_desc),
            badgeText = null,
            highlighted = false,
            enabled = !initialAdFree,
            dp = ::dp
        ) {
            launchPlan(AdFreeBillingManager.BASE_PLAN_MONTHLY)
        }
        root.addView(monthlyViews.card)

        yearlyViews = buildPlanCard(
            activity = activity,
            btnTag = TAG_YEARLY_BTN,
            title = activity.getString(R.string.adfree_plan_yearly_title),
            price = AdFreeBillingManager.getYearlyPriceText(activity),
            desc = activity.getString(R.string.adfree_plan_yearly_desc),
            badgeText = activity.getString(R.string.adfree_yearly_badge),
            highlighted = true,
            enabled = !initialAdFree,
            dp = ::dp
        ) {
            launchPlan(AdFreeBillingManager.BASE_PLAN_YEARLY)
        }
        root.addView(yearlyViews.card)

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
            .setNeutralButton(R.string.adfree_btn_restore, null)
            .setPositiveButton(R.string.adfree_btn_close, null)
            .create()

        val purchaseListener: (Boolean) -> Unit = { nowAdFree ->
            if (nowAdFree && !initialAdFree && dialog.isShowing && !activity.isFinishing && !activity.isDestroyed) {
                onStatusChanged?.invoke()
                dialog.dismiss()
            } else if (dialog.isShowing && !activity.isFinishing && !activity.isDestroyed) {
                syncCardStates()
            }
        }
        val priceListener: () -> Unit = {
            if (dialog.isShowing && !activity.isFinishing && !activity.isDestroyed) {
                monthlyViews.priceView.text = AdFreeBillingManager.getMonthlyPriceText(activity)
                yearlyViews.priceView.text = AdFreeBillingManager.getYearlyPriceText(activity)
            }
        }

        AdFreeBillingManager.addListener(purchaseListener)
        AdFreeBillingManager.addPriceListener(priceListener)
        dialog.setOnDismissListener {
            AdFreeBillingManager.removeListener(purchaseListener)
            AdFreeBillingManager.removePriceListener(priceListener)
        }
        dialog.show()

        // Override Restore button AFTER show() so dialog stays open during query
        val restoreBtn = dialog.getButton(DialogInterface.BUTTON_NEUTRAL)
        restoreBtn?.setOnClickListener {
            if (restoreInFlight || purchaseInFlight) return@setOnClickListener
            restoreInFlight = true
            restoreBtn.isEnabled = false
            syncCardStates()
            AdFreeBillingManager.refreshPurchases(activity) { active ->
                restoreInFlight = false
                if (activity.isFinishing || activity.isDestroyed) return@refreshPurchases
                restoreBtn.isEnabled = true
                syncCardStates()
                val msgRes = if (active) {
                    R.string.billing_restore_active
                } else {
                    R.string.billing_restore_none
                }
                Toast.makeText(activity, msgRes, Toast.LENGTH_LONG).show()
                onStatusChanged?.invoke()
                if (active && dialog.isShowing) {
                    dialog.dismiss()
                }
            }
        }

        return dialog
    }

    private fun openManageSubscription(activity: Activity) {
        val uri = Uri.parse(
            "https://play.google.com/store/account/subscriptions?sku=${AdFreeBillingManager.PRODUCT_ID_AD_FREE}&package=${activity.packageName}"
        )
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: Throwable) {
            // No browser / Play Store available
        }
    }

    private fun buildPlanCard(
        activity: Activity,
        btnTag: String,
        title: String,
        price: String,
        desc: String,
        badgeText: String?,
        highlighted: Boolean,
        enabled: Boolean,
        dp: (Int) -> Int,
        onSubscribeClick: () -> Unit
    ): PlanCardViews {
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
            tag = btnTag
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
            setOnClickListener {
                if (isEnabled) onSubscribeClick()
            }
        }
        card.addView(subBtn)

        return PlanCardViews(card = card, priceView = priceTv, subscribeButton = subBtn)
    }
}
