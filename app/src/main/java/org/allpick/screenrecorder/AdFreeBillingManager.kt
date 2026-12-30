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
 * Unified Google Play Billing (8.0.0) manager for Allpick Ad-Free subscriptions.
 * Product ID: allpick_ad_free (base plans: "monthly", "yearly").
 */
object AdFreeBillingManager {

    const val PRODUCT_ID_AD_FREE = "allpick_ad_free"
    const val BASE_PLAN_MONTHLY = "monthly"
    const val BASE_PLAN_YEARLY = "yearly"

    private const val PREFS_NAME = "allpick_billing_prefs"
    private const val KEY_IS_AD_FREE = "is_ad_free"
    private const val PURCHASE_IN_FLIGHT_TIMEOUT_MS = 15_000L
    private val ACK_RETRY_DELAYS_MS = longArrayOf(1_500L, 4_000L, 9_000L)

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<(Boolean) -> Unit>()
    private val priceListeners = CopyOnWriteArraySet<() -> Unit>()
    private val clientLock = Any()
    private val connectionLock = Any()
    private val purchaseLock = Any()
    private val pendingConnectCallbacks = mutableListOf<(Boolean) -> Unit>()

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
    private var purchaseInFlight = false

    @Volatile
    private var pendingPurchaseCallback: ((String) -> Unit)? = null

    @Volatile
    private var pendingFlowEndedCallback: (() -> Unit)? = null

    private val purchaseTimeoutRunnable = Runnable {
        val ended: (() -> Unit)?
        synchronized(purchaseLock) {
            purchaseInFlight = false
            pendingPurchaseCallback = null
            ended = pendingFlowEndedCallback
            pendingFlowEndedCallback = null
        }
        ended?.let { cb -> postOnMain { cb() } }
    }

    private val purchasesUpdatedListener = PurchasesUpdatedListener { billingResult, purchases ->
        val ctx = appContext ?: return@PurchasesUpdatedListener
        handlePurchasesUpdatedInternal(
            appCtx = ctx,
            responseCode = billingResult.responseCode,
            purchases = purchases,
            overrideMessageCallback = null
        )
    }

    private fun isRobolectric(): Boolean =
        (Build.FINGERPRINT ?: "").contains("robolectric", ignoreCase = true)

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

    fun addPriceListener(listener: () -> Unit) {
        priceListeners.add(listener)
    }

    fun removePriceListener(listener: () -> Unit) {
        priceListeners.remove(listener)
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
        connectIfNeeded(appCtx, null)
    }

    fun refreshPurchases(context: Context, onComplete: ((Boolean) -> Unit)? = null) {
        val appCtx = context.applicationContext
        appContext = appCtx
        if (isRobolectric()) {
            postOnMain { onComplete?.invoke(isAdFree(appCtx)) }
            return
        }

        ensureClient(appCtx)
        connectIfNeeded(appCtx) { connected ->
            val activeClient = billingClient
            if (connected && activeClient != null && activeClient.isReady) {
                if (adFreeProductDetails == null) {
                    queryProductDetails(activeClient)
                }
                queryActiveSubscriptions(activeClient, appCtx, onComplete)
            } else {
                postOnMain { onComplete?.invoke(isAdFree(appCtx)) }
            }
        }
    }

    fun launchSubscription(
        activity: Activity,
        basePlanId: String,
        onMessage: (String) -> Unit,
        onFlowEnded: (() -> Unit)? = null
    ) {
        val appCtx = activity.applicationContext
        appContext = appCtx

        if (isAdFree(appCtx)) {
            postOnMain {
                onMessage(activity.getString(R.string.billing_already_owned))
                onFlowEnded?.invoke()
            }
            return
        }

        if (isRobolectric()) {
            postOnMain {
                onMessage(activity.getString(R.string.billing_not_ready))
                onFlowEnded?.invoke()
            }
            return
        }

        val client = ensureClient(appCtx)
        val details = adFreeProductDetails
        val offerToken = when (basePlanId) {
            BASE_PLAN_MONTHLY -> monthlyOfferToken
            BASE_PLAN_YEARLY -> yearlyOfferToken
            else -> null
        }

        if (!client.isReady || details == null || offerToken.isNullOrBlank()) {
            refreshPurchases(appCtx)
            postOnMain {
                onMessage(activity.getString(R.string.billing_not_ready))
                onFlowEnded?.invoke()
            }
            return
        }

        synchronized(purchaseLock) {
            if (purchaseInFlight) {
                return
            }
            purchaseInFlight = true
            pendingPurchaseCallback = onMessage
            pendingFlowEndedCallback = onFlowEnded
        }
        mainHandler.removeCallbacks(purchaseTimeoutRunnable)
        mainHandler.postDelayed(purchaseTimeoutRunnable, PURCHASE_IN_FLIGHT_TIMEOUT_MS)

        val productDetailsParams = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(details)
            .setOfferToken(offerToken)
            .build()

        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(productDetailsParams))
            .build()

        val result = try {
            client.launchBillingFlow(activity, flowParams)
        } catch (_: Throwable) {
            clearPurchaseInFlightAndGetCallbacks()
            postOnMain {
                onMessage(activity.getString(R.string.billing_purchase_failed))
                onFlowEnded?.invoke()
            }
            return
        }

        when (result.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                // Result will arrive via PurchasesUpdatedListener (or 15s safety reset).
            }
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> {
                clearPurchaseInFlightAndGetCallbacks()
                refreshPurchases(appCtx)
                postOnMain {
                    onMessage(activity.getString(R.string.billing_already_owned))
                    onFlowEnded?.invoke()
                }
            }
            BillingClient.BillingResponseCode.USER_CANCELED -> {
                clearPurchaseInFlightAndGetCallbacks()
                postOnMain { onFlowEnded?.invoke() }
            }
            else -> {
                clearPurchaseInFlightAndGetCallbacks()
                postOnMain {
                    onMessage(activity.getString(R.string.billing_purchase_failed))
                    onFlowEnded?.invoke()
                }
            }
        }
    }

    internal fun handlePurchasesUpdatedForTest(
        context: Context,
        responseCode: Int,
        purchases: List<Purchase>?,
        onMessage: ((String) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        appContext = appCtx
        handlePurchasesUpdatedInternal(appCtx, responseCode, purchases, onMessage)
    }

    internal fun applyQueriedPurchasesForTest(
        context: Context,
        responseCode: Int,
        purchases: List<Purchase>?
    ) {
        val appCtx = context.applicationContext
        appContext = appCtx
        applyQueriedPurchases(appCtx, responseCode, purchases, null)
    }

    private fun ensureClient(appCtx: Context): BillingClient {
        synchronized(clientLock) {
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
    }

    private fun connectIfNeeded(appCtx: Context, onConnected: ((Boolean) -> Unit)? = null) {
        val client = ensureClient(appCtx)
        if (client.isReady) {
            onConnected?.invoke(true)
            return
        }

        val shouldStart: Boolean
        synchronized(connectionLock) {
            if (client.isReady) {
                shouldStart = false
            } else {
                if (onConnected != null) {
                    pendingConnectCallbacks.add(onConnected)
                }
                if (isConnecting) {
                    return
                }
                isConnecting = true
                shouldStart = true
            }
        }

        if (!shouldStart) {
            onConnected?.invoke(true)
            return
        }

        try {
            client.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(billingResult: BillingResult) {
                    val ok = billingResult.responseCode == BillingClient.BillingResponseCode.OK
                    val drainedCount = drainConnectCallbacks(ok)
                    if (ok) {
                        queryProductDetails(client)
                        if (drainedCount == 0) {
                            queryActiveSubscriptions(client, appCtx, null)
                        }
                    }
                }

                override fun onBillingServiceDisconnected() {
                    drainConnectCallbacks(false)
                }
            })
        } catch (_: Throwable) {
            drainConnectCallbacks(false)
        }
    }

    private fun drainConnectCallbacks(connected: Boolean): Int {
        val callbacks: List<(Boolean) -> Unit>
        synchronized(connectionLock) {
            isConnecting = false
            callbacks = pendingConnectCallbacks.toList()
            pendingConnectCallbacks.clear()
        }
        for (cb in callbacks) {
            try {
                cb(connected)
            } catch (_: Throwable) {
            }
        }
        return callbacks.size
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
            val monthlyOffer = offers.firstOrNull { it.basePlanId == BASE_PLAN_MONTHLY && it.offerId == null }
                ?: offers.firstOrNull { it.basePlanId == BASE_PLAN_MONTHLY }
            val yearlyOffer = offers.firstOrNull { it.basePlanId == BASE_PLAN_YEARLY && it.offerId == null }
                ?: offers.firstOrNull { it.basePlanId == BASE_PLAN_YEARLY }

            monthlyOfferToken = monthlyOffer?.offerToken
            monthlyFormattedPrice = monthlyOffer?.pricingPhases?.pricingPhaseList
                ?.lastOrNull()?.formattedPrice

            yearlyOfferToken = yearlyOffer?.offerToken
            yearlyFormattedPrice = yearlyOffer?.pricingPhases?.pricingPhaseList
                ?.lastOrNull()?.formattedPrice
            notifyPriceListeners()
        }
    }

    private fun queryActiveSubscriptions(
        client: BillingClient,
        appCtx: Context,
        onDone: ((Boolean) -> Unit)?
    ) {
        if (!client.isReady) {
            postOnMain { onDone?.invoke(isAdFree(appCtx)) }
            return
        }
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.SUBS)
            .build()

        client.queryPurchasesAsync(params) { billingResult, purchases ->
            applyQueriedPurchases(appCtx, billingResult.responseCode, purchases, onDone)
        }
    }

    private fun applyQueriedPurchases(
        appCtx: Context,
        responseCode: Int,
        purchases: List<Purchase>?,
        onDone: ((Boolean) -> Unit)?
    ) {
        if (responseCode != BillingClient.BillingResponseCode.OK) {
            postOnMain { onDone?.invoke(isAdFree(appCtx)) }
            return
        }
        var hasActive = false
        for (purchase in purchases.orEmpty()) {
            if (purchase.products.contains(PRODUCT_ID_AD_FREE) &&
                purchase.purchaseState == Purchase.PurchaseState.PURCHASED
            ) {
                hasActive = true
                acknowledgeWithRetry(purchase, attempt = 0)
            }
        }
        updateAdFreeState(appCtx, hasActive)
        postOnMain { onDone?.invoke(hasActive) }
    }

    private fun handlePurchasesUpdatedInternal(
        appCtx: Context,
        responseCode: Int,
        purchases: List<Purchase>?,
        overrideMessageCallback: ((String) -> Unit)?
    ) {
        val (savedMsgCb, savedFlowEndedCb) = clearPurchaseInFlightAndGetCallbacks()
        val messageCb = overrideMessageCallback ?: savedMsgCb

        when (responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                val list = purchases.orEmpty()
                var hasPurchased = false
                var hasPending = false

                for (purchase in list) {
                    if (!purchase.products.contains(PRODUCT_ID_AD_FREE)) continue
                    when (purchase.purchaseState) {
                        Purchase.PurchaseState.PURCHASED -> {
                            hasPurchased = true
                            acknowledgeWithRetry(purchase, attempt = 0)
                        }
                        Purchase.PurchaseState.PENDING -> {
                            hasPending = true
                        }
                    }
                }

                if (hasPurchased) {
                    updateAdFreeState(appCtx, true)
                    postOnMain {
                        messageCb?.invoke(appCtx.getString(R.string.billing_purchase_success))
                        savedFlowEndedCb?.invoke()
                    }
                } else if (hasPending) {
                    // Do NOT grant or revoke entitlement while payment is pending.
                    postOnMain {
                        messageCb?.invoke(appCtx.getString(R.string.billing_purchase_pending))
                        savedFlowEndedCb?.invoke()
                    }
                } else {
                    if (!isRobolectric()) {
                        refreshPurchases(appCtx)
                    }
                    postOnMain { savedFlowEndedCb?.invoke() }
                }
            }
            BillingClient.BillingResponseCode.USER_CANCELED -> {
                // Silent cancel; unlock dialog flow state cleanly.
                postOnMain { savedFlowEndedCb?.invoke() }
            }
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> {
                if (!isRobolectric()) {
                    refreshPurchases(appCtx)
                }
                postOnMain {
                    messageCb?.invoke(appCtx.getString(R.string.billing_already_owned))
                    savedFlowEndedCb?.invoke()
                }
            }
            else -> {
                postOnMain {
                    messageCb?.invoke(appCtx.getString(R.string.billing_purchase_failed))
                    savedFlowEndedCb?.invoke()
                }
            }
        }
    }

    private fun clearPurchaseInFlightAndGetCallbacks(): Pair<((String) -> Unit)?, (() -> Unit)?> {
        mainHandler.removeCallbacks(purchaseTimeoutRunnable)
        synchronized(purchaseLock) {
            purchaseInFlight = false
            val msgCb = pendingPurchaseCallback
            val endCb = pendingFlowEndedCallback
            pendingPurchaseCallback = null
            pendingFlowEndedCallback = null
            return msgCb to endCb
        }
    }

    private fun acknowledgeWithRetry(purchase: Purchase, attempt: Int) {
        if (purchase.isAcknowledged || isRobolectric()) return
        val client = billingClient
        if (client == null || !client.isReady) {
            if (attempt < ACK_RETRY_DELAYS_MS.size) {
                mainHandler.postDelayed({
                    val ctx = appContext ?: return@postDelayed
                    connectIfNeeded(ctx) { ok ->
                        if (ok) {
                            acknowledgeWithRetry(purchase, attempt + 1)
                        }
                    }
                }, ACK_RETRY_DELAYS_MS[attempt])
            }
            return
        }

        val ackParams = AcknowledgePurchaseParams.newBuilder()
            .setPurchaseToken(purchase.purchaseToken)
            .build()
        try {
            client.acknowledgePurchase(ackParams) { billingResult ->
                if (billingResult.responseCode != BillingClient.BillingResponseCode.OK &&
                    attempt < ACK_RETRY_DELAYS_MS.size
                ) {
                    mainHandler.postDelayed(
                        { acknowledgeWithRetry(purchase, attempt + 1) },
                        ACK_RETRY_DELAYS_MS[attempt]
                    )
                }
            }
        } catch (_: Throwable) {
            if (attempt < ACK_RETRY_DELAYS_MS.size) {
                mainHandler.postDelayed(
                    { acknowledgeWithRetry(purchase, attempt + 1) },
                    ACK_RETRY_DELAYS_MS[attempt]
                )
            }
        }
    }

    private fun updateAdFreeState(appCtx: Context, enabled: Boolean) {
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val previous = prefs.getBoolean(KEY_IS_AD_FREE, false)
        prefs.edit().putBoolean(KEY_IS_AD_FREE, enabled).apply()
        if (enabled) {
            AdManager.clearCachedAd()
        }
        if (previous != enabled) {
            postOnMain {
                for (listener in listeners) {
                    try {
                        listener(enabled)
                    } catch (_: Throwable) {
                    }
                }
            }
        }
    }

    private fun notifyPriceListeners() {
        postOnMain {
            for (listener in priceListeners) {
                try {
                    listener()
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun postOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }
}
