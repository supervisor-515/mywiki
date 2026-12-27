package com.supervisor515.mywiki.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.supervisor515.mywiki.AccountState
import com.supervisor515.mywiki.ConnectionState
import com.supervisor515.mywiki.Look
import com.supervisor515.mywiki.R
import com.supervisor515.mywiki.Theme
import com.supervisor515.mywiki.backup.Backups
import com.supervisor515.mywiki.core.backup.DriveProblem
import com.supervisor515.mywiki.core.github.GitHubProblem
import com.supervisor515.mywiki.github.Commits
import com.supervisor515.mywiki.TidyPrefs
import com.supervisor515.mywiki.signin.SignInStatus
import com.supervisor515.mywiki.tidy.TidyNotice

@Composable
fun SettingsScreen(state: ConnectionState, version: String, actions: Actions, look: Look, tidy: TidyPrefs, backups: Backups?, commits: Commits?, onOpenLab: () -> Unit) {
    val nav = ui.nav
    var choosingModel by rememberSaveable { mutableStateOf(false) }
    var signingOut by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenTitle("설정")
        SectionCap("ChatGPT 연결")
        when {
            state.signIn is SignInStatus.Waiting || state.signIn is SignInStatus.Finishing ->
                SigningIn(state.signIn, actions)
            state.account is AccountState.SignedIn ->
                SignedIn(state, state.account, actions, onOpenLab, { choosingModel = true }, { signingOut = true })
            state.account is AccountState.SignedOut -> SignedOut(state, state.account, actions)
        }
        Band()
        TidySettings(tidy, actions.setTidy)
        Band()
        SectionCap("내 위키")
        val model = ui.model
        val resolver = LocalContext.current.contentResolver
        val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { model.openFile(it, resolver) { nav.open(Route.Write) } } }
        SettingRow("문서 가져오기", sub = "써 둔 마크다운 문서를 zip으로 한꺼번에 넣어요") { file.launch(arrayOf("*/*")) }
        SettingRow("위키 전체 정리", sub = "문서를 모두 새 위키 형식으로 다시 짜요") { nav.open(Route.Organize) }
        val github = commits?.state?.collectAsStateWithLifecycle()?.value
        SettingRow(
            "GitHub 커밋 정리",
            sub = when {
                github?.problem != null && github.problem.kind != GitHubProblem.Kind.TEMPORARY -> "멈췄어요. ${github.problem.message()}"
                github?.on == true -> "매일 밤 10시쯤 새 커밋을 문서에 정리해요"
                else -> "만들고 있는 것들의 커밋을 매일 밤 문서에 정리해요"
            },
            value = github?.takeIf { it.on }?.checkedAt?.let { ui.dates.ago(it) },
        ) { nav.open(Route.Commits) }
        val backup = backups?.state?.collectAsStateWithLifecycle()?.value
        SettingRow(
            "백업과 되살리기",
            sub = if (backup?.problem != null && backup.problem.kind != DriveProblem.Kind.TEMPORARY) "백업이 멈췄어요" else if (backup?.waiting == true) "아직 올리지 않은 것이 있어요" else "구글 드라이브에 저장하거나 파일로 내보내요",
            value = when {
                backup?.account == null -> null
                backup.checkedAt != null -> ui.dates.ago(backup.checkedAt)
                else -> "연결됨"
            },
        ) { nav.open(Route.Backup) }
        Band()
        SectionCap("화면")
        Column(Modifier.screenPadding()) {
            Text("테마", Modifier.padding(top = 6.dp, bottom = Space.x2), style = type.row, color = colors.ink)
            Segments(listOf(Theme.AUTO to "기기 설정", Theme.LIGHT to "라이트", Theme.DARK to "다크"), look.theme) {
                actions.setLook(look.copy(theme = it))
            }
            Text("글자 크기", Modifier.padding(top = Space.x4, bottom = Space.x2), style = type.row, color = colors.ink)
            Segments(listOf(90 to "작게", 100 to "보통", 120 to "크게", 150 to "더 크게"), look.size) {
                actions.setLook(look.copy(size = it))
            }
            Text("초당순두부를 먹으려고 40분을 기다렸다.", Modifier.padding(top = Space.x3), style = type.body, color = colors.ink)
        }
        Band()
        SectionCap("앱 정보")
        SettingRow("글꼴", sub = "Wanted Sans, SIL Open Font License") { nav.open(Sheet.FontLicense) }
        SettingRow("버전", value = version)
        Spacer(Modifier.height(Space.x6))
    }

    if (choosingModel) ModelDialog(state, actions) { choosingModel = false }
    if (signingOut) {
        WikiDialog("로그아웃할까요?", onDismiss = { signingOut = false }) {
            Text("다시 연결할 때까지 AI 기능을 쓸 수 없어요.", style = type.bodyCompact, color = colors.ink2)
            DialogButtons {
                WikiButton("취소", Modifier.weight(1f)) { signingOut = false }
                WikiButton("로그아웃", Modifier.weight(1f), primary = true) {
                    signingOut = false
                    actions.signOut()
                }
            }
        }
    }
}

@Composable
private fun TidySettings(tidy: TidyPrefs, onChange: (TidyPrefs) -> Unit) {
    var choosingMode by rememberSaveable { mutableStateOf(false) }
    var refused by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        refused = !granted
        if (granted) onChange(tidy.copy(notify = true))
    }
    SectionCap("AI 정리")
    SettingRow("기본 정리 방식", sub = "글마다 따로 고를 수도 있어요", value = tidy.mode.label()) { choosingMode = true }
    SwitchRow("이웃 문서도 고치기", "새 메모로 틀려진 문장만 고쳐요. 문서를 정해서 쓴 글은 그 문서만 고쳐요", tidy.near) { onChange(tidy.copy(near = it)) }
    SwitchRow("직접 고친 곳도 정리하기", "고친 단락만 읽어요. 오타를 고치거나 지우기만 하면 돌지 않아요", tidy.edits) { onChange(tidy.copy(edits = it)) }
    SwitchRow(
        "정리가 끝나면 알림", if (refused) "폰 설정에서 이 앱의 알림을 허용해 주세요" else "앱을 나가 있을 때만 알려요", tidy.notify,
    ) { on -> if (on && TidyNotice.needsPermission(context)) ask.launch(Manifest.permission.POST_NOTIFICATIONS) else onChange(tidy.copy(notify = on)) }
    Column(Modifier.screenPadding()) {
        Text("농담", Modifier.padding(top = 10.dp, bottom = Space.x2), style = type.row, color = colors.ink)
        Segments(TONES.map { it.first to it.second }, tidy.tone) { onChange(tidy.copy(tone = it)) }
        WikiText(TONES.first { it.first == tidy.tone }.third, Modifier.padding(top = Space.x3))
        Text(
            "다음에 정리하는 글부터 적용돼요. 진지한 글에는 넣지 않아요.",
            Modifier.padding(top = Space.x1), style = type.support, color = colors.ink2,
        )
    }
    if (choosingMode) WikiDialog("기본 정리 방식", { choosingMode = false }) {
        Column(Modifier.selectableGroup()) {
            MODES.forEach { (mode, name, about) ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = Space.touch).selectable(mode == tidy.mode, role = Role.RadioButton) {
                        onChange(tidy.copy(mode = mode))
                        choosingMode = false
                    }.padding(vertical = Space.x2),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(name, style = type.item, color = colors.ink)
                        Text(about, style = type.support, color = colors.ink2)
                    }
                    if (mode == tidy.mode) WikiIcon(R.drawable.ic_check, colors.accent)
                }
            }
        }
    }
}

@Composable
private fun SignedOut(state: ConnectionState, account: AccountState.SignedOut, actions: Actions) {
    Column(Modifier.padding(horizontal = Space.x5), verticalArrangement = Arrangement.spacedBy(Space.x3)) {
        Text(
            "메모를 위키로 정리할 때 내 ChatGPT 요금제를 써요. 앱에 따로 내는 돈은 없어요.",
            style = type.bodyCompact, color = colors.ink2,
        )
        if (state.signOutUnconfirmed) {
            Notice("폰에서는 로그아웃했지만 ChatGPT 쪽 연결 해제는 확인하지 못했어요. ChatGPT 설정에서 이 앱의 연결을 끊어 주세요.")
        }
        (state.signIn as? SignInStatus.Failed)?.let { Notice(it.message(), it.code.takeIf { _ -> it.reason == SignInStatus.Reason.OTHER }) }
        account.knownEmail?.let { Text("전에 쓰던 계정: $it", style = type.support, color = colors.ink2) }
        ChatGptButton({ actions.signIn(false, false) })
        if (account.registered) {
            WikiButton("다른 계정으로 연결", Modifier.fillMaxWidth()) { actions.signIn(true, false) }
        }
    }
}

@Composable
private fun SigningIn(status: SignInStatus, actions: Actions) {
    Column(Modifier.padding(horizontal = Space.x5), verticalArrangement = Arrangement.spacedBy(Space.x3)) {
        val waiting = status is SignInStatus.Waiting
        Text(
            if (waiting) "브라우저에서 로그인을 기다리고 있어요. 브라우저를 닫았다면 취소하고 다시 눌러 주세요."
            else "로그인을 마무리하고 있어요.",
            style = type.bodyCompact, color = colors.ink2,
        )
        if (waiting) WikiButton("취소", Modifier.fillMaxWidth(), onClick = actions.cancelSignIn)
    }
}

@Composable
private fun SignedIn(
    state: ConnectionState,
    account: AccountState.SignedIn,
    actions: Actions,
    onOpenLab: () -> Unit,
    onChooseModel: () -> Unit,
    onSignOut: () -> Unit,
) {
    if (account.planEnabled) {
        SettingRow("Using ChatGPT plan", sub = account.email, value = "Manage usage") { actions.openUrl(USAGE_URL) }
        val problem = state.modelsProblem
        when {
            problem != null -> {
                SettingRow("모델", sub = problem.message(), value = "다시 시도", onClick = actions.reloadModels)
                Text(
                    problem.code, Modifier.padding(horizontal = Space.x5),
                    style = type.meta, color = colors.ink3,
                )
            }
            state.models.isEmpty() -> SettingRow("모델", value = "불러오는 중")
            else -> SettingRow(
                "모델",
                sub = if (state.chosenModel == null) "지금은 ${state.model?.name}" else null,
                value = if (state.chosenModel == null) "알아서 고르기" else state.model?.name,
                onClick = onChooseModel,
            )
        }
        SettingRow("품질 시험", sub = "지어낸 메모로 AI가 얼마나 잘 정리하는지 재요", onClick = onOpenLab)
    } else {
        SettingRow("로그인했어요", sub = account.email)
        Column(Modifier.padding(horizontal = Space.x5), verticalArrangement = Arrangement.spacedBy(Space.x3)) {
            Notice("앱에서 ChatGPT 요금제를 쓰는 것은 아직 허용되지 않았어요. 허용해야 AI가 메모를 정리할 수 있어요.")
            (state.signIn as? SignInStatus.Failed)?.let { Notice(it.message(), it.code.takeIf { _ -> it.reason == SignInStatus.Reason.OTHER }) }
            ChatGptButton({ actions.signIn(false, true) })
        }
    }
    SettingRow("로그아웃", onClick = onSignOut)
}

@Composable
private fun ModelDialog(state: ConnectionState, actions: Actions, onDismiss: () -> Unit) {
    WikiDialog("모델", onDismiss) {
        val choices = listOf(null to "알아서 고르기") + state.models.map { it.slug to it.name }
        Column {
            choices.forEach { (slug, name) ->
                val on = slug == state.chosenModel
                Row(
                    Modifier.fillMaxWidth().heightIn(min = Space.touch)
                        .selectable(selected = on, role = Role.RadioButton) {
                            actions.chooseModel(slug)
                            onDismiss()
                        }.padding(vertical = Space.x2),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(name, Modifier.weight(1f), style = type.item, color = colors.ink)
                    if (on) WikiIcon(R.drawable.ic_check, colors.accent)
                }
            }
        }
    }
}

/** 처음 연결했을 때 한 번만 보여 준다. */
@Composable
fun PlanNotice(actions: Actions) {
    WikiDialog("You're using your ChatGPT plan", actions.dismissPlanNotice) {
        Text(
            "이제 메모를 정리할 때 내 ChatGPT 요금제의 사용량을 써요. 사용량과 한도는 ChatGPT 설정에서 바꿀 수 있어요.",
            style = type.bodyCompact, color = colors.ink2,
        )
        WikiButton("Got it", Modifier.fillMaxWidth(), primary = true, onClick = actions.dismissPlanNotice)
    }
}

@Composable
fun Notice(text: String, code: String? = null) {
    Column(Modifier.fillMaxWidth().background(colors.fill, Corner).padding(Space.x4)) {
        Text(text, style = type.support, color = colors.ink)
        if (code != null) Text(code, Modifier.padding(top = Space.x1), style = type.meta, color = colors.ink3)
    }
}

@Composable
fun WikiDialog(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismiss) {
        KeepTextScale { Column(
            Modifier.fillMaxWidth().background(colors.sheet, RoundedCornerShape(20.dp))
                .verticalScroll(rememberScrollState()).padding(Space.x5),
            verticalArrangement = Arrangement.spacedBy(Space.x3),
        ) {
            Text(title, Modifier.semantics { heading() }, style = type.barTitle, color = colors.ink)
            content()
        } }
    }
}

@Composable
fun DialogButtons(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.padding(top = Space.x2), horizontalArrangement = Arrangement.spacedBy(Space.x2), content = content)
}
