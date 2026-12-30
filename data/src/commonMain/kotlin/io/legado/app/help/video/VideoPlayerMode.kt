package io.legado.app.help.video

import io.legado.app.constant.AppLog
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.PreferenceProviders
import kotlin.concurrent.Volatile

/**
 * 视频播放器二选一 (同一集只允许一个出声)。
 *
 * # 为什么需要
 *
 * 有的书源正文规则自带一句 `java.startBrowser(baseUrl, book.name + ' - ' + chapter.title)`
 * (例如"最大资源网",其书源备注还专门写了"不想要反复弹出播放器就删掉这一行")。桌面端
 * `startBrowser` = 开一个独立内置浏览器窗口,而规则随后 `result = baseUrl` 又把同一条地址
 * 交给应用内播放器 —— 于是点一次播放,窗口里和主界面里各播一遍,声音叠在一起。
 *
 * # 取舍怎么做
 *
 * - [BUILTIN] (默认): 正文解析期间的 `java.startBrowser` 让路不开窗,地址只交给应用内播放器。
 * - [BROWSER]: 应用内播放器不装载,这一集交给浏览器窗口播 (书源规则没开窗就由视频页补开一次)。
 *
 * 预解析前后章也会跑正文规则, 那时 [allowBrowser] 为 false —— 浏览器模式下也不许为"别的集"
 * 弹窗, 否则播第 1 集会连带把第 2 集的窗口也开出来。
 */
object VideoPlayerMode {

    /** 应用内播放器 (mpv / ExoPlayer / AVPlayer…)。 */
    const val BUILTIN = "builtin"

    /** 内置浏览器窗口 (桌面 = WebView2/WebKitGTK/WKWebView 独立窗, 移动端 = WebView 页面)。 */
    const val BROWSER = "browser"

    /**
     * 视频章节装载进行中 (含预解析)。装载协程持有, 书源 JS 的 `java.startBrowser` 据此
     * 判断自己是不是在"抢播放器"。
     */
    @Volatile
    var inVideoContent = false

    /**
     * 仅**当前这一集**的正文解析期间为 true。为 false 时即使 [inVideoContent] 也为真
     * (预解析前后章), 浏览器模式同样不开窗。
     */
    @Volatile
    var allowBrowser = false

    /** 本轮装载里浏览器窗口是否已经开过 (开过就不用视频页补开)。 */
    @Volatile
    var browserOpened = false

    /** 当前选择的播放器 ([BUILTIN] / [BROWSER])。 */
    fun mode(): String =
        PreferenceProviders.get().getString(PreferKey.videoPlayerMode, BUILTIN)

    fun isBrowser(): Boolean = mode() == BROWSER

    /** 进入视频章节装载: 清掉上一轮的开窗痕迹。 */
    fun beginContentLoad() {
        inVideoContent = true
        allowBrowser = false
        browserOpened = false
    }

    /** 当前这一集的正文解析开始/结束 (预解析不在这个窗口里)。 */
    fun beginCurrentChapter() {
        allowBrowser = true
    }

    fun endCurrentChapter() {
        allowBrowser = false
    }

    /** 装载结束: 无论成败都收干净, 否则下一次普通书源的登录验证会被误判成抢播放器。 */
    fun endContentLoad() {
        inVideoContent = false
        allowBrowser = false
    }

    /**
     * `java.startBrowser` 是否该让路 (视频装载期间)。
     *
     * @return true = 不开窗, 调用方直接返回
     */
    fun shouldYieldBrowser(): Boolean {
        if (!inVideoContent) return false
        if (!isBrowser()) {
            AppLog.put("视频播放器=内置: 忽略正文规则的 java.startBrowser")
            return true
        }
        if (!allowBrowser) {
            AppLog.put("预解析其它章节: 忽略 java.startBrowser")
            return true
        }
        browserOpened = true
        return false
    }

    /** 切换到另一个播放器并落盘 (调用方负责刷新当前集以按新模式重新装载)。 */
    fun toggle() {
        val next = if (isBrowser()) BUILTIN else BROWSER
        PreferenceProviders.get().putString(PreferKey.videoPlayerMode, next)
        AppLog.put("视频播放器切换为: $next")
    }
}
