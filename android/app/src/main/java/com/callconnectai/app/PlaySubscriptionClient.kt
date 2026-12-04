package com.callconnectai.app

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.ProductDetailsResponseListener
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Google Play owns checkout; CallConnect backend validates purchase tokens before entitlement is granted. */
class PlaySubscriptionClient(
    private val activity: Activity,
    private val onStatus: (String) -> Unit,
    private val onActivated: (AccountSnapshot?) -> Unit,
    private val anonymous: Boolean = false,
    private val onAnonymousActivated: (AnonymousEntitlementSnapshot) -> Unit = {}
) : PurchasesUpdatedListener {
    private var productId: String = ""
    private var accountRef: String = ""
    private var product: ProductDetails? = null
    private val client = BillingClient.newBuilder(activity)
        .setListener(this)
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().enablePrepaidPlans().build())
        .build()

    fun start(productId: String, obfuscatedAccountId: String) {
        this.productId = productId
        this.accountRef = obfuscatedAccountId
        if (productId.isBlank()) { onStatus("Subscription product is not configured on the backend."); return }
        if (client.isReady) queryProduct() else client.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) queryProduct()
                else onStatus("Google Play Billing unavailable: ${result.debugMessage}")
            }
            override fun onBillingServiceDisconnected() { onStatus("Google Play disconnected. Tap Subscribe to retry.") }
        })
    }

    private fun queryProduct() {
        val params = QueryProductDetailsParams.newBuilder().setProductList(listOf(
            QueryProductDetailsParams.Product.newBuilder().setProductId(productId)
                .setProductType(BillingClient.ProductType.SUBS).build()
        )).build()
        client.queryProductDetailsAsync(params, ProductDetailsResponseListener { result, response ->
            if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                onStatus("Could not load Google Play subscription: ${result.debugMessage}")
                return@ProductDetailsResponseListener
            }
            product = response.productDetailsList.firstOrNull()
            if (product == null) onStatus("Subscription is not available in Google Play. Confirm the product is active in Play Console and this app is installed from a test track.")
            else onStatus(product?.subscriptionOfferDetails?.firstOrNull { offer ->
                offer.offerId == null && offer.pricingPhases.pricingPhaseList.any { phase -> phase.billingPeriod == "P1M" }
            }?.pricingPhases?.pricingPhaseList?.lastOrNull()?.formattedPrice?.let { "Premium: $it per month (Google Play price)" } ?: "Premium monthly plan is ready.")
        })
    }

    fun subscribe() {
        val details = product
        if (!client.isReady || details == null) { start(productId, accountRef); onStatus("Connecting to Google Play…"); return }
        val offer = details.subscriptionOfferDetails?.firstOrNull { item ->
            item.offerId == null && item.pricingPhases.pricingPhaseList.any { phase -> phase.billingPeriod == "P1M" }
        }
        if (offer == null) { onStatus("Google Play has no active subscription offer for this product."); return }
        val productParams = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(details).setOfferToken(offer.offerToken).build()
        val flow = BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(productParams))
            .setObfuscatedAccountId(accountRef.take(64)).build()
        val result = client.launchBillingFlow(activity, flow)
        if (result.responseCode != BillingClient.BillingResponseCode.OK) onStatus("Google Play checkout could not open: ${result.debugMessage}")
    }

    fun restore(productId: String, obfuscatedAccountId: String) {
        this.productId = productId
        this.accountRef = obfuscatedAccountId
        if (!client.isReady) { start(productId, obfuscatedAccountId); onStatus("Connecting to Google Play to restore purchases…"); return }
        client.queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build()) { result, purchases ->
            if (result.responseCode != BillingClient.BillingResponseCode.OK) onStatus("Could not restore purchases: ${result.debugMessage}")
            else {
                val purchase = purchases.firstOrNull { productId in it.products && it.purchaseState == Purchase.PurchaseState.PURCHASED }
                if (purchase == null) onStatus("No active CallConnect AI subscription was found in this Play account.") else verify(purchase)
            }
        }
    }

    override fun onPurchasesUpdated(result: BillingResult, purchases: MutableList<Purchase>?) {
        when (result.responseCode) {
            BillingClient.BillingResponseCode.OK -> purchases.orEmpty().forEach { purchase ->
                if (purchase.purchaseState == Purchase.PurchaseState.PENDING) onStatus("Purchase is pending. Messaging stays locked until Google confirms payment.")
                else if (purchase.purchaseState == Purchase.PurchaseState.PURCHASED) verify(purchase)
            }
            BillingClient.BillingResponseCode.USER_CANCELED -> onStatus("Checkout canceled.")
            else -> onStatus("Google Play checkout failed: ${result.debugMessage}")
        }
    }

    private fun verify(purchase: Purchase) {
        if (productId !in purchase.products) { onStatus("Purchase product does not match this plan."); return }
        onStatus("Payment received; verifying securely with CallConnect AI…")
        CoroutineScope(Dispatchers.Main).launch {
            runCatching {
                if (anonymous) {
                    AccountApi.verifyAnonymousPlayPurchase(activity, productId, purchase.purchaseToken).also(onAnonymousActivated)
                } else AccountApi.verifyPlayPurchase(activity, productId, purchase.purchaseToken)
            }
                .onSuccess { if (!anonymous) onActivated(it as AccountSnapshot); onStatus("Subscription activated. You can continue messaging.") }
                .onFailure { onStatus("Payment is not activated yet: ${it.message ?: "verification failed"}. Tap Restore purchases to retry.") }
        }
    }

    fun close() { if (client.isReady) client.endConnection() }
}
