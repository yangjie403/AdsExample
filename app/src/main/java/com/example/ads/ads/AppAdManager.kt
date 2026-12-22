package com.example.ads.ads

import android.app.Activity
import android.app.Application
import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.example.ads.BuildConfig
import com.google.android.ump.ConsentDebugSettings
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference

class AppAdManager(
    private val application: Application,
    private val provider: AdProvider = AdsConfig.createProvider(),
    private val rewardedAdEligible: () -> Boolean = { true }
) : DefaultLifecycleObserver {

    companion object {
        private const val TAG = "AppAdManager"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val appOpenPolicy = AppOpenPolicy()
    private val consentInformation = UserMessagingPlatform.getConsentInformation(application)
    private var initialized = false
    private var initializing = false
    private var consentRequesting = false
    private var consentReady = false
    private var consentUpdateRequestedForProcess = false
    private var rewardedLoadRequested = false
    private var foreground = false
    private var host = WeakReference<ComponentActivity>(null)
    private var pendingAppOpenAttempt: Job? = null
    private var appOpenDeferred = false
    private var consentRetryJob: Job? = null
    private var _privacyOptionsRequired = MutableStateFlow(false)
    private var _rewardedAdReady = MutableStateFlow(false)

    /** UMP 是否要求应用提供隐私选项入口。 */
    val privacyOptionsRequired: StateFlow<Boolean> = _privacyOptionsRequired.asStateFlow()

    /** 激励广告是否已缓存，供首页结合连接状态和领奖资格启用按钮。 */
    val rewardedAdReady: StateFlow<Boolean> = _rewardedAdReady.asStateFlow()

    /** 是否已消费一条广告并等待展示结束，用于避免设置提示等流程与广告重叠。 */
    val isShowingFullscreenAd: Boolean
        get() = cache.isShowing

    private var _adsReady = MutableStateFlow(false)
    val adsReady: StateFlow<Boolean> = _adsReady.asStateFlow()

    private val _nativeAds = MutableStateFlow<Map<NativeAdSlot, NativeAdHandle>>(emptyMap())
    val nativeAds: StateFlow<Map<NativeAdSlot, NativeAdHandle>> = _nativeAds.asStateFlow()
    private val nativeLoadingSlots = mutableSetOf<NativeAdSlot>()
    val nativeAdRenderer: NativeAdRenderer
        get() = provider.nativeAdRenderer

    private val cache = FullscreenAdCache(
        lifetimes = AdsConfig.cacheLifetimes,
        now = SystemClock::elapsedRealtime,
        load = provider::load,
        schedule = { delayMillis, action ->
            val job = scope.launch { delay(delayMillis); action() }
            val cancel: () -> Unit = { job.cancel() }
            cancel
        },
        destroy = FullscreenAd::destroy,
        canShow = { slot -> slot != AdSlot.REWARDED || rewardedAdEligible() },
        onReadyChanged = { slot, ready ->
            if (slot == AdSlot.REWARDED) _rewardedAdReady.value = ready
        }
    )

    /** 注册进程生命周期；有可用的缓存同意状态时立即启动 SDK 初始化。 */
    fun start() {
        ProcessLifecycleOwner.get().lifecycle.addObserver(this)
        consentReady = consentInformation.canRequestAds()
        if (consentReady) initializeIfNeeded()
    }

    /** 进程进入前台后创建开屏机会；UMP 和广告 SDK 在宿主恢复后按顺序启动。 */
    override fun onStart(owner: LifecycleOwner) {
        foreground = true
        appOpenPolicy.onForeground(cache.isShowing)
        if (initialized && consentReady) cache.resume()
    }

    /** 进程退到后台后取消本次开屏机会，暂停缓存重试及过期刷新任务。 */
    override fun onStop(owner: LifecycleOwner) {
        foreground = false
        cancelAppOpenAttempt()
        appOpenPolicy.onBackground(cache.isShowing)
        cache.pause()
    }

    /**
     * 宿主进入 RESUMED 后登记可用的展示页面，等待窗口获得焦点后再尝试开屏。
     * onResume 回调不代表窗口已就绪，提前消费机会会导致展示失败或错过本次开屏。
     */
    fun onHostResumed(activity: ComponentActivity) {
        host = WeakReference(activity)
        if (!consentUpdateRequestedForProcess) {
            consentUpdateRequestedForProcess = true
            requestConsentAndInitialize(activity)
        }
        scheduleAppOpenAttempt()
    }

    /** 窗口获得焦点后检查尚未消费的开屏机会，失去焦点时取消排队中的展示任务。 */
    fun onHostWindowFocusChanged(activity: ComponentActivity, hasFocus: Boolean) {
        if (host.get() !== activity) return
        if (hasFocus) {
            scheduleAppOpenAttempt()
        } else {
            cancelAppOpenAttempt()
        }
    }

    /** 宿主暂停时清除展示页面引用，禁止使用已离开前台的 Activity 播放广告。 */
    fun onHostPaused(activity: ComponentActivity) {
        if (host.get() === activity) {
            cancelAppOpenAttempt()
            host.clear()
        }
    }

    /** 权限弹窗、系统设置等由应用主动发起的外部流程不算热启动广告机会。 */
    fun suppressAppOpenUntilResume() = appOpenPolicy.suppressUntilResume()

    /** 冷启动闪屏期间暂缓自动开屏，待闪屏结束后由宿主显式触发展示。 */
    fun deferAppOpenUntilSplashFinished() {
        appOpenDeferred = true
        cancelAppOpenAttempt()
    }

    /** 闪屏结束后恢复本次冷启动的开屏机会。 */
    fun showAppOpenAfterSplash(activity: ComponentActivity) {
        if (!appOpenDeferred) return
        appOpenDeferred = false
        host = WeakReference(activity)
        scheduleAppOpenAttempt()
    }

    /** 展示 UMP 隐私选项表单，供用户重新查看或修改隐私授权。 */
    fun showPrivacyOptions(activity: ComponentActivity) {
        if (!isValidActivity(activity) || !_privacyOptionsRequired.value) return
        try {
            UserMessagingPlatform.showPrivacyOptionsForm(activity) { formError ->
                if (formError != null) {
                    Log.d(
                        "AppAdManager",
                        "UMP privacy options form failed: ${formError.message}"
                    )
                }
                updatePrivacyOptionsRequirement()
            }
        } catch (error: Exception) {
            Log.d("AppAdManager", "UMP privacy options request failed: ${error.message}", error)
        }
    }

    /**
     * 尝试消费一条插屏缓存，首选位由缓存层负责轮换。
     * 无缓存或不能展示时立即回调；正常关闭或展示失败后也会回调，便于继续后续流程。
     */
    fun showInterstitialIfReady(activity: ComponentActivity, onFinished: () -> Unit = {}) {
        show(activity = activity, take = cache::takeInterstitial, onFinished = onFinished)
    }

    /** 由用户主动操作调用；无可用缓存时立即返回 false，不等待广告加载或自动补弹。 */
    fun showRewardedIfReady(
        activity: ComponentActivity,
        onUserEarnedReward: (AdReward) -> Unit = {},
        onFinished: () -> Unit = {}
    ): Boolean {
        return show(
            activity = activity,
            take = cache::takeRewarded,
            onFinished = {
                onFinished()
            },
            onUserEarnedReward = onUserEarnedReward
        )
    }

    /** 主动请求加载激励广告 */
    fun preloadRewarded() {
        // 已经发起了激励广告加载请求，避免重复加载
        rewardedLoadRequested = true
        loadRequestedRewardedIfReady()
    }

    private fun loadRequestedRewardedIfReady() {
        if (!rewardedLoadRequested || !consentReady || !initialized) return
        rewardedLoadRequested = false
        cache.loadOnce(AdSlot.REWARDED)
    }

    /**
     * 排到下一次主线程消息处理，避开生命周期、窗口焦点与 SDK 前台状态更新的回调时序。
     * 执行时重新校验宿主；窗口尚未就绪则保留机会，就绪但无缓存则直接跳过且不补弹。
     */
    private fun scheduleAppOpenAttempt() {
        if (appOpenDeferred || !initialized || consentRequesting || !consentReady) return
        val activity = host.get() ?: return
        if (pendingAppOpenAttempt?.isActive == true) return
        pendingAppOpenAttempt = scope.launch {
            pendingAppOpenAttempt = null
            if (appOpenPolicy.consumeIfReady(canShowFullscreenAd(activity))) {
                Log.d("AppAdManager", "App open attempt consumed")
                show(
                    activity = activity,
                    take = cache::takeAppOpen,
                    onFinished = {}
                )
            }
        }
    }

    /** 页面暂停、进程退到后台或窗口失焦时，取消尚未执行的开屏检查。 */
    private fun cancelAppOpenAttempt() {
        pendingAppOpenAttempt?.cancel()
        pendingAppOpenAttempt = null
    }

    /** 进程、宿主生命周期与窗口焦点同时就绪后，才允许向 SDK 提交全屏展示请求。 */
    private fun canShowFullscreenAd(activity: ComponentActivity): Boolean =
        foreground && consentReady && !consentRequesting && isCurrentResumedHost(activity) && activity.hasWindowFocus()

    private fun show(
        activity: ComponentActivity,
        take: () -> FullscreenAd?,
        onFinished: () -> Unit,
        onUserEarnedReward: (AdReward) -> Unit = {}
    ): Boolean {
        val canShowAd = canShowFullscreenAd(activity)
        Log.d("AppAdManager", "Ad show requested, canShow=$canShowAd")
        if (!canShowAd) {
            onFinished()
            return false
        }
        val ad = take()
        Log.d("AppAdManager", "Ad show attempt, ad=$ad")
        if (ad == null) {
            onFinished()
            return false
        }
        var finished = false
        val finish = {
            if (!finished) {
                finished = true
                ad.destroy()
                cache.finishShowing()
                onFinished()
            }
        }
        try {
            ad.show(activity, finish, onUserEarnedReward)
            return true
        } catch (error: Exception) {
            Log.d("AppAdManager", "Ad show failed: ${error.message}")
            finish()
            return false
        }
    }

    /**
     * 当前同意状态允许请求广告后初始化 SDK；成功后只启动缓存维护，不主动播放广告。
     * 初始化失败时延迟 30 秒检查，应用仍在前台才重试，后台则等下次进入前台。
     */
    private fun initializeIfNeeded() {
        if (!consentReady) return
        if (initialized || initializing) return
        initializing = true
        provider.initialize(application) { result ->
            initializing = false
            initialized = result.isSuccess
            if (initialized) {
                _adsReady.value = true
                consentRetryJob?.cancel()
                consentRetryJob = null
                if (foreground && consentReady) cache.resume()
                // 避免主动请求加载时，sdk 还没准备好，再发起一次加载
                loadRequestedRewardedIfReady()
                scheduleAppOpenAttempt()
                preloadNative(NativeAdSlot.HOME_FEED)
            } else {
                Log.d("AppAdManager", "Ad SDK initialization failed")
                scope.launch {
                    delay(30_000L)
                    if (foreground) initializeIfNeeded()
                }
            }
        }
    }

    /** 刷新 UMP 同意信息；需要时展示表单，并按最新状态启动或暂停广告缓存。 */
    private fun requestConsentAndInitialize(activity: ComponentActivity) {
        if (consentRequesting || !isValidActivity(activity)) return

        consentRetryJob?.cancel()
        consentRetryJob = null
        consentRequesting = true
        val parameters = ConsentRequestParameters.Builder().apply {
            if (BuildConfig.DEBUG && AdsConfig.umpTestDeviceHashedIds.isNotEmpty()) {
                val debugSettings = ConsentDebugSettings.Builder(application).apply {
                    setDebugGeography(ConsentDebugSettings.DebugGeography.DEBUG_GEOGRAPHY_EEA)
                    AdsConfig.umpTestDeviceHashedIds.forEach(::addTestDeviceHashedId)
                }.build()
                setConsentDebugSettings(debugSettings)
            }
        }.build()
        try {
            consentInformation.requestConsentInfoUpdate(
                activity,
                parameters,
                {
                    if (isCurrentResumedHost(activity)) {
                        UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) { formError ->
                            Log.d(
                                "AppAdManager",
                                "UMP consent form failed: ${formError?.message}"
                            )
                            finishConsentRequest()
                        }
                    } else {
                        consentRequesting = false
                        consentUpdateRequestedForProcess = false
                    }
                }, { requestError ->
                    Log.d(
                        "AppAdManager",
                        "UMP consent info update failed: ${requestError.message}"
                    )
                    finishConsentRequest()
                }
            )
        } catch (error: Exception) {
            Log.d("AppAdManager", "UMP consent request failed: ${error.message}", error)
            finishConsentRequest()
        }
    }

    /** 根据 UMP 结果决定是否初始化广告 SDK；无法请求广告时稍后重试同意流程。 */
    private fun finishConsentRequest() {
        consentRequesting = false
        updatePrivacyOptionsRequirement()
        // 在调用 requestConsentInfoUpdate() 之前， canRequestAds() 始终返回 false
        consentReady = consentInformation.canRequestAds()
        Log.d("AppAdManager", "UMP consent request finished, ready=$consentReady")
        if (consentReady) {
            initializeIfNeeded()
            if (initialized && foreground) cache.resume()
            loadRequestedRewardedIfReady()
            scheduleAppOpenAttempt()
        } else {
            cache.pause()
            releaseAllNative()
            consentRetryJob = scope.launch {
                delay(30_000L)
                if (foreground) {
                    val currentActivity = host.get()
                    if (currentActivity != null && isCurrentResumedHost(currentActivity)) {
                        requestConsentAndInitialize(currentActivity)
                    } else {
                        consentUpdateRequestedForProcess = false
                    }
                }
            }
        }
    }

    private fun isValidActivity(activity: Activity): Boolean =
        !activity.isFinishing && !activity.isDestroyed

    private fun isCurrentResumedHost(activity: ComponentActivity): Boolean {
        return host.get() === activity && isValidActivity(activity) &&
                activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    }

    private fun updatePrivacyOptionsRequirement() {
        _privacyOptionsRequired.value =
            consentInformation.privacyOptionsRequirementStatus ==
                    ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED
    }

    fun preloadNative(slot: NativeAdSlot) {
        if (!initialized || !consentReady || consentRequesting) {
            return
        }

        if (_nativeAds.value.containsKey(slot)) {
            return
        }

        if (!nativeLoadingSlots.add(slot)) {
            return
        }
        Log.d(TAG, "开始加载原生广告")
        provider.loadNative(slot) { result ->
            result.fold(
                onSuccess = { newAd ->
                    Log.d(TAG, "原生广告加载成功")
                    _nativeAds.value[slot]?.destroy()
                    _nativeAds.value += (slot to newAd)
                },
                onFailure = { error ->
                    Log.d(
                        "AppAdManager",
                        "原生广告加载失败 slot=$slot, message=${error.message}",
                        error,
                    )
                }
            )
        }
    }

    fun releaseNative(slot: NativeAdSlot) {
        _nativeAds.value[slot]?.destroy()
        _nativeAds.update { current ->
            current - slot
        }
        nativeLoadingSlots.remove(slot)
    }

    fun releaseAllNative() {
        _nativeAds.value.values.forEach { it.destroy() }
        _nativeAds.value = emptyMap()
        nativeLoadingSlots.clear()
    }
}