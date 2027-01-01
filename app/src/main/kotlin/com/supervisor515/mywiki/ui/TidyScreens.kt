package com.supervisor515.mywiki.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.supervisor515.mywiki.R
import com.supervisor515.mywiki.TidyPrefs
import com.supervisor515.mywiki.core.tidy.TidyMode
import com.supervisor515.mywiki.core.tidy.TidyStep
import com.supervisor515.mywiki.core.tidy.TidyTask
import com.supervisor515.mywiki.core.tidy.Tone
import com.supervisor515.mywiki.core.tidy.withoutJokes
import com.supervisor515.mywiki.core.wiki.Block
import com.supervisor515.mywiki.core.wiki.LineKind
import com.supervisor515.mywiki.core.wiki.kinds
import com.supervisor515.mywiki.core.github.commitRepo
import com.supervisor515.mywiki.core.wiki.Memo
import com.supervisor515.mywiki.core.wiki.Section
import com.supervisor515.mywiki.core.wiki.Wiki
import com.supervisor515.mywiki.core.wiki.isJoke
import com.supervisor515.mywiki.core.wiki.photoIn
import com.supervisor515.mywiki.core.wiki.plain
import com.supervisor515.mywiki.core.wiki.plainLine
import com.supervisor515.mywiki.core.wiki.sentences
import com.supervisor515.mywiki.data.Draft
import com.supervisor515.mywiki.data.RevisionHead
import com.supervisor515.mywiki.data.TidyJob
import com.supervisor515.mywiki.tidy.Hold
import com.supervisor515.mywiki.tidy.TidyStatus

internal val STEPS = listOf("알맞은 문서를 찾는 중", "커밋 글로 모자란 코드를 더 보는 중", "필요한 단락만 읽고 고치는 중", "메모와 다른 내용이 없는지 확인하는 중")

val MODES = listOf(
    Triple(TidyMode.AUTO, "알아서", "글과 표로 엮어서 알맞은 단락에 넣어요"),
    Triple(TidyMode.SERIOUS, "진지하게", "농담을 켜 두었어도 넣지 않아요"),
    Triple(TidyMode.SPELL, "맞춤법만", "문장은 그대로 두고 맞춤법만 고쳐요"),
    Triple(TidyMode.RAW, "원문 그대로", "알맞은 문서에 넣기만 해요"),
)

fun TidyMode.label() = MODES.first { it.first == this }.second

val TONES = listOf(
    Triple(Tone.MILD, "넣지 않기", "쌀뜨물을 넣으면 국물이 진해진다."),
    Triple(Tone.NORMAL, "조금", "쌀뜨물을 넣으면 국물이 진해진다. ~~버리려던 물의 화려한 복귀~~"),
    Triple(Tone.SPICY, "많이", "쌀뜨물을 넣으면 국물이 진해진다. ~~버리려던 물의 화려한 복귀~~ ~~하수구는 이 소식을 접하고 말을 아꼈다~~"),
)

/** 정리한 결과를 볼 화면. 메모가 없는 일이면 문서를 연다. */
fun resultRoute(memoId: Long): Route = when (val docId = TidyTask.docOf(memoId)) {
    null -> Route.Saved(memoId)
    -memoId -> Route.Organize
    else -> Route.Doc(docId)
}

/** 메모가 아니라 AI에게 시킨 말. 원본 메모로 보여 주지 않는다. */
fun Map<Long, TidyJob>.orders(): Set<Long> = values.filter { it.task.request || it.task.research }.mapTo(HashSet()) { it.task.memoId }

/** 정리한 결과를 한 줄로 */
fun TidyJob.headline(wiki: Wiki): String {
    val repo = wiki.memoById[task.memoId]?.takeIf { task.wrong == null }?.let { commitRepo(it.text) }?.substringAfter('/')
    val report = report
    val first = report?.items?.firstOrNull()
    val title = first?.let { wiki.byId[it.docId]?.title }
    return when {
        task.request && report?.undone != true -> if (first == null) "‘${task.target}’ 문서를 고치지 않았어요" else if (report.problems.isEmpty()) "‘$title’ 문서를 말한 대로 고쳤어요" else "‘$title’ 문서를 일부만 고쳤어요"
        task.edit && report?.undone != true -> if (first == null) "‘${task.target}’ 문서에서 더 고칠 것이 없었어요" else "‘$title’ 문서에서 고친 곳을 정리했어요"
        report == null -> "메모를 정리하지 못했어요"
        first == null && task.research -> "조사했지만 문서는 고치지 않았어요"
        task.research && !report.undone -> if (first?.fresh == true) "조사해서 ‘$title’ 문서를 만들었어요" else "조사한 내용으로 ‘$title’ 문서를 채웠어요"
        report.undone -> "되돌렸어요"
        first == null && repo != null && report.looked && report.problems.isEmpty() -> "$repo 코드를 봤지만 더 채울 것이 없었어요"
        first == null && repo != null -> "$repo 커밋을 정리하지 못했어요"
        repo != null -> if (first?.fresh == true) "$repo 커밋으로 ‘$title’ 문서를 만들었어요" else "$repo 커밋을 ‘$title’ 문서에 정리했어요"
        first == null && task.wrong != null -> "더 고칠 곳이 없었어요"
        first == null -> "문서에 넣지 않았어요"
        task.wrong != null -> if (report.items.size == 1) "‘$title’ 문서의 같은 내용도 바로잡았어요" else "문서 ${report.items.size}개의 같은 내용도 바로잡았어요"
        report.asWritten -> "원문을 그대로 두었어요"
        report.items.size > 1 -> "메모 하나로 문서 ${report.items.size}개가 자랐어요"
        first.fresh -> "‘$title’ 문서를 만들었어요"
        else -> "‘$title’ 문서에 보탰어요"
    }
}

/** 끝났다고 알릴 말. 알릴 것이 없으면 null */
fun TidyJob.news(wiki: Wiki, jobs: Map<Long, TidyJob>): String? = when {
    // 문서를 다시 짜는 일은 하나하나 알리지 않고 모두 끝났을 때만 알린다.
    task.organize -> "문서 정리를 마쳤어요".takeIf { jobs.values.none { it.task.organize && it.state == TidyJob.State.QUEUED } }
    (task.wrong != null || task.edit) && report?.items.isNullOrEmpty() -> null
    else -> headline(wiki)
}

internal fun Hold?.reason() = when (this) {
    Hold.OFFLINE -> "인터넷이 연결되면 정리할게요."
    Hold.SIGNED_OUT -> "ChatGPT를 연결하면 정리할게요."
    Hold.NOT_ALLOWED -> "앱에서 ChatGPT 요금제를 쓰도록 허용하면 정리할게요."
    Hold.USAGE_LIMIT -> "ChatGPT 사용 한도에 닿았어요. 다시 쓸 수 있을 때 정리할게요."
    Hold.TEMPORARY -> "지금은 ChatGPT에 연결할 수 없어요. 잠시 뒤 다시 해 볼게요."
    null -> "앞선 메모를 먼저 정리하고 있어요."
}

/** 대문 맨 위에서 정리가 어떻게 되고 있는지 알린다. */
@Composable
fun TidyBanner() {
    val ui = ui
    val model = ui.model
    val status by model.tidying.status.collectAsStateWithLifecycle()
    val jobs by model.jobs.collectAsStateWithLifecycle()
    val (documents, memos) = jobs.values.filter { it.state == TidyJob.State.QUEUED }.partition { it.task.organize }
    if (documents.isEmpty() && memos.isEmpty()) return
    val running = status.memoId
    // 메모가 먼저다. 메모가 없을 때만 문서 정리를 알린다.
    val organizing = memos.isEmpty()
    Column(Modifier.screenPadding().padding(vertical = Space.x2).fillMaxWidth().background(colors.fill, Corner).padding(start = Space.x2, top = Space.x3, bottom = Space.x1)) {
        Text(
            when {
                organizing && status.hold == null -> "문서를 새 형식으로 정리하고 있어요. ${documents.size}개 남았어요."
                organizing -> "정리할 문서가 ${documents.size}개 남았어요. ${status.hold.reason()}"
                status.hold == null && running != null -> (if (jobs[running]?.task?.edit == true) "직접 고친 곳을" else "메모를") + " 정리하고 있어요. ${STEPS[status.step.ordinal]}"
                else -> "메모 ${memos.size}개는 저장했어요. ${status.hold.reason()}"
            },
            Modifier.padding(start = Space.x2, end = Space.x4).semantics { liveRegion = LiveRegionMode.Polite }, style = type.support, color = colors.ink,
        )
        Row {
            when (status.hold) {
                null -> if (organizing) TextAction("진행 보기", style = type.support) { ui.nav.open(Route.Organize) }
                else if (running != null && running > 0) TextAction("메모 보기", style = type.support) { ui.nav.open(Route.Saved(running)) }
                Hold.SIGNED_OUT, Hold.NOT_ALLOWED -> TextAction("연결하기", style = type.support) { ui.nav.root(Tab.SETTINGS) }
                else -> TextAction("다시 시도", style = type.support, onClick = model::retryTidying)
            }
            if (status.hold == Hold.USAGE_LIMIT) {
                val open = LocalUriHandler.current
                TextAction("Manage usage", style = type.support) { open.openUri(USAGE_URL) }
            }
        }
    }
}

/** 완료를 누른 뒤. 정리하는 동안과 끝난 뒤의 결과를 같은 자리에서 보여 준다. */
@Composable
fun SavedScreen(memoId: Long) {
    val ui = ui
    val jobs by ui.model.jobs.collectAsStateWithLifecycle()
    val status by ui.model.tidying.status.collectAsStateWithLifecycle()
    val memo = ui.wiki.memoById[memoId] ?: return
    val job = jobs[memoId]
    // GitHub 커밋 화면에서 하나씩 눌러 보던 중이면 그 목록으로 돌아간다.
    val listed = ui.nav.state.stack.let { it.getOrNull(it.lastIndex - 1)?.route == Route.Commits }
    val home = { if (listed) ui.nav.back() else ui.nav.root(Tab.HOME) }
    BackHandler(onBack = home)
    Column(Modifier.fillMaxSize()) {
        TopBar(icon = R.drawable.ic_close, iconLabel = "닫기", onIcon = home)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = Space.x5)) {
            when (job?.state) {
                null -> {
                    Title("메모를 저장했어요")
                    Lead(if (memo.waiting) "아직 문서에 넣지 않았어요." else "문서에 넣었어요.")
                }
                TidyJob.State.QUEUED -> if (status.memoId == memoId) {
                    Title(if (job.task.research) "‘${job.task.target}’ 문서를 조사하고 있어요" else if (job.task.request) "‘${job.task.target}’ 문서를 고치고 있어요" else if (job.task.edit) "‘${job.task.target}’ 문서에서 고친 곳을 정리하고 있어요" else "메모를 정리하고 있어요")
                    Steps(status.step.ordinal, job.task.research, commitRepo(memo.text) != null)
                } else {
                    Title(if (job.task.request) "고칠 차례를 기다려요" else "메모를 저장했어요")
                    Lead(status.hold.reason())
                }
                TidyJob.State.FAILED -> {
                    Title(if (job.task.research) "조사하지 못했어요" else if (job.task.request) "‘${job.task.target}’ 문서를 고치지 못했어요" else "메모를 정리하지 못했어요")
                    Lead(if (job.problem == "no_section") "고르신 단락을 찾지 못했어요. 문서는 그대로예요." else if (job.problem == "no_sources") "출처가 있는 내용을 찾지 못했어요. 문서는 그대로예요. 조사할 것을 더 자세히 적어 보세요." else if (job.task.research || job.task.request) "문서는 그대로예요. 다시 해도 안 되면 아래 코드를 알려 주세요." else "메모는 쓴 그대로 있어요. 다시 해도 안 되면 아래 코드를 알려 주세요.")
                    job.problem?.let { Text(it, Modifier.screenPadding(), style = type.meta, color = colors.ink3) }
                }
                TidyJob.State.DONE -> {
                    Title(job.headline(ui.wiki))
                    if (commitRepo(memo.text) != null && job.report?.problems.orEmpty().isNotEmpty()) {
                        Lead(if (job.report?.items.isNullOrEmpty()) "확인되지 않는 내용이 섞여서 문서는 그대로 두었어요." else "확인되지 않는 단락은 빼고 넣었어요.")
                    }
                    if (job.task.request && job.report?.problems.orEmpty().isNotEmpty()) {
                        Lead(if (job.report?.items.isNullOrEmpty()) "말한 것과 다르게 고쳐질 수 있어서 문서는 그대로 두었어요. 조금 더 자세히 말해 보세요." else "고치지 못한 곳: " + job.report.problems.joinToString("\n") { it.forReader(job.task.target.orEmpty()) })
                    }
                    if (job.report?.asWritten == true && !job.report.undone) Lead("다듬은 글이 메모와 달라질 수 있어서, 쓴 그대로 넣었어요. 문서의 옛 내용과 다르면 이 메모가 최신이에요.")
                    if (job.task.research && job.report?.problems.orEmpty().isNotEmpty()) Lead(if (job.report?.items.isNullOrEmpty()) "출처로 확인되지 않는 내용이 섞여서 반영하지 않았어요." else "출처로 확인되지 않는 곳은 빼고 넣었어요.")
                }
            }
            MemoBox(memo, Modifier.screenPadding().padding(top = Space.x4, bottom = Space.x2))
            if (job?.state == TidyJob.State.DONE) Outcome(memo, job)
        }
        SavedFoot(memo, job, status, if (listed) "돌아가기" else "대문으로 가기", home)
    }
}

@Composable
private fun Title(text: String) = Text(
    text, Modifier.screenPadding().semantics { heading(); liveRegion = LiveRegionMode.Polite }, style = type.screenTitle, color = colors.ink,
)

@Composable
private fun Lead(text: String) =
    Text(text, Modifier.screenPadding().padding(top = Space.x2), style = type.row, color = colors.ink2)

@Composable
private fun Steps(now: Int, research: Boolean, commits: Boolean) = Column(Modifier.screenPadding().padding(top = Space.x3)) {
    STEPS.forEachIndexed { i, step ->
        if (i == TidyStep.LOOK.ordinal && !commits) return@forEachIndexed
        Row(
            Modifier.heightIn(min = 34.dp).semantics(mergeDescendants = true) { stateDescription = if (i < now) "끝남" else if (i == now) "하는 중" else "기다림" },
            horizontalArrangement = Arrangement.spacedBy(Space.x2), verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                if (i < now) WikiIcon(R.drawable.ic_check, colors.accent, Modifier.size(18.dp))
                else Box(Modifier.size(8.dp).background(if (i == now) colors.accent else colors.line, CircleShape))
            }
            Text(if (research && i == 0) "웹에서 찾는 중" else step, style = if (i == now) type.item else type.row, color = if (i == now) colors.ink else colors.ink3)
        }
    }
}

@Composable
private fun Outcome(memo: Memo, job: TidyJob) {
    val ui = ui
    val report = job.report ?: return
    report.items.forEach { item ->
        val title = ui.wiki.byId[item.docId]?.title ?: return@forEach
        if (item.undone) {
            Text("$title, 되돌림", Modifier.screenPadding().padding(vertical = 13.dp), style = type.row, color = colors.ink3)
            return@forEach
        }
        val head by produceState<RevisionHead?>(null, item) { value = ui.model.store.history(item.docId).find { it.n == item.n } }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { head?.let { Change(it, openDiff = true) } }
            if (report.items.size > 1) TextAction(
                "되돌리기", Modifier.padding(end = Space.x3).semantics { contentDescription = "$title 되돌리기" }, color = colors.ink2, style = type.support,
            ) { ui.undoTidy(memo.id, job, setOf(item.docId)) }
        }
    }
    val target = report.items.firstOrNull()?.let { ui.wiki.byId[it.docId] }
    if (report.redirects.isNotEmpty() && !report.undone && target != null) {
        Note(report.redirects.joinToString(", ") { "‘$it’" } + " 제목으로 찾아도 넘어오게 했어요")
    }
    if (report.read > 0) Note("단락 ${report.read}개를 읽고 토큰 ${"%,d".format(report.tokens)}개를 썼어요")
    if (report.skipped.isNotEmpty()) Note(report.skipped.joinToString(", ") + " 문서는 AI 수정 금지라서 고치지 않았어요")
    if (target != null && !target.gone && target.content.categories.isEmpty()) {
        ListRow("분류를 정하지 못했어요", sub = "분류 대기에 두었어요", trailing = "분류 고르기") { ui.nav.open(Sheet.Categories(target.id)) }
    }
}

@Composable
private fun Note(text: String) = Text(text, Modifier.screenPadding().padding(top = Space.x3), style = type.support, color = colors.ink2)

/** 정리한 뒤에 다시 고친 문서가 있으면 먼저 묻는다. */
internal fun WikiUi.undoTidy(memoId: Long, job: TidyJob, docIds: Set<Long>) {
    val changed = job.report?.changedSince(wiki).orEmpty().filter { it.docId in docIds }
    if (changed.isEmpty()) model.undoTidy(memoId, docIds) else nav.open(Sheet.Conflict(memoId, docIds.toList()))
}

@Composable
private fun SavedFoot(memo: Memo, job: TidyJob?, status: TidyStatus, away: String, home: () -> Unit) {
    val ui = ui
    val model = ui.model
    val report = job?.report
    val queued = job?.state == TidyJob.State.QUEUED
    Column {
        Foot {
            when {
                queued && status.memoId == memo.id -> {}
                queued && (status.hold == Hold.SIGNED_OUT || status.hold == Hold.NOT_ALLOWED) ->
                    WikiButton("연결하기", Modifier.weight(1f)) { ui.nav.root(Tab.SETTINGS) }
                queued && status.hold != null -> WikiButton("다시 시도", Modifier.weight(1f), onClick = model::retryTidying)
                queued -> {}
                (job?.task?.research == true || job?.task?.request == true) && report?.live.orEmpty().isEmpty() ->
                    WikiButton(if (job.task.request) "다시 고치기" else "다시 조사하기", Modifier.weight(1f)) { model.tidy(listOf(memo.id)) }
                memo.waiting -> {
                    WikiButton("문서에 넣기", Modifier.weight(1f)) { ui.nav.open(Sheet.Place(memo.id)) }
                    WikiButton(if (job == null) "정리하기" else "다시 정리하기", Modifier.weight(1f)) { model.tidy(listOf(memo.id)) }
                }
                report != null && report.live.isNotEmpty() ->
                    WikiButton(if (report.live.size == 1) "되돌리기" else "모두 되돌리기", Modifier.weight(1f)) {
                        ui.undoTidy(memo.id, job, report.live.mapTo(HashSet()) { it.docId })
                    }
            }
            if (!memo.waiting || queued) WikiButton(if (queued) away else "확인", Modifier.weight(1f), primary = true, onClick = home)
        }
        if (queued && status.memoId == memo.id) Text(
            "나가도 정리는 계속돼요", Modifier.fillMaxWidth().padding(bottom = Space.x3),
            style = type.support, color = colors.ink2, textAlign = TextAlign.Center,
        )
    }
}

@Composable
fun ConflictSheet(memoId: Long, docIds: List<Long>) {
    val ui = ui
    val jobs by ui.model.jobs.collectAsStateWithLifecycle()
    val report = jobs[memoId]?.report ?: return
    val changed = report.changedSince(ui.wiki).filter { it.docId in docIds }
    val rest = docIds - changed.mapTo(HashSet()) { it.docId }
    val close = { ui.nav.open(null) }
    SheetTitle("정리한 뒤에 고친 문서가 있어요")
    Quiet("되돌리면 그 뒤에 고친 내용도 함께 사라져요. 역사에는 남아요.")
    changed.forEach { item ->
        val doc = ui.wiki.byId[item.docId] ?: return@forEach
        ListRow(doc.title, trailing = "그 뒤 바뀐 곳") { ui.nav.open(Route.Diff(doc.id, item.n, doc.rev)) }
    }
    if (rest.isNotEmpty()) SheetButton("이 문서는 두고 되돌리기") { ui.model.undoTidy(memoId, rest.toSet(), close) }
    WikiButton(
        if (docIds.size == 1) "그래도 되돌리기" else "모두 되돌리기", Modifier.screenPadding().padding(top = Space.x2).fillMaxWidth(),
    ) { ui.model.undoTidy(memoId, docIds.toSet(), close) }
}

/** 하나를 고르는 목록. 큰 글씨로 이름, 그 아래 설명 */
@Composable
fun <T> Options(options: List<Triple<T, String, String>>, selected: T, onSelect: (T) -> Unit) = Column(Modifier.selectableGroup()) {
    options.forEach { (value, name, about) ->
        val on = value == selected
        Row(
            Modifier.screenPadding().padding(vertical = Space.x1).fillMaxWidth().clip(Corner)
                .border(if (on) 2.dp else 1.dp, if (on) colors.accent else colors.line, Corner)
                .selectable(on, role = Role.RadioButton) { onSelect(value) }.padding(horizontal = Space.x4, vertical = Space.x3),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(name, style = type.item, color = colors.ink)
                if (about.isNotEmpty()) WikiText(about, style = type.support, color = colors.ink2)
            }
            if (on) WikiIcon(R.drawable.ic_check, colors.accent)
        }
    }
}

@Composable
fun ModeSheet(default: TidyMode) {
    val model = ui.model
    val nav = ui.nav
    val drafts by model.drafts.collectAsStateWithLifecycle()
    val draft = drafts?.get(Draft.NEW) ?: Draft()
    SheetTitle("정리 방식")
    Options(MODES, draft.mode ?: default) { mode ->
        model.setDraft(Draft.NEW, (model.drafts.value?.get(Draft.NEW) ?: Draft()).copy(mode = mode))
        nav.open(null)
    }
}

/** 고칠 수 있는 문장과 표의 줄 */
private fun Section.said(): List<String> = lines.zip(lines.kinds())
    .filter { (_, kind) -> kind == LineKind.PROSE || kind == LineKind.QUOTE || kind == LineKind.ROW }
    .flatMap { sentences(it.first) }.filter { plainLine(it).isNotEmpty() }

/** 단락 하나를 다듬는 여러 방법 */
@Composable
fun SectionSheet(docId: Long, index: Int) {
    val ui = ui
    val nav = ui.nav
    val doc = ui.wiki.byId[docId] ?: return
    val section = doc.sections.getOrNull(index) ?: return
    var shortening by remember { mutableStateOf(false) }
    val parts = section.said()
    SheetTitle("${section.number} ${section.title}")
    ListRow("직접 고치기") {
        ui.model.startEditing(docId, index)
        nav.open(Route.Edit(docId))
    }
    if (parts.any { !isJoke(it) }) ListRow("사실이 틀려요", sub = "맞는 내용을 적으면 근거로 남겨요") { nav.open(Sheet.Fact(docId, index)) }
    if (parts.any(::isJoke)) ListRow("농담 빼기") {
        ui.model.change("농담을 뺐어요", { nav.open(null) }) { now -> withoutJokes(docId, index, now) }
    }
    if (ui.model.tidying.connected && !doc.locked) ListRow("AI에게 고쳐 달라고 하기", sub = "이 단락에서 말한 것만 고쳐요") { nav.open(Sheet.Ask(docId, index)) }
    if (ui.model.tidying.connected && !doc.locked && parts.count { !isJoke(it) } > 1) {
        ListRow(if (shortening) "줄이는 중" else "짧게 줄이기", sub = "숫자와 날짜는 그대로 두고 문장만 줄여요") {
            if (!shortening) {
                shortening = true
                ui.model.shorten(docId, index) {
                    shortening = false
                    if (nav.sheet == Sheet.Section(docId, index)) nav.open(null)
                }
            }
        }
    }
}

@Composable
fun FactSheet(docId: Long, index: Int) {
    val ui = ui
    val doc = ui.wiki.byId[docId] ?: return
    val section = doc.sections.getOrNull(index) ?: return
    val facts = section.said().filterNot(::isJoke)
    var chosen by rememberSaveable { mutableIntStateOf(0) }
    val field = rememberTextFieldState()
    val right = field.text.toString()
    SheetTitle("어디가 틀렸나요?")
    Options(facts.mapIndexed { i, text -> Triple(i, plainLine(text), "") }, chosen) { chosen = it }
    WikiField(field, "맞는 내용", "맞는 내용을 적어 주세요", Modifier.screenPadding().padding(top = Space.x3), lines = TextFieldLineLimits.MultiLine(1, 4))
    SheetButton("바로잡기", enabled = right.isNotBlank() && chosen in facts.indices) {
        ui.model.correct(docId, index, facts[chosen], right) { ui.nav.open(null) }
    }
}

private val EXAMPLE = Block.Table(
    listOf("날짜", "거리", "시간", "1km당"), listOf(listOf("12월 3일", "3km", "21분", "7분"), listOf("12월 6일", "5km", "32분", "6분 24초")),
    listOf(false, true, true, true),
)

/** 처음 켰을 때 한 번만 보여 준다. */
@Composable
fun Welcome(actions: Actions) {
    val nav = ui.nav
    var page by rememberSaveable { mutableIntStateOf(0) }
    BackHandler(enabled = page > 0) { page-- }
    Column(Modifier.fillMaxSize().background(colors.bg).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 56.dp, bottom = Space.x5)) {
            when (page) {
                0 -> {
                    Title("대충 적으면\n위키가 됩니다")
                    Lead("메모를 알맞은 문서에 넣고, 앞선 기록과 엮어 글과 표로 정리해요.")
                    Text(
                        "오늘 하천길 5km 32분. 저번보다 덜 힘듦",
                        Modifier.screenPadding().padding(top = Space.x5).fillMaxWidth().background(colors.fill, Corner).padding(Space.x4),
                        style = type.bodyCompact, color = colors.ink,
                    )
                    Text("이렇게 바뀌어요", Modifier.screenPadding().padding(vertical = Space.x3), style = type.support, color = colors.ink2)
                    Column(Modifier.screenPadding().fillMaxWidth().border(1.dp, colors.line, Corner).padding(Space.x4)) {
                        Text(
                            buildAnnotatedString {
                                withStyle(SpanStyle(colors.accent)) { append("2.") }
                                append(" 달린 기록")
                            },
                            Modifier.padding(bottom = Space.x1), style = type.subsection, color = colors.ink,
                        )
                        WikiText("두 번 달렸다. 거리는 3km에서 **5km**로 늘었고, 더 길었는데도 덜 힘들었다.", style = type.bodyCompact)
                        BlockView(EXAMPLE, null)
                    }
                }
                else -> {
                    Title("ChatGPT를 연결하면\n메모를 정리해요")
                    Lead("내 ChatGPT 요금제의 사용량을 써요. 메모는 폰에 저장하고, 정리할 때 필요한 내용만 OpenAI로 보내요.")
                }
            }
        }
        Column(Modifier.padding(horizontal = Space.x5).padding(bottom = Space.x4), verticalArrangement = Arrangement.spacedBy(Space.x1)) {
            if (page < 1) {
                WikiButton("다음", Modifier.fillMaxWidth(), primary = true) { page++ }
                TextAction("백업에서 되살리기", Modifier.align(Alignment.CenterHorizontally), color = colors.ink2) {
                    nav.open(Route.Backup)
                    actions.setWelcomed()
                }
            }
            else {
                ChatGptButton({
                    // 로그인이 어떻게 되고 있는지는 설정에서 볼 수 있다.
                    nav.root(Tab.SETTINGS)
                    actions.setWelcomed()
                    actions.signIn(false, false)
                })
                TextAction("나중에 연결하기", Modifier.align(Alignment.CenterHorizontally), color = colors.ink2, onClick = actions.setWelcomed)
            }
        }
    }
}
