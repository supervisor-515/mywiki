package com.supervisor515.mywiki.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.supervisor515.mywiki.R
import com.supervisor515.mywiki.core.wiki.Block
import com.supervisor515.mywiki.core.wiki.Document
import com.supervisor515.mywiki.core.wiki.plainLine

/**
 * 본문의 덩어리 하나: 문단, 목록, 표, 안내문, 글자 그림, 사진, 접는 글
 * @param doc 각주 번호를 매길 문서. null이면 각주를 그리지 않는다.
 * @param marked 바뀌었다고 표시할 글
 */
@Composable
fun BlockView(block: Block, doc: Document?, modifier: Modifier = Modifier, marked: Set<String> = emptySet(), style: TextStyle = type.body) {
    when (block) {
        is Block.Text -> WikiText(block.text, modifier.padding(vertical = Space.x1), style, doc = doc, marked = marked)
        is Block.Item -> Row(modifier.padding(start = 16.dp * block.depth.coerceAtMost(4), top = 2.dp, bottom = 2.dp)) {
            val done = block.done
            if (done == null) {
                val numbered = block.marker != "•"
                Text(
                    block.marker, Modifier.padding(end = if (numbered) 6.dp else 0.dp).then(if (numbered) Modifier else Modifier.width(18.dp).clearAndSetSemantics {}),
                    style = style, color = colors.ink3,
                )
            } else {
                CheckMark(done, Modifier.padding(top = 5.dp, end = 10.dp))
            }
            WikiText(block.text, style = style, color = if (done == true) colors.ink3 else colors.ink, doc = doc, marked = marked)
        }
        is Block.Quote -> Row(modifier.padding(vertical = 6.dp).fillMaxWidth().height(IntrinsicSize.Min)) {
            Spacer(Modifier.width(3.dp).fillMaxHeight().background(colors.line))
            Column(Modifier.padding(start = Space.x3, top = 2.dp, bottom = 2.dp)) {
                block.lines.forEach { WikiText(it, style = type.bodyCompact, color = colors.ink2, doc = doc, marked = marked) }
            }
        }
        is Block.Table -> Table(block, doc, modifier.padding(vertical = Space.x2), marked)
        is Block.Code -> Text(
            block.text,
            modifier.padding(vertical = Space.x2).fillMaxWidth().background(colors.box, Corner).horizontalScroll(rememberScrollState()).padding(Space.x3),
            style = type.meta.copy(fontFamily = FontFamily.Monospace, lineBreak = LineBreak.Simple), color = colors.ink, softWrap = false,
        )
        is Block.Photo -> Photo(block.name, modifier.padding(vertical = Space.x2))
        is Block.Fold -> {
            var open by rememberSaveable(block.title) { mutableStateOf(false) }
            Column(modifier.padding(vertical = Space.x2).fillMaxWidth().border(1.dp, colors.line, Corner).clip(Corner)) {
                Row(
                    Modifier.fillMaxWidth().clickable(role = Role.Button) { open = !open }.semantics { stateDescription = if (open) "펼쳐짐" else "접힘" }
                        .heightIn(min = Space.touch).padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(block.title, Modifier.weight(1f), style = type.item, color = colors.ink)
                    Text(if (open) "접기" else "펼치기", Modifier.clearAndSetSemantics {}, style = type.support, color = colors.accent)
                }
                if (open) Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = Space.x3)) {
                    block.blocks.forEach { BlockView(it, doc, marked = marked, style = type.bodyCompact) }
                }
            }
        }
    }
}

@Composable
private fun CheckMark(done: Boolean, modifier: Modifier) {
    val shape = RoundedCornerShape(5.dp)
    Box(
        modifier.size(18.dp).then(if (done) Modifier.background(colors.ink3, shape) else Modifier.border(1.5.dp, colors.ink3, shape))
            .semantics { contentDescription = if (done) "끝낸 일" else "할 일" },
        contentAlignment = Alignment.Center,
    ) { if (done) WikiIcon(R.drawable.ic_check, colors.bg, Modifier.size(14.dp)) }
}

/** 칸 너비를 내용에 맞춘다. 화면에 다 들어가지 않으면 옆으로 밀어 본다. */
@Composable
private fun Table(table: Block.Table, doc: Document?, modifier: Modifier, marked: Set<String>) {
    val rows = if (table.head.isEmpty()) table.rows else listOf(table.head) + table.rows
    val columns = table.right.size
    val line = colors.line
    val changed = colors.mark
    val new = remember(table, marked) {
        rows.map { row -> marked.isNotEmpty() && plainLine("| " + row.joinToString(" | ") + " |") in marked }
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val room = constraints.maxWidth
        Box(Modifier.clip(Corner).border(1.dp, line, Corner).horizontalScroll(rememberScrollState())) {
            var tops by remember(table) { mutableStateOf(emptyList<Int>()) }
            val box = colors.box
            Layout(
                content = {
                    rows.forEachIndexed { r, row ->
                        val head = r == 0 && table.head.isNotEmpty()
                        row.forEachIndexed { c, cell ->
                            val style = type.support.copy(
                                fontWeight = if (head) FontWeight.Bold else type.support.fontWeight,
                                textAlign = if (table.right[c]) TextAlign.End else TextAlign.Start,
                            )
                            WikiText(cell, Modifier.padding(horizontal = 10.dp, vertical = 7.dp), style, if (head) colors.ink2 else colors.ink, doc = doc)
                        }
                    }
                },
                modifier = Modifier.drawBehind {
                    tops.forEachIndexed { r, top ->
                        val bottom = tops.getOrNull(r + 1)?.toFloat() ?: size.height
                        val fill = if (new.getOrElse(r) { false }) changed else if (r == 0 && table.head.isNotEmpty()) box else null
                        if (fill != null) drawRect(fill, Offset(0f, top.toFloat()), size.copy(height = bottom - top))
                        if (r > 0) drawLine(line, Offset(0f, top.toFloat()), Offset(size.width, top.toFloat()), 1.dp.toPx())
                    }
                },
            ) { cells, _ ->
                val most = 230.dp.roundToPx()
                val wide = IntArray(columns) { c -> rows.indices.maxOf { cells[it * columns + c].maxIntrinsicWidth(Constraints.Infinity) }.coerceAtMost(most) }
                val narrow = IntArray(columns) { c -> rows.indices.maxOf { cells[it * columns + c].minIntrinsicWidth(Constraints.Infinity) }.coerceIn(minOf(wide[c], 64.dp.roundToPx()), wide[c]) }
                val widths = when {
                    wide.sum() <= room -> IntArray(columns) { wide[it] + (room - wide.sum()) * wide[it] / wide.sum().coerceAtLeast(1) }
                    narrow.sum() <= room -> {
                        val spare = wide.sum() - narrow.sum()
                        IntArray(columns) { narrow[it] + ((room - narrow.sum()).toLong() * (wide[it] - narrow[it]) / spare).toInt() }
                    }
                    else -> IntArray(columns) { wide[it].coerceAtMost(maxOf(narrow[it], 170.dp.roundToPx())) }
                }
                val placed = cells.mapIndexed { i, cell -> cell.measure(Constraints.fixedWidth(widths[i % columns])) }
                val heights = rows.indices.map { r -> (0 until columns).maxOf { placed[r * columns + it].height } }
                val starts = heights.runningFold(0, Int::plus)
                tops = starts.dropLast(1)
                layout(maxOf(widths.sum(), 0), starts.last()) {
                    placed.forEachIndexed { i, cell -> cell.place(widths.take(i % columns).sum(), starts[i / columns]) }
                }
            }
        }
    }
}
