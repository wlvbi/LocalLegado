package io.legado.app.ui.association

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull

/**
 * 旧版**扁平**书源格式 → 当前**嵌套**格式 的导入期归一化。
 *
 * 背景: 老书源是 `ruleSearchList` / `ruleBookName` 这类扁平键 + `bookSourceType` 中文别名
 * (如 `"漫画"`), 当前实体只有 `ruleSearch{...}` 嵌套块 + `bookSourceType: Int`。
 * 解析器 `ignoreUnknownKeys=true`, 所以旧源导入时**不报错但规则全丢** —— 表现为
 * 搜索/发现/正文全是空; 而 `bookSourceType` 是字符串时又会直接
 * `JsonDecodingException`(Int 期望字符串) → 整条被判「不是书源」。
 *
 * 两种失败都发生在 `GSON.fromJsonObject<BookSource>` 这一步, 故在它之前插本归一化,
 * 让 URL / 本地 JSON 两种导入入口共用(二者最终都汇到 `importFromJson`)。
 *
 * 只处理**看起来是旧格式**的源([looksLegacy]), 现代源原样返回, 不做任何改写。
 */
internal object LegacyBookSourceAdapter {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** 旧扁平键 → (目标块, 目标键)。目标块为 null 表示 BookSource 顶层字段。 */
    private val flatRules: List<Triple<String, String?, String>> = listOf(
        // 搜索
        Triple("ruleSearchUrl", null, "searchUrl"),
        Triple("ruleSearchList", "ruleSearch", "bookList"),
        Triple("ruleSearchName", "ruleSearch", "name"),
        Triple("ruleSearchAuthor", "ruleSearch", "author"),
        Triple("ruleSearchKind", "ruleSearch", "kind"),
        Triple("ruleSearchLastChapter", "ruleSearch", "lastChapter"),
        Triple("ruleSearchIntroduce", "ruleSearch", "intro"),
        Triple("ruleSearchCoverUrl", "ruleSearch", "coverUrl"),
        Triple("ruleSearchNoteUrl", "ruleSearch", "bookUrl"),
        Triple("ruleSearchUrlNext", "ruleSearch", "nextPageUrl"),
        // 发现
        Triple("ruleFindUrl", null, "exploreUrl"),
        Triple("ruleFindList", "ruleExplore", "bookList"),
        Triple("ruleFindName", "ruleExplore", "name"),
        Triple("ruleFindAuthor", "ruleExplore", "author"),
        Triple("ruleFindKind", "ruleExplore", "kind"),
        Triple("ruleFindLastChapter", "ruleExplore", "lastChapter"),
        Triple("ruleFindIntroduce", "ruleExplore", "intro"),
        Triple("ruleFindCoverUrl", "ruleExplore", "coverUrl"),
        Triple("ruleFindNoteUrl", "ruleExplore", "bookUrl"),
        // 详情页
        Triple("ruleBookName", "ruleBookInfo", "name"),
        Triple("ruleBookAuthor", "ruleBookInfo", "author"),
        Triple("ruleBookIntroduce", "ruleBookInfo", "intro"),
        Triple("ruleBookKind", "ruleBookInfo", "kind"),
        Triple("ruleBookLastChapter", "ruleBookInfo", "lastChapter"),
        Triple("ruleCoverUrl", "ruleBookInfo", "coverUrl"),
        Triple("ruleBookUrlPattern", null, "bookUrlPattern"),
        Triple("ruleChapterUrl", "ruleBookInfo", "tocUrl"),
        // 目录
        Triple("ruleChapterList", "ruleToc", "chapterList"),
        Triple("ruleChapterName", "ruleToc", "chapterName"),
        Triple("ruleContentUrl", "ruleToc", "chapterUrl"),
        Triple("ruleChapterUrlNext", "ruleToc", "nextTocUrl"),
        // 正文
        Triple("ruleBookContent", "ruleContent", "content"),
        Triple("ruleContentUrlNext", "ruleContent", "nextContentUrl"),
    )

    /** 纯遗留、当前实体无对应字段的键 —— 归一化后一并移除, 免得下游误读。 */
    private val dropKeys = setOf(
        "ruleChapterId", "ruleChapterParentId", "ruleChapterParentName",
        "ruleCoverDecoder", "ruleBookContentDecoder",
        "bookSingleThread", "bookDelayTime", "loginUrlResult",
    )

    /** `bookSourceType` 中文/别名 → BookSourceType.kt 的 Int。 */
    private val typeAlias: Map<String, Int> = buildMap {
        put("0", 0); put("文本", 0); put("txt", 0); put("text", 0)
        put("1", 1); put("音频", 1); put("audio", 1)
        put("2", 2); put("漫画", 2); put("图片", 2); put("image", 2); put("img", 2); put("comic", 2)
        put("3", 3); put("文件", 3); put("file", 3)
        put("4", 4); put("视频", 4); put("video", 4)
        put("5", 5); put("订阅", 5); put("订阅源", 5); put("rss", 5)
    }

    /** 旧模板变量 → 当前引擎实际认的 JsVarName(key/page/tags)。 */
    private fun substituteTemplates(s: String): String {
        if (!s.contains("{{")) return s
        var r = s
        // 完整令牌先替换, 再兜前缀变体 ({{searchKey|xxx}} 这类)。
        // 顺序不能反: 前缀规则会把 {{searchKeyword}} 误伤成 {{keyword}}。
        r = r.replace("{{searchKeyword}}", "{{key}}")
        r = r.replace("{{searchKey}}", "{{key}}")
        r = r.replace("{{searchPage}}", "{{page}}")
        r = r.replace("{{keyword}}", "{{key}}")
        r = r.replace("{{searchKey", "{{key")
        r = r.replace("{{searchPage", "{{page")
        return r
    }

    private fun looksLegacy(obj: JsonObject): Boolean {
        if (obj.containsKey("ruleSearchList") || obj.containsKey("ruleSearchUrl") ||
            obj.containsKey("ruleBookContent") || obj.containsKey("ruleChapterList") ||
            obj.containsKey("ruleFindUrl") || obj.containsKey("ruleBookName")
        ) return true
        val t = obj["bookSourceType"]
        // 中文别名 / 非数字字符串 → 必须转, 否则解码直接抛
        return t is JsonPrimitive && t.isString && t.content.trim().toIntOrNull() == null
    }

    /** 规则块在源里可能是 JSON 字符串(老导出习惯), 统一摊成对象便于补键。 */
    private fun asObject(el: JsonElement?): JsonObject? = when (el) {
        is JsonObject -> el
        is JsonPrimitive -> if (el.isString) {
            runCatching { json.parseToJsonElement(el.content) as? JsonObject }.getOrNull()
        } else null
        else -> null
    }

    /**
     * 取任意**原始值**的文本。
     * 不能只认 isString: 旧源的 `enable` 是 JSON 布尔、`serialNumber` 是数字,
     * 按 isString 过滤会取到 null → enabled/customOrder 没写进去 → 解码回落默认值
     * (enable:false 的源会被当成启用)。
     */
    private fun textOf(el: JsonElement?): String? =
        (el as? JsonPrimitive)?.contentOrNull

    private fun isBlankText(el: JsonElement?): Boolean {
        val p = el as? JsonPrimitive ?: return el == null
        return !p.isString || p.content.isBlank()
    }

    fun normalize(obj: JsonObject): JsonObject {
        if (!looksLegacy(obj)) return obj
        val m = LinkedHashMap<String, JsonElement>(obj)

        // 1) 类型: 中文别名 / 数字字符串 → Int
        (m["bookSourceType"] as? JsonPrimitive)?.let { p ->
            if (p.isString) {
                val raw = p.content.trim()
                val n = raw.toIntOrNull() ?: typeAlias[raw] ?: typeAlias[raw.lowercase()]
                if (n != null) m["bookSourceType"] = JsonPrimitive(n)
            }
        }

        // 2) enable → enabled (旧键名不同, 默认值恰为 true 掩盖了 false 场景)
        if (!m.containsKey("enabled")) {
            textOf(m["enable"])?.toBooleanStrictOrNull()?.let { m["enabled"] = JsonPrimitive(it) }
        }
        // serialNumber → customOrder (旧版手动排序号)
        if (!m.containsKey("customOrder")) {
            textOf(m["serialNumber"])?.toIntOrNull()?.let { m["customOrder"] = JsonPrimitive(it) }
        }

        // 3) httpUserAgent → header (当前实体已无该字段, 不映射就等于丢掉站点要求的 UA)
        if (!m.containsKey("header")) {
            textOf(m["httpUserAgent"])?.takeIf { it.isNotBlank() }?.let { ua ->
                m["header"] = buildJsonObject { put("User-Agent", JsonPrimitive(ua)) }
            }
        }

        // 4) 扁平规则 → 嵌套块 (块已存在只补空缺, 不覆盖新格式已有的值)
        for ((legacy, block, key) in flatRules) {
            val legacyEl = m[legacy] ?: continue
            if (legacyEl !is JsonPrimitive) continue
            val value = legacyEl.content
            if (block == null) {
                if (isBlankText(m[key])) m[key] = JsonPrimitive(value)
            } else {
                if (value.isBlank()) continue
                val bm = LinkedHashMap<String, JsonElement>(asObject(m[block]) ?: emptyMap())
                if (isBlankText(bm[key])) bm[key] = JsonPrimitive(value)
                m[block] = JsonObject(bm)
            }
        }

        // 5) 移除纯遗留键。规则块**不**做无条件的 字符串→对象 摊平:
        //    输入里以 JSON 字符串形态给出的 ruleSearch 等, 只有在我们真的补过键时
        //    (第 4 步) 才被改成对象, 其余原样保留, 交给解析器按它原本就支持的形态走。
        (flatRules.map { it.first } + dropKeys).forEach { m.remove(it) }
        m.remove("enable")
        m.remove("serialNumber")
        m.remove("httpUserAgent")

        // 6) 模板变量: 当前引擎只认 key/page/tags, {{searchKey}}/{{searchPage}} 不替换会拼出 404
        val substituted = LinkedHashMap<String, JsonElement>(m.size)
        m.forEach { (k, v) -> substituted[k] = substitute(v) }

        // 7) 发现兜底: 有发现地址却没有发现列表规则 → 发现页点进去是白页。
        //    实测同站的发现页与搜索结果页是同一套列表结构, 直接拿搜索规则兜底。
        val exploreUrl = textOf(substituted["exploreUrl"])
        if (!exploreUrl.isNullOrBlank()) {
            val explore = asObject(substituted["ruleExplore"])
            if (isBlankText(explore?.get("bookList"))) {
                val search = asObject(substituted["ruleSearch"])
                val searchList = search?.get("bookList")
                if (searchList is JsonPrimitive && searchList.content.isNotBlank()) {
                    substituted["ruleExplore"] = JsonObject(LinkedHashMap(search))
                }
            }
        }

        return JsonObject(substituted)
    }

    private fun substitute(el: JsonElement): JsonElement = when (el) {
        is JsonPrimitive -> if (el.isString) {
            JsonPrimitive(substituteTemplates(el.content))
        } else el

        is JsonObject -> JsonObject(el.mapValues { (_, v) -> substitute(v) })
        is JsonArray -> JsonArray(el.map { substitute(it) })
        else -> el
    }
}
