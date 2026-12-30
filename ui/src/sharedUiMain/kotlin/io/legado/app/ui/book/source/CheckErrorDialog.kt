package io.legado.app.ui.book.source

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.legado.app.data.AppDbProviders
import io.legado.app.data.entities.BookSourcePart
import io.legado.app.data.entities.CHECK_ERROR_COMMENT_PREFIX
import io.legado.app.help.coroutine.IoDispatcher
import io.legado.app.ui.compose.component.AlertButton
import io.legado.app.ui.compose.component.AppAlertDialog
import io.legado.app.ui.root.PlatformCapabilityProviders
import kotlinx.coroutines.withContext
import legado.ui.generated.resources.Res
import legado.ui.generated.resources.check_error_none
import legado.ui.generated.resources.check_error_title
import legado.ui.generated.resources.copy
import legado.ui.generated.resources.ok
import org.jetbrains.compose.resources.stringResource

/**
 * 点行首状态点弹出的「检测失败原因」(书源管理与发现页共用)。
 *
 * 原因取自 `bookSourceComment` 里的 [CHECK_ERROR_COMMENT_PREFIX] 行 ——
 * `CheckSourceShared.addErrorComment` 每轮校验前先清再写, 所以最多一条, 重启不丢。
 *
 * 自己读库、自己解析, 调用方只管传目标源与关闭回调。**弹窗挂在路由层而不是行内**:
 * 行滚出视口就组合释放, 挂行内的弹窗会跟着一起消失。
 *
 * @param target 被点的书源; null = 不显示
 * @param onDismiss 关闭 (确认 / 遮罩)
 */
@Composable
fun CheckErrorDialog(target: BookSourcePart?, onDismiss: () -> Unit) {
    if (target == null) return
    val strNone = stringResource(Res.string.check_error_none)
    var reason by remember(target) { mutableStateOf<String?>(null) }
    LaunchedEffect(target) {
        val comment = withContext(IoDispatcher) {
            runCatching {
                AppDbProviders.get().bookSourceDao
                    .getBookSource(target.bookSourceUrl)?.bookSourceComment
            }.getOrNull()
        }
        val text = comment?.trim().orEmpty()
        reason = if (text.startsWith(CHECK_ERROR_COMMENT_PREFIX)) {
            // 只取错误行本身, 别把源自己后面跟的备注一起端上来
            text.removePrefix(CHECK_ERROR_COMMENT_PREFIX)
                .substringBefore("\n\n")
                .trim()
                .ifBlank { strNone }
        } else {
            strNone
        }
    }
    // 查库一帧内回来; 没回来先不画, 免得闪一个空正文的框
    val message = reason ?: return
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.check_error_title),
        message = message,
        // 复制留在框里 (dismissOnClick=false): 长错误串拷走后还要再看一眼
        neutralButton = AlertButton(
            text = stringResource(Res.string.copy),
            dismissOnClick = false,
        ) {
            // 桌面端 copyToClipboard 自己会 toast "已复制", 这里不再重复提示
            PlatformCapabilityProviders.get().copyToClipboard(message)
        },
        okButton = AlertButton(stringResource(Res.string.ok)) { onDismiss() },
    )
}
