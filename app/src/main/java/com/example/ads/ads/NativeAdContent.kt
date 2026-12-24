package com.example.ads.ads

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * 展示指定广告位的原生广告，并在组件退出时归还广告使用权。
 *
 * @param refreshKey 由调用方在下拉刷新等场景中更新。初次进入时以传入值为基准。
 */
@Composable
fun NativeAdPlacement(
    manager: AppAdManager,
    slot: NativeAdSlot,
    modifier: Modifier = Modifier,
    refreshKey: Int = 0,
) {
    val adsReady by manager.adsReady.collectAsStateWithLifecycle()
    val nativeAds by manager.nativeAds.collectAsStateWithLifecycle()

    // 缓存中的广告是候选对象，取得使用权后才能交给渲染器。
    val availableAd = nativeAds[slot]

    // 当前组件持有的使用权。管理器或广告位变化时，重新记录。
    var lease by remember(manager, slot) {
        mutableStateOf<NativeAdLease?>(null)
    }

    // 记住上一次处理的刷新标记，避免把首次进入页面当成一次刷新。
    var previousRefreshKey by remember(manager, slot) {
        mutableIntStateOf(refreshKey)
    }

    // 首次进入或切换广告位时，通知管理器准备广告。
    LaunchedEffect(manager, slot) {
        manager.preloadNative(slot)
    }

    LaunchedEffect(
        manager,
        slot,
        refreshKey,
        availableAd,
        adsReady,
    ) {
        // 广告不可用时归还已持有的使用权，等待就绪状态变化。
        if (!adsReady) {
            lease?.release()
            lease = null
            return@LaunchedEffect
        }

        // 收到刷新请求时，先归还旧广告，再让管理器刷新该广告位。
        // 本轮到此结束，等缓存更新后再尝试获取广告。
        if (previousRefreshKey != refreshKey) {
            lease?.release()
            lease = null
            previousRefreshKey = refreshKey
            manager.refreshNative(slot)
            return@LaunchedEffect
        }

        // 将观察到的候选广告传给管理器，由它确认这条广告是否仍可获取。
        if (lease == null && availableAd != null) {
            lease = manager.acquireNative(slot, availableAd)
        }
    }

    // 组件离开组合，或切换管理器、广告位时，归还原先持有的使用权。
    DisposableEffect(manager, slot) {
        onDispose {
            lease?.release()
        }
    }

    val currentLease = lease
    if (adsReady && currentLease != null) {
        // 使用权 ID 变化时重建渲染内容，让渲染器为新广告重新绑定视图。
        key(currentLease.id) {
            manager.nativeAdRenderer.Render(
                ad = currentLease.ad,
                modifier = modifier,
            )
        }
    }
}