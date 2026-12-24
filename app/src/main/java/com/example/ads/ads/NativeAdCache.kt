package com.example.ads.ads

import androidx.annotation.MainThread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

internal class NativeAdLease internal constructor(
    val id: String,
    val ad: NativeAdHandle,
    private val onRelease: (String) -> Unit
) {

    private var released = false

    @MainThread
    fun release() {
        if (released) return
        released = true
        onRelease(id)
    }
}

internal class NativeAdCache(
    lifetimes: Map<NativeAdSlot, Long>,
    private val now: () -> Long,
    private val scope: CoroutineScope,
    private val canLoad: () -> Boolean,
    private val load: (NativeAdLoadRequest, (Result<NativeAdHandle>) -> Unit) -> Unit,
    private val onLoadFailure: (NativeAdSlot, Throwable) -> Unit = { _, _ -> }
) {
    companion object {
        private val RETRY_DELAYS_MILLIS = longArrayOf(
            30_000L,
            60_000L,
            120_000L,
        )
    }

    /** 单个原生广告位的缓存、加载和展示状态。 */
    private class Entry(
        // 广告加载成功后，在尚未被领用时可以缓存多久，单位为毫秒。
        val lifetimeMillis: Long,
    ) {
        // 当前广告对象。广告被领用后仍保留此引用，归还时用于销毁。
        var ad: NativeAdHandle? = null

        // 加载成功时的单调时钟读数，用于计算广告已缓存多久。
        var loadedAtMillis = 0L

        // 当前是否有尚未完成的加载请求，用于防止重复发起。
        var loading = false

        // 加载代次。开始新请求或清空缓存时递增，用于识别并丢弃旧回调。
        var generation = 0L

        // 当前持有者的使用凭证 ID。为 null 时表示广告尚未被领用。
        var leaseId: String? = null

        // 本轮已安排的重试次数，也用于选择下一次重试的等待时长。
        var retryCount = 0

        // 等待退避时间结束后重新加载的协程任务。
        var retryJob: Job? = null

        // 清理到期且尚未被领用的广告。广告被领用时取消该任务。
        var expiryJob: Job? = null

        // 还有一次加载需求待处理，恢复到允许加载时由 resume() 检查。
        var pendingLoad = false

        // 展示期间收到刷新请求，等当前广告归还后再加载新广告。
        var refreshAfterRelease = false

        // 展示期间收到清空请求，等当前广告归还后销毁，并跳过后续刷新。
        var clearAfterRelease = false
    }

    private val entries = lifetimes.mapValues { (_, lifetimeMillis) ->
        require(lifetimeMillis > 0L)
        Entry(lifetimeMillis)
    }

    private val _availableAds = MutableStateFlow<Map<NativeAdSlot, NativeAdHandle>>(emptyMap())


    val availableAds: StateFlow<Map<NativeAdSlot, NativeAdHandle>> = _availableAds.asStateFlow()

    fun preload(slot: NativeAdSlot) {
        val entry = entries[slot] ?: return
        if (!canLoad()) {
            entry.pendingLoad = true
            return
        }

        if (entry.leaseId != null) return

        val currentAd = entry.ad
        if (currentAd != null && !isExpired(entry)) return
        if (currentAd != null) destroyAd(slot, entry)
        if (entry.loading) return
        if (entry.retryJob?.isActive == true) return
        entry.retryCount = 0
        startLoad(slot, entry)
    }

    fun refresh(slot: NativeAdSlot) {
        val entry = entries[slot] ?: return
        entry.retryJob?.cancel()
        entry.retryJob = null
        entry.retryCount = 0
        entry.pendingLoad = true

        if (entry.leaseId != null) {
            entry.refreshAfterRelease = true
            return
        }

        if (entry.loading) return

        destroyAd(slot, entry)

        if (canLoad()) {
            startLoad(slot, entry)
        }
    }

    fun acquire(slot: NativeAdSlot, expectedAd: NativeAdHandle): NativeAdLease? {
        val entry = entries[slot] ?: return null
        if (entry.ad !== expectedAd) return null
        if (entry.leaseId != null) return null

        if (isExpired(entry)) {
            destroyAd(slot, entry)
            preload(slot)
            return null
        }

        val leaseId = UUID.randomUUID().toString()
        entry.leaseId = leaseId
        entry.expiryJob?.cancel()
        entry.expiryJob = null
        publish(slot)
        return NativeAdLease(
            id = leaseId,
            ad = expectedAd,
            onRelease = { releasedLeaseId ->
                release(slot, releasedLeaseId)
            }
        )
    }

    fun pause() {
        entries.values.forEach { entry ->
            if (entry.retryJob?.isActive == true) {
                entry.retryJob?.cancel()
                entry.retryJob = null
                entry.pendingLoad = true
            }
        }
    }

    fun resume() {
        if (!canLoad()) return
        entries.forEach { (slot, entry) ->
            when {
                entry.pendingLoad -> preload(slot)
                entry.leaseId == null && entry.ad != null && isExpired(entry) -> preload(slot)
            }
        }
    }

    fun clear() {
        entries.forEach { (slot, entry) ->
            entry.generation += 1
            entry.loading = false
            entry.pendingLoad = false
            entry.retryCount = 0
            entry.retryJob?.cancel()
            entry.retryJob = null
            entry.expiryJob?.cancel()
            entry.expiryJob = null
            entry.refreshAfterRelease = false

            if (entry.leaseId != null) {
                // 页面持有这条广告，NativeAdView 可能还绑定着它，等页面调用 lease.release() 后再销毁。
                entry.clearAfterRelease = true
            } else {
                // 没有页面持有这条广告，可以立即调用 destroyAd()
                entry.clearAfterRelease = false
                destroyAd(slot, entry)
            }

            publish(slot)
        }
    }

    private fun startLoad(slot: NativeAdSlot, entry: Entry) {
        if (!canLoad()) {
            entry.pendingLoad = true
            return
        }
        if (entry.loading || entry.leaseId != null) return

        entry.retryJob?.cancel()
        entry.retryJob = null
        entry.pendingLoad = false
        entry.loading = true
        entry.generation += 1
        val requestGeneration = entry.generation

        try {
            load(
                NativeAdLoadRequest(
                    slot = slot,
                    mediaRatio = AdsConfig.nativeAdMediaRatios[slot] ?: NativeMediaRatio.ANY
                )
            ) { result ->
                if (entry.generation != requestGeneration) {
                    result.getOrNull()?.destroy()
                    return@load
                }
                entry.loading = false
                if (!canLoad()) {
                    result.getOrNull()?.destroy()
                    entry.pendingLoad = true
                    return@load
                }

                result.fold(
                    onSuccess = { newAd ->
                        if (entry.ad != null || entry.leaseId != null) {
                            newAd.destroy()
                            return@fold
                        }
                        entry.ad = newAd
                        entry.loadedAtMillis = now()
                        entry.retryCount = 0
                        entry.pendingLoad = false
                        publish(slot)
                        scheduleExpiry(slot, entry, newAd, requestGeneration)
                    },
                    onFailure = { error ->
                        onLoadFailure(slot, error)
                        scheduleRetry(slot, entry, requestGeneration)
                    }
                )
            }
        } catch (error: Exception) {
            if (entry.generation == requestGeneration) {
                entry.loading = false
                scheduleRetry(slot, entry, requestGeneration)
            }
        }
    }

    private fun scheduleRetry(
        slot: NativeAdSlot,
        entry: Entry,
        requestGeneration: Long
    ) {
        if (entry.retryCount >= RETRY_DELAYS_MILLIS.size) return
        val delayMillis = RETRY_DELAYS_MILLIS[entry.retryCount]
        entry.retryCount += 1

        entry.retryJob = scope.launch {
            delay(delayMillis)
            entry.retryJob = null

            if (entry.generation != requestGeneration) return@launch
            if (entry.ad != null || entry.leaseId != null) return@launch

            if (canLoad()) {
                startLoad(slot, entry)
            } else {
                entry.pendingLoad = true
            }
        }
    }

    private fun scheduleExpiry(
        slot: NativeAdSlot,
        entry: Entry,
        ad: NativeAdHandle,
        requestGeneration: Long
    ) {
        entry.expiryJob?.cancel()
        entry.expiryJob = scope.launch {
            delay(entry.lifetimeMillis)
            if (entry.generation != requestGeneration) return@launch
            if (entry.ad !== ad || entry.leaseId != null) return@launch
            if (isExpired(entry)) {
                destroyAd(slot, entry)
            }
        }
    }

    private fun release(slot: NativeAdSlot, leaseId: String) {
        val entry = entries[slot] ?: return
        if (entry.leaseId != leaseId) return
        entry.leaseId = null
        val shouldClear = entry.clearAfterRelease
        val shouldRefresh = entry.refreshAfterRelease
        entry.clearAfterRelease = false
        entry.refreshAfterRelease = false
        destroyAd(slot, entry)

        if (shouldClear) return
        if (!shouldRefresh) return

        if (canLoad()) {
            startLoad(slot, entry)
        } else {
            entry.pendingLoad = true
        }
    }

    private fun isExpired(entry: Entry): Boolean {
        val ad = entry.ad ?: return false
        if (entry.leaseId != null) return false
        return now() - entry.loadedAtMillis >= entry.lifetimeMillis
    }

    private fun destroyAd(
        slot: NativeAdSlot,
        entry: Entry
    ) {
        entry.expiryJob?.cancel()
        entry.expiryJob = null
        entry.ad?.destroy()
        entry.ad = null
        entry.loadedAtMillis = 0L
        publish(slot)
    }

    private fun publish(slot: NativeAdSlot) {
        val entry = entries[slot] ?: return
        val availableAd = entry.ad?.takeIf { entry.leaseId == null }
        _availableAds.update { current ->
            if (availableAd == null) {
                current - slot
            } else {
                current + (slot to availableAd)
            }
        }
    }
}