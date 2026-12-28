package io.legado.app.ui.book.read.page.provider

import com.fleeksoft.ksoup.Ksoup
import com.fleeksoft.ksoup.nodes.Element
import com.fleeksoft.ksoup.nodes.Node
import com.fleeksoft.ksoup.nodes.TextNode
import io.legado.app.help.book.BookContent
import io.legado.app.ui.book.read.page.entities.column.InlineStyle
import io.legado.app.utils.INLINE_START
import io.legado.app.utils.InlineStyleTokens
import io.legado.app.utils.MixedContentCodec
import io.legado.app.utils.forEachInlineSpan

/**
 * 章节正文轻量解析器的共享实现。
 *
 * 逐项消费 [BookContent.textList]：先 canonicalize，再经 Ksoup 按 HTML5 规则解析；
 * 把 `<img>` 替换为 [srcReplaceChar]，保留 src/style/onclick/width/height/alt，
 * 把 `<br>` 转换为换行，文本实体只解码一次。
 */
object ChapterContentParserShared {

    const val srcReplaceChar = "▩"

    fun parse(bookContent: BookContent): List<ParsedParagraph> {
        return bookContent.textList.map { content ->
            if (content.isEmpty()) return@map ParsedParagraph("", emptyList())
            val canonical = MixedContentCodec.canonicalize(content)
            val images = mutableListOf<ImgData>()
            val rubies = ArrayList<RubySpan>()
            val styles = ArrayList<StyleSpan>()
            val aligns = ArrayList<AlignSpan>()
            val textBuilder = StringBuilder(canonical.length)
            val stack = ArrayDeque<Node>()
            stack.addLast(Ksoup.parseBodyFragment(canonical).body())
            while (stack.isNotEmpty()) {
                when (val node = stack.removeLast()) {
                    is TextNode -> appendDecodedText(
                        node.getWholeText(), textBuilder, rubies, styles, aligns
                    )

                    is Element -> {
                        when (node.tagName()) {
                            "img" -> if (node.hasAttr("src")) {
                                images.add(node.toImgData())
                                textBuilder.append(srcReplaceChar)
                            }

                            "br" -> textBuilder.append('\n')

                            else -> {
                                val children = node.childNodes()
                                for (i in children.indices.reversed()) {
                                    stack.addLast(children[i])
                                }
                            }
                        }
                    }

                    else -> Unit
                }
            }

            ParsedParagraph(textBuilder.toString(), images, rubies, styles, aligns)
        }
    }

    /**
     * 裸图片 URL 兜底。
     *
     * 书源的正文规则常直接 `return 图片URL数组`, 而 [io.legado.app.model.analyzeRule.AnalyzeRuleCore.getString]
     * 对数组走 `List.toString()` → 正文变成 `[https://a.jpg, https://b.jpg]`,
     * 一个 `<img>` 都没有, 上面 `select("img")` 全空 → 漫画阅读器报「正文没有图片」。
     *
     * 只在**正文完全不含标签**时启用: 有标签就说明走的是 HTML 契约,
     * ` <img data-src="...">` 这类"刻意只认 src"的既有行为不能被兜回来(有用例钉住)。
     * 且只认带图片扩展名的链接, 免得纯文本里一个普通 http 链接被当成插图。
     */
    private val bareImageUrl = Regex(
        """https?://[^\s"'<>,\])]+\.(?:jpe?g|png|gif|webp|bmp|avif)(?:\?[^\s"'<>,\])]*)?""",
        RegexOption.IGNORE_CASE,
    )

    fun extractImages(content: String): List<ImgData> {
        val canonical = MixedContentCodec.canonicalize(content)
        val fromTags = Ksoup.parseBodyFragment(canonical).body().select("img")
            .filter { it.hasAttr("src") }
            .map { it.toImgData() }
        if (fromTags.isNotEmpty()) return fromTags
        if (canonical.indexOf('<') != -1) return emptyList()
        return bareImageUrl.findAll(canonical)
            .map { ImgData(src = it.value, style = "", onclick = "") }
            .toList()
    }

    private fun Element.toImgData() = ImgData(
        src = attr("src"),
        style = attr("style"),
        onclick = attr("onclick"),
        width = attr("width"),
        height = attr("height"),
        alt = attr("alt"),
    )

    private fun appendDecodedText(
        text: String,
        textBuilder: StringBuilder,
        rubies: MutableList<RubySpan>,
        styles: MutableList<StyleSpan>,
        aligns: MutableList<AlignSpan>,
    ) {
        if (text.indexOf(INLINE_START) == -1) {
            textBuilder.append(text)
            return
        }
        var spanStart = 0
        forEachInlineSpan(
            text = text,
            onText = { start, end -> textBuilder.append(text, start, end) },
            onRuby = { baseStart, baseEnd, rubyStart, rubyEnd ->
                val start = textBuilder.length
                textBuilder.append(text, baseStart, baseEnd)
                rubies.add(
                    RubySpan(start, textBuilder.length, text.substring(rubyStart, rubyEnd)),
                )
            },
            onStyleStart = { _, _ -> spanStart = textBuilder.length },
            onStyleEnd = { attrStart, attrEnd ->
                val spanEnd = textBuilder.length
                val attrs = text.substring(attrStart, attrEnd)
                if (spanEnd > spanStart) {
                    parseStyleAttrs(attrs)?.let { style ->
                        val last = styles.lastOrNull()
                        if (last != null && last.end == spanStart && last.style == style) {
                            styles[styles.lastIndex] = StyleSpan(last.start, spanEnd, style)
                        } else {
                            styles.add(StyleSpan(spanStart, spanEnd, style))
                        }
                    }
                } else {
                    parseAlign(attrs)?.let { aligns.add(AlignSpan(spanStart, it)) }
                }
            },
        )
    }

    private fun parseStyleAttrs(attrs: String): InlineStyle? {
        var bold = false
        var italic = false
        var underline = false
        var strike = false
        var script = 0
        var scale = 1f
        var color: Int? = null
        for (raw in attrs.split(';')) {
            when (val token = raw.trim()) {
                InlineStyleTokens.BOLD -> bold = true
                InlineStyleTokens.ITALIC -> italic = true
                InlineStyleTokens.UNDERLINE -> underline = true
                InlineStyleTokens.STRIKE -> strike = true
                InlineStyleTokens.SUP -> script = 1
                InlineStyleTokens.SUB -> script = 2
                InlineStyleTokens.BIG -> scale = InlineStyleTokens.SCALE_BIG
                InlineStyleTokens.SMALL -> scale = InlineStyleTokens.SCALE_SMALL
                else -> when {
                    token.startsWith(InlineStyleTokens.SCALE_PREFIX) -> {
                        token.substring(InlineStyleTokens.SCALE_PREFIX.length).toFloatOrNull()
                            ?.let { scale = InlineStyleTokens.quantizeScale(it) }
                    }
                    token.startsWith(InlineStyleTokens.COLOR_PREFIX) -> {
                        color = token.substring(InlineStyleTokens.COLOR_PREFIX.length).toIntOrNull(16)
                    }
                }
            }
        }
        val style = InlineStyle(bold, italic, underline, strike, script, scale, color)
        return if (style == InlineStyle()) null else style
    }

    private fun parseAlign(attrs: String): Int? {
        for (raw in attrs.split(';')) {
            when (raw.trim()) {
                InlineStyleTokens.ALIGN_CENTER -> return 1
                InlineStyleTokens.ALIGN_RIGHT -> return 2
                InlineStyleTokens.ALIGN_LEFT -> return 3
            }
        }
        return null
    }
}
