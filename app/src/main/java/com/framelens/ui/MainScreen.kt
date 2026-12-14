package com.framelens.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * The main screen: connect Shizuku, choose a target, run a capture, watch the
 * live numbers.
 *
 * Layout intent - the state that matters is visible without scrolling, and the
 * actions are ordered by how often they are used: the capture toggle first, then
 * the overlay, then session history. The live readout sits directly under the
 * buttons that produce it so the cause and the effect are adjacent.
 */
@Composable
fun MainScreen(
    controller: SamplerController,
    live: SamplerController.Live,
    shizukuState: SamplerController.ShizukuState,
    message: String,
    overlayShowing: Boolean,
    onOpenSessions: () -> Unit,
    onRequestShizuku: () -> Unit,
    onToggleOverlay: () -> Unit,
    onToast: (String) -> Unit
) {
    var pkg by remember { mutableStateOf(controller.savedPackage()) }
    var showHelp by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = "FrameLens",
                // Kept short so it stays on one line. The previous wording ran to
                // "...应用自身不需要 root" and wrapped, leaving "root" alone on a second
                // row under a two-line title - three lines of chrome above the first
                // control.
                subtitle = "通过 Shizuku 采集 · 无需 root"
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(scroll)
                .padding(horizontal = 16.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ShizukuCard(shizukuState, live, onRequestShizuku)

            SmallTitle("目标应用包名")
            PackageField(
                value = pkg,
                onValueChange = {
                    pkg = it
                    controller.rememberPackage(it)
                },
                modifier = Modifier.fillMaxWidth()
            )

            // Capture is started from the overlay, not from here.
            //
            // An earlier version had a "start capture" button on this screen and it
            // could not work: pressing it brings the activity forward, which pushes
            // the game to the background, which stops it rendering - and a layer that
            // is not rendering reports an empty ring buffer, so layer resolution fails
            // and the button reports an error. The control has to live in a window
            // that floats above the game, which is the whole reason the overlay exists.
            //
            // Keeping the button would have meant keeping a control that fails every
            // time it is used for its stated purpose.
            // The one action this screen exists for, so it gets the filled primary
            // style. Previously it used the same tinted surface as the package field
            // and the sessions button, which left three controls of equal weight
            // stacked on top of each other and nothing to say which to press.
            Button(
                onClick = onToggleOverlay,
                colors = ButtonDefaults.buttonColorsPrimary(),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (overlayShowing) "隐藏悬浮窗" else "显示悬浮窗")
            }

            // Only shown while a capture is running. The idle case used to carry a hint
            // here, but that hint was the same on every visit and belongs with the rest
            // of the instructions rather than in the middle of the controls.
            if (live.running) {
                Text(
                    text = "正在采集 · 在悬浮窗上点一下即停止",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }

            TextButton(
                text = "会话记录 / 报表",
                onClick = onOpenSessions,
                modifier = Modifier.fillMaxWidth()
            )

            // Only once there is something to read. Idle, all four cards were dashes
            // occupying the middle of the first screen and pushing the single action
            // this app has further down.
            if (live.running || live.fps > 0) {
                LiveReadout(live)
            }

            if (message.isNotEmpty()) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = message,
                        color = MiuixTheme.colorScheme.error,
                        style = MiuixTheme.textStyles.body2,
                        // Miuix's Card has InsideMargin = 0 and a 16dp corner
                        // radius, so content placed at the edge is clipped by the
                        // corner. Every card needs its own inset.
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                    )
                }
            }

            // Collapsed by default. The instructions run to three screens once
            // expanded, and they do not change between visits - keeping them open
            // pushed everything else up the page for the sake of text the user reads
            // once. The button keeps them one tap away.
            TextButton(
                text = if (showHelp) "收起使用说明" else "使用说明",
                onClick = { showHelp = !showHelp },
                modifier = Modifier.fillMaxWidth()
            )
            if (showHelp) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "① 启动 Shizuku（adb 或 root 方式），点上方状态卡片授权\n" +
                        "\n" +
                        "② 选目标应用：点「选择」从列表里挑，比手输包名省事\n" +
                        "\n" +
                        "③ 点「显示悬浮窗」，会出现一条常驻通知 —— 那是防止后台被系统" +
                        "回收的保命符，别划掉\n" +
                        "\n" +
                        "④ 打开游戏，到画面在动的状态\n" +
                        "\n" +
                        "⑤ 点悬浮窗上的数字开始录制，再点一下停止\n" +
                        "\n" +
                        "⑥ 游戏中点右侧箭头展开，按「标记事件」记录当时在做什么\n" +
                        "\n" +
                        "⑦ 到「会话记录 / 报表」查看结果或导出单文件 HTML\n" +
                        "\n" +
                        "────────────────────\n" +
                        "【标记怎么用】\n" +
                        "关键是「无条件标记」—— 看到卡顿才按是不够的。只在卡的时候按，事后" +
                        "只能知道「这里卡了」，回答不了「为什么卡」。\n" +
                        "\n" +
                        "建议每 1–2 分钟按一次，标你当时在干什么（对枪、跑图、开镜、菜单），" +
                        "卡不卡都按。这样同一场景在不同温度下的表现就能对照，才分得清掉帧" +
                        "是温度造成的还是场景造成的。\n" +
                        "\n" +
                        "────────────────────\n" +
                        "【为什么必须从悬浮窗启动采集】\n" +
                        "图层解析要求采集开始的那一刻目标正在渲染。在应用内点按钮会把游戏" +
                        "切到后台、渲染随之停止，解析必然失败 —— 这就是采集开关放在悬浮窗" +
                        "上的原因。\n" +
                        "\n" +
                        "若提示找不到渲染层，说明游戏当前停在静止画面（不产生新帧），" +
                        "等画面动起来再点即可。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                )
            }
            }
        }
    }
}

@Composable
private fun ShizukuCard(
    state: SamplerController.ShizukuState,
    live: SamplerController.Live,
    onRequest: () -> Unit
) {
    val label = when (state) {
        SamplerController.ShizukuState.NOT_RUNNING -> "Shizuku 未运行"
        SamplerController.ShizukuState.NEEDS_PERMISSION -> "Shizuku 已就绪，等待授权"
        // Kept to one line. The parenthesised phrasing ("已连接（运行身份 uid=0）")
        // wrapped, leaving "uid=0）" alone on the second row of a card whose whole job
        // is to be readable at a glance.
        SamplerController.ShizukuState.READY ->
            if (live.connected) "UserService 已连接 · uid=${live.uid}"
            else "Shizuku 已授权，正在连接"
        SamplerController.ShizukuState.UNKNOWN -> "正在检查 Shizuku"
    }

    // Two different situations, two different actions. Shizuku stops when the
    // device reboots and has to be started again from its own app, so "not
    // running" is the routine case rather than an error - the useful thing to
    // offer is the way there, not a permission prompt.
    val hint = when (state) {
        SamplerController.ShizukuState.NOT_RUNNING -> "点此打开 Shizuku 并启动"
        SamplerController.ShizukuState.NEEDS_PERMISSION -> "点此授权"
        else -> ""
    }
    val actionable = hint.isNotEmpty()

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        onClick = if (actionable) onRequest else null
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            Box(
                modifier = Modifier
                    .padding(end = 12.dp)
                    .background(
                        color = if (live.connected) MiuixTheme.colorScheme.primary
                        else MiuixTheme.colorScheme.outline,
                        shape = CircleShape
                    )
                    .padding(5.dp)
            ) {}
            Column(modifier = Modifier.weight(1f)) {
                Text(text = label, style = MiuixTheme.textStyles.main)
                if (actionable) {
                    Text(
                        text = hint,
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

/**
 * The live numbers.
 *
 * A static screen presents about one frame per second, so a bare rate would read
 * as 0 and look like a failure - it says 静止 instead, and keeps the dash for
 * "nothing measured yet".
 */
@Composable
private fun LiveReadout(live: SamplerController.Live) {
    val fpsText = when {
        live.fps > 0 -> String.format("%.1f", live.fps)
        live.running && live.inWindow == 0 && live.frames > 0 -> "静止"
        else -> "--"
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Metric("帧率", fpsText, "fps", Modifier.weight(1f), accent = true)
            Metric(
                "帧耗时中位数",
                if (live.frameMs > 0) String.format("%.2f", live.frameMs) else "--",
                "ms",
                Modifier.weight(1f)
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Metric(
                "面板刷新率",
                if (live.refreshHz > 0) String.format("%.0f", live.refreshHz) else "--",
                "Hz",
                Modifier.weight(1f)
            )
            Metric("已记录 / 遥测", "${live.frames} / ${live.samples}", "", Modifier.weight(1f))
        }

        // The resolved layer is a diagnostic, not a feature: it is meaningful only
        // while a capture is running, and "尚未解析渲染层" told the user nothing except
        // that the app was not doing anything - which the missing numbers already said.
        if (live.layer.isNotEmpty() || live.error.isNotEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                    if (live.layer.isNotEmpty()) {
                        Text(
                            text = live.layer,
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (live.error.isNotEmpty()) {
                        Text(
                            text = live.error,
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Metric(
    label: String,
    value: String,
    unit: String,
    modifier: Modifier = Modifier,
    accent: Boolean = false
) {
    Card(modifier = modifier) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(
                text = label,
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
            )
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = value,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (accent) MiuixTheme.colorScheme.primary
                    else MiuixTheme.colorScheme.onSurface
                )
                if (unit.isNotEmpty()) {
                    Text(
                        text = " $unit",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(bottom = 4.dp)
                    )
                }
            }
        }
    }
}
