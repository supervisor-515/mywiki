package com.supervisor515.mywiki.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextDecoration
import com.supervisor515.mywiki.core.wiki.Fix
import com.supervisor515.mywiki.core.wiki.Trace
import com.supervisor515.mywiki.core.wiki.cleanTitle
import com.supervisor515.mywiki.core.wiki.delete
import com.supervisor515.mywiki.core.wiki.onlyIn
import com.supervisor515.mywiki.core.wiki.plain
import com.supervisor515.mywiki.core.wiki.redirect
import com.supervisor515.mywiki.core.wiki.suggest
import com.supervisor515.mywiki.core.wiki.traces

/** 문서를 지울 때, 그 문서를 가리키던 곳을 어떻게 할지 고른다. */
@Composable
internal fun RetireSheet(title: String) {
    val ui = ui
    val traces = remember(ui.wiki, title) { ui.wiki.traces(title) }
    val live = traces.doc?.takeUnless { it.gone }
    // 링크에 적힌 별칭이 아니라 원래 제목으로 보여 준다.
    val name = traces.doc?.title ?: title
    SheetTitle(if (live != null) "‘$name’ 문서를 지울까요?" else "‘$name’ 문서는 지금 없어요")
    Quiet(
        listOfNotNull(
            "문서 ${traces.links}개가 이 문서를 가리켜요.".takeIf { traces.links > 0 },
            "문서 ${traces.children.size}개의 상위 문서예요.".takeIf { traces.children.isNotEmpty() },
            "글에서 말하는 곳이 있어요.".takeIf { traces.links == 0 && traces.asks.isNotEmpty() },
        ).joinToString(" "),
    )
    ListRow("가리키는 곳도 정리하기", sub = "링크와 안내 문장을 치워요. 바꾸기 전에 보여 드려요") { ui.nav.open(Route.Retire(name)) }
    ListRow("다른 문서로 돌리기", sub = "가리키던 링크가 모두 고른 문서로 이어져요") { ui.nav.open(Sheet.Redirect(name)) }
    if (live != null) ListRow("문서만 지우기", sub = "빈 링크가 남아요. 같은 제목으로 다시 쓸 때 골라요") {
        ui.model.change("‘${live.title}’ 문서를 지웠어요", ui.nav::back) { now -> delete(live.id, now) }
    }
}

@Composable
internal fun RedirectSheet(title: String) {
    val ui = ui
    val wiki = ui.wiki
    val field = rememberTextFieldState()
    val name = field.text.toString()
    val own = remember(wiki, title) { wiki.traces(title).doc?.id }
    val choices = remember(wiki, name) {
        (if (cleanTitle(name).isNotEmpty()) wiki.suggest(name, 8).map { it.doc } else wiki.documents.sortedByDescending { it.updatedAt }.take(7))
            .distinctBy { it.id }.filter { it.id != own }
    }
    SheetTitle("어느 문서로 돌릴까요?")
    WikiField(field, "문서 제목", "문서 찾기", Modifier.screenPadding())
    Spacer(Modifier.height(Space.x2))
    choices.forEach { doc ->
        ListRow(doc.title, kind = RowKind.LINK) {
            ui.model.change("‘$title’ 링크를 ‘${doc.title}’ 문서로 돌렸어요", { ui.nav.replace(Route.Doc(doc.id)) }) { now -> redirect(title, doc.id, now) }
        }
    }
}

private enum class Choice { REMOVE, REWRITE, KEEP }

/** 가리키던 문장을 하나씩 보여 주고, 고른 대로 한 번에 치운다. */
@Composable
fun RetireScreen(title: String) {
    val ui = ui
    val wiki = ui.wiki
    val traces = remember(wiki, title) { wiki.traces(title) }
    val live = traces.doc?.takeUnless { it.gone }
    val only = remember(wiki, title) { traces.doc?.let(wiki::onlyIn).orEmpty() }
    val choices = remember(title) { mutableStateMapOf<Trace, Choice>() }
    val rewrites = remember(title) { mutableStateMapOf<Trace, String>() }
    val moving = remember(title) { mutableStateMapOf<String, Boolean>() }
    var asking by remember { mutableStateOf(false) }
    var asked by remember(title) { mutableStateOf(false) }
    val ask = {
        asking = true
        ui.model.askFixes(title) { fixes ->
            asking = false
            if (fixes != null) asked = true
            fixes?.forEach { (trace, fix) ->
                choices[trace] = when (fix) {
                    null -> Choice.KEEP
                    Fix.Remove -> Choice.REMOVE
                    is Fix.Rewrite -> Choice.REWRITE.also { rewrites[trace] = fix.text }
                }
            }
        }
        Unit
    }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = Space.x5)) {
            item {
                Quiet(
                    listOfNotNull(
                        "링크만 있는 줄처럼 뻔한 곳 ${traces.auto}군데는 알아서 치워요.".takeIf { traces.auto > 0 },
                        "이 문서를 상위 문서로 둔 문서 ${traces.children.size}개는 한 단계 위로 옮겨요.".takeIf { traces.children.isNotEmpty() },
                        "가리키는 곳이 없어요.".takeIf { traces.empty },
                    ).joinToString(" "),
                )
            }
            if (traces.asks.isNotEmpty()) {
                item {
                    SectionCap("확인할 문장 ${traces.asks.size}개")
                    val unsure = traces.asks.count { it !in choices }
                    Quiet(
                        when {
                            asked && unsure > 0 -> "AI가 고르지 못한 ${unsure}개는 직접 봐 주세요. 고르지 않으면 링크만 풀어요."
                            asked -> "AI가 고른 거예요. 마음에 안 드는 것만 바꿔 주세요."
                            else -> "고르지 않은 문장은 링크만 풀고 글은 그대로 둬요."
                        },
                    )
                    if (ui.model.tidying.connected && !asked) WikiButton(
                        if (asking) "AI가 읽고 있어요" else "AI에게 추천받기", Modifier.screenPadding().fillMaxWidth(), enabled = !asking, onClick = ask,
                    )
                }
                items(traces.asks) { trace ->
                    TraceRow(trace, choices[trace] ?: Choice.KEEP, rewrites[trace], trace in choices || !asked) { choices[trace] = it }
                }
            }
            if (only.isNotEmpty()) {
                item {
                    SectionCap("이 문서에만 있는 내용")
                    Quiet("다른 문서에서 찾지 못한 글이에요. 남길 것을 켜면 " + if (ui.model.tidying.connected) "AI가 알맞은 문서로 옮겨요." else "메모로 남겨 둬요.")
                }
                if (only.size > 3) item {
                    val all = only.all { moving[it] == true }
                    SwitchRow("모두 남기기", "${only.size}줄", all) { on -> only.forEach { moving[it] = on } }
                }
                items(only) { line -> SwitchRow(line, null, moving[line] == true) { moving[line] = it } }
            }
        }
        Foot {
            WikiButton("취소", Modifier.weight(1f), onClick = ui.nav::back)
            WikiButton(if (live != null) "지우고 정리하기" else "정리하기", Modifier.weight(1f), primary = true, enabled = !asking) {
                val fixes = choices.mapNotNull { (trace, choice) ->
                    when (choice) {
                        Choice.REMOVE -> trace to Fix.Remove
                        Choice.REWRITE -> rewrites[trace]?.let { trace to Fix.Rewrite(it) }
                        Choice.KEEP -> null
                    }
                }.toMap()
                ui.model.retire(title, fixes, only.filter { moving[it] == true }) {
                    // 이미 지운 제목이면 "만들어야 할 문서" 같은, 오기 전 목록으로 돌아간다.
                    if (live != null) ui.nav.root(Tab.HOME) else repeat(2) { ui.nav.back() }
                }
            }
        }
    }
}

@Composable
private fun TraceRow(trace: Trace, choice: Choice, rewrite: String?, sure: Boolean, onPick: (Choice) -> Unit) = Column(Modifier.screenPadding().padding(top = Space.x4)) {
    Row {
        Text(ui.wiki.byId[trace.docId]?.title.orEmpty(), Modifier.weight(1f), style = type.meta, color = colors.ink3)
        if (!sure) Text("직접 확인", style = type.meta, color = colors.accent)
    }
    Text(
        plain(trace.core), Modifier.padding(vertical = Space.x1), style = type.row,
        color = if (choice == Choice.KEEP) colors.ink else colors.ink3, textDecoration = if (choice == Choice.KEEP) null else TextDecoration.LineThrough,
    )
    if (choice == Choice.REWRITE && rewrite != null) Text(plain(rewrite), Modifier.padding(bottom = Space.x1), style = type.row, color = colors.added)
    Segments(listOfNotNull(Choice.REMOVE to "지우기", (Choice.REWRITE to "고치기").takeIf { rewrite != null }, Choice.KEEP to "두기"), choice, onPick)
}
