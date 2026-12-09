package org.allpick.screenrecorder

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Unified Google Play Billing (7.1.1) manager for Allpick Ad-Free subscriptions.
 * Product ID: allpick_ad_free (base plans: "monthly", "yearly").
 */
object AdFreeBillingManager {

    const val PRODUCT_ID_AD_FREE = "allpick_ad_free"
    const val BASE_PLAN_MONTHLY = "monthly"
    const val BASE_PLAN_YEARLY = "yearly"

    private const val PREFS_NAME = "allpick_billing_prefs"
    private const val KEY_IS_AD_FREE = "is_ad_free"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<(Boolean) -> Unit>()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var billingClient: BillingClient? = null

    @Volatile
    private var isConnecting = false

    @Volatile
    private var adFreeProductDetails: ProductDetails? = null

    @Volatile
    private var monthlyOfferToken: String? = null

    @Volatile
    private var yearlyOfferToken: String? = null

    @Volatile
    private var monthlyFormattedPrice: String? = null

    @Volatile
    private var yearlyFormattedPrice: String? = null

    @Volatile
    private var pendingPurchaseCallback: ((String) -> Unit)? = null

    private fun isRobolectric(): Boolean =
        Build.FINGERPRINT.contains("robolectric", ignoreCase = true)

    fun isAdFree(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_IS_AD_FREE, false)
    }

    internal fun setAdFreeForTest(context: Context, enabled: Boolean) {
        updateAdFreeState(context.applicationContext, enabled)
    }

    fun addListener(listener: (Boolean) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (Boolean) -> Unit) {
        listeners.remove(listener)
    }

    fun getMonthlyPriceText(context: Context): String {
        val price = monthlyFormattedPrice
        return if (!price.isNullOrBlank()) {
            context.getString(R.string.adfree_price_monthly_format, price)
        } else {
            context.getString(R.string.adfree_price_monthly_fallback)
        }
    }

    fun getYearlyPriceText(context: Context): String {
        val price = yearlyFormattedPrice
        return if (!price.isNullOrBlank()) {
            context.getString(R.string.adfree_price_yearly_format, price)
        } else {
            context.getString(R.string.adfree_price_yearly_fallback)
        }
    }

    fun initialize(context: Context) {
        val appCtx = context.applicationContext
        appContext = appCtx
        if (isRobolectric()) return

        ensureClient(appCtx)
        connectIfNeeded()
    }

    fun refreshPurchases(context: Context, onComplete: ((Boolean) -> Unit)? = null) {
        val appCtx = context.applicationContext
        appContext = appCtx
        if (isRobolectric()) {
            val active = isAdFree(appCtx)
            onComplete?.let { cb -> mainHandler.post { cb(active) } }
            return
        }

        val client = ensureClient(appCtx)
        if (client.isReady) {
            queryProductDetails(client)
            queryActiveSubscriptions(client, appCtx, onComplete)
        } else {
            connectIfNeeded(onConnected = { connected ->
                val activeClient = billingClient
                if (connected && activeClient != null && activeClient.isReady) {
                    queryProductDetails(activeClient)
                    queryActiveSubscriptions(activeClient, appCtx, onComplete)
                } else {
                    val active = isAdFree(appCtx)
                    onComplete?.let { cb -> mainHandler.post { cb(active) } }
                }
            })
        }
    }

    fun launchSubscription(
        activity: Activity,
        basePlanId: String,
        onMessage: (String) -> Unit
    ) {
        val appCtx = activity.applicationContext
        appContext = appCtx
        if (isRobolectric()) {
            onMessage(activity.getString(R.string.billing_not_ready))
            return
        }

        val client = ensureClient(appCtx)
        if (!client.isReady) {
            connectIfNeeded()
            onMessage(activity.getString(R.string.billing_not_ready))
            return
        }

        val details = adFreeProductDetails
        val offerToken = when (basePlanId) {
            BASE_PLAN_MONTHLY -> monthlyOfferToken
            BASE_PLAN_YEARLY -> yearlyOfferToken
            else -> null
        }

        if (details == null || offerToken.isNullOrBlank()) {
            queryProductDetails(client)
            onMessage(activity.getString(R.string.billing_not_ready))
            return
        }

        val productDetailsParams = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(details)
            .setOfferToken(offerToken)
            .build()

        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(productDetailsParams))
            .build()

        pendingPurchaseCallback = onMessage
        val result = client.launchBillingFlow(activity, flowParams)
        if (result.responseCode != BillingClient.BillingResponseCode.OK) {
            pendingPurchaseCallback = null
            if (result.responseCode == BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED) {
                queryActiveSubscriptions(client, appCtx, null)
                onMessage(activity.getString(R.string.billing_already_owned))
            } else {
                onMessage(activity.getString(R.string.billing_not_ready))
            }
        }
    }

    private val purchasesUpdatedListener = PurchasesUpdatedListener { billingResult, purchases ->
        val ctx = appContext ?: return@PurchasesUpdatedListener
        val callback = pendingPurchaseCallback
        pendingPurchaseCallback = null

        when (billingResult.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                val list = purchases.orEmpty()
                val client = billingClient
                var hasPurchased = false
                var hasPending = false

                for (purchase in list) {
                    if (!purchase.products.contains(PRODUCT_ID_AD_FREE)) continue
                    when (purchase.purchaseState) {
                        Purchase.PurchaseState.PURCHASED -> {
                            hasPurchased = true
                            if (!purchase.isAcknowledged && client != null && client.isReady) {
                                acknowledgePurchase(client, purchase)
                            }
                        }
                        Purchase.PurchaseState.PENDING -> {
                            hasPending = true
                        }
                    }
                }

                if (hasPurchased) {
                    updateAdFreeState(ctx, true)
                    AdManager.clearCachedAd()
                    callback?.let { cb ->
                        mainHandler.post { cb(ctx.getString(R.string.billing_purchase_success)) }
                    }
                } else if (hasPending) {
                    callback?.let { cb ->
                        mainHandler.post { cb(ctx.getString(R.string.billing_purchase_pending)) }
                    }
                }
            }
            BillingClient.BillingResponseCode.USER_CANCELED -> {
                callback?.let { cb ->
                    mainHandler.post { cb(ctx.getString(R.string.billing_purchase_cancelled)) }
                }
            }
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> {
                billingClient?.let { client ->
                    if (client.isReady) {
                        queryActiveSubscriptions(client, ctx, null)
                    }
                }
                callback?.let { cb ->
                    mainHandler.post { cb(ctx.getString(R.string.billing_already_owned)) }
                }
            }
            else -> {
                callback?.let { cb ->
                    mainHandler.post { cb(ctx.getString(R.string.billing_purchase_failed)) }
                }
            }
        }
    }

    @Synchronized
    private fun ensureClient(appCtx: Context): BillingClient {
        billingClient?.let { return it }
        val pendingParams = PendingPurchasesParams.newBuilder()
            .enableOneTimeProducts()
            .enablePrepaidPlans()
            .build()
        val client = BillingClient.newBuilder(appCtx)
            .setListener(purchasesUpdatedListener)
            .enablePendingPurchases(pendingParams)
            .build()
        billingClient = client
        return client
    }

    private fun connectIfNeeded(onConnected: ((Boolean) -> Unit)? = null) {
        val ctx = appContext ?: return
        val client = ensureClient(ctx)
        if (client.isReady) {
            onConnected?.invoke(true)
            return
        }
        if (isConnecting) {
            onConnected?.invoke(false)
            return
        }
        isConnecting = true
        try {
            client.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(billingResult: BillingResult) {
                    isConnecting = false
                    val ok = billingResult.responseCode == BillingClient.BillingResponseCode.OK
                    if (ok) {
                        queryProductDetails(client)
                        queryActiveSubscriptions(client, ctx, null)
                    }
                    onConnected?.invoke(ok)
                }

                override fun onBillingServiceDisconnected() {
                    isConnecting = false
                }
            })
        } catch (_: Throwable) {
            isConnecting = false
            onConnected?.invoke(false)
        }
    }

    private fun queryProductDetails(client: BillingClient) {
        if (!client.isReady) return
        val product = QueryProductDetailsParams.Product.newBuilder()
            .setProductId(PRODUCT_ID_AD_FREE)
            .setProductType(BillingClient.ProductType.SUBS)
            .build()
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(listOf(product))
            .build()

        client.queryProductDetailsAsync(params) { billingResult, queryResult ->
            if (billingResult.responseCode != BillingClient.BillingResponseCode.OK) return@queryProductDetailsAsync
            val productDetailsList = queryResult.productDetailsList
            val details = productDetailsList.firstOrNull { it.productId == PRODUCT_ID_AD_FREE }
                ?: return@queryProductDetailsAsync
            adFreeProductDetails = details

            val offers = details.subscriptionOfferDetails.orEmpty()
            val monthlyOffer = offers.firstOrNull { it.basePlanId == BASE_PLAN_MONTHLY }
            val yearlyOffer = offers.firstOrNull { it.basePlanId == BASE_PLAN_YEARLY }

            monthlyOfferToken = monthlyOffer?.offerToken
            monthlyFormattedPrice = monthlyOffer?.pricingPhases?.pricingPhaseList
                ?.lastOrNull()?.formattedPrice

            yearlyOfferToken = yearlyOffer?.offerToken
            yearlyFormattedPrice = yearlyOffer?.pricingPhases?.pricingPhaseList
                ?.lastOrNull()?.formattedPrice
        }
    }

    private fun queryActiveSubscriptions(
        client: BillingClient,
        appCtx: Context,
        onDone: ((Boolean) -> Unit)?
    ) {
        if (!client.isReady) {
            val active = isAdFree(appCtx)
            onDone?.let { cb -> mainHandler.post { cb(active) } }
            return
        }
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.SUBS)
            .build()

        client.queryPurchasesAsync(params) { billingResult, purchases ->
            if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                var hasActive = false
                for (purchase in purchases) {
                    if (purchase.products.contains(PRODUCT_ID_AD_FREE) &&
                        purchase.purchaseState == Purchase.PurchaseState.PURCHASED
                    ) {
                        hasActive = true
                        if (!purchase.isAcknowledged) {
                            acknowledgePurchase(client, purchase)
                        }
                    }
                }
                updateAdFreeState(appCtx, hasActive)
                if (hasActive) {
                    AdManager.clearCachedAd()
                }
                onDone?.let { cb -> mainHandler.post { cb(hasActive) } }
            } else {
                val active = isAdFree(appCtx)
                onDone?.let { cb -> mainHandler.post { cb(active) } }
            }
        }
    }

    private fun acknowledgePurchase(client: BillingClient, purchase: Purchase) {
        val ackParams = AcknowledgePurchaseParams.newBuilder()
            .setPurchaseToken(purchase.purchaseToken)
            .build()
        client.acknowledgePurchase(ackParams) { _ -> }
    }

    private fun updateAdFreeState(appCtx: Context, enabled: Boolean) {
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_IS_AD_FREE, enabled).apply()
        mainHandler.post {
            for (listener in listeners) {
                listener(enabled)
            }
        }
    }
}
