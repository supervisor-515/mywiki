package com.supervisor515.mywiki.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.supervisor515.mywiki.R
import com.supervisor515.mywiki.core.wiki.DiffKind
import com.supervisor515.mywiki.core.wiki.DiffLine
import com.supervisor515.mywiki.core.wiki.Editor
import com.supervisor515.mywiki.core.wiki.diff
import com.supervisor515.mywiki.core.wiki.folded
import com.supervisor515.mywiki.core.wiki.units
import com.supervisor515.mywiki.data.RevisionHead
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun Editor.label() = when (this) {
    Editor.ME -> "나"
    Editor.AI -> "AI 정리"
    Editor.REVERT -> "되돌리기"
}

@Composable
private fun rememberHistory(docId: Long): List<RevisionHead> {
    val ui = ui
    val list by produceState(emptyList<RevisionHead>(), ui.wiki.byId[docId]?.rev) { value = ui.model.store.history(docId) }
    return list
}

@Composable
fun HistoryScreen(docId: Long) {
    val ui = ui
    val history = rememberHistory(docId)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Space.x6)) {
        item { Quiet("판을 누르면 바로 앞 판과 비교해요.") }
        items(history, key = { it.n }) { head ->
            if (head.n != history.first().n) Line(Modifier.screenPadding())
            Row(Modifier.padding(start = Space.x5, end = Space.x2)) {
                Row(
                    Modifier.weight(1f).clickable(role = Role.Button) { ui.nav.open(Route.Diff(docId, head.n - 1, head.n)) }
                        .padding(vertical = Space.x3),
                    horizontalArrangement = Arrangement.spacedBy(Space.x3),
                ) {
                    Text("r${head.n}", Modifier.widthIn(min = 30.dp), style = type.chip.copy(fontWeight = FontWeight.SemiBold), color = colors.ink)
                    Column {
                        Text(head.summary, style = type.row, color = colors.ink)
                        Row(horizontalArrangement = Arrangement.spacedBy(Space.x2)) {
                            Text(head.editor.label(), style = type.meta, color = colors.ink3)
                            Delta(head.delta)
                            Text("${ui.dates.short(head.at)} ${ui.dates.clock(head.at)}", style = type.meta, color = colors.ink3)
                        }
                    }
                }
                IconAction(R.drawable.ic_more, "r${head.n} 메뉴", Modifier.padding(top = Space.x1)) {
                    ui.nav.open(Sheet.RevisionMenu(docId, head.n))
                }
            }
        }
    }
}

@Composable
fun DiffScreen(route: Route.Diff) {
    val ui = ui
    val doc = ui.wiki.byId[route.docId] ?: return
    var before by rememberSaveable { mutableIntStateOf(route.before) }
    var after by rememberSaveable { mutableIntStateOf(route.after) }
    val history = rememberHistory(doc.id)
    val head = history.find { it.n == after }
    val lines by produceState<List<DiffLine>?>(null, before, after) {
        val store = ui.model.store
        val old = store.revision(doc.id, before)?.takeUnless { it.gone }?.content?.units().orEmpty()
        val new = store.revision(doc.id, after)?.takeUnless { it.gone }?.content?.units().orEmpty()
        value = withContext(Dispatchers.Default) { diff(old, new).folded() }
    }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = Space.x4)) {
            item {
                Row(Modifier.screenPadding().padding(bottom = Space.x3), horizontalArrangement = Arrangement.spacedBy(Space.x2)) {
                    RevisionPicker("이전", before, history, withNone = true, Modifier.weight(1f)) { before = it }
                    RevisionPicker("이후", after, history, withNone = false, Modifier.weight(1f)) { after = it }
                }
                head?.let {
                    Text(
                        "${it.summary} · ${it.editor.label()}", Modifier.screenPadding().padding(bottom = 10.dp),
                        style = type.support, color = colors.ink2,
                    )
                }
            }
            lines?.let { shown ->
                if (shown.isEmpty()) item { Quiet(if (before == after) "같은 판이에요." else "글은 그대로이고 각주나 제목, 링크만 바뀌었어요.") }
                items(shown) { DiffRowView(it) }
            }
        }
        Foot {
            if (after < doc.rev) {
                WikiButton("r${after}로 되돌리기", Modifier.weight(1f)) { ui.model.revert(doc.id, after, ui.nav::back) }
            } else {
                WikiButton("역사 보기", Modifier.weight(1f)) { ui.nav.open(Route.History(doc.id)) }
            }
            WikiButton("문서 보기", Modifier.weight(1f), primary = true) { ui.nav.open(Route.Doc(doc.id, changedAt = after)) }
        }
    }
}

@Composable
private fun DiffRowView(line: DiffLine) {
    val back = if (line.kind == DiffKind.ADDED) colors.mark else Color.Transparent
    Row(Modifier.fillMaxWidth().background(back).padding(end = Space.x5, top = Space.x2, bottom = Space.x2)) {
        val (sign, label) = when (line.kind) {
            DiffKind.SAME -> "" to null
            DiffKind.ADDED -> "+" to "추가"
            DiffKind.REMOVED -> "−" to "삭제"
        }
        Text(
            sign, Modifier.width(36.dp).clearAndSetSemantics { if (label != null) contentDescription = label },
            style = type.item, color = if (line.kind == DiffKind.ADDED) colors.added else colors.linkMissing, textAlign = TextAlign.Center,
        )
        if (line.skipped > 0) Text("그대로인 부분 ${line.skipped}줄", style = type.support, color = colors.ink3)
        else Text(
            line.text, style = type.row.copy(textDecoration = if (line.kind == DiffKind.REMOVED) TextDecoration.LineThrough else null),
            color = if (line.kind == DiffKind.REMOVED) colors.ink2 else colors.ink,
        )
    }
}

@Composable
private fun RevisionPicker(
    label: String, selected: Int, history: List<RevisionHead>, withNone: Boolean, modifier: Modifier, onPick: (Int) -> Unit,
) {
    val ui = ui
    var open by remember { mutableStateOf(false) }
    fun name(n: Int) = history.find { it.n == n }?.let { "r$n · ${ui.dates.compact(it.at)}" } ?: "문서 없음"
    Column(modifier) {
        Text(label, style = type.meta, color = colors.ink3)
        Box {
            Box(
                Modifier.fillMaxWidth().heightIn(min = Space.touch).clip(Corner).background(colors.fill)
                    .clickable(role = Role.DropdownList, onClickLabel = "$label 판 고르기") { open = true }.padding(horizontal = 14.dp),
                contentAlignment = Alignment.CenterStart,
            ) { Text(name(selected), style = type.row, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            DropdownMenu(open, { open = false }, containerColor = colors.sheet) {
                ((if (withNone) listOf(0) else emptyList()) + history.map { it.n }.reversed()).forEach { n ->
                    DropdownMenuItem(
                        { Text(name(n), style = type.row, color = if (n == selected) colors.accent else colors.ink) },
                        { open = false; onPick(n) },
                    )
                }
            }
        }
    }
}
