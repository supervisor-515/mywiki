package com.supervisor515.mywiki.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.supervisor515.mywiki.ConnectionState
import com.supervisor515.mywiki.R
import com.supervisor515.mywiki.TrialState

enum class Tab(val label: String, @param:DrawableRes val icon: Int, @param:DrawableRes val selectedIcon: Int) {
    HOME("대문", R.drawable.ic_home, R.drawable.ic_home_fill),
    CATEGORY("분류", R.drawable.ic_category, R.drawable.ic_category_fill),
    SEARCH("검색", R.drawable.ic_search, R.drawable.ic_search_fill),
    RECENT("최근 바뀜", R.drawable.ic_recent, R.drawable.ic_recent_fill),
    SETTINGS("설정", R.drawable.ic_settings, R.drawable.ic_settings_fill),
}

/** 화면이 할 수 있는 일. 화면은 저장소나 통신을 직접 알지 못한다. */
class Actions(
    val signIn: (register: Boolean, askConsent: Boolean) -> Unit = { _, _ -> },
    val cancelSignIn: () -> Unit = {},
    val signOut: () -> Unit = {},
    val dismissPlanNotice: () -> Unit = {},
    val chooseModel: (String?) -> Unit = {},
    val reloadModels: () -> Unit = {},
    val runTrial: (String) -> Unit = {},
    val testRefresh: () -> Unit = {},
    val openUrl: (String) -> Unit = {},
)

@Composable
fun MainScreen(
    connection: ConnectionState,
    trial: TrialState,
    version: String,
    actions: Actions,
    startTab: Tab = Tab.HOME,
    startInTrial: Boolean = false,
) {
    var tab by rememberSaveable { mutableStateOf(startTab) }
    var inTrial by rememberSaveable { mutableStateOf(startInTrial) }

    Box(Modifier.fillMaxSize().background(colors.bg)) {
        if (inTrial) {
            BackHandler { inTrial = false }
            TrialScreen(connection, trial, actions, onBack = { inTrial = false })
        } else {
            BackHandler(enabled = tab != Tab.HOME) { tab = Tab.HOME }
            Column(
                Modifier.fillMaxSize().windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                ),
            ) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when (tab) {
                        Tab.SETTINGS -> SettingsScreen(connection, version, actions, onOpenTrial = { inTrial = true })
                        else -> EmptyTab(tab)
                    }
                }
                TabBar(tab, onSelect = { tab = it })
            }
        }
        if (connection.showPlanNotice) PlanNotice(actions)
    }
}

/** 문서 기능이 들어오기 전까지의 빈 화면 */
@Composable
private fun EmptyTab(tab: Tab) {
    Column(Modifier.fillMaxSize()) {
        ScreenTitle(if (tab == Tab.HOME) "내 위키" else tab.label)
        Text(
            "아직 문서가 없어요. 글을 쓰고 읽는 기능은 다음 버전에 들어가요. 지금은 설정에서 ChatGPT 연결을 시험할 수 있어요.",
            Modifier.padding(horizontal = Space.x5),
            style = WikiType.bodyCompact, color = colors.ink2,
        )
    }
}

@Composable
private fun TabBar(selected: Tab, onSelect: (Tab) -> Unit) {
    Column(Modifier.background(colors.bg)) {
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(colors.line))
        Row(Modifier.fillMaxWidth().navigationBarsPadding().selectableGroup()) {
            Tab.entries.forEach { tab ->
                val on = tab == selected
                val color = if (on) colors.ink else colors.ink3
                Column(
                    Modifier.weight(1f).heightIn(min = 62.dp)
                        .selectable(selected = on, role = Role.Tab) { onSelect(tab) }
                        .padding(vertical = Space.x2),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    WikiIcon(if (on) tab.selectedIcon else tab.icon, color)
                    Spacer(Modifier.height(Space.x1))
                    // 글씨를 크게 키워도 한 줄에 남도록 칸에 맞춰 줄인다.
                    BasicText(
                        tab.label,
                        style = WikiType.tab.copy(color = color, textAlign = TextAlign.Center),
                        maxLines = 1,
                        autoSize = TextAutoSize.StepBased(minFontSize = 6.sp, maxFontSize = WikiType.tab.fontSize),
                    )
                }
            }
        }
    }
}
