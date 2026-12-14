package com.framelens.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Pick the app to measure by name and icon.
 *
 * Asking for a package name is asking the user to know something they have no
 * reason to know - the package identifier is not visible anywhere in the system UI.
 * The only ways to obtain it otherwise are a third-party app or a shell command, so
 * a text field on its own makes the tool unusable for most people. This lists what
 * is installed and lets them tap it.
 *
 * @param onPicked receives the chosen package name
 * @param onDismiss called when the sheet is closed without a choice
 */
@Composable
fun AppPickerDialog(
    onPicked: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val ctx = LocalContext.current
    // Resolution walks every launcher entry and rasterises icons, so it happens once
    // when the sheet opens rather than on each keystroke.
    val apps = remember { AppNames.launchable(ctx) }
    var query by remember { mutableStateOf("") }

    // Match on label or package: someone who already knows the package name should
    // be able to paste it here instead of scrolling.
    val filtered = remember(query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) apps
        else apps.filter {
            it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
        }
    }

    // A plain Compose Dialog rather than Miuix's OverlayDialog.
    //
    // OverlayDialog installs a NavigationBackHandler so the system back gesture closes
    // it, and that requires a NavigationEventDispatcherOwner in the composition. This
    // app's activities do not provide one, so it threw
    // "No NavigationEventDispatcher was provided via LocalNavigationEventDispatcherOwner"
    // and took the process down the moment the picker opened. The standard Dialog has
    // no such dependency, and back still dismisses it.
    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.widthIn(max = 420.dp)) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                Text(
                    text = "选择应用",
                    style = MiuixTheme.textStyles.title3,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                TextField(
                    value = query,
                    onValueChange = { query = it },
                    label = "搜索",
                    useLabelAsPlaceholder = true,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "${filtered.size} 个应用",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(top = 6.dp, bottom = 4.dp)
                )
                if (filtered.isEmpty()) {
                    Text(
                        text = if (apps.isEmpty()) "读不到应用列表（缺少包可见性权限）" else "没有匹配的应用",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            // Bounded so the sheet cannot grow past the screen on a
                            // device with hundreds of apps.
                            .heightIn(max = 380.dp)
                    ) {
                        items(filtered, key = { it.packageName }) { app ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onPicked(app.packageName) }
                                    .padding(vertical = 8.dp)
                            ) {
                                if (app.icon != null) {
                                    Image(
                                        bitmap = app.icon,
                                        contentDescription = null,
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(RoundedCornerShape(7.dp))
                                    )
                                }
                                Column(
                                    modifier = Modifier
                                        .padding(start = 10.dp)
                                        .weight(1f)
                                ) {
                                    Text(
                                        text = app.label,
                                        style = MiuixTheme.textStyles.main,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = app.packageName,
                                        style = MiuixTheme.textStyles.footnote1,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * A text field for a package name with a picker beside it.
 *
 * The field stays: the picker covers the common case, but pasting a package name is
 * faster for someone who already has one, and an app can be missing from the
 * launcher list while still being a valid target.
 */
@Composable
fun PackageField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var picking by remember { mutableStateOf(false) }

    Column(modifier = modifier) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TextField(
                value = value,
                onValueChange = onValueChange,
                label = "包名",
                useLabelAsPlaceholder = true,
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            top.yukonga.miuix.kmp.basic.TextButton(
                text = "选择",
                onClick = { picking = true }
            )
        }
    }

    if (picking) {
        AppPickerDialog(
            onPicked = {
                onValueChange(it)
                picking = false
            },
            onDismiss = { picking = false }
        )
    }
}
