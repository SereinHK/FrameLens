package com.framelens.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.framelens.SessionStats
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Session history: what was recorded, what it measured, and a way to turn one or
 * several sessions into a report.
 *
 * Reading the recordings is possible because the sampler writes them to
 * /data/local/tmp/framelens, which is world-readable - see service/SessionStore
 * for why the app's own private directory cannot be used for that.
 */
@Composable
fun SessionsScreen(
    sessions: List<SessionStats.Session>,
    picked: Set<File>,
    loading: Boolean,
    confirmingDelete: Boolean,
    onTogglePick: (File) -> Unit,
    onRefresh: () -> Unit,
    onViewReport: () -> Unit,
    onExportHtml: () -> Unit,
    onDeleteRequest: () -> Unit,
    onDeleteConfirm: () -> Unit,
    onDeleteCancel: () -> Unit
) {
    val stamp = remember { SimpleDateFormat("MM-dd HH:mm", Locale.US) }
    val withFrames = sessions.count { it.frames != null }

    Scaffold(
        topBar = {
            TopAppBar(
                title = "会话记录",
                subtitle = if (loading) "读取中…"
                else "共 ${sessions.size} 个会话，$withFrames 个含帧数据 · 已选 ${picked.size}",
                actions = {
                    TextButton(text = "刷新", onClick = onRefresh)
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (sessions.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (loading) "读取中…"
                        else "还没有记录\n在主页开始一次采集后，会话会出现在这里",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(sessions, key = { it.dir.absolutePath }) { s ->
                        SessionRow(
                            session = s,
                            whenText = stamp.format(Date(s.timestamp)),
                            checked = picked.contains(s.dir),
                            onToggle = { onTogglePick(s.dir) }
                        )
                    }
                }
            }

            ActionBar(
                enabled = sessions.isNotEmpty(),
                canDelete = picked.isNotEmpty(),
                onViewReport = onViewReport,
                onExportHtml = onExportHtml,
                onDelete = onDeleteRequest
            )
        }
    }

    if (confirmingDelete) {
        // A plain Compose Dialog, for the same reason the app picker uses one: Miuix's
        // OverlayDialog installs a NavigationBackHandler, which requires a
        // NavigationEventDispatcherOwner that this app's activities do not provide. It
        // threw "No NavigationEventDispatcher was provided via
        // LocalNavigationEventDispatcherOwner" and killed the process the moment the
        // dialog opened - so the delete confirmation was broken outright.
        Dialog(onDismissRequest = onDeleteCancel) {
            Card(modifier = Modifier.widthIn(max = 420.dp)) {
                Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
                    Text(
                        text = "删除会话",
                        style = MiuixTheme.textStyles.title3
                    )
                    Text(
                        text = "将永久删除 ${picked.size} 个会话的全部数据，无法恢复。",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(top = 6.dp, bottom = 14.dp)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TextButton(
                            text = "取消",
                            onClick = onDeleteCancel,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = onDeleteConfirm,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("删除")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SessionRow(
    session: SessionStats.Session,
    whenText: String,
    checked: Boolean,
    onToggle: () -> Unit
) {
    val ctx = LocalContext.current
    // Resolved through the shared cache: a list of sessions is mostly one package
    // repeated, and PackageManager plus icon rasterisation per row would be costly.
    val face = remember(session.label) { AppNames.resolve(ctx, session.label) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        onClick = onToggle
    ) {
        // Miuix's Card has InsideMargin = 0 and a 16dp corner radius, so content
        // placed at the edge gets clipped by the corner. Every card carries its own
        // inset for that reason.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Checkbox(
                state = if (checked) ToggleableState.On else ToggleableState.Off,
                onClick = onToggle
            )
            // The icon is what makes a list of sessions scannable: a package name is
            // the same string for every recording of the same game, so without a
            // visual anchor the rows read as identical.
            if (face?.icon != null) {
                Image(
                    bitmap = face.icon,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .padding(start = 10.dp)
                        .size(34.dp)
                        .clip(RoundedCornerShape(8.dp))
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 10.dp)
            ) {
                Text(
                    text = face?.label ?: session.label,
                    style = MiuixTheme.textStyles.main,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                // Package and timestamp on one line. They are both identifiers - "which
                // app" and "which run" - and giving each its own row cost a line per
                // session for no gain. The raw package stays visible because two apps
                // can share a label, and it is what identifies a session unambiguously.
                val subtitle = buildString {
                    if (face?.label != null && face.label != session.label) {
                        append(session.label).append(" · ")
                    }
                    append(whenText)
                }
                Text(
                    text = subtitle,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = summaryOf(session),
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
            }
        }
    }
}

/** One line describing what a session measured. */
private fun summaryOf(s: SessionStats.Session): String {
    val f = s.frames
    if (f != null) {
        val dur = f.count * f.meanMs / 1000.0
        // Three figures, not six. The row used to carry frame median, 1% low, frame
        // count and duration on top of the rate and the jank share, which wrapped onto
        // a second line and made every row four lines tall - four sessions visible per
        // screen, and none of the numbers comparable at a glance because they were in
        // different positions relative to the eye.
        //
        // The list is for scanning; the report is where the rest belongs.
        return String.format(Locale.US, "%.1f fps · 卡顿 %.2f%% · %.0fs", f.meanFps, f.jankPercent, dur)
    }
    val t = s.telemetry
    return if (t != null) "仅遥测 · ${t.count} 次采样 / %.0fs".format(t.durationS) else "无数据"
}

@Composable
private fun ActionBar(
    enabled: Boolean,
    canDelete: Boolean,
    onViewReport: () -> Unit,
    onExportHtml: () -> Unit,
    onDelete: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 20.dp, top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onViewReport,
                enabled = enabled,
                modifier = Modifier.weight(1f)
            ) {
                Text("查看报表")
            }
            Button(
                onClick = onExportHtml,
                enabled = enabled,
                modifier = Modifier.weight(1f)
            ) {
                Text("导出 HTML")
            }
        }
        TextButton(
            text = "删除选中",
            onClick = onDelete,
            enabled = canDelete,
            modifier = Modifier.fillMaxWidth()
        )
        SmallTitle("勾选要对比的会话（不勾选则全部）")
    }
}
