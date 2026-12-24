package com.supervisor515.mywiki.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.supervisor515.mywiki.AccountState
import com.supervisor515.mywiki.ConnectionState
import com.supervisor515.mywiki.R
import com.supervisor515.mywiki.signin.SignInStatus

@Composable
fun SettingsScreen(state: ConnectionState, version: String, actions: Actions, onOpenTrial: () -> Unit) {
    var choosingModel by rememberSaveable { mutableStateOf(false) }
    var signingOut by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenTitle("설정")
        SectionCap("ChatGPT 연결")
        when {
            state.signIn is SignInStatus.Waiting || state.signIn is SignInStatus.Finishing ->
                SigningIn(state.signIn, actions)
            state.account is AccountState.SignedIn ->
                SignedIn(state, state.account, actions, onOpenTrial, { choosingModel = true }, { signingOut = true })
            state.account is AccountState.SignedOut -> SignedOut(state, state.account, actions)
        }
        Band()
        SectionCap("앱 정보")
        SettingRow("버전", value = version)
        Spacer(Modifier.height(Space.x6))
    }

    if (choosingModel) ModelDialog(state, actions) { choosingModel = false }
    if (signingOut) {
        WikiDialog("로그아웃할까요?", onDismiss = { signingOut = false }) {
            Text("다시 연결할 때까지 AI 기능을 쓸 수 없어요.", style = WikiType.bodyCompact, color = colors.ink2)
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
private fun SignedOut(state: ConnectionState, account: AccountState.SignedOut, actions: Actions) {
    Column(Modifier.padding(horizontal = Space.x5), verticalArrangement = Arrangement.spacedBy(Space.x3)) {
        Text(
            "메모를 위키로 정리할 때 내 ChatGPT 요금제를 써요. 앱에 따로 내는 돈은 없어요.",
            style = WikiType.bodyCompact, color = colors.ink2,
        )
        if (state.signOutUnconfirmed) {
            Notice("폰에서는 로그아웃했지만 ChatGPT 쪽 연결 해제는 확인하지 못했어요. ChatGPT 설정에서 이 앱의 연결을 끊어 주세요.")
        }
        (state.signIn as? SignInStatus.Failed)?.let { Notice(it.message(), it.code.takeIf { _ -> it.reason == SignInStatus.Reason.OTHER }) }
        account.knownEmail?.let { Text("전에 쓰던 계정: $it", style = WikiType.support, color = colors.ink2) }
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
            style = WikiType.bodyCompact, color = colors.ink2,
        )
        if (waiting) WikiButton("취소", Modifier.fillMaxWidth(), onClick = actions.cancelSignIn)
    }
}

@Composable
private fun SignedIn(
    state: ConnectionState,
    account: AccountState.SignedIn,
    actions: Actions,
    onOpenTrial: () -> Unit,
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
                    style = WikiType.meta, color = colors.ink3,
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
        SettingRow("연결 시험", sub = "예시 메모로 AI가 잘 되는지, 사용량이 얼마인지 확인해요", onClick = onOpenTrial)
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
                    Text(name, Modifier.weight(1f), style = WikiType.item, color = colors.ink)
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
            style = WikiType.bodyCompact, color = colors.ink2,
        )
        WikiButton("Got it", Modifier.fillMaxWidth(), primary = true, onClick = actions.dismissPlanNotice)
    }
}

@Composable
fun Notice(text: String, code: String? = null) {
    Column(Modifier.fillMaxWidth().background(colors.fill, Corner).padding(Space.x4)) {
        Text(text, style = WikiType.support, color = colors.ink)
        if (code != null) Text(code, Modifier.padding(top = Space.x1), style = WikiType.meta, color = colors.ink3)
    }
}

@Composable
private fun WikiDialog(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismiss) {
        Column(
            Modifier.fillMaxWidth().background(colors.sheet, RoundedCornerShape(20.dp))
                .verticalScroll(rememberScrollState()).padding(Space.x5),
            verticalArrangement = Arrangement.spacedBy(Space.x3),
        ) {
            Text(title, Modifier.semantics { heading() }, style = WikiType.barTitle, color = colors.ink)
            content()
        }
    }
}

@Composable
private fun DialogButtons(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(Modifier.padding(top = Space.x2), horizontalArrangement = Arrangement.spacedBy(Space.x2), content = content)
}
