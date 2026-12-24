package com.example.ads.ads

/** 广告 ID 和平台装配集中在此处，首页与连接逻辑无需随平台修改。 */
object AdsConfig {
    /** UMP 测试设备哈希 ID，仅 Debug 构建读取；拿到设备日志中的 ID 后填入此处。 */
    val umpTestDeviceHashedIds: Set<String> = setOf("51B203BCB52D5ABA5D1D1A345779457D")

    const val ADMOB_APP_ID = "ca-app-pub-3940256099942544~3347511713"

    const val BANNER_AD_UNIT_ID = "ca-app-pub-3940256099942544/9214589741"

    // 使用当前官方文档列出的测试 ID，两个插屏缓存位共用插屏测试单元。
    val adUnitIds = mapOf(
        AdSlot.APP_OPEN to
                "ca-app-pub-3940256099942544/9257395921",
        AdSlot.INTERSTITIAL_A to
                "ca-app-pub-3940256099942544/1033173712",
        AdSlot.INTERSTITIAL_B to
                "ca-app-pub-3940256099942544/1033173712",
        AdSlot.REWARDED to
                "ca-app-pub-3940256099942544/5224354917"
    )

    val nativeAdUnitIds = mapOf(
        NativeAdSlot.HOME_FEED to "ca-app-pub-3940256099942544/2247696110",
    )

    // 提前于 SDK 的缓存上限淘汰，避免拿到过期广告。
    val cacheLifetimes = mapOf(
        AdSlot.APP_OPEN to 235 * 60_000L,
        AdSlot.INTERSTITIAL_A to 55 * 60_000L,
        AdSlot.INTERSTITIAL_B to 55 * 60_000L,
        AdSlot.REWARDED to 55 * 60_000L
    )

    val nativeAdLifetimes = mapOf(
        NativeAdSlot.HOME_FEED to 55 * 60_000L,
    )
    val nativeAdMediaRatios = mapOf(NativeAdSlot.HOME_FEED to NativeMediaRatio.LANDSCAPE)

    /** 创建当前平台的适配器；切换平台时在此替换实现，业务层继续使用统一接口。 */
    fun createProvider(): AdProvider = AdMobProvider(ADMOB_APP_ID, adUnitIds, nativeAdUnitIds)
}
