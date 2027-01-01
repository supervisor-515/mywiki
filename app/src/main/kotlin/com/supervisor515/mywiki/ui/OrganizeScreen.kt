package com.supervisor515.mywiki.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.supervisor515.mywiki.core.tidy.EDITED_MEANWHILE
import com.supervisor515.mywiki.core.tidy.PROMPT_VERSION
import com.supervisor515.mywiki.core.wiki.Document
import com.supervisor515.mywiki.core.wiki.Wiki
import com.supervisor515.mywiki.data.TidyJob

/** 아직 새 형식으로 정리하지 않은 문서. 한 번 정리한 문서는 되돌렸거나 정리 방식이 바뀌었어도 다시 권하지 않는다. */
internal fun Wiki.unorganized(jobs: Map<Long, TidyJob>): List<Document> = documents.filter { doc ->
    val job = jobs[-doc.id]
    val report = job?.report
    val done = job?.state == TidyJob.State.DONE && report != null &&
        (report.items.isNotEmpty() || report.prompt == PROMPT_VERSION && report.problems.isEmpty() && report.kept.isEmpty())
    !doc.locked && !done && job?.state != TidyJob.State.QUEUED
}

/** 문서를 하나씩 새 형식으로 다시 짜게 하고, 어디까지 했는지 보여 준다. */
@Composable
fun OrganizeScreen() {
    val ui = ui
    val model = ui.model
    val jobs by model.jobs.collectAsStateWithLifecycle()
    val status by model.tidying.status.collectAsStateWithLifecycle()
    val rows = jobs.values.filter { it.task.organize && ui.wiki.byId[it.task.docId]?.gone == false }
        .sortedWith(compareBy({ it.task.memoId != status.memoId }, { it.state != TidyJob.State.QUEUED }, { it.task.docId }))
    val queued = rows.count { it.state == TidyJob.State.QUEUED }
    val left = ui.wiki.unorganized(jobs)
    val live = rows.count { it.report?.live?.isNotEmpty() == true }
    var undoing by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = Space.x5)) {
            item {
                Column(Modifier.screenPadding()) {
                    Text(
                        when {
                            queued > 0 && status.hold != null -> "${queued}개 남았어요. ${status.hold.reason()}"
                            queued > 0 -> "문서를 정리하고 있어요. ${queued}개 남았어요."
                            left.isEmpty() -> "정리할 문서가 없어요."
                            else -> "정리할 문서가 ${left.size}개 있어요."
                        },
                        style = type.subsection, color = colors.ink,
                    )
                    Text(
                        "개요, 정보상자, 표, 문서끼리의 링크와 분류를 새로 갖춰요. 내용이 틀어진 단락만 원래 글로 두고 나머지는 모두 반영해요.",
                        Modifier.padding(top = Space.x2), style = type.bodyCompact, color = colors.ink2,
                    )
                    Text(
                        if (!model.tidying.connected) "먼저 설정에서 ChatGPT를 연결해 주세요."
                        else "문서 하나에 ChatGPT를 두세 번 쓰고, 긴 문서일수록 토큰이 많이 들어요. 한도에 닿으면 쉬었다가 이어서 하고, 앱을 나가도 계속돼요.",
                        Modifier.padding(top = Space.x2, bottom = Space.x3), style = type.support, color = colors.ink2,
                    )
                }
            }
            items(rows, key = { it.task.memoId }) { job -> OrganizeRow(job, status.memoId == job.task.memoId) }
        }
        Foot {
            when {
                queued > 0 -> {
                    WikiButton("그만두기", Modifier.weight(1f), onClick = model::stopOrganizing)
                    if (status.hold != null) WikiButton("다시 시도", Modifier.weight(1f), primary = true, onClick = model::retryTidying)
                }
                left.isNotEmpty() && model.tidying.connected -> {
                    if (left.size > 3) WikiButton("짧은 3개만 먼저", Modifier.weight(1f)) { model.organize(left.sortedBy { it.content.size }.take(3).map { it.id }) }
                    WikiButton("${left.size}개 정리하기", Modifier.weight(1f), primary = true) { model.organize(left.map { it.id }) }
                }
            }
            if (queued == 0 && live > 1 && left.size <= 3) WikiButton("모두 되돌리기", Modifier.weight(1f)) { undoing = true }
        }
    }
    if (undoing) WikiDialog("정리한 문서 ${live}개를 되돌릴까요?", { undoing = false }) {
        Text("새 형식으로 정리하기 전의 글로 돌아가요. 그 뒤에 고친 문서는 그대로 둬요.", style = type.bodyCompact, color = colors.ink2)
        DialogButtons {
            WikiButton("취소", Modifier.weight(1f)) { undoing = false }
            WikiButton("모두 되돌리기", Modifier.weight(1f), primary = true) {
                undoing = false
                model.undoOrganized()
            }
        }
    }
}

@Composable
private fun OrganizeRow(job: TidyJob, running: Boolean) {
    val ui = ui
    val doc = ui.wiki.byId[job.task.docId] ?: return
    val report = job.report
    val item = report?.live?.firstOrNull()
    val stuck = report?.kept.orEmpty()
    var why by rememberSaveable { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        ListRow(
            doc.title, Modifier.weight(1f), kind = RowKind.LINK,
            sub = when {
                running -> "정리하는 중"
                job.state == TidyJob.State.QUEUED -> "기다림"
                job.state == TidyJob.State.FAILED -> "정리하지 못해서 그대로 두었어요 (${job.problem})"
                item != null && stuck.isNotEmpty() -> "정리함. 단락 ${stuck.size}개는 원래 글로 두었어요"
                item != null -> "정리함. 누르면 바뀐 곳을 봐요"
                job.report?.undone == true -> "되돌림"
                report?.problems == listOf(EDITED_MEANWHILE) -> "정리하는 사이에 직접 고쳐서 그대로 두었어요"
                stuck.isNotEmpty() || report?.problems?.isNotEmpty() == true -> "바뀐 단락이 모두 검사에 걸려서 그대로 두었어요"
                else -> "고칠 것이 없었어요"
            },
        ) { ui.nav.open(if (item != null) Route.Diff(doc.id, item.n - 1, item.n) else Route.Doc(doc.id)) }
        if (stuck.isNotEmpty() || report?.problems?.isNotEmpty() == true) TextAction(
            "이유", Modifier.padding(end = Space.x3).semantics { contentDescription = "${doc.title} 이유 보기" }, color = colors.ink2, style = type.support,
        ) { why = true }
        if (item != null) TextAction(
            "되돌리기", Modifier.padding(end = Space.x3).semantics { contentDescription = "${doc.title} 되돌리기" }, color = colors.ink2, style = type.support,
        ) { ui.undoTidy(job.task.memoId, job, setOf(doc.id)) }
    }
    if (why && report != null) WikiDialog("원래 글로 둔 까닭", { why = false }) {
        Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
            stuck.forEach {
                Text(it.section.ifEmpty { "첫머리" }, style = type.bodyCompact, color = colors.ink)
                Text(it.why.forReader(doc.title), Modifier.padding(bottom = Space.x3), style = type.support, color = colors.ink2)
            }
            if (report.problems.isNotEmpty()) Text(if (item != null) "확인해 볼 곳" else "걸린 곳", style = type.bodyCompact, color = colors.ink)
            report.problems.forEach { Text(it.forReader(doc.title), Modifier.padding(bottom = Space.x2), style = type.support, color = colors.ink2) }
            if (report.tokens > 0) Text("쓴 토큰 ${"%,d".format(report.tokens)}", style = type.support, color = colors.ink2)
        }
        DialogButtons { WikiButton("닫기", Modifier.weight(1f), primary = true) { why = false } }
    }
}

private val MARK = Regex("""\[\^\d+]""")

/** AI에게 고치라고 적은 말에서 읽는 사람에게 필요 없는 부분을 뺀다. */
internal fun String.forReader(title: String) = removePrefix("‘$title’: ")
    .removeSuffix(" 계산한 값이면 sums에 식을 적는다.").removeSuffix(" 되살려라.").replace("메모에 없는", "원래 글에 없는")
    .replace(MARK, "메모")

/** 고른 zip을 정말 넣을지 묻는다. */
@Composable
fun ImportDialog() {
    val ui = ui
    val bundle = ui.model.bundle.collectAsStateWithLifecycle().value ?: return
    val close = { ui.model.bundle.value = null }
    val preview = bundle.preview
    WikiDialog("문서 ${preview.added + preview.replaced}개를 넣을까요?", close) {
        val notes = listOfNotNull(
            "글은 그대로 두고, 폴더는 분류로 바꿔요. AI는 쓰지 않아요.",
            "있던 문서 ${preview.replaced}개는 zip의 글로 바꿔요. 지금 글은 역사에 남아요.".takeIf { preview.replaced > 0 },
            "똑같은 글이 이미 있는 ${preview.same}개는 건너뛰어요.".takeIf { preview.same > 0 },
            "수정을 금지한 ${preview.locked.size}개는 건너뛰어요.".takeIf { preview.locked.isNotEmpty() },
            "글이 아니거나 너무 긴 파일 ${bundle.skipped.size}개는 넣지 않아요: ${bundle.skipped.take(3).joinToString { it.substringAfterLast('/') }}".takeIf { bundle.skipped.isNotEmpty() },
        )
        notes.forEach { Text(it, Modifier.padding(bottom = Space.x2), style = type.bodyCompact, color = colors.ink2) }
        DialogButtons {
            WikiButton("취소", Modifier.weight(1f), onClick = close)
            WikiButton("넣기", Modifier.weight(1f), primary = true) { ui.model.importBundle { ui.nav.open(Route.AllDocuments()) } }
        }
    }
}
