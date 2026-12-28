package io.legado.app.model.analyzeRule

import io.legado.app.exception.NoStackTraceException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * `@web:` 正文模式 (Mode.Web) 解析金样。
 *
 * 背景: 书源的 `@web:html@@<js>` 原本引擎认不出来 (Mode 只有 XPath/Json/Default/Js/Regex),
 * 整段掉进 CSS 分支 —— [io.legado.app.model.analyzeRule.AnalyzeByJSoup] 里
 * `RuleAnalyzer.trim()` 先把开头的 `@` 修掉, 再按 `@` 切出 `web:html` 丢给
 * `element.select()`, 报 `Could not parse query 'web:html': unexpected token at ""`。
 * 界面上就是"获取正文失败 + 一句看不懂的 CSS 解析错误"。
 */
class AnalyzeRuleWebModeTest {

    private fun firstRule(ruleStr: String): AnalyzeRuleCore.SourceRule =
        AnalyzeRuleCore().splitSourceRule(ruleStr).first()

    @Test
    fun `web 前缀识别为 Mode Web 并拆出类型段与脚本`() {
        val r = firstRule("@web:html@@(function(){return 1})()")
        assertEquals(AnalyzeRuleCore.Mode.Web, r.mode)
        assertEquals("html", r.webType)
        assertEquals("(function(){return 1})()", r.rule)
    }

    @Test
    fun `没有 @@ 时只留类型段 脚本为空`() {
        val r = firstRule("@web:text")
        assertEquals(AnalyzeRuleCore.Mode.Web, r.mode)
        assertEquals("text", r.webType)
        assertEquals("", r.rule)
    }

    @Test
    fun `web 段与后面的 js 段各自成段`() {
        // 真实书源的两段式: @web 取回图片 HTML, @js 再从里面抠出图片链接
        val rules = AnalyzeRuleCore().splitSourceRule(
            "@web:html@@(function(){return 1})()@js:(function(){return result})()"
        )
        assertEquals(2, rules.size)
        assertEquals(AnalyzeRuleCore.Mode.Web, rules[0].mode)
        assertEquals("html", rules[0].webType)
        assertEquals(AnalyzeRuleCore.Mode.Js, rules[1].mode)
    }

    @Test
    fun `脚本里的 $1 字样不会把 web 段降级成正则模式`() {
        // splitRegex 见到 $\d{1,2} 会把 mode 改成 Regex —— Web 段必须像 Js 段一样免疫,
        // 否则规则再也走不到 WebView 分支, 又退回 CSS 解析报错
        val r = firstRule("@web:html@@(function(){return \"\$1\"})()")
        assertEquals(AnalyzeRuleCore.Mode.Web, r.mode)
    }

    @Test
    fun `没有 baseUrl 时给人话错误 而不是 CSS 解析错误`() {
        val analyzeRule = AnalyzeRuleCore()
        analyzeRule.setContent("<html><body>hi</body></html>", null)
        try {
            analyzeRule.getString("@web:html@@(function(){return 1})()")
            fail("应当抛出 @web: 相关错误")
        } catch (e: NoStackTraceException) {
            assertTrue("实际消息: ${e.message}", e.message.orEmpty().startsWith("@web:"))
        }
    }

    @Test
    fun `普通 CSS 规则不受影响`() {
        val analyzeRule = AnalyzeRuleCore()
        analyzeRule.setContent("<div><span>正文</span></div>", null)
        assertEquals("正文", analyzeRule.getString("div > span@text"))
    }
}
