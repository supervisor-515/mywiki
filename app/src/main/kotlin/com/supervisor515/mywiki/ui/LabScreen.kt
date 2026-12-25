package com.supervisor515.mywiki.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.supervisor515.mywiki.core.tidy.Lab
import com.supervisor515.mywiki.core.tidy.LabResult
import com.supervisor515.mywiki.core.wiki.parseBlocks
import com.supervisor515.mywiki.core.wiki.parseSections
import com.supervisor515.mywiki.tidy.LabRunner
import java.util.Locale

/** 지어낸 메모 40개로 실제 ChatGPT의 품질을 재는 화면 */
@Composable
fun LabScreen(lab: LabRunner, share: (String) -> Unit) {
    val state by lab.state.collectAsStateWithLifecycle()
    val results = state.results
    var clearing by rememberSaveable { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Space.x6)) {
        item {
            Column(Modifier.screenPadding(), verticalArrangement = Arrangement.spacedBy(Space.x3)) {
                Text(
                    "지어낸 메모 ${Lab.cases.size}개를 예시 위키에 넣어 보고 품질을 재요. 내 위키는 바뀌지 않고, ChatGPT 사용량은 써요.",
                    style = type.bodyCompact, color = colors.ink2,
                )
                if (results.isNotEmpty()) Scores(results)
                state.problem?.let { Notice(it.message(), it.code) }
                val left = Lab.cases.size - results.size
                val running = state.running
                when {
                    running != null -> WikiButton("${running}번 정리하는 중. 멈추기", Modifier.fillMaxWidth(), onClick = lab::stop)
                    left > 0 -> WikiButton(if (left > 10) "10개 해 보기" else "남은 ${left}개 해 보기", Modifier.fillMaxWidth(), primary = true) { lab.run(10) }
                }
                if (results.isNotEmpty() && running == null) Row(horizontalArrangement = Arrangement.spacedBy(Space.x2)) {
                    WikiButton("처음부터 다시", Modifier.weight(1f)) { clearing = true }
                    WikiButton("결과 보내기", Modifier.weight(1f)) { share(Lab.report(results, state.model)) }
                }
            }
        }
        items(results.sortedBy { it.id }, key = { it.id }) { result -> Trial(result, lab::mark) }
    }
    if (clearing) WikiDialog("결과를 지우고 다시 할까요?", { clearing = false }) {
        DialogButtons {
            WikiButton("취소", Modifier.weight(1f)) { clearing = false }
            WikiButton("지우기", Modifier.weight(1f), primary = true) {
                clearing = false
                lab.clear()
            }
        }
    }
}

@Composable
private fun Scores(results: List<LabResult>) = Column(Modifier.fillMaxWidth().background(colors.fill, Corner).padding(horizontal = Space.x4, vertical = Space.x2)) {
    val seen = results.filter { it.better != null }
    listOf(
        "정리한 메모" to "${results.size} / ${Lab.cases.size}",
        "알맞은 자리" to "${results.count { it.placed }} / ${results.size}",
        "AI본 선호" to "${seen.count { it.better == true }} / ${seen.size}",
        "메모와 다름" to "${results.count { it.wrong }}개",
        "쓴 그대로 넣음" to "${results.count { it.asWritten }}개",
        "메모 하나에" to "%.1f번, 토큰 %,d개".format(Locale.KOREA, results.sumOf { it.calls } / results.size.toDouble(), results.sumOf { it.tokens } / results.size),
    ).forEach { (name, value) ->
        Row(Modifier.padding(vertical = Space.x1)) {
            Text(name, Modifier.weight(1f), style = type.support, color = colors.ink2)
            Text(value, style = type.support, color = colors.ink)
        }
    }
}

@Composable
private fun Trial(result: LabResult, mark: (LabResult) -> Unit) {
    val case = Lab.cases.find { it.id == result.id } ?: return
    Column(Modifier.screenPadding().padding(top = Space.x6)) {
        Text(
            "${case.id}번" + (if (result.placed) "" else ", 자리가 달라요") + if (result.asWritten) ", 쓴 그대로 넣었어요" else "",
            Modifier.semantics { heading() }, style = type.subsection, color = colors.ink,
        )
        Text(
            case.memo, Modifier.padding(vertical = Space.x2).fillMaxWidth().background(colors.fill, Corner).padding(Space.x4),
            style = type.bodyCompact, color = colors.ink,
        )
        result.pages.forEach { page ->
            Text(page.title + if (page.fresh) " (새 문서)" else "", Modifier.padding(top = Space.x2), style = type.item, color = colors.accent)
            parseSections(page.text).forEach { section ->
                if (section.title.isNotEmpty()) Text(section.title, Modifier.padding(top = Space.x2), style = type.subsection, color = colors.ink)
                parseBlocks(section.lines).forEach { BlockView(it, null, style = type.bodyCompact) }
            }
        }
        result.problems.forEach { Text(it, Modifier.padding(top = Space.x1), style = type.meta, color = colors.ink3) }
        FlowRow(Modifier.padding(top = Space.x2), horizontalArrangement = Arrangement.spacedBy(Space.x2)) {
            Chip("이게 나아요", result.better == true) { mark(result.copy(better = true)) }
            Chip("원문이 나아요", result.better == false) { mark(result.copy(better = false)) }
            Chip("메모와 달라요", result.wrong) { mark(result.copy(wrong = !result.wrong)) }
        }
    }
}
