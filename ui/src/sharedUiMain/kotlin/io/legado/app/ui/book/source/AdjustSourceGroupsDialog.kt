package io.legado.app.ui.book.source

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import io.legado.app.constant.AppPattern
import io.legado.app.data.entities.BookSourcePart
import io.legado.app.ui.compose.component.AppCheckbox
import io.legado.app.ui.compose.component.AppDialogSizes
import io.legado.app.ui.compose.component.AppPickDialog
import io.legado.app.ui.compose.component.AppTextButton
import io.legado.app.ui.compose.component.AppUnderlineTextField
import io.legado.app.ui.compose.component.rememberAppDialogSearchState
import io.legado.app.ui.compose.theme.AppTheme
import io.legado.app.ui.compose.theme.AppTheme.DesignTokens
import io.legado.app.utils.splitNotBlank
import legado.ui.generated.resources.Res
import legado.ui.generated.resources.adjust_group
import legado.ui.generated.resources.cancel
import legado.ui.generated.resources.group_name
import legado.ui.generated.resources.ok
import org.jetbrains.compose.resources.stringResource

/**
 * 单条书源的分组调整对话框 (书源管理行尾 ⋮ → 「调整分组」)。
 *
 * 结构对齐 [io.legado.app.ui.book.search.SearchScopeDialog] 的书源模式: 顶栏搜索过滤 +
 * 勾选行 + 底栏 取消/确定, 另在列表上方给一个「分组名称」输入框 —— 只能在已有分组里挑,
 * 新建的组还得先跑去「分组管理」建一次, 手感断了。
 *
 * @param item   待调整的书源 (只读 [BookSourcePart.bookSourceGroup] 初值, 不就地改)
 * @param groups 已有分组名 (调用方给的顺序); 本条源已挂但不在其中的 (例如只挂在禁用源上的组)
 *               会并进列表, 否则那几项在界面上根本勾不回来
 * @param onConfirm 回传**整串**分组 (逗号分隔, 可为空串 = 清空分组), 持久化由调用方负责
 * @param onDismiss 取消
 */
@Composable
fun AdjustSourceGroupsDialog(
    item: BookSourcePart,
    groups: List<String>,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AppTheme.colors
    val searchState = rememberAppDialogSearchState()
    val current = remember(item) {
        item.bookSourceGroup.orEmpty().splitNotBlank(AppPattern.splitGroupRegex).toList()
    }
    var checked by remember(item) { mutableStateOf(current.toSet()) }
    var newGroup by remember(item) { mutableStateOf("") }
    val display = remember(groups, current) { (groups + current).distinct() }
    val query = searchState.query.trim()
    val visible = if (query.isEmpty()) {
        display
    } else {
        display.filter { it.contains(query, ignoreCase = true) }
    }

    AppPickDialog(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.adjust_group),
        searchState = searchState,
        searchHint = stringResource(Res.string.group_name),
        properties = AppDialogSizes.properties(),
        bottomBar = {
            AppTextButton(
                text = stringResource(Res.string.cancel),
                color = colors.secondaryText,
                onClick = onDismiss,
            )
            Spacer(Modifier.weight(1f))
            AppTextButton(text = stringResource(Res.string.ok)) {
                val names = checked.toMutableList()
                // 逗号是分组串的分隔符 (见 BookSourcePart.addGroup), 名字里再带一个会把组切开
                val extra = newGroup.trim().replace(",", "")
                if (extra.isNotEmpty() && extra !in names) names += extra
                onConfirm(names.joinToString(","))
            }
        },
    ) {
        // 新建分组: 与勾选的既有分组合并后一次性写回, 省掉「先去分组管理建组再回来挑」的来回
        AppUnderlineTextField(
            value = newGroup,
            onValueChange = { newGroup = it },
            label = stringResource(Res.string.group_name),
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = DesignTokens.spacingLg,
                    vertical = DesignTokens.spacingXs,
                ),
        )
        Box(Modifier.fillMaxWidth().weight(1f)) {
            LazyColumn(Modifier.fillMaxWidth()) {
                items(visible, key = { it }) { group ->
                    val isChecked = group in checked
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .toggleable(
                                value = isChecked,
                                role = Role.Checkbox,
                            ) {
                                checked = if (isChecked) {
                                    checked - group
                                } else {
                                    checked + group
                                }
                            }
                            .padding(
                                horizontal = DesignTokens.spacingLg,
                                vertical = DesignTokens.spacingDefault,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AppCheckbox(checked = isChecked, onCheckedChange = null)
                        Text(
                            text = group,
                            color = colors.primaryText,
                            modifier = Modifier.padding(start = DesignTokens.spacingDefault),
                        )
                    }
                }
            }
        }
    }
}
