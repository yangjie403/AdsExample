package com.example.ads.ads

internal class AppOpenPolicy {
    // 本次进入前台尚未消费的开屏展示机会，不表示广告已经加载完成。
    private var pending = false
    // 权限、设置或广告跳转返回时，临时禁止尝试开屏，直到宿主恢复且窗口就绪后清除。
    private var suppressed = false

    /** 进入前台时记录一次展示机会；仍在展示全屏广告或处于跳过状态时不创建机会。 */
    fun onForeground(isShowing: Boolean) {
        pending = !suppressed && !isShowing
    }

    /** 清除本次机会；若因广告点击离开应用，则跳过随后返回时的开屏尝试。 */
    fun onBackground(isShowing: Boolean) {
        pending = false
        if (isShowing) suppressed = true
    }

    /** 主动打开权限或系统设置等页面前调用，避免返回应用时接着播放开屏。 */
    fun suppressUntilResume() {
        pending = false
        suppressed = true
    }

    /**
     * 宿主恢复且窗口就绪时消费展示机会并清除临时跳过状态。
     * 尚未就绪时保留机会；一旦消费，无缓存或重复获得焦点都不会补发同一次机会。
     */
    fun consumeIfReady(isHostReady: Boolean): Boolean {
        if (!isHostReady) return false
        val shouldTry = pending && !suppressed
        pending = false
        suppressed = false
        return shouldTry
    }
}