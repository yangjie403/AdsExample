package com.example.ads.ads

import android.os.Handler
import android.os.Looper
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdLoader
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdLoaderCallback
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdRequest
import java.util.UUID
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAd as GmaNativeAd

internal class AdMobNativePlatform(private val unitIds: Map<NativeAdSlot, String>) :
    NativeAdPlatform {

    private val mainHandler = Handler(Looper.getMainLooper())

    override val renderer: NativeAdRenderer
        get() = AdMobNativeAdRenderer()

    override fun load(request: NativeAdLoadRequest, onComplete: (Result<NativeAdHandle>) -> Unit) {
        val adUnitId = unitIds[request.slot]

        if (adUnitId == null) {
            deliver(
                onComplete, Result.failure(
                    IllegalArgumentException(
                        "没有配置原生广告单元：${request.slot}",
                    ),
                )
            )
        } else{
            try {
                val builder = NativeAdRequest.Builder(
                    adUnitId,
                    listOf(GmaNativeAd.NativeAdType.NATIVE),
                )

                builder.setMediaAspectRatio(
                    when (request.mediaRatio) {
                        NativeMediaRatio.ANY -> GmaNativeAd.NativeMediaAspectRatio.ANY
                        NativeMediaRatio.LANDSCAPE ->
                            GmaNativeAd.NativeMediaAspectRatio.LANDSCAPE

                        NativeMediaRatio.PORTRAIT ->
                            GmaNativeAd.NativeMediaAspectRatio.PORTRAIT

                        NativeMediaRatio.SQUARE ->
                            GmaNativeAd.NativeMediaAspectRatio.SQUARE
                    },
                )

                NativeAdLoader.load(
                    builder.build(),
                    object : NativeAdLoaderCallback {
                        override fun onNativeAdLoaded(nativeAd: GmaNativeAd) {
                            deliver(
                                onComplete,
                                Result.success(AdMobNativeAd(nativeAd)),
                            )
                        }

                        override fun onAdFailedToLoad(adError: LoadAdError) {
                            deliver(
                                onComplete,
                                Result.failure(
                                    IllegalStateException(
                                        "原生广告加载失败 code=${adError.code}, " +
                                                "message=${adError.message}",
                                    ),
                                ),
                            )
                        }
                    },
                )
            } catch (error: Exception) {
                deliver(onComplete, Result.failure(error))
            }
        }
    }

    private fun deliver(
        callback: (Result<NativeAdHandle>) -> Unit,
        result: Result<NativeAdHandle>
    ) {
        mainHandler.post {
            callback(result)
        }
    }
}

internal class AdMobNativeAd(
    internal val sdkAd: GmaNativeAd,
) : NativeAdHandle {
    override val id: String = UUID.randomUUID().toString()

    override fun destroy() {
        sdkAd.destroy()
    }
}