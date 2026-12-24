package com.supervisor515.mywiki.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.supervisor515.mywiki.ConnectionState
import com.supervisor515.mywiki.ProblemKind
import com.supervisor515.mywiki.TrialState
import com.supervisor515.mywiki.core.ai.TrialPrompt
import java.util.Locale

/** 1단계에서 로그인, 답변, 토큰 갱신, 사용량을 실제 폰으로 확인하는 화면 */
@Composable
fun TrialScreen(connection: ConnectionState, trial: TrialState, actions: Actions, onBack: () -> Unit) {
    val field = rememberTextFieldState(TrialPrompt.SAMPLE)
    val memo = field.text.toString()

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        BackBar("연결 시험", onBack)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState())
                .padding(start = Space.x5, end = Space.x5, top = Space.x2, bottom = Space.x6),
            verticalArrangement = Arrangement.spacedBy(Space.x3),
        ) {
            Text("메모", style = WikiType.subsection, color = colors.ink)
            BasicTextField(
                field,
                Modifier.fillMaxWidth().background(colors.fill, Corner).padding(Space.x4)
                    .semantics { contentDescription = "시험할 메모" },
                textStyle = WikiType.bodyCompact.copy(color = colors.ink),
                cursorBrush = SolidColor(colors.accent),
            )
            WikiButton(
                if (trial.running) "정리하는 중" else "정리해 보기",
                Modifier.fillMaxWidth(),
                primary = true,
                enabled = !trial.running && memo.isNotBlank() && connection.model != null,
            ) { actions.runTrial(memo) }
            if (connection.model == null) {
                Text(
                    connection.modelsProblem?.message() ?: "모델 목록을 불러오면 시험할 수 있어요.",
                    style = WikiType.support, color = colors.ink2,
                )
            }

            trial.problem?.let {
                Notice(it.message(), it.code)
                if (it.kind == ProblemKind.USAGE_LIMIT) {
                    WikiButton("Manage usage", Modifier.fillMaxWidth(), primary = true) { actions.openUrl(USAGE_URL) }
                }
            }
            if (trial.text.isNotEmpty()) {
                Text("결과", style = WikiType.subsection, color = colors.ink)
                SelectionContainer { Text(trial.text, style = WikiType.body, color = colors.ink) }
            }
            if (trial.answer != null) {
                Text(
                    trial.summary(),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = WikiType.support, color = colors.ink2,
                )
            }

            Text("로그인 유지", Modifier.padding(top = Space.x4), style = WikiType.subsection, color = colors.ink)
            Text(
                "로그인 정보는 1시간마다 새로 받아요. 기다리지 않고 지금 받아 볼 수 있어요.",
                style = WikiType.support, color = colors.ink2,
            )
            WikiButton(
                when (trial.refresh) {
                    TrialState.Refresh.RUNNING -> "받는 중"
                    TrialState.Refresh.DONE -> "새로 받았어요. 다시 해 보기"
                    null -> "로그인 정보 새로 받기"
                },
                Modifier.fillMaxWidth(),
                enabled = trial.refresh != TrialState.Refresh.RUNNING,
                onClick = actions.testRefresh,
            )
        }
    }
}

private fun TrialState.summary(): String {
    val time = String.format(Locale.KOREA, "%s · %.1f초", model, seconds)
    val usage = answer?.usage ?: return "$time · 사용량을 알려 주지 않았어요"
    return String.format(
        Locale.KOREA, "%s\n토큰 %,d개 (입력 %,d, 출력 %,d, 그중 생각 %,d)",
        time, usage.total, usage.input, usage.output, usage.reasoning,
    )
}
