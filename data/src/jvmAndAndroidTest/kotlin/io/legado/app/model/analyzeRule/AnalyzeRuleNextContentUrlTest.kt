package io.legado.app.model.analyzeRule

import io.legado.app.help.image.ImageOps
import io.legado.app.help.image.ImageRef
import io.legado.app.model.script.JsBindingInjector
import io.legado.app.model.script.JsEngineType
import io.legado.app.model.script.JsEngines
import io.legado.app.model.script.quickjs.QuickJsJsEngine
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * 正文「下一页」规则的求值金样。
 *
 * 背景 (笔趣阁 biquge555 书源 8351): `ruleContent.nextContentUrl` 写成
 * `@css:a#next_url@href##$##<js>...out=[n];...out;</js>`。
 * `BookContent.analyzeContent` 走的是 [AnalyzeRuleCore.getStringList] (`isUrl = true`):
 * CSS 段先产出 `["/book/..."]` 这样的 **Kotlin List**, 再整个塞给 `<js>` 段当 `result`。
 * 原版 legado 跑 Rhino, List 会变成 JS 数组 (`Array.prototype.toString` 是 `a,b`);
 * 本引擎的 QuickJS 桥把 List 字符串化成 `[a, b]` —— 脚本里 `n = 域名 + result` 就拼出
 * `https://www.biquge555.net[/book/...]`, 拿去请求直接
 * `Invalid URL host: "www.biquge555.net["`, 界面表现为「获取正文失败」。
 */
class AnalyzeRuleNextContentUrlTest {

    /** 本用例只跑链接拼接, 不碰图片; 宿主没起, 给个占位实现让 JS 绑定能建起来。 */
    @Before
    fun registerHostProviders() {
        JsBindingInjector.registerImageOps(object : ImageOps {
            private fun nope(): Nothing = throw UnsupportedOperationException("test")
            override fun decode(bytes: ByteArray): ImageRef = nope()
            override fun decode(base64: String): ImageRef = nope()
            override fun encode(img: ImageRef, format: String, quality: Int): ByteArray = nope()
            override fun split(img: ImageRef, rows: Int, cols: Int): List<ImageRef> = nope()
            override fun stitch(imgs: List<ImageRef>, direction: String): ImageRef = nope()
            override fun crop(img: ImageRef, x: Int, y: Int, w: Int, h: Int): ImageRef = nope()
            override fun rotate(img: ImageRef, deg: Int): ImageRef = nope()
            override fun flip(img: ImageRef, direction: String): ImageRef = nope()
            override fun size(img: ImageRef): Map<String, Int> = nope()
        })
        // 桌面端在 registerDesktopJsEngines 里注册, 测试宿主没跑那一步
        JsEngines.registerProvider { type ->
            when (type) {
                JsEngineType.QUICKJS -> QuickJsJsEngine
            }
        }
    }

    /** 书源 8351 的 ruleContent.nextContentUrl 原文 */
    private val nextRule =
        "@css:a#next_url@href##\$##<js>var out=[];if(result){" +
            "var cur=String(baseUrl||\"\");" +
            "var n=result.indexOf(\"http\")===0?result:\"https://www.biquge555.net\"+result;" +
            "var c=cur.match(/\\/(\\d+)(?:_(\\d+))?\\.html/);" +
            "var d=n.match(/\\/(\\d+)(?:_(\\d+))?\\.html/);" +
            "if(c&&d&&c[1]===d[1]){out=[n];}}" +
            "out;</js>"

    private fun analyze(href: String): AnalyzeRuleCore {
        val ar = AnalyzeRuleCore()
        ar.setContent(
            """<div class="bottem1"><a id="next_url" href="$href">下一页</a></div>""",
            "https://www.biquge555.net/book/69277/46381842.html"
        )
        ar.setRedirectUrl("https://www.biquge555.net/book/69277/46381842.html")
        return ar
    }

    @Test
    fun `下一页链接是合法的绝对地址`() {
        val got = analyze("/book/69277/46381842_2.html")
            .getStringList(nextRule, null, true)
        assertEquals(listOf("https://www.biquge555.net/book/69277/46381842_2.html"), got)
    }

    @Test
    fun `跨书的下一页链接被丢掉 列表为空`() {
        val got = analyze("/book/99999/1_2.html")
            .getStringList(nextRule, null, true)
        assertEquals(emptyList<String>(), got)
    }
}
