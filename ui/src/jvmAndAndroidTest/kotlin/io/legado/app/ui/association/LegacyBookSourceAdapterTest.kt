package io.legado.app.ui.association

import io.legado.app.data.entities.BookSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 旧版扁平书源导入归一化。
 *
 * 覆盖线上真实源 `https://www.yck2027.vip/yiciyuan/tuyuan/json/id/1022.json` 的形态:
 * `bookSourceType:"漫画"`(中文) + `ruleSearchList`/`ruleBookName` 等扁平键 + `{{searchKey}}` 模板。
 * 不转换的后果是两种: 类型为字符串时整条被判「不是书源」; 类型能过时规则被
 * ignoreUnknownKeys 静默吞掉 → 搜索/发现/正文全空。
 */
class LegacyBookSourceAdapterTest {

    private val legacyJson = """
        {
          "bookSourceName": "测试旧源",
          "bookSourceUrl": "https://example.com",
          "bookSourceType": "漫画",
          "enable": false,
          "serialNumber": 7,
          "httpUserAgent": "Mozilla/5.0 TestUA",
          "ruleSearchUrl": "https://example.com/s?key={{searchKey}}&page={{searchPage}}",
          "ruleSearchList": "@js:searchList",
          "ruleSearchName": "$.name",
          "ruleSearchNoteUrl": "$.url",
          "ruleFindUrl": "全部::https://example.com/all-{{searchPage}}.html",
          "ruleBookName": "h1",
          "ruleChapterList": "@js:tocList",
          "ruleChapterName": "$.name",
          "ruleContentUrl": "$.url",
          "ruleBookContent": "@js:content",
          "bookSingleThread": "否",
          "loginUrlResult": ""
        }
    """.trimIndent()

    private fun normalize(text: String): JsonObject =
        LegacyBookSourceAdapter.normalize(
            Json.parseToJsonElement(text) as JsonObject
        )

    @Test
    fun `中文类型别名转 Int`() {
        val out = normalize(legacyJson)
        val t = out["bookSourceType"]
        assertTrue(t is kotlinx.serialization.json.JsonPrimitive, "bookSourceType 应为原始值")
        t as kotlinx.serialization.json.JsonPrimitive
        assertTrue(t.isString.not(), "bookSourceType 应转成数字而不是保留字符串")
        assertEquals(2, t.content.toInt())
    }

    @Test
    fun `扁平规则迁入嵌套块`() {
        val out = normalize(legacyJson)
        val search = out["ruleSearch"] as JsonObject
        assertEquals("@js:searchList", (search["bookList"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals("$.name", (search["name"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals("$.url", (search["bookUrl"] as kotlinx.serialization.json.JsonPrimitive).content)

        val info = out["ruleBookInfo"] as JsonObject
        assertEquals("h1", (info["name"] as kotlinx.serialization.json.JsonPrimitive).content)

        val toc = out["ruleToc"] as JsonObject
        assertEquals("@js:tocList", (toc["chapterList"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals("$.name", (toc["chapterName"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals("$.url", (toc["chapterUrl"] as kotlinx.serialization.json.JsonPrimitive).content)

        val content = out["ruleContent"] as JsonObject
        assertEquals("@js:content", (content["content"] as kotlinx.serialization.json.JsonPrimitive).content)

        assertEquals(
            "https://example.com/s?key={{key}}&page={{page}}",
            (out["searchUrl"] as kotlinx.serialization.json.JsonPrimitive).content,
        )
        // 扁平键必须清掉, 免得下游再读一遍旧字段
        assertFalse(out.containsKey("ruleSearchList"))
        assertFalse(out.containsKey("ruleBookName"))
        assertFalse(out.containsKey("bookSingleThread"))
    }

    @Test
    fun `模板变量换成引擎认的 key page`() {
        val out = normalize(legacyJson)
        val exploreUrl = (out["exploreUrl"] as kotlinx.serialization.json.JsonPrimitive).content
        assertEquals("全部::https://example.com/all-{{page}}.html", exploreUrl)
        val searchUrl = (out["searchUrl"] as kotlinx.serialization.json.JsonPrimitive).content
        assertFalse(searchUrl.contains("{{searchKey}}"))
        assertFalse(searchUrl.contains("{{searchPage}}"))
    }

    @Test
    fun `有发现地址却无发现列表规则时拿搜索规则兜底`() {
        val out = normalize(legacyJson)
        val explore = out["ruleExplore"] as JsonObject
        val bookList = explore["bookList"] as kotlinx.serialization.json.JsonPrimitive
        assertEquals("@js:searchList", bookList.content)
        assertEquals("$.name", (explore["name"] as kotlinx.serialization.json.JsonPrimitive).content)
    }

    @Test
    fun `旧键名 enable 与 serialNumber 以及 httpUserAgent 都接上`() {
        val out = normalize(legacyJson)
        assertEquals("false", (out["enabled"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals("7", (out["customOrder"] as kotlinx.serialization.json.JsonPrimitive).content)
        val header = out["header"] as JsonObject
        assertEquals("Mozilla/5.0 TestUA", (header["User-Agent"] as kotlinx.serialization.json.JsonPrimitive).content)
    }

    /** 归一化后必须能被 BookSource 真正解码 —— 这才是导入失败与否的判定点。 */
    @Test
    fun `归一化结果可解码为 BookSource`() {
        val normalized = normalize(legacyJson).toString()
        val source = Json.decodeFromString(BookSource.serializer(), normalized)
        assertEquals("https://example.com", source.bookSourceUrl)
        assertEquals(2, source.bookSourceType)
        assertEquals(false, source.enabled)
        assertEquals(7, source.customOrder)
        assertNotNull(source.searchUrl)
        assertTrue(source.searchUrl!!.contains("{{key}}"))
        assertNotNull(source.exploreUrl)
        assertNotNull(source.ruleSearch)
        assertNotNull(source.ruleExplore)
        assertNotNull(source.ruleBookInfo)
        assertNotNull(source.ruleToc)
        assertNotNull(source.ruleContent)
        assertNotNull(source.header)
    }

    /** 现代格式原样放行, 不做任何改写。 */
    @Test
    fun `现代书源原样返回`() {
        val modern = """
            {"bookSourceName":"新源","bookSourceUrl":"https://new.example.com","bookSourceType":2,
             "searchUrl":"https://new.example.com/s?key={{key}}",
             "ruleSearch":{"bookList":"li","name":"a@text"}}
        """.trimIndent()
        val before = Json.parseToJsonElement(modern) as JsonObject
        val after = LegacyBookSourceAdapter.normalize(before)
        assertEquals(before, after)
    }
}
