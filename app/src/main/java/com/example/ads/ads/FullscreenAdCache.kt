package com.example.ads.ads

import android.util.Log

/**
 * 管理各逻辑广告位的单条缓存、插屏轮换和全屏展示锁，不依赖具体广告平台。
 *
 * 所有方法及加载回调均在主线程执行，避免同时消费或覆盖同一份缓存。
 *
 * @param lifetimes 各逻辑广告位的缓存有效时长，单位为毫秒。
 * @param now 返回单调递增的时间，用于判断过期及退避时间，不受系统时间调整影响。
 * @param load 发起一次异步加载，每次请求只回调一次。
 * @param schedule 异步调度延迟任务，返回用于取消该任务的函数。
 * @param destroy 释放过期广告占用的资源，已消费广告由展示方负责释放。
 * @param canShow 检查指定广告位当前是否允许展示。
 * @param onReadyChanged 广告缓存就绪状态变化时通知观察者。
 */
class FullscreenAdCache<T>(
    lifetimes: Map<AdSlot, Long>,
    private val now: () -> Long,
    private val load: (AdSlot, (Result<T>) -> Unit) -> Unit,
    private val schedule: (Long, () -> Unit) -> (() -> Unit),
    private val destroy: (T) -> Unit,
    private val canShow: (AdSlot) -> Boolean = { true },
    private val onReadyChanged: (AdSlot, Boolean) -> Unit = { _, _ -> }
) {
    companion object {
        const val MAX_RETRY_COUNT = 5
    }

    /** 单个逻辑广告位的缓存及加载状态，重试和过期刷新共用一个可取消任务。 */
    private class Entry<T>(val lifetime: Long) {
        var ad: T? = null
        var loadedAt = 0L
        var loading = false
        var failures = 0
        var retryAt = 0L
        var cancelTask: (() -> Unit)? = null
        var enabled = true
    }

    private val entries = lifetimes.mapValues { Entry<T>(it.value) }
    private var active = false
    private var preferredInterstitial = AdSlot.INTERSTITIAL_A
    var isShowing = false
        private set

    /** 进入前台后检查全部缓存，按需加载或恢复定时维护，不重复发起正在进行的请求。 */
    fun resume() {
        active = true
        entries.keys.forEach(::maintain)
    }

    /** 进入后台后停止重试和刷新任务，保留现有缓存及正在进行的加载请求。 */
    fun pause() {
        active = false
        entries.values.forEach {
            it.cancelTask?.invoke()
            it.cancelTask = null
        }
    }

    /** 消费一条有效开屏缓存；无缓存或当前不能展示时立即返回空，不等待加载。 */
    fun takeAppOpen(): T? = take(listOf(AdSlot.APP_OPEN))

    /** 消费一条有效激励广告缓存；不等待加载完成，避免延迟用户的主动操作。 */
    fun takeRewarded(): T? = take(listOf(AdSlot.REWARDED))

    /** 优先消费上次使用的另一插屏位，首选未就绪时回退到另一位。 */
    fun takeInterstitial(): T? {
        val fallback = otherInterstitial(preferredInterstitial)
        return take(listOf(preferredInterstitial, fallback))
    }

    /** 直接加载一条广告，不检查展示资格，也不经过缓存维护和重试。 */
    fun loadOnce(slot: AdSlot) {
        val entry = entries.getValue(slot)
        evictExpired(slot, entry)
        if (entry.ad != null || entry.loading) return

        entry.cancelTask?.invoke()
        entry.cancelTask = null
        entry.loading = true
        val loadStartedAt = now()
        load(slot) { result ->
            entry.loading = false
            result.fold(
                onSuccess = {
                    setAd(slot, entry, it)
                    entry.loadedAt = now()
                    entry.failures = 0
                    entry.retryAt = 0L
                },
                onFailure = { error ->
                    entry.failures = (entry.failures + 1).coerceAtMost(MAX_RETRY_COUNT)
                    val retryDelay = (5_000L shl (entry.failures - 1)).coerceAtMost(600_000L)
                    entry.retryAt = now() + retryDelay
                    Log.e(
                        "FullscreenAdCache",
                        "一次性广告加载失败 type=${slot.logName}, " +
                                "elapsedMs=${now() - loadStartedAt}, message=${error.message}",
                        error
                    )
                }
            )
            maintain(slot)
        }
    }

    /** 展示关闭或失败后释放全屏展示锁，让后续触发可以消费其他广告。 */
    fun finishShowing() {
        isShowing = false
    }

    /**
     * 按给定优先级查找有效缓存，取出时立即清空缓存并占用展示锁。
     * 普通广告位会立即补载；激励广告由展示完成后的管理器按最新资格补载。
     */
    private fun take(slots: List<AdSlot>): T? {
        if (!active || isShowing) return null
        for (slot in slots) {
            val entry = entries.getValue(slot)
            entry.enabled = canShow(slot)
            if (!entry.enabled) continue
            evictExpired(slot, entry)
            val ad = entry.ad
            if (ad == null) {
                maintain(slot)
                continue
            }
            setAd(slot, entry, null, destroyPrevious = false)
            isShowing = true
            if (slot == AdSlot.INTERSTITIAL_A || slot == AdSlot.INTERSTITIAL_B) {
                preferredInterstitial = otherInterstitial(slot)
            }
            // 展示时即补充缓存，下一次操作不必等本次广告关闭才开始加载。
            maintain(slot)
            return ad
        }
        return null
    }

    /**
     * 维护一个广告位：有效缓存安排到期刷新；正在加载则复用请求；失败后等待退避重试。
     * 加载完成只更新缓存与后续维护任务，不主动播放广告，防止错过触发时机后补弹。
     */
    private fun maintain(slot: AdSlot) {
        val entry = entries.getValue(slot)
        entry.cancelTask?.invoke()
        entry.cancelTask = null
        if (!active) return
        evictExpired(slot, entry)
        if (!entry.enabled) return
        if (entry.ad != null) {
            entry.cancelTask = schedule(entry.lifetime - (now() - entry.loadedAt)) {
                maintain(slot)
            }
            return
        }
        if (entry.loading) return
        if (entry.retryAt > now()) {
            entry.cancelTask = schedule(entry.retryAt - now()) { maintain(slot) }
            return
        }
        entry.loading = true
        val loadStartedAt = now()
        load(slot) { result ->
            entry.loading = false
            result.fold(
                onSuccess = {
                    setAd(slot, entry, it)
                    entry.loadedAt = now()
                    entry.failures = 0
                    entry.retryAt = 0L
                },
                onFailure = { error ->
                    entry.failures = (entry.failures + 1).coerceAtMost(MAX_RETRY_COUNT)
                    val retryDelay = (5_000L shl (entry.failures - 1)).coerceAtMost(600_000L)
                    entry.retryAt = now() + retryDelay
                    Log.d(
                        "FullscreenAdCache",
                        "广告加载失败 type=${slot.logName}, failures=${entry.failures}, " +
                                "elapsedMs=${now() - loadStartedAt}, retryInMs=$retryDelay, " +
                                "message=${error.message}",
                        error
                    )
                }
            )
            maintain(slot = slot)
        }
    }

    /** 淘汰并释放超出有效期的缓存，避免向 SDK 提交过期广告。 */
    private fun evictExpired(slot: AdSlot, entry: Entry<T>) {
        if (entry.ad != null && now() - entry.loadedAt >= entry.lifetime) {
            setAd(slot, entry, null)
        }
    }

    /** 更新缓存引用，并只在就绪状态实际变化时通知观察者。 */
    private fun setAd(
        slot: AdSlot,
        entry: Entry<T>,
        ad: T?,
        destroyPrevious: Boolean = true
    ) {
        val wasReady = entry.ad != null
        if (destroyPrevious && entry.ad != ad) entry.ad?.let(destroy)
        entry.ad = ad
        if (wasReady != (ad != null)) onReadyChanged(slot, ad != null)
    }

    /** 返回另一插屏逻辑位，用于轮换首选位及选择回退位。 */
    private fun otherInterstitial(slot: AdSlot) =
        if (slot == AdSlot.INTERSTITIAL_A) AdSlot.INTERSTITIAL_B else AdSlot.INTERSTITIAL_A
}