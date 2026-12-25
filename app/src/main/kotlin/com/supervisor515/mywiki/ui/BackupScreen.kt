package com.supervisor515.mywiki.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.supervisor515.mywiki.Message
import com.supervisor515.mywiki.backup.BackupNews
import com.supervisor515.mywiki.backup.BackupState
import com.supervisor515.mywiki.backup.Backups
import com.supervisor515.mywiki.core.backup.DriveProblem
import com.supervisor515.mywiki.core.wiki.BadArchive

/** 이만큼 백업하지 못하면 대문에서 알린다. */
const val BACKUP_LATE = 3 * 24 * 3_600_000L

fun DriveProblem.message(): String = when (kind) {
    DriveProblem.Kind.SIGN_IN -> "구글 드라이브를 쓸 허락이 필요해요. 다시 연결하고 드라이브 항목을 켜 주세요."
    DriveProblem.Kind.NOT_SET_UP -> "Google Cloud 설정이 이 앱과 맞지 않아요. 패키지 이름, SHA-1, Drive API를 확인해 주세요."
    DriveProblem.Kind.FULL -> "구글 드라이브의 저장 공간이 꽉 찼어요. 비우면 다시 백업해요."
    DriveProblem.Kind.TEMPORARY -> "인터넷이나 구글 서버에 문제가 있어요. 나중에 다시 할게요."
    DriveProblem.Kind.DAMAGED -> "파일이 온전하지 않아서 쓰지 않았어요. 다시 해 주세요."
    DriveProblem.Kind.OTHER -> "백업하는 중에 문제가 생겼어요."
}

fun BackupNews.message(): String = when (this) {
    BackupNews.BackedUp -> "드라이브에 백업했어요"
    BackupNews.Unchanged -> "바뀐 것이 없어요. 마지막 백업이 최신이에요"
    BackupNews.Empty -> "아직 백업할 글이 없어요"
    is BackupNews.Restored -> "문서 ${documents}개를 되살렸어요"
    is BackupNews.Failed -> when (val e = problem) {
        is DriveProblem -> if (e.code.startsWith("file_")) "파일을 읽거나 쓰지 못했어요. 폰의 저장 공간을 확인해 주세요" else e.message()
        is BadArchive -> when (e.reason) {
            BadArchive.Reason.NOT_ARCHIVE -> "이 앱에서 내보낸 파일이 아니에요"
            BadArchive.Reason.DAMAGED -> "파일이 깨져 있어요. 지금 위키는 그대로예요"
            BadArchive.Reason.NEWER -> "더 새로운 앱에서 만든 백업이에요. 앱을 업데이트해 주세요"
        }
        else -> "되살리지 못했어요. 지금 위키는 그대로예요"
    }
}

@Composable
fun BackupScreen(backups: Backups, actions: Actions) {
    val ui = ui
    val state by backups.state.collectAsStateWithLifecycle()
    val resolver = LocalContext.current.contentResolver
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) backups.prepare { resolver.openInputStream(uri) }
    }
    var leaving by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.account) {
        backups.setAsked()
        if (state.account != null && state.list == null) backups.loadList()
    }
    val idle = state.busy == null
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Space.x6)) {
        item {
            SectionCap("구글 드라이브")
            if (state.account == null) {
                Quiet("글이 바뀌면 몇 초 안에 내 드라이브에 저장해요. 이 앱은 자기가 만든 파일만 볼 수 있고, 드라이브의 다른 파일은 보지 못해요.")
                WikiButton(
                    if (state.busy == BackupState.Busy.CONNECTING) "연결하고 있어요" else "구글 드라이브 연결",
                    Modifier.screenPadding().fillMaxWidth(), primary = true, enabled = idle, onClick = actions.connectDrive,
                )
            } else {
                SettingRow("계정", sub = state.account)
                SettingRow(
                    "마지막 저장",
                    sub = if (state.waiting) "아직 올리지 않은 것이 있어요. 인터넷이 이어져 있으면 곧 저장해요" else "모두 저장했어요. 글이 바뀌면 몇 초 안에 저장해요",
                    value = when (state.busy) {
                        BackupState.Busy.BACKING_UP, BackupState.Busy.CONNECTING -> "저장하는 중"
                        else -> state.checkedAt?.let { ui.dates.ago(it) } ?: "아직 없음"
                    },
                )
                state.problem?.let { problem ->
                    Column(Modifier.screenPadding().padding(bottom = Space.x3)) { Notice(problem.message(), problem.code) }
                    if (problem.kind == DriveProblem.Kind.SIGN_IN) WikiButton(
                        "다시 연결", Modifier.screenPadding().padding(bottom = Space.x2).fillMaxWidth(), primary = true, enabled = idle, onClick = actions.connectDrive,
                    )
                }
                WikiButton("지금 백업", Modifier.screenPadding().fillMaxWidth(), enabled = idle) { backups.backUpNow() }
            }
            Band()
            SectionCap("되살리기")
            Quiet(
                when {
                    state.busy == BackupState.Busy.READING -> "백업을 읽고 있어요."
                    state.busy == BackupState.Busy.RESTORING -> "되살리고 있어요."
                    state.account == null -> "내보낸 파일로 되살리거나, 드라이브를 연결해 백업을 골라요."
                    state.list?.isEmpty() == true -> "드라이브에 아직 백업이 없어요."
                    else -> "백업을 고르면 바꾸기 전에 한 번 더 물어요."
                },
            )
        }
        items(state.list.orEmpty(), key = { it.file.id }) { backup ->
            ListRow(ui.dates.full(backup.at), sub = "문서 ${backup.documents}개 · 메모 ${backup.memos}개") { if (idle) backups.prepare(backup) }
        }
        item {
            if (state.canReturn) ListRow("되살리기 전으로 돌아가기", sub = "마지막으로 되살리기 직전의 위키예요") { if (idle) backups.prepareReturn() }
            ListRow("파일에서 되살리기", sub = "이 앱에서 내보낸 zip 파일을 골라요") { if (idle) file.launch(arrayOf("*/*")) }
            Band()
            ListRow("파일로 내보내기", sub = "모든 문서와 메모, 사진, 역사를 한 파일로 저장해요", onClick = actions.export)
            if (state.account != null) ListRow("드라이브 연결 끊기") { leaving = true }
        }
    }
    if (leaving) WikiDialog("드라이브 연결을 끊을까요?", { leaving = false }) {
        Text("더는 백업하지 않아요. 드라이브에 있는 백업은 그대로 남아요.", style = type.bodyCompact, color = colors.ink2)
        DialogButtons {
            WikiButton("취소", Modifier.weight(1f)) { leaving = false }
            WikiButton("끊기", Modifier.weight(1f), primary = true) {
                leaving = false
                backups.disconnect()
            }
        }
    }
}

/** 고른 백업으로 정말 바꿀지 묻는다. */
@Composable
fun RestoreDialog(backups: Backups) {
    val ui = ui
    val chosen = backups.pending.collectAsStateWithLifecycle().value ?: return
    val archive = chosen.archive
    val empty = ui.wiki.byId.isEmpty() && ui.wiki.memoById.isEmpty()
    WikiDialog(chosen.at?.let { "${ui.dates.full(it)}의 위키로 바꿀까요?" } ?: "이 파일의 위키로 바꿀까요?", backups::dismiss) {
        listOfNotNull(
            "문서 ${archive.documents.count { !it.gone }}개와 메모 ${archive.memos.size}개가 역사까지 그대로 돌아와요.",
            "지금 위키의 문서 ${ui.wiki.documents.size}개와 메모 ${ui.wiki.memos.size}개는 백업의 것으로 바뀌어요. 합치지 않아요. 바꾼 뒤에도 백업 화면에서 돌아올 수 있어요.".takeIf { !empty },
            "사진 ${chosen.missing}장은 찾지 못했어요. 글은 모두 돌아와요.".takeIf { chosen.missing > 0 },
        ).forEach { Text(it, style = type.bodyCompact, color = colors.ink2) }
        DialogButtons {
            WikiButton("취소", Modifier.weight(1f), onClick = backups::dismiss)
            WikiButton("되살리기", Modifier.weight(1f), primary = true) { backups.restore { ui.nav.root(Tab.HOME) } }
        }
    }
}

/** 백업의 결과를 아래쪽에 알린다. */
@Composable
fun BackupNewsBar(backups: Backups) {
    val ui = ui
    val news = backups.news.collectAsStateWithLifecycle().value ?: return
    LaunchedEffect(news) {
        backups.news.value = null
        ui.model.message.value = Message(news.message())
    }
}

/** 대문에서 백업을 권하거나, 멈춘 것을 알린다. */
@Composable
fun BackupHint(backups: Backups, now: Long) {
    val ui = ui
    val state by backups.state.collectAsStateWithLifecycle()
    val late = state.account != null && state.problem != null &&
        (state.problem?.kind != DriveProblem.Kind.TEMPORARY || now - (state.checkedAt ?: 0) > BACKUP_LATE)
    if (late) ListRow("백업이 멈췄어요", sub = state.problem?.message()) { ui.nav.open(Route.Backup) }
    else if (state.account == null && !state.asked && ui.wiki.documents.size >= 5) {
        ListRow("구글 드라이브 백업", sub = "폰을 잃어버려도 위키를 되살릴 수 있어요") { ui.nav.open(Route.Backup) }
    }
}
