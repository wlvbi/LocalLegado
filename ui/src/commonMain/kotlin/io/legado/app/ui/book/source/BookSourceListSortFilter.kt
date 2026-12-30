package io.legado.app.ui.book.source

/**
 * 书源列表排序方式。
 */
enum class BookSourceSort {
    Default, Name, Url, Weight, Update, Enable, Respond
}

/**
 * 书源列表过滤条件: host 端把 searchKey 字面串映射到本 sealed class,
 * commonMain 不依赖 `R.string` 资源。
 */
sealed class SourceFilter {
    /** 全部 (对应空 searchKey) */
    object All : SourceFilter()
    /** 启用 (对应 R.string.enabled) */
    object Enabled : SourceFilter()
    /** 禁用 (对应 R.string.disabled) */
    object Disabled : SourceFilter()
    /** 需登录 (对应 R.string.need_login) */
    object NeedLogin : SourceFilter()
    /** 未分组 (对应 R.string.no_group) */
    object NoGroup : SourceFilter()
    /** 启用发现 (对应 R.string.enabled_explore) */
    object EnabledExplore : SourceFilter()
    /** 禁用发现 (对应 R.string.disabled_explore) */
    object DisabledExplore : SourceFilter()
    /** 按分组名筛选 (对应 searchKey.startsWith("group:")) */
    data class Group(val name: String) : SourceFilter()
    /** 完全不能用 (对应 searchKey == [SEARCH_KEY_CHECK_FAILED]), 校验完自动筛选用 */
    object CheckFailed : SourceFilter()
    /** 关键字搜索 (对应 else 分支) */
    data class Search(val key: String) : SourceFilter()
}

/**
 * "完全不能用"筛选的 searchKey 字面串。
 *
 * 校验跑完后若存在红点源, 宿主把 searchKey 置成本串自动筛出来 (对照旧版的 `group:失效` ——
 * 那时结果写在分组里, 现在结果走 checkState 列, 只能按这个键筛)。
 */
const val SEARCH_KEY_CHECK_FAILED = "check:failed"
