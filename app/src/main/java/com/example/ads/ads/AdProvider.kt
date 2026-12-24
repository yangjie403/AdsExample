package com.example.ads.ads

import android.app.Activity
import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

enum class AdSlot {
    APP_OPEN,
    INTERSTITIAL_A,
    INTERSTITIAL_B,
    REWARDED,
}

enum class NativeAdSlot {
    HOME_FEED
}

enum class NativeMediaRatio {
    ANY,
    LANDSCAPE,
    PORTRAIT,
    SQUARE
};

/** 用于日志的广告位名称，避免日志中只显示枚举名而难以判断广告格式。 */
internal val AdSlot.logName: String
    get() = when (this) {
        AdSlot.APP_OPEN -> "开屏广告"
        AdSlot.INTERSTITIAL_A -> "插屏广告 A"
        AdSlot.INTERSTITIAL_B -> "插屏广告 B"
        AdSlot.REWARDED -> "激励广告"
    }

/** 平台实现负责把所有回调切回主线程，业务层不接触广告 SDK。 */
interface AdProvider {
    /** 初始化平台 SDK；成功或失败均通过主线程回调一次，不在此处触发展示。 */
    fun initialize(application: Application, onComplete: (Result<Unit>) -> Unit)

    /** 为指定逻辑广告位加载一条广告；主线程回调加载结果，由上层负责缓存与重试。 */
    fun load(slot: AdSlot, onComplete: (Result<FullscreenAd>) -> Unit)

    val nativeAds: NativeAdPlatform
}

/** 已加载的全屏广告，屏蔽不同平台的展示和资源释放接口。 */
interface FullscreenAd {
    /** 在可交互的前台页面展示；奖励回调仅由激励广告触发，结束回调覆盖关闭和展示失败。 */
    fun show(
        activity: Activity,
        onFinished: () -> Unit,
        onUserEarnedReward: (AdReward) -> Unit = {}
    )

    /** 释放已消费或过期广告占用的平台资源，调用后不再展示该实例。 */
    fun destroy()
}

data class NativeAdLoadRequest(
    val slot: NativeAdSlot,
    val mediaRatio: NativeMediaRatio = NativeMediaRatio.ANY
)

/**
 * 广告平台返回的原生广告句柄。
 *
 * 业务层不接触 AdMob 或其他平台的原生广告对象。
 */
interface NativeAdHandle {
    val id: String
    fun destroy()
}

/**
 * 各广告平台负责实现自己的原生广告渲染逻辑。
 */
interface NativeAdRenderer {
    @Composable
    fun Render(ad: NativeAdHandle, modifier: Modifier = Modifier)
}

interface NativeAdPlatform {
    val renderer: NativeAdRenderer

    fun load(request: NativeAdLoadRequest, onComplete: (Result<NativeAdHandle>) -> Unit)
}

/** 与广告平台无关的奖励结果，供应用决定如何发放奖励。 */
data class AdReward(val amount: Int, val type: String)
