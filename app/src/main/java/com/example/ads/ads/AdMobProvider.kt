package com.example.ads.ads

import android.app.Activity
import android.app.Application
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.google.android.libraries.ads.mobile.sdk.MobileAds
import com.google.android.libraries.ads.mobile.sdk.appopen.AppOpenAd
import com.google.android.libraries.ads.mobile.sdk.appopen.AppOpenAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.common.Ad
import com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback
import com.google.android.libraries.ads.mobile.sdk.common.AdRequest
import com.google.android.libraries.ads.mobile.sdk.common.FullScreenContentError
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.initialization.InitializationConfig
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAd
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdLoader
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdLoaderCallback
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAd as GmaNativeAd
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdRequest
import com.google.android.libraries.ads.mobile.sdk.rewarded.RewardedAd
import com.google.android.libraries.ads.mobile.sdk.rewarded.RewardedAdEventCallback
import java.util.concurrent.Executors

/** AdMob 平台适配器，仅此处依赖 SDK 的初始化、加载及广告回调类型。 */
internal class AdMobProvider(
    private val appId: String,
    private val unitIds: Map<AdSlot, String>,
    private val nativeUnitIds: Map<NativeAdSlot, String>
) : AdProvider {

    companion object {
        private const val TAG = "AdMobProvider"
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    /** 在独立后台线程初始化 SDK，完成或异常后切回主线程通知管理器。 */
    override fun initialize(
        application: Application,
        onComplete: (Result<Unit>) -> Unit
    ) {
        val executor = Executors.newSingleThreadExecutor()
        executor.execute {
            try {
                MobileAds.initialize(application, InitializationConfig.Builder(appId).build()) {
                    mainHandler.post { onComplete(Result.success(Unit)) }
                }
            } catch (error: Exception) {
                mainHandler.post { onComplete(Result.failure(error)) }
            } finally {
                executor.shutdown()
            }
        }
    }

    /** 根据逻辑广告位选择开屏、插屏或激励广告接口，加载成功后交给统一缓存管理。 */
    override fun load(
        slot: AdSlot,
        onComplete: (Result<FullscreenAd>) -> Unit
    ) {
        val startedAt = SystemClock.elapsedRealtime()
        Log.d(TAG, "开始加载广告 type=${slot.logName}")
        try {
            val request = AdRequest.Builder(unitIds.getValue(slot)).build()
            if (slot == AdSlot.APP_OPEN) {
                AppOpenAd.load(request, object : AdLoadCallback<AppOpenAd> {
                    override fun onAdLoaded(ad: AppOpenAd) {
                        val elapsedMs = SystemClock.elapsedRealtime() - startedAt
                        Log.d(TAG, "加载成功 type=${slot.logName}, elapsedMs=$elapsedMs")
                        mainHandler.post {
                            onComplete(Result.success(wrap(slot, ad) { activity, _ ->
                                ad.show(activity)
                            }))
                        }
                    }

                    override fun onAdFailedToLoad(adError: LoadAdError) {
                        failed(slot, startedAt, adError, onComplete)
                    }
                })
            } else if (slot == AdSlot.REWARDED) {
                RewardedAd.load(request, object : AdLoadCallback<RewardedAd> {
                    override fun onAdLoaded(ad: RewardedAd) {
                        val elapsedMs = SystemClock.elapsedRealtime() - startedAt
                        Log.d(TAG, "加载成功 type=${slot.logName}, elapsedMs=$elapsedMs")
                        mainHandler.post {
                            onComplete(
                                Result.success(wrap(slot, ad) { activity, onUserEarnedReward ->
                                    ad.show(activity) { rewardItem ->
                                        val reward = AdReward(
                                            amount = rewardItem.amount,
                                            type = rewardItem.type
                                        )
                                        mainHandler.post {
                                            Log.d(
                                                TAG,
                                                "用户获得奖励 type=${reward.type}, amount=${reward.amount}"
                                            )
                                            onUserEarnedReward(reward)
                                        }
                                    }
                                })
                            )
                        }
                    }

                    override fun onAdFailedToLoad(adError: LoadAdError) {
                        failed(slot, startedAt, adError, onComplete)
                    }
                })
            } else {
                InterstitialAd.load(request, object : AdLoadCallback<InterstitialAd> {
                    override fun onAdLoaded(ad: InterstitialAd) {
                        val elapsedMs = SystemClock.elapsedRealtime() - startedAt
                        Log.d(TAG, "加载成功 type=${slot.logName}, elapsedMs=$elapsedMs")
                        mainHandler.post {
                            onComplete(Result.success(wrap(slot, ad) { activity, _ ->
                                ad.show(activity)
                            }))
                        }
                    }

                    override fun onAdFailedToLoad(adError: LoadAdError) {
                        failed(slot, startedAt, adError, onComplete)
                    }
                })
            }
        } catch (error: Exception) {
            val elapsedMs = SystemClock.elapsedRealtime() - startedAt
            Log.e(
                TAG,
                "加载失败 type=${slot.logName}, elapsedMs=$elapsedMs, " + "exception=${error.message}",
                error
            )
            mainHandler.post { onComplete(Result.failure(error)) }
        }
    }

    /** 记录广告类型、加载耗时和 SDK 错误码，并在主线程返回统一的加载失败结果。 */
    private fun failed(
        slot: AdSlot,
        startedAt: Long,
        error: LoadAdError,
        callback: (Result<FullscreenAd>) -> Unit
    ) {
        val elapsedMs = System.currentTimeMillis() - startedAt
        Log.e(
            TAG,
            "广告加载失败 type=${slot.logName}, elapsedMs=$elapsedMs, " + "code=${error.code}, message=${error.message}"
        )
        mainHandler.post { callback(Result.failure(IllegalStateException(error.message))) }
    }

    /** 将各格式 SDK 广告包装为统一接口，隐藏各自不同的事件与奖励回调类型。 */
    private fun wrap(
        slot: AdSlot,
        ad: Ad,
        showAd: (Activity, (AdReward) -> Unit) -> Unit
    ): FullscreenAd = object : FullscreenAd {
        override fun show(
            activity: Activity,
            onFinished: () -> Unit,
            onUserEarnedReward: (AdReward) -> Unit
        ) {
            val finish: () -> Unit = { mainHandler.post { onFinished() } }
            when (ad) {
                is AppOpenAd -> ad.adEventCallback = object : AppOpenAdEventCallback {
                    /** 用户关闭开屏后通知上层结束本次展示。 */
                    override fun onAdDismissedFullScreenContent() {
                        Log.d(TAG, "开屏广告展示结束")
                        finish()
                    }

                    /** 开屏展示失败也必须通知结束，避免全屏展示锁一直被占用。 */
                    override fun onAdFailedToShowFullScreenContent(fullScreenContentError: FullScreenContentError) {
                        Log.d(TAG, "开屏广告展示失败: ${fullScreenContentError.code}")
                        finish()
                    }
                }

                is InterstitialAd -> ad.adEventCallback = object : InterstitialAdEventCallback {
                    override fun onAdDismissedFullScreenContent() {
                        Log.d(TAG, "插屏广告展示结束")
                        finish()
                    }

                    override fun onAdFailedToShowFullScreenContent(fullScreenContentError: FullScreenContentError) {
                        Log.d(TAG, "插屏广告展示失败: ${fullScreenContentError.code}")
                        finish()
                    }
                }

                is RewardedAd -> ad.adEventCallback = object : RewardedAdEventCallback {
                    override fun onAdDismissedFullScreenContent() {
                        Log.d(TAG, "激励广告展示结束")
                        finish()
                    }

                    override fun onAdFailedToShowFullScreenContent(fullScreenContentError: FullScreenContentError) {
                        Log.d(TAG, "激励广告展示失败: ${fullScreenContentError.code}")
                        finish()
                    }
                }
            }
            Log.d(TAG, "开始展示广告 type=${slot.logName}")
            showAd(activity, onUserEarnedReward)
        }

        override fun destroy() {
            ad.destroy()
        }

    }

    override fun loadNative(slot: NativeAdSlot, onComplete: (Result<NativeAdHandle>) -> Unit) {
        val adUnitId = nativeUnitIds[slot]

        if (adUnitId == null) {
            mainHandler.post {
                onComplete(Result.failure(IllegalArgumentException("没有配置原生广告单元：$slot")))
            }
            return
        }

        try {
            val request =
                NativeAdRequest.Builder(adUnitId, listOf(GmaNativeAd.NativeAdType.NATIVE)).build()
            NativeAdLoader.load(request, object : NativeAdLoaderCallback {
                override fun onNativeAdLoaded(nativeAd: GmaNativeAd) {
                    mainHandler.post { onComplete(Result.success(AdMobNativeAd(nativeAd))) }
                }

                override fun onAdFailedToLoad(adError: LoadAdError) {
                    mainHandler.post {
                        onComplete(
                            Result.failure(
                                IllegalStateException(
                                    "原生广告加载失败 code=${adError.code}, " +
                                            "message=${adError.message}",
                                )
                            )
                        )
                    }
                }
            })
        } catch (error: Exception) {
            mainHandler.post {
                onComplete(Result.failure(error))
            }
        }
    }

    override val nativeAdRenderer: NativeAdRenderer
        get() = AdMobNativeAdRenderer()
}

internal class AdMobNativeAd(internal val sdkAd: GmaNativeAd) : NativeAdHandle {
    override fun destroy() {
        sdkAd.destroy()
    }
}