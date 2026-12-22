package com.example.ads.ads

import android.util.Log
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.libraries.ads.mobile.sdk.banner.AdSize
import com.google.android.libraries.ads.mobile.sdk.banner.AdView
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAd
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAdRequest
import com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val REFRESH_DELAY_AFTER_SUCCESS_MS = 300_000L
private const val RETRY_DELAY_AFTER_FAILURE_MS = 20_000L
@Composable
fun AdMobBanner(
    modifier: Modifier = Modifier,
    adUnitId: String = AdsConfig.BANNER_AD_UNIT_ID
) {
    val context = LocalContext.current
    BoxWithConstraints(
        modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        val widthDp = maxWidth.value.roundToInt().coerceAtLeast(1)
        val adSize = remember(context, widthDp) {
            AdSize.getLargeAnchoredAdaptiveBannerAdSize(context, widthDp)
        }
        var freshGeneration by remember(adUnitId, widthDp) { mutableIntStateOf(0) }
        key(adUnitId, widthDp, freshGeneration) {
            // 若 AdMob 后台已开启自动刷新，请移除这两个定时任务，避免额外请求。
            val refreshScope = rememberCoroutineScope()
            AndroidView(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(adSize.height.dp),
                factory = { viewContext ->
                    AdView(viewContext).apply {
                        val request = BannerAdRequest.Builder(adUnitId, adSize).build()
                        loadAd(request, object : AdLoadCallback<BannerAd> {
                            override fun onAdLoaded(ad: BannerAd) {
                                Log.d("AdMobBanner", "横幅广告加载成功")
                                // 手动刷新
                                // refreshScope.launch {
                                //     delay(REFRESH_DELAY_AFTER_SUCCESS_MS)
                                //     freshGeneration++
                                // }
                            }

                            override fun onAdFailedToLoad(adError: LoadAdError) {
                                Log.e(
                                    "AdMobBanner",
                                    "横幅广告加载失败 code=${adError.code}, message=${adError.message}",
                                )
                                // refreshScope.launch {
                                //     delay(RETRY_DELAY_AFTER_FAILURE_MS)
                                //     freshGeneration++
                                // }
                            }
                        })
                    }
                },
                onRelease = { adView -> adView.destroy() }
            )
        }
    }
}