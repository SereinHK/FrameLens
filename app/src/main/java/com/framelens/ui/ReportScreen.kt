package com.framelens.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.framelens.ReportModel

/**
 * Renders a [ReportModel.Doc] with Miuix components.
 *
 * The model is shared with the HTML exporter, so the figures on screen and the
 * figures in the exported file cannot disagree - only the presentation differs.
 *
 * Two layouts deviate from the HTML on purpose, because a phone is not a browser:
 *
 *  - A seven-column comparison grid does not fit. It is rendered as one card per
 *    session with the figures in a row underneath, which gives every number a
 *    readable share of the width instead of clipping it to "11 ...".
 *  - Charts are sized to the screen rather than to a fixed viewBox.
 */
@Composable
fun ReportScreen(
    doc: ReportModel.Doc?,
    onExport: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = if ((doc?.sections?.size ?: 0) > 1) "对比报表" else "报表",
                subtitle = doc?.let { "${it.sections.size} 个区块 · ${it.generated}" } ?: "读取中…",
                actions = {
                    TextButton(text = "导出 HTML", onClick = onExport, enabled = doc != null)
                }
            )
        }
    ) { padding ->
        if (doc == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center
            ) {
                Text("读取中…", color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
            return@Scaffold
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            // 18dp matches the session list and the main screen, so the page margin
            // does not change as the user moves between them.
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
            // Between sections. The spacing inside a section is handled by the
            // Column below, since spacedBy here only separates items.
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(doc.sections) { section ->
                // A Column per section, because spacedBy on the LazyColumn only
                // separates ITEMS - and a section's heading and all of its blocks
                // are emitted inside a single item. Without this the KPI grid and
                // the chart below it sat flush against each other.
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionHeader(section.title, section.subtitle)
                    for (block in section.blocks) {
                        BlockView(block)
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, subtitle: String) {
    Column(modifier = Modifier.padding(top = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .padding(end = 8.dp)
                    .size(width = 3.dp, height = 16.dp)
                    .background(MiuixTheme.colorScheme.primary, RoundedCornerShape(2.dp))
            ) {}
            Text(
                text = title,
                style = MiuixTheme.textStyles.main,
                fontWeight = FontWeight.SemiBold
            )
        }
        if (subtitle.isNotEmpty()) {
            Text(
                text = subtitle,
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
            )
        }
    }
}

@Composable
private fun BlockView(block: ReportModel.Block) {
    when (block) {
        is ReportModel.Block.Cards -> CardGrid(block.items)
        is ReportModel.Block.Chart -> ChartBlock(block)
        is ReportModel.Block.MultiChart -> MultiChartBlock(block)
        is ReportModel.Block.DualChart -> DualChartBlock(block)
        is ReportModel.Block.Rows -> RowsBlock(block)
        is ReportModel.Block.Note -> Text(
            text = block.text,
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
        )
    }
}

/**
 * Two cards per row; a two-column split suits the ten fixed KPIs.
 *
 * Spacing matches the 12dp used for the other report cards. At 8dp a white card
 * on a near-white page showed almost no seam, so a column of them read as one
 * continuous block - the "cards are touching" complaint - even though the gap was
 * present. The gap has to be generous when the two surfaces are this close in
 * value.
 */
@Composable
private fun CardGrid(items: List<ReportModel.Card>) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { c ->
                    KpiCard(c, Modifier.weight(1f))
                }
                // Keep the last card the same width as the ones above instead of
                // letting a lone trailing card stretch across the screen.
                if (row.size == 1) Box(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun KpiCard(card: ReportModel.Card, modifier: Modifier = Modifier) {
    val color = if (card.label == "卡顿率") jankColor(card.value) else MiuixTheme.colorScheme.onSurface
    Card(modifier = modifier) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                text = card.label,
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
            )
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = card.value,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = color
                )
                if (card.unit.isNotEmpty()) {
                    Text(
                        text = " ${card.unit}",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(bottom = 3.dp)
                    )
                }
            }
        }
    }
}

private fun jankColor(value: String): Color {
    val p = value.removeSuffix("%").toDoubleOrNull() ?: return Color.Unspecified
    return when {
        p < 1.0 -> Color(0xFF34C759)
        p < 5.0 -> Color(0xFFFF9F0A)
        else -> Color(0xFFFF3B30)
    }
}

@Composable
private fun ChartBlock(b: ReportModel.Block.Chart) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                text = b.caption,
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
            )
            LineChart(
                series = listOf(ChartSeries(b.values, MiuixTheme.colorScheme.primary, "")),
                reference = b.reference,
                zeroBased = b.zeroBased,
                modifier = Modifier.padding(top = 6.dp)
            )
        }
    }
}

/**
 * Frame rate and temperature overlaid, each on its own axis.
 *
 * The caption doubles as the legend, because the two colours have to be identified
 * and a separate legend row would cost vertical space that the plot needs.
 */
@Composable
private fun DualChartBlock(b: ReportModel.Block.DualChart) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                text = b.caption,
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
            )
            Row(
                modifier = Modifier.padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                LegendDot(Color(0xFF0E9F6E), b.fpsLabel)
                LegendDot(Color(0xFFFF7E00), b.tempLabel)
            }
            DualLineChart(
                fpsValues = b.fpsValues,
                tempValues = b.tempValues,
                fpsReference = b.fpsReference,
                tempLo = b.tempLo,
                tempHi = b.tempHi,
                markers = b.markers,
                totalSeconds = b.totalSeconds,
                modifier = Modifier.padding(top = 6.dp)
            )
            if (b.markers.isNotEmpty()) {
                Text(
                    text = "虚线为手动标记的事件（${b.markers.size} 处）",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun LegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .padding(end = 5.dp)
                .size(width = 14.dp, height = 3.dp)
                .background(color, RoundedCornerShape(2.dp))
        ) {}
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
        )
    }
}

@Composable
private fun MultiChartBlock(b: ReportModel.Block.MultiChart) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                text = b.caption,
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
            )
            LineChart(
                series = b.series.map { ChartSeries(it.values, Color(it.colorArgb), it.label) },
                zeroBased = b.unit == "%",
                modifier = Modifier.padding(top = 6.dp)
            )
            // Legend: the colours carry the entire meaning of a multi-series chart.
            // Wrapped by hand because a Row does not flow, and a clipped legend is
            // exactly the bug that once made an eight-core chart look like a
            // five-core one.
            Column(modifier = Modifier.padding(top = 6.dp)) {
                b.series.chunked(4).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { s ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .padding(end = 5.dp)
                                        .size(width = 14.dp, height = 3.dp)
                                        .background(Color(s.colorArgb), RoundedCornerShape(2.dp))
                                ) {}
                                Text(
                                    text = s.label,
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RowsBlock(b: ReportModel.Block.Rows) {
    if (b.compact) {
        // 12dp, matching every other card gap in the report: an 8dp seam between
        // two white cards on a near-white page is not visible.
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            b.rows.forEach { row ->
                if (row.isEmpty()) return@forEach
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                        Text(
                            text = row[0],
                            style = MiuixTheme.textStyles.main,
                            fontWeight = FontWeight.SemiBold
                        )
                        val figs = row.drop(1)
                        if (figs.isNotEmpty()) {
                            Row(modifier = Modifier.padding(top = 4.dp)) {
                                figs.forEachIndexed { i, v ->
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = b.header.getOrElse(i + 1) { "" },
                                            style = MiuixTheme.textStyles.footnote1,
                                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                        )
                                        Text(text = v, style = MiuixTheme.textStyles.footnote1)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        return
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            // Content inset, because the card's rounded corners clip whatever sits
            // hard against its edge: the time column's leading digit was being cut
            // off ("03:08" rendering as "?3:08"). The radius is roughly 12dp, so the
            // inset has to clear that on every side, not just at the top.
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            if (b.caption.isNotEmpty()) {
                Text(
                    text = b.caption,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(bottom = 6.dp)
                )
            }
            // Widths follow the longest cell per column: a package name needs far
            // more room than a frame rate, and equal columns wrap the name onto six
            // lines.
            val weights = columnWeights(b)
            Row {
                b.header.forEachIndexed { i, h ->
                    Text(
                        text = h,
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(weights[i])
                    )
                }
            }
            b.rows.forEach { row ->
                Row(modifier = Modifier.padding(top = 7.dp)) {
                    row.forEachIndexed { i, v ->
                        Text(
                            text = v,
                            style = MiuixTheme.textStyles.footnote1,
                            color = if (i == 0) MiuixTheme.colorScheme.onSurfaceVariantSummary
                            else MiuixTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(weights.getOrElse(i) { 1f })
                        )
                    }
                }
            }
        }
    }
}

private fun columnWeights(b: ReportModel.Block.Rows): List<Float> {
    val cols = b.header.size
    val widths = FloatArray(cols)
    for (i in 0 until cols) {
        widths[i] = b.header[i].length.toFloat()
        b.rows.forEach { row ->
            if (i < row.size) {
                val len = row[i].length.toFloat()
                if (len > widths[i]) widths[i] = len
            }
        }
        // Cache the pre-clamp length: the visual-size floor below needs the real
        // value, and clamping in place would lose it.
        widths[i] = widths[i]
    }
    val raw = widths.copyOf()
    for (i in 0 until cols) {
        // Upper clamp stops one pathological cell from squeezing every other
        // column. The bound has to clear the longest legitimate value - a
        // "MM-dd HH:mm" stamp is 11 characters and a duration is 7 - because
        // clamping below that wraps the value onto a second line, which is
        // exactly what a 16-character cap did to the timestamp column.
        widths[i] = widths[i].coerceIn(4f, 22f)
    }
    // Text columns are held at their measured width; numeric columns then share
    // the remainder equally. Allocating purely by character count makes the
    // figures unequal, which reads as a mistake when they are stacked.
    val textCeiling = 20f
    val textBudget = (0 until cols).filter { raw[it] > textCeiling }
    val usedByText = textBudget.sumOf { widths[it].toDouble() }.toFloat()
    val numericCount = cols - textBudget.size
    if (numericCount > 0 && usedByText < cols * 0.75f) {
        val numericWidth = ((cols * 0.9f) - usedByText) / numericCount
        for (i in 0 until cols) {
            if (raw[i] <= textCeiling) widths[i] = numericWidth.coerceAtLeast(4f)
        }
    }
    return widths.toList()
}
