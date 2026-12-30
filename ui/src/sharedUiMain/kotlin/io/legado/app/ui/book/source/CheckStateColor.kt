package io.legado.app.ui.book.source

import androidx.compose.ui.graphics.Color
import io.legado.app.model.CheckState

/**
 * 行首校验状态点颜色 (书源管理与发现页共用同一套三色)。
 *
 * 能用绿 / 规则取不到数据橙 / 连不上红 —— 分档口径见 [io.legado.app.model.classifyCheckState]:
 * 红只给"连不上" (超时/网络/JS 报错), 站点活着但规则抓不到东西一律橙。
 * [CheckState.UNKNOWN] (从未校验) 归绿, 与"没跑过校验一律绿"的既有观感一致。
 *
 * 结果本身存在 `book_sources.checkState` 列, **不进 bookSourceGroup**: 写分组会在
 * 「按书源分组折叠」下各自撑出一整节, 淹掉用户自己建的分组。
 */
fun checkStateColor(checkState: Int): Color = when (checkState) {
    CheckState.FAILED -> Color(0xFFE53935) // 红: 完全不能用
    CheckState.PARTIAL -> Color(0xFFFF9800) // 橙: 规则取不到数据 (站点活着)
    else -> Color(0xFF43A047) // 绿: 能用 (含从未校验)
}
