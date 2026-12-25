package com.supervisor515.mywiki.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.supervisor515.mywiki.core.github.GitHubProblem
import com.supervisor515.mywiki.core.github.commitRepo
import com.supervisor515.mywiki.core.github.isThin
import com.supervisor515.mywiki.core.wiki.Wiki
import com.supervisor515.mywiki.data.TidyJob
import com.supervisor515.mywiki.github.CommitState
import com.supervisor515.mywiki.github.Commits
import com.supervisor515.mywiki.tidy.Hold
import java.time.LocalDate

private const val NEW_TOKEN = "https://github.com/settings/personal-access-tokens/new"

/** 기한이 이만큼 남으면 알린다. */
private const val EXPIRES_SOON = 14 * 24 * 3_600_000L

private const val MAX_FINISHED = 15

/** 가져온 커밋이 어떻게 되었는지 */
private fun TidyJob.outcome(wiki: Wiki): String {
    val item = report?.items?.firstOrNull()
    val title = item?.let { wiki.byId[it.docId]?.title }
    return when {
        state == TidyJob.State.QUEUED -> "차례를 기다려요"
        state == TidyJob.State.FAILED -> "정리하지 못했어요. 누르면 다시 할 수 있어요"
        report?.undone == true -> "되돌렸어요"
        item == null && report?.looked == true && report.problems.isEmpty() -> "코드까지 봤지만 더 채울 것이 없었어요"
        item == null -> "문서는 고치지 않았어요. 누르면 까닭을 봐요"
        item.fresh -> "‘$title’ 문서를 만들었어요"
        else -> "‘$title’ 문서에 정리했어요"
    }
}

fun GitHubProblem.message(): String = when (kind) {
    GitHubProblem.Kind.TOKEN -> if (code == "format") "토큰이 아닌 것 같아요. github_pat_로 시작하는 글자를 모두 복사해 주세요." else "토큰이 맞지 않거나 기한이 지났어요. 새 토큰을 넣어 주세요."
    GitHubProblem.Kind.FORBIDDEN, GitHubProblem.Kind.NOT_FOUND -> "토큰에 권한이 없어요. 모든 리포와 Contents 읽기 권한을 확인해 주세요."
    GitHubProblem.Kind.TEMPORARY -> "인터넷이나 GitHub에 문제가 있어요. 나중에 다시 할게요."
}

@Composable
fun CommitsScreen(commits: Commits, openUrl: (String) -> Unit) {
    val ui = ui
    val state by commits.state.collectAsStateWithLifecycle()
    val jobs by ui.model.jobs.collectAsStateWithLifecycle()
    val status by ui.model.tidying.status.collectAsStateWithLifecycle()
    // 남은 것은 모두, 끝난 것은 최근 것만 보여 준다.
    val (waiting, finished) = jobs.values.filter { job -> job.task.wrong == null && ui.wiki.memoById[job.task.memoId]?.let { commitRepo(it.text) } != null }
        .partition { it.state == TidyJob.State.QUEUED }
    val queued = waiting.size
    val rows = waiting.sortedWith(compareBy({ it.task.memoId != status.memoId }, { it.task.memoId })) + finished.sortedByDescending { it.task.memoId }.take(MAX_FINISHED)
    val shallow = finished.filter { job ->
        val log = ui.wiki.memoById.getValue(job.task.memoId).text
        job.state == TidyJob.State.DONE && job.report?.looked == false && !job.report.undone && isThin(log) && state.code && commitRepo(log) !in state.off
    }
    var leaving by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.login) { if (state.login != null && state.repos == null) commits.loadRepos() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Space.x6)) {
        item {
            if (state.login == null) {
                SectionCap("GitHub 연결")
                Quiet("매일 밤 10시쯤 내 리포의 새 커밋을 읽어 문서에 정리해요. 폰이 꺼져 있던 날의 것도 다음에 가져와요.")
                TokenField(state, commits, openUrl)
            } else {
                SectionCap("GitHub")
                SettingRow("계정", sub = state.login)
                if (state.on) {
                    SettingRow(
                        "마지막으로 가져온 때",
                        sub = state.found?.let { (n, repos) -> if (n == 0) "새 커밋이 없었어요" else "리포 ${repos}개에서 커밋 ${n}개를 가져왔어요" } ?: "매일 밤 10시쯤 저절로 해요",
                        value = if (state.busy) "하는 중" else state.checkedAt?.let { ui.dates.ago(it) } ?: "아직 없음",
                    )
                    state.reading?.let { Quiet("${it.substringAfter('/')} 리포를 읽고 있어요.") }
                }
                val renew = state.problem?.kind == GitHubProblem.Kind.TOKEN || (state.expires ?: Long.MAX_VALUE) - ui.dates.now < EXPIRES_SOON
                if (renew) {
                    if (state.problem == null) Quiet("토큰의 기한이 ${ui.dates.day(state.expires!!)}에 끝나요. 새 토큰으로 바꿔 주세요.")
                    TokenField(state, commits, openUrl)
                } else {
                    state.problem?.let { Column(Modifier.screenPadding().padding(bottom = Space.x3)) { Notice(it.message(), it.code) } }
                    if (state.on) WikiButton("지금 가져오기", Modifier.screenPadding().fillMaxWidth(), enabled = !state.busy) { commits.collectNow() }
                    else Start(state, commits)
                }
            }
        }
        if (rows.isNotEmpty()) {
            item {
                Band()
                SectionCap("문서에 정리")
                Quiet(
                    when {
                        queued == 0 -> "가져온 커밋을 모두 처리했어요. 누르면 결과를 봐요."
                        status.hold != null -> "${queued}개 남았어요. ${status.hold.reason()}"
                        else -> "AI가 하나씩 정리하고 있어요. ${queued}개 남았고, 앱을 나가도 계속해요."
                    },
                )
                when {
                    queued == 0 || status.hold == null -> {}
                    status.hold == Hold.SIGNED_OUT || status.hold == Hold.NOT_ALLOWED ->
                        WikiButton("ChatGPT 연결하기", Modifier.screenPadding().padding(bottom = Space.x2).fillMaxWidth()) { ui.nav.root(Tab.SETTINGS) }
                    else -> WikiButton("정리 다시 시도", Modifier.screenPadding().padding(bottom = Space.x2).fillMaxWidth(), onClick = ui.model::retryTidying)
                }
            }
            if (queued == 0 && shallow.isNotEmpty()) item {
                WikiButton("${shallow.size}개는 코드까지 보고 더 채우기", Modifier.screenPadding().fillMaxWidth()) { ui.model.deepen(shallow.map { it.task.memoId }) }
                Quiet("커밋 글만 보고 정리했던 것이에요. 제목뿐인 커밋의 내용을 GitHub에서 찾아 문서를 채워요. 리포마다 ChatGPT를 보통 네 번, 많으면 일곱 번 써요.")
            }
            items(rows, key = { "job ${it.task.memoId}" }) { job ->
                ListRow(
                    commitRepo(ui.wiki.memoById.getValue(job.task.memoId).text)!!.substringAfter('/'),
                    sub = if (status.memoId == job.task.memoId) STEPS[status.step.ordinal] else job.outcome(ui.wiki),
                ) { ui.nav.open(Route.Saved(job.task.memoId)) }
            }
        }
        if (state.login != null) {
            item {
                Band()
                SectionCap("리포")
                Quiet(if (state.repos == null) "리포를 읽고 있어요." else "켜 둔 리포의 커밋 내용과 README에서 바뀐 글을 OpenAI로 보내요.")
                if (state.repos != null) SwitchRow(
                    "내용이 비면 코드도 보기", "커밋 글로 모자랄 때만 AI가 고른 커밋과 파일의 코드를 함께 보내요. 비밀이 들었을 만한 파일과 자료 파일은 빼요.", state.code, commits::setCode,
                )
            }
            items(state.repos.orEmpty(), key = { it.name }) { repo ->
                SwitchRow(repo.name.substringAfter('/'), if (repo.private) "비공개" else null, repo.name !in state.off) { commits.setOff(repo.name, !it) }
            }
            item {
                Band()
                ListRow("GitHub 연결 끊기") { leaving = true }
            }
        }
    }
    if (leaving) WikiDialog("GitHub 연결을 끊을까요?", { leaving = false }) {
        Text("폰에서 토큰을 지우고 더는 가져오지 않아요. 정리한 문서는 그대로 남아요.", style = type.bodyCompact, color = colors.ink2)
        DialogButtons {
            WikiButton("취소", Modifier.weight(1f)) { leaving = false }
            WikiButton("끊기", Modifier.weight(1f), primary = true) {
                leaving = false
                commits.disconnect()
            }
        }
    }
}

@Composable
private fun TokenField(state: CommitState, commits: Commits, openUrl: (String) -> Unit) {
    // 화면을 되살릴 때 쓰려고 폰에 적어 두는 일이 없게 rememberSaveable을 쓰지 않는다.
    val field = remember { TextFieldState() }
    val token = field.text.toString()
    // 연결했으면 화면에 토큰을 남기지 않는다.
    LaunchedEffect(state.login, state.problem) { if (state.login != null && state.problem == null) field.clearText() }
    Column(Modifier.screenPadding().padding(bottom = Space.x2)) {
        WikiField(field, "GitHub 토큰", "github_pat_로 시작하는 토큰", secret = true)
        state.problem?.let { Column(Modifier.padding(top = Space.x2)) { Notice(it.message(), it.code) } }
        WikiButton(
            if (state.busy) "확인하고 있어요" else "연결", Modifier.padding(top = Space.x2).fillMaxWidth(), primary = true,
            enabled = token.isNotBlank() && !state.busy,
        ) { commits.connect(token) }
    }
    ListRow("토큰 새로 만들기", sub = "All repositories, 권한은 Contents의 Read-only 하나") { openUrl(NEW_TOKEN) }
}

/** 언제부터 가져올지 고른다. */
@Composable
private fun Start(state: CommitState, commits: Commits) {
    val ui = ui
    val today = ui.dates.today
    val last = state.last
    val options = listOfNotNull(
        last?.let { Triple(it, "멈춘 때부터", "위키에 적힌 마지막 날인 ${ui.dates.day(it)}부터 밀린 것을 모두 가져와요") },
        Triple(today.minusDays(30), "한 달 전부터", "${ui.dates.day(today.minusDays(30))}부터 가져와요"),
        Triple(today, "오늘부터", "지난 것은 가져오지 않아요"),
    ).distinctBy { it.first }
    var from by rememberSaveable { mutableStateOf(options.first().first.toString()) }
    Column(Modifier.padding(bottom = Space.x2)) {
        Text("언제부터 가져올까요?", Modifier.screenPadding().padding(bottom = Space.x1), style = type.row, color = colors.ink)
        Options(options, LocalDate.parse(from)) { from = it.toString() }
        Text("이미 위키에 적힌 커밋은 빼고 가져와요. 아래에서 빼고 싶은 리포를 먼저 꺼 두세요.", Modifier.screenPadding().padding(vertical = Space.x2), style = type.support, color = colors.ink2)
        WikiButton("가져오기 시작", Modifier.screenPadding().fillMaxWidth(), primary = true, enabled = !state.busy) { commits.start(LocalDate.parse(from)) }
    }
}
