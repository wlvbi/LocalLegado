package io.legado.app.data.entities

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [BookSourcePart.isCheckFailed] 金样: 发现页行首红/绿点的判据。
 *
 * 这个判据必须和书源管理里 `group:失效` 的筛选**完全同口径** (精确匹配 "失效" 这个分组
 * token), 否则"点重新检测变红"和"筛失效组"两处会给出不一样的集合。
 */
class BookSourcePartCheckTest {

    private fun part(group: String?) = BookSourcePart(bookSourceGroup = group)

    @Test
    fun `校验打上失效分组的源判红`() {
        assertTrue(part("失效").isCheckFailed())
        // checkSource 先按原因分组 (网站失效/js失效/校验超时), 之后无条件再补一个"失效"
        assertTrue(part("网站失效,失效").isCheckFailed())
        assertTrue(part("都市,失效,我的").isCheckFailed())
        assertTrue(part("失效,网站失效").isCheckFailed())
    }

    @Test
    fun `没跑过校验或校验通过的源判绿`() {
        assertFalse(part(null).isCheckFailed())
        assertFalse(part("").isCheckFailed())
        assertFalse(part("我的").isCheckFailed())
        assertFalse(part("自用书源,都市").isCheckFailed())
    }

    @Test
    fun `只按整段分组精确匹配 不做子串猜测`() {
        // 名字里带"失效"两个字的自定义分组不能被误判成红点
        assertFalse(part("书源失效了").isCheckFailed())
        assertFalse(part("防止失效").isCheckFailed())
        // 只有更细的原因组、没有独立"失效" token (旧版存量数据) 时与 group:失效 筛选一致 —— 判绿,
        // 重新校验一轮后会被 checkSource 归入"失效"组变红
        assertFalse(part("网站失效").isCheckFailed())
    }
}
