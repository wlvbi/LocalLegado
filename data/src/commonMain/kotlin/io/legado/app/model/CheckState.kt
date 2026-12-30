package io.legado.app.model

import io.legado.app.model.script.JsEngines
import kotlinx.coroutines.TimeoutCancellationException
import okio.IOException

/**
 * 书源校验结果, 持久化在 `book_sources.checkState` (重启不丢)。
 *
 * # 为什么不写分组
 *
 * 旧实现把结果写成 `bookSourceGroup` 里的 token ("失效"/"网站失效"/"搜索目录失败"…) ——
 * 那些 token 在「按书源分组折叠」下会各自撑出一整节, 把用户自己建的分组淹掉。
 * 现在分组只留用户自己的, 校验结果改走本字段, 界面上只画状态点:
 * 能用绿 / 一半能用橙 / 完全不能用红。
 *
 * 分档口径见 [classifyCheckState]: 红只给"连不上"这类硬失败, 规则取不到数据一律黄。
 */
object CheckState {

    /** 从未校验 (或旧数据): 状态点按"能用"画绿, 与改动前的默认观感一致 */
    const val UNKNOWN = 0

    /** 能用: 本轮所有校验项都过了 */
    const val OK = 1

    /**
     * 规则取不到数据 (黄): 站点连得上, 但规则抓不到东西
     * —— 搜索失效 / 正文失效 / 目录失效 / 规则为空…
     *
     * 「只开了搜索、搜索规则坏了」也落这里: 站点本身没挂, 只是这条探测路径废了,
     * 说它"完全不能用"是冤枉它 (图库漫画就是这种: 站点好好的, 搜索规则过期了)。
     */
    const val PARTIAL = 2

    /**
     * 完全不能用 (红): 站点连不上 —— 超时 / 传输层失败 / JS 报错。
     * 判据见 [isHardFailure]: **只有连不上才红**, 规则自己的问题一律黄。
     */
    const val FAILED = 3
}

/**
 * 把一轮校验的结果归成 [CheckState]。
 *
 * 纯函数, 便于单测 —— 分档口径是这个功能唯一的"业务规则", 别散到调用点。
 *
 * # 口径
 *
 * - **红 [CheckState.FAILED]**: 站点连不上 —— 超时 / 网络异常 / JS 报错。这才是"完全不能用"。
 * - **黄 [CheckState.PARTIAL]**: 连得上但规则取不到数据 —— 搜索失效、正文失效、规则为空…
 *   不管几项失败都算黄: 站点活着, 只是这条探测路径废了。哪怕只开了搜索、搜索规则过期了,
 *   也不该判成"完全不能用"。
 * - **绿 [CheckState.OK]**: 一个失败项都没有 (含一个校验项都没跑到)。
 *
 * 所以 `passed` 不再参与分档: 以前靠"至少过一项"才敢判黄, 现在黄的判据只看
 * 「是不是硬失败」, 与开了几个开关、过了几项无关。
 *
 * @param hardFailure 是否硬失败 (连不上), 由 [isHardFailure] 按异常类型判定
 * @param failed 规则级失败项数 (每项一个原因名, 调用方另存用于失败文案)
 */
fun classifyCheckState(hardFailure: Boolean, failed: Int): Int = when {
    hardFailure -> CheckState.FAILED
    failed > 0 -> CheckState.PARTIAL
    else -> CheckState.OK
}

/**
 * 判定一次校验失败是不是**硬失败** (→ [CheckState.FAILED] 红)。
 *
 * 口径: **只有"站点连不上"才红**, 规则自己的毛病一律黄 —— 站点能打开、只是这条规则废了,
 * 说它"完全不能用"是冤枉它。
 *
 * - **红**: 超时 ([TimeoutCancellationException])、传输层失败 ([IOException] —— DNS/连接/SSL/
 *   读写中断)、JS 报错 (脚本跑不起来, 规则整条废掉)。
 * - **黄**: 其余全部 ——
 *   规则取不到数据 (搜索失效 / 正文失效 / 目录失效 / 规则为空, 都是我们自己抛的 [io.legado.app.exception.NoStackTraceException]);
 *   **规则把地址或请求头拼坏了** (OkHttp 的
 *   `Expected URL scheme 'http' or 'https' but no scheme was found for …`、
 *   `Unexpected char 0x2011 at 4 in header name: User-Agent` 都是 [IllegalArgumentException];
 *   jsoup 的 `URL(url)` 则抛 `MalformedURLException`)。这些是规则的锅, 站点好好的 ——
 *   得奇小说（优+++）点开详情能正常看书, 却因为规则拼了个没 scheme 的地址被标红, 就是被这条误伤的。
 *
 * 两处容易踩的坑:
 *
 * 1. **白名单而非黑名单**: 用"是不是 [IOException]"认连不上, 而不是"不是我们自己抛的就是红"。
 *    后者会把 `IllegalArgumentException` / `NullPointerException` 这类规则层异常全判成红。
 * 2. **`MalformedURLException` 是 [IOException] 的子类**, 但它是"地址拼错了"而不是"连不上",
 *    所以要先被 [isBadAddress] 剔掉, 否则会被第 1 条的白名单误判成红。
 *
 * 判定沿 cause 链走: [io.legado.app.help.http.OkHttpExceptionInterceptor] 会把拦截器内部的
 * 非 IO 异常包成 `IOException(e.toString(), e)`, 直接看顶层类型会漏。
 */
fun isHardFailure(e: Throwable): Boolean {
    if (e is TimeoutCancellationException) return true
    val chain = causeChain(e)
    // JS 报错 → 红 (脚本跑不起来, 规则整条废)。宿主没注册引擎时 isJsException 会抛,
    // 单测/纯规则环境没有引擎, 当"不是 JS 异常"处理。
    if (chain.any { runCatching { JsEngines.isJsException(it) }.getOrDefault(false) }) return true
    // 规则拼坏了地址/请求头 → 站点没毛病, 黄
    if (chain.any { isBadAddress(it) }) return false
    // 传输层失败 → 红
    return chain.any { it is IOException }
}

/** 沿 cause 链收集 (含自身), 截断防自引用/成环的异常链死循环 */
private fun causeChain(e: Throwable): List<Throwable> {
    val out = ArrayList<Throwable>(4)
    var cur = e
    while (out.size < 16) {
        out.add(cur)
        val next = cur.cause ?: break
        if (out.any { it === next }) break
        cur = next
    }
    return out
}

/** 规则把地址/请求头拼坏了 —— 不是站点的锅 */
private fun isBadAddress(t: Throwable): Boolean = when {
    // OkHttp: "Expected URL scheme 'http' or 'https' but no scheme was found for …"
    //         "Unexpected char 0x2011 at 4 in header name: User-Agent"
    t is IllegalArgumentException -> true
    // jvm/Android 上是 java.net.MalformedURLException (IOException 子类), 不剔会被白名单误判成红;
    // native 端没这个类, 按类名兜底即可
    t::class.simpleName == "MalformedURLException" -> true
    else -> false
}
