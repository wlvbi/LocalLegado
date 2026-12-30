package io.legado.app.ui.association

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * 导入批次标签推导 (书源管理「按导入批次分组显示」的分组键)。
 *
 * 分组要回答的是"这批源是哪一次导入进来的", 所以标签必须满足:
 * 同一份 JSON/同一条 URL 反复导入得到同一个标签 (组不散), 不同来源得到不同标签 (组不混)。
 */
class ImportBatchLabelTest {

    @Test
    fun urlWithFileNameUsesLastPathSegment() {
        assertEquals(
            "0827.json",
            deriveImportBatchLabel("https://raw.githubusercontent.com/gaotianliuyun/gao/master/0827.json"),
        )
    }

    @Test
    fun fileNameWinsOverQueryStringAndFragment() {
        assertEquals(
            "list.json",
            deriveImportBatchLabel("https://example.com/dir/list.json?ac=detail#top"),
        )
    }

    @Test
    fun bareHostFallsBackToAuthority() {
        assertEquals("zuidazy.co", deriveImportBatchLabel("https://zuidazy.co"))
        assertEquals("zuidazy.co", deriveImportBatchLabel("https://zuidazy.co/"))
    }

    @Test
    fun extensionlessPathKeepsHostSoDifferentSitesDoNotCollide() {
        // 两个不同站都可能有 /tv 这种短路径, 丢掉域名就会被并成同一组
        assertEquals("www.饭太硬.com/tv", deriveImportBatchLabel("http://www.饭太硬.com/tv"))
        assertNotEquals(
            deriveImportBatchLabel("http://a.com/tv"),
            deriveImportBatchLabel("http://b.com/tv"),
        )
    }

    @Test
    fun nestedExtensionlessPathUsesLastSegment() {
        // 路径有多段且末段无扩展名时只取末段 (与上面的单段情形区分开)
        assertEquals("list", deriveImportBatchLabel("https://example.com/cat/list"))
    }

    @Test
    fun plainJsonFallsBackToMinuteTimestamp() {
        val label = deriveImportBatchLabel("""{"bookSourceName":"x"}""")
        assertTrue(
            label.matches(Regex("""\d{2}-\d{2} \d{2}:\d{2}""")),
            "纯 JSON 载荷没有名字, 应退回时间戳标签, 实际: $label",
        )
    }

    @Test
    fun nonUrlTextIsNeverTreatedAsAUrl() {
        // 含 http 字样但不以 http 开头的 JSON 不能被当成地址去切路径
        val label = deriveImportBatchLabel("""{"ruleSearchUrl":"http://a.com/x"}""")
        assertTrue(label.matches(Regex("""\d{2}-\d{2} \d{2}:\d{2}""")), "实际: $label")
    }
}
