package com.maheshgkraj.lockzone

import android.app.Activity
import android.content.Context
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback

object AdMobManager {

    // Google Official Test Ad Unit IDs â€” Replace with your real AdMob Unit IDs before Play Store production
    const val BANNER_AD_UNIT_ID = "ca-app-pub-3940256099942544/9214589741"
    const val REWARDED_AD_UNIT_ID = "ca-app-pub-3940256099942544/5224354917"

    private var rewardedAd: RewardedAd? = null
    private var isLoadingRewarded = false

    fun initialize(context: Context) {
        MobileAds.initialize(context.applicationContext) {
            preloadRewardedAd(context.applicationContext)
        }
    }

    fun preloadRewardedAd(context: Context) {
        if (rewardedAd != null || isLoadingRewarded) return
        isLoadingRewarded = true
        RewardedAd.load(
            context.applicationContext,
            REWARDED_AD_UNIT_ID,
            AdRequest.Builder().build(),
            object : RewardedAdLoadCallback() {
                override fun onAdLoaded(ad: RewardedAd) {
                    rewardedAd = ad
                    isLoadingRewarded = false
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    rewardedAd = null
                    isLoadingRewarded = false
                }
            }
        )
    }

    fun showRewardedProPass(
        activity: Activity,
        onRewardGranted: () -> Unit,
        onUnavailable: () -> Unit
    ) {
        val ad = rewardedAd
        if (ad == null) {
            preloadRewardedAd(activity)
            onUnavailable()
            return
        }
        rewardedAd = null
        ad.show(activity) {
            onRewardGranted()
            preloadRewardedAd(activity)
        }
    }
}

@Composable
fun AdaptiveBannerSlot(modifier: Modifier = Modifier) {
    AndroidView(
        modifier = modifier.fillMaxWidth(),
        factory = { ctx ->
            val density = ctx.resources.displayMetrics.density
            val widthDp = (ctx.resources.displayMetrics.widthPixels / density).toInt().coerceAtLeast(320)
            AdView(ctx).apply {
                adUnitId = AdMobManager.BANNER_AD_UNIT_ID
                setAdSize(AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(ctx, widthDp))
                loadAd(AdRequest.Builder().build())
            }
        }
    )
}