package io.legado.app.data.entities

import androidx.room3.DatabaseView
import io.legado.app.constant.AppPattern
import io.legado.app.utils.splitNotBlank
import kotlinx.serialization.Serializable

@Serializable
@DatabaseView(
    """select bookSourceUrl, bookSourceName, bookSourceGroup, customOrder, enabled, enabledExplore,
    (ifnull(trim(loginUrl), '') <> '' or ifnull(trim(loginUi), '') <> '') hasLoginUrl, lastUpdateTime, respondTime, weight,
    (ifnull(trim(exploreUrl), '') <> '') hasExploreUrl, bookSourceIcon, ifnull(importBatch, '') importBatch
    from book_sources""",
    viewName = "book_sources_part"
)
data class BookSourcePart(
    // 地址，包括 http/https
    var bookSourceUrl: String = "",
    // 名称
    var bookSourceName: String = "",
    // 分组
    var bookSourceGroup: String? = null,
    // 手动排序编号
    var customOrder: Int = 0,
    // 是否启用
    var enabled: Boolean = true,
    // 启用发现
    var enabledExplore: Boolean = true,
    // 是否有登录地址
    var hasLoginUrl: Boolean = false,
    // 最后更新时间，用于排序
    var lastUpdateTime: Long = 0,
    // 响应时间，用于排序
    var respondTime: Long = 180000L,
    // 智能排序的权重
    var weight: Int = 0,
    // 是否有发现url
    var hasExploreUrl: Boolean = false,
    // 行首图标地址 (网络地址或本地文件路径), 空 = 首字占位
    var bookSourceIcon: String? = null,
    // 导入批次标签 (空 = 该功能上线前导入的旧源), 见 BookSource.importBatch
    var importBatch: String = ""
) {

    // 不覆写 equals/hashCode: 理由同 BookSource —— 只比 url 会让列表状态整表判等,
    // 启用开关/改分组/校验回填都发射不出去; 按身份比较请显式写 bookSourceUrl

    /**
     * 归属的**第一个**分组 (分组字段是逗号分隔的多值)。
     *
     * 列表按分组分节时一条源只能出现一次 —— LazyGrid 的 itemKey 要求唯一, 重复行会撞键;
     * 取第一个与 [getDisPlayNameGroup] 的展示顺序一致。
     *
     * @return 空串 = 未分组
     */
    fun firstGroupName(): String =
        bookSourceGroup?.splitNotBlank(AppPattern.splitGroupRegex)?.firstOrNull().orEmpty()

    fun getDisPlayNameGroup(): String {
        return if (bookSourceGroup.isNullOrBlank()) {
            bookSourceName
        } else {
            // String.format 改字符串模板，避免 commonMain 引入 java.lang.String.format 平台依赖
            "$bookSourceName ($bookSourceGroup)"
        }
    }

    fun addGroup(groups: String) {
        bookSourceGroup?.splitNotBlank(AppPattern.splitGroupRegex)?.toHashSet()?.let {
            it.addAll(groups.splitNotBlank(AppPattern.splitGroupRegex))
            bookSourceGroup = it.joinToString(",")
        }
        if (bookSourceGroup.isNullOrBlank()) bookSourceGroup = groups
    }

    fun removeGroup(groups: String) {
        bookSourceGroup?.splitNotBlank(AppPattern.splitGroupRegex)?.toHashSet()?.let {
            it.removeAll(groups.splitNotBlank(AppPattern.splitGroupRegex).toSet())
            bookSourceGroup = it.joinToString(",")
        }
    }

    /**
     * 上一次「校验书源」是否判定这条源失效。
     *
     * `CheckSourceShared.checkSource` 失败时无条件 `addGroup("失效")`,
     * `CheckSourceRunner` 末尾 `bookSourceDao.update(source)` 把分组写回库;
     * 成功路径则在 `doCheckSource` 开头 `removeInvalidGroups()` 清掉旧标记 ——
     * 所以 "失效" 这个分组 token 就是**持久化的检测结果**, 重启不丢。
     * 校验项里还会带 "网站失效"/"js失效"/"校验超时" 等更细的原因组, 但它们都伴随 "失效"。
     *
     * 精确匹配单个分组 (而非 contains 子串), 与书源管理里 `group:失效` 的筛选口径一致,
     * 避免把名字里恰好带"失效"两个字的自定义分组误判成红点。
     */
    fun isCheckFailed(): Boolean =
        bookSourceGroup?.splitNotBlank(AppPattern.splitGroupRegex)?.contains("失效") == true

}
