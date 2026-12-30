package io.legado.app.data.entities

import androidx.room3.DatabaseView
import io.legado.app.constant.AppPattern
import io.legado.app.utils.splitNotBlank
import kotlinx.serialization.Serializable

@Serializable
@DatabaseView(
    """select bookSourceUrl, bookSourceName, bookSourceGroup, customOrder, enabled, enabledExplore,
    (ifnull(trim(loginUrl), '') <> '' or ifnull(trim(loginUi), '') <> '') hasLoginUrl, lastUpdateTime, respondTime, weight,
    (ifnull(trim(exploreUrl), '') <> '') hasExploreUrl, bookSourceIcon, ifnull(importBatch, '') importBatch,
    ifnull(checkState, 0) checkState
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
    var importBatch: String = "",
    // 上次校验结果 (CheckState.*): 0 未校验 / 1 能用 / 2 一半能用 / 3 完全不能用
    var checkState: Int = 0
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

    // 校验三态 (状态点) 由 UI 直接读 [checkState] 对照 io.legado.app.model.CheckState 分色:
    // 能用绿 / 一半能用橙 / 完全不能用红。判据不再看 bookSourceGroup —— 旧实现把"失效"当分组
    // token, 那会在按分组折叠的列表里撑出一整节, 分组从此只归用户自己管;
    // UNKNOWN (从未校验) 画绿, 与改动前的默认观感一致。

}
