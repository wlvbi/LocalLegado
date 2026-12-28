package io.legado.app.model.webBook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 正文取空时的 WebView 兜底 (见 [BookContent.renderBodyForRule]) 里两段纯逻辑的金样。
 *
 * 兜底能不能触发、会等多久, 全由这两段决定:
 * - [BookContent.cssSelectorOf] 决定"拿什么当页面就绪的判据", 取不出就不兜底;
 * - [BookContent.waitScriptFor] 决定轮询脚本, 必须在有限次后主动放弃,
 *   否则 VIP 章 / 真没正文时会吃满引擎 30 次 × 1s 的重试上限。
 */
class BookContentRenderFallbackTest {

    // ---- cssSelectorOf ----

    @Test
    fun `书海阁正文规则取出的就是规则自己写的选择器`() {
        assertEquals(
            "#readcontent .readChapterPrimaryBlock .readChapterAppendBody",
            BookContent.cssSelectorOf(
                "#readcontent .readChapterPrimaryBlock .readChapterAppendBody@html"
            ),
        )
    }

    @Test
    fun `先切掉替换段再切属性后缀`() {
        assertEquals("div.content", BookContent.cssSelectorOf("div.content@text##\\s+## "))
        assertEquals("a#next_url", BookContent.cssSelectorOf("a#next_url@href"))
    }

    @Test
    fun `没有属性后缀时整段就是选择器`() {
        assertEquals("#content", BookContent.cssSelectorOf("#content"))
    }

    @Test
    fun `取不出可靠选择器时返回 null 也就是不兜底`() {
        // 只有后缀没有选择器
        assertNull(BookContent.cssSelectorOf("@html"))
        // @ 后面不是单纯后缀 (说明 @ 属于选择器本身或规则写法未知), 宁可不猜
        assertNull(BookContent.cssSelectorOf("div@a@b"))
        // 空规则
        assertNull(BookContent.cssSelectorOf(""))
        assertNull(BookContent.cssSelectorOf("   "))
    }

    // ---- waitScriptFor ----

    @Test
    fun `脚本按选择器轮询 命中就返回整页`() {
        val js = BookContent.waitScriptFor("#showReading .readChapterAppendBody")
        assertTrue("应当查询选择器", js.contains("document.querySelector(\"#showReading .readChapterAppendBody\")"))
        assertTrue("应当返回整页 outerHTML", js.contains("document.documentElement.outerHTML"))
    }

    @Test
    fun `脚本必须自己封顶 否则会吃满引擎三十次重试`() {
        val js = BookContent.waitScriptFor("#x")
        assertTrue("应当有自增计数器", js.contains("__legadoRenderWait"))
        assertTrue("应当在有限次后主动返回", js.contains("__legadoRenderWait > 5"))
    }

    @Test
    fun `选择器里的引号和反斜杠会被转义`() {
        val js = BookContent.waitScriptFor("div[data-x=\"a\\b\"]")
        assertTrue(js.contains("div[data-x=\\\"a\\\\b\\\"]"))
        assertFalse("不能把原始引号漏进字符串字面量", js.contains("querySelector(\"div[data-x=\""))
    }
}
