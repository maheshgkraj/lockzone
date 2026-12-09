package com.maheshgkraj.lockzone

import android.app.Activity
import android.content.Context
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class BillingManager(
    context: Context,
    private val prefs: LockPrefs
) : PurchasesUpdatedListener {

    companion object {
        // Create this exact One-Time Product ID in Google Play Console > Monetize > In-app products
        const val PRODUCT_PRO_LIFETIME = "lockzone_pro_lifetime"
    }

    private val _isProFlow = MutableStateFlow(prefs.hasProAccess())
    val isProFlow: StateFlow<Boolean> = _isProFlow.asStateFlow()

    private val _priceLabelFlow = MutableStateFlow("₹99 / $2.99")
    val priceLabelFlow: StateFlow<String> = _priceLabelFlow.asStateFlow()

    private val _statusMsgFlow = MutableStateFlow<String?>(null)
    val statusMsgFlow: StateFlow<String?> = _statusMsgFlow.asStateFlow()

    private var productDetails: ProductDetails? = null

    private val billingClient: BillingClient = BillingClient.newBuilder(context.applicationContext)
        .setListener(this)
        .enablePendingPurchases(
            PendingPurchasesParams.newBuilder()
                .enableOneTimeProducts()
                .build()
        )
        .build()

    fun startConnection() {
        if (billingClient.isReady) {
            queryProductAndPurchases()
            return
        }
        billingClient.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    queryProductAndPurchases()
                }
            }

            override fun onBillingServiceDisconnected() {
                // Will reconnect on next user action
            }
        })
    }

    private fun queryProductAndPurchases() {
        val productList = listOf(
            QueryProductDetailsParams.Product.newBuilder()
                .setProductId(PRODUCT_PRO_LIFETIME)
                .setProductType(BillingClient.ProductType.INAPP)
                .build()
        )
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(productList)
            .build()

        billingClient.queryProductDetailsAsync(params) { billingResult, queryResult ->
            if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                val details = queryResult.productDetailsList.firstOrNull()
                if (details != null) {
                    productDetails = details
                    details.oneTimePurchaseOfferDetails?.formattedPrice?.let { price ->
                        _priceLabelFlow.value = price
                    }
                }
            }
        }

        restorePurchases()
    }

    fun restorePurchases() {
        if (!billingClient.isReady) {
            startConnection()
            return
        }
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.INAPP)
            .build()

        billingClient.queryPurchasesAsync(params) { result, purchases ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                purchases.forEach { handlePurchase(it) }
                refreshEntitlementState()
            }
        }
    }

    fun launchPurchaseFlow(activity: Activity) {
        val details = productDetails
        if (!billingClient.isReady || details == null) {
            _statusMsgFlow.value = "Store not ready yet. Ensure app is installed from Play Internal Testing."
            startConnection()
            return
        }
        val productDetailsParams = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(details)
            .build()
        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(productDetailsParams))
            .build()
        billingClient.launchBillingFlow(activity, flowParams)
    }

    override fun onPurchasesUpdated(result: BillingResult, purchases: MutableList<Purchase>?) {
        when (result.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                purchases?.forEach { handlePurchase(it) }
            }
            BillingClient.BillingResponseCode.USER_CANCELED -> {
                _statusMsgFlow.value = "Purchase cancelled"
            }
            else -> {
                _statusMsgFlow.value = "Billing status: ${result.debugMessage}"
            }
        }
    }

    private fun handlePurchase(purchase: Purchase) {
        if (purchase.products.contains(PRODUCT_PRO_LIFETIME) &&
            purchase.purchaseState == Purchase.PurchaseState.PURCHASED
        ) {
            prefs.isLifetimePro = true
            refreshEntitlementState()
            _statusMsgFlow.value = "LockZone Lifetime Pro Unlocked!"

            if (!purchase.isAcknowledged) {
                val ackParams = AcknowledgePurchaseParams.newBuilder()
                    .setPurchaseToken(purchase.purchaseToken)
                    .build()
                billingClient.acknowledgePurchase(ackParams) { }
            }
        }
    }

    fun refreshEntitlementState() {
        _isProFlow.value = prefs.hasProAccess()
    }

    fun destroy() {
        if (billingClient.isReady) {
            billingClient.endConnection()
        }
    }
}