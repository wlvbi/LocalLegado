package io.legado.app.model

import io.legado.app.data.entities.BookSource
import io.legado.app.exception.NoStackTraceException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.MalformedURLException

/**
 * 校验结果分档 + 旧分组标记清理的金样。
 *
 * 行首状态点 (能用绿 / 规则取不到数据橙 / 连不上红) 的判据就是 [classifyCheckState] ——
 * 分档错了, 红橙绿就全错。红黄之分由 [isHardFailure] 定, 一并在这里钉住。
 *
 * 口径: 红只给"连不上" (超时/传输层失败/JS), 规则取不到数据一律橙, 全过才绿。
 */
class CheckStateTest {

    @Test
    fun `站点连不上 判完全不能用`() {
        // 超时 / 网络异常 / JS 报错 —— 红只给这种
        assertEquals(CheckState.FAILED, classifyCheckState(hardFailure = true, failed = 0))
        assertEquals(CheckState.FAILED, classifyCheckState(hardFailure = true, failed = 1))
        assertEquals(CheckState.FAILED, classifyCheckState(hardFailure = true, failed = 3))
    }

    @Test
    fun `规则取不到数据 判黄 不管几项失败`() {
        // 只开了搜索、搜索规则过期了 → 站点活着, 黄 (图库漫画就是这种)
        assertEquals(CheckState.PARTIAL, classifyCheckState(hardFailure = false, failed = 1))
        // 搜索+发现+正文全取不到 → 还是黄: 连得上, 只是规则废了
        assertEquals(CheckState.PARTIAL, classifyCheckState(hardFailure = false, failed = 3))
    }

    @Test
    fun `一个失败项都没有 判能用`() {
        // 两个校验开关都关掉、或一个校验项都没跑到时也落这里
        assertEquals(CheckState.OK, classifyCheckState(hardFailure = false, failed = 0))
    }

    @Test
    fun `清理旧校验标记 但不动用户自己起的分组`() {
        val source = BookSource(
            bookSourceGroup = "能用,失效,网站失效,搜索目录失败,校验超时,书源失效了",
        )
        source.removeInvalidGroups()
        val left = source.bookSourceGroup.orEmpty()
            .split(Regex("[,;，；]"))
            .filter { it.isNotBlank() }
            .toSet()
        // 校验写进去的 token 全清; 「书源失效了」是用户自己的分组, 不能被子串匹配连坐
        assertEquals(setOf("能用", "书源失效了"), left)
    }

    @Test
    fun `旧版各种叫法的校验标记都在清理清单里`() {
        val legacy = listOf(
            "失效", "校验超时", "js失效", "网站失效",
            "搜索失效", "发现失效", "搜索目录失效", "搜索正文失效",
            "发现目录失效", "发现正文失效", "搜索链接规则为空", "发现规则为空",
            "搜索失败", "搜索目录失败", "网站失败",
        )
        val source = BookSource(bookSourceGroup = legacy.joinToString(","))
        source.removeInvalidGroups()
        assertEquals("", source.bookSourceGroup.orEmpty().trim(',', ';', '，', '；'))
    }

    // ---- isHardFailure: 红只给"站点连不上" ----

    private fun timeout(): Throwable = runCatching {
        runBlocking { withTimeout(1) { delay(1_000) } }
    }.exceptionOrNull() ?: error("withTimeout 应当抛 TimeoutCancellationException")

    @Test
    fun `超时 判硬失败`() {
        assertTrue(isHardFailure(timeout()))
    }

    @Test
    fun `传输层失败 判硬失败`() {
        // DNS 解析不了 / 连不上 / 读写中断 —— 站点确实够不着
        assertTrue(isHardFailure(java.net.UnknownHostException("www.example.com")))
        assertTrue(isHardFailure(java.net.ConnectException("Connection refused")))
        assertTrue(isHardFailure(IOException("unexpected end of stream on http://example.com")))
        // OkHttp 内部异常被 OkHttpExceptionInterceptor 包成 IOException 的形态
        assertTrue(
            isHardFailure(
                IOException("java.net.SocketTimeoutException: connect timed out"),
            ),
        )
    }

    @Test
    fun `规则拼坏了地址 判规则级 不是连不上`() {
        // 得奇小说（优+++）: 站点能打开详情看书, 但规则拼出来的地址没有 scheme,
        // OkHttp 在建请求时直接拒了 —— 这是规则的锅, 站点好好的, 标红是冤枉它
        assertFalse(
            isHardFailure(
                IllegalArgumentException(
                    "Expected URL scheme 'http' or 'https' but no scheme was found for /book/1",
                ),
            ),
        )
        // 请求头里有非法字符 (规则取 User-Agent 的表达式出了问题), 同理
        assertFalse(
            isHardFailure(IllegalArgumentException("Unexpected char 0x2011 at 4 in header name: User-Agent")),
        )
        // jsoup 走 java.net.URL 时抛的 —— MalformedURLException 是 IOException 子类,
        // 不单独剔掉会被"传输层失败"的白名单误判成红
        assertFalse(isHardFailure(MalformedURLException("no protocol: /book/1")))
        // 被 OkHttpExceptionInterceptor 包了一层: 顶层是 IOException, 真凶在 cause 上
        val badUrl = IllegalArgumentException(
            "Expected URL scheme 'http' or 'https' but no scheme was found for /book/1",
        )
        assertFalse(isHardFailure(IOException(badUrl.toString(), badUrl)))
    }

    @Test
    fun `规则取不到数据 判规则级`() {
        // doCheckSource 自己抛的: 搜索失效 / 正文失效 / 目录失效
        assertFalse(isHardFailure(NoStackTraceException("搜索失效,正文失效")))
        assertFalse(isHardFailure(NullPointerException("ruleBookList 解析出 null")))
    }
}
