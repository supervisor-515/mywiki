package com.supervisor515.mywiki.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.supervisor515.mywiki.AccountState
import com.supervisor515.mywiki.Browsing
import com.supervisor515.mywiki.ConnectionState
import com.supervisor515.mywiki.Look
import com.supervisor515.mywiki.Message
import com.supervisor515.mywiki.R
import com.supervisor515.mywiki.TidyPrefs
import com.supervisor515.mywiki.WikiModel
import com.supervisor515.mywiki.backup.Backups
import com.supervisor515.mywiki.github.Commits
import com.supervisor515.mywiki.core.wiki.Dates
import com.supervisor515.mywiki.tidy.LabRunner
import java.time.ZoneId
import kotlinx.coroutines.delay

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
    val openUrl: (String) -> Unit = {},
    val export: () -> Unit = {},
    val connectDrive: () -> Unit = {},
    val share: (String) -> Unit = {},
    val setLook: (Look) -> Unit = {},
    val setTidy: (TidyPrefs) -> Unit = {},
    val setWelcomed: () -> Unit = {},
    val togglePin: (Long) -> Unit = {},
    val recordView: (Long) -> Unit = {},
)

@Composable
fun MainScreen(
    connection: ConnectionState,
    version: String,
    actions: Actions,
    model: WikiModel,
    look: Look = Look(),
    tidy: TidyPrefs = TidyPrefs(),
    welcomed: Boolean = true,
    browsing: Browsing = Browsing(),
    lab: LabRunner? = null,
    backups: Backups? = null,
    commits: Commits? = null,
    navigator: Navigator = rememberSaveable(saver = Navigator.Saver) { Navigator() },
    clock: () -> Long = System::currentTimeMillis,
) {
    val wiki by model.wiki.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize().background(colors.bg)) {
        val current = wiki
        if (current != null) {
            val ui = remember(current, navigator.state, browsing) {
                WikiUi(model, navigator, current, Dates(clock(), ZoneId.systemDefault()), browsing, actions.togglePin, actions.recordView)
            }
            ProvideUi(ui) {
                val fresh = !welcomed && current.byId.isEmpty() && current.memoById.isEmpty()
                when {
                    !fresh || connection.account is AccountState.SignedIn -> {
                        Screens(connection, version, actions, look, tidy, lab, backups, commits, clock)
                        SheetHost(tidy.mode)
                        TidyNews()
                        ImportDialog()
                        if (backups != null) {
                            RestoreDialog(backups)
                            BackupNewsBar(backups)
                        }
                    }
                    connection.account is AccountState.SignedOut -> Welcome(actions)
                }
            }
        }
        if (connection.showPlanNotice) PlanNotice(actions)
    }
}

/** 정리가 끝나면 아래쪽에 알린다. 그 메모를 보고 있으면 화면이 저절로 바뀌므로 알리지 않는다. */
@Composable
private fun TidyNews() {
    val ui = rememberUpdatedState(ui)
    LaunchedEffect(Unit) {
        val model = ui.value.model
        model.tidying.finished.collect { memoId ->
            val job = model.jobs.value[memoId] ?: return@collect
            val here = resultRoute(memoId)
            val news = job.news(model.wiki.value ?: return@collect, model.jobs.value) ?: return@collect
            if (here is Route.Doc || ui.value.nav.top.route != here) model.message.value = Message(news, result = memoId)
        }
    }
}

@Composable
private fun Screens(
    connection: ConnectionState, version: String, actions: Actions, look: Look, tidy: TidyPrefs, lab: LabRunner?, backups: Backups?, commits: Commits?, clock: () -> Long,
) {
    val nav = ui.nav
    val holder = rememberSaveableStateHolder()
    val top = nav.top
    val tab = (top.route as? Route.Root)?.tab ?: Tab.SEARCH.takeIf { top.route == Route.Search }
    BackHandler(enabled = nav.canGoBack, onBack = nav::back)

    // 지나간 화면의 스크롤 위치는 버린다.
    var known by remember { mutableStateOf(emptySet<Int>()) }
    LaunchedEffect(nav.state) {
        val keys = nav.state.stack.mapTo(HashSet()) { it.key }
        (known - keys).forEach(holder::removeState)
        known = keys
    }

    val sides = WindowInsetsSides.Top + WindowInsetsSides.Horizontal
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(if (tab == null) sides + WindowInsetsSides.Bottom else sides))) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                holder.SaveableStateProvider(top.key) { Screen(top.route, connection, version, actions, look, tidy, lab, backups, commits, clock) }
                if (tab == Tab.HOME || tab == Tab.CATEGORY || tab == Tab.RECENT) {
                    WriteButton(Modifier.align(Alignment.BottomEnd).padding(end = Space.x5, bottom = Space.x4))
                }
            }
            if (tab != null) TabBar(tab, onSelect = nav::root)
        }
        if (nav.sheet == null) {
            val above = when {
                top.route is Route.Doc || top.route is Route.Diff || top.route is Route.Saved || top.route is Route.NoDoc -> 88.dp
                tab == null || tab == Tab.SEARCH || tab == Tab.SETTINGS -> 76.dp
                else -> 144.dp
            }
            MessageBar(Modifier.align(Alignment.BottomCenter).then(if (tab != null) Modifier.navigationBarsPadding() else Modifier).padding(bottom = above))
        }
    }
}

@Composable
private fun Screen(
    route: Route, connection: ConnectionState, version: String, actions: Actions, look: Look, tidy: TidyPrefs, lab: LabRunner?, backups: Backups?, commits: Commits?, clock: () -> Long,
) {
    val ui = ui
    val wiki = ui.wiki
    val back = ui.nav::back
    @Composable
    fun page(title: String, content: @Composable () -> Unit) = Column(Modifier.fillMaxSize()) {
        TopBar(title, onIcon = back)
        content()
    }
    when (route) {
        is Route.Root -> when (route.tab) {
            Tab.HOME -> HomeScreen(connected = (connection.account as? AccountState.SignedIn)?.planEnabled ?: (connection.account is AccountState.Loading)) {
                if (backups != null) BackupHint(backups, clock())
            }
            Tab.CATEGORY -> CategoriesTab()
            Tab.SEARCH -> SearchScreen()
            Tab.RECENT -> RecentScreen()
            Tab.SETTINGS -> SettingsScreen(connection, version, actions, look, tidy, backups, commits, onOpenLab = { ui.nav.open(Route.Lab) })
        }
        Route.Search -> SearchScreen()
        is Route.CategoryPage -> page("분류: ${route.name}") { CategoryScreen(route.name) }
        is Route.AllDocuments -> page("모든 문서") { AllDocumentsScreen(route) }
        Route.Uncategorized -> page("분류 대기") { UncategorizedScreen() }
        Route.Missing -> page("만들어야 할 문서") { MissingScreen() }
        is Route.Memos -> page(if (route.docId != null) "원본 메모" else if (route.waitingOnly) "자리를 기다리는 메모" else "내 메모") { MemosScreen(route) }
        is Route.Doc -> DocScreen(route)
        is Route.NoDoc -> {
            // 쓰고 돌아오면 그 사이 생긴 문서를 보여 준다.
            val doc = wiki.find(route.title)
            if (doc != null) DocScreen(Route.Doc(doc.id)) else NoDocScreen(route.title)
        }
        is Route.History -> page("${wiki.byId[route.docId]?.title}의 역사") { HistoryScreen(route.docId) }
        is Route.Diff -> page(wiki.byId[route.docId]?.title.orEmpty()) { DiffScreen(route) }
        Route.Write -> WriteScreen(tidy.mode)
        is Route.Edit -> EditScreen(route)
        is Route.Saved -> SavedScreen(route.memoId)
        Route.Organize -> page("위키 전체 정리") { OrganizeScreen() }
        is Route.Retire -> page("‘${route.title}’ 흔적 정리") { RetireScreen(route.title) }
        Route.Commits -> page("GitHub 커밋") { commits?.let { CommitsScreen(it, actions.openUrl) } }
        Route.Backup -> page("백업") { backups?.let { BackupScreen(it, actions) } }
        Route.Lab -> page("품질 시험") { lab?.let { LabScreen(it, actions.share) } }
    }
}

@Composable
private fun WriteButton(modifier: Modifier) {
    val ui = ui
    Row(
        modifier.shadow(6.dp, RoundedCornerShape(26.dp)).background(colors.accent, RoundedCornerShape(26.dp)).clip(RoundedCornerShape(26.dp))
            .clickable(role = Role.Button) { ui.write() }.heightIn(min = 52.dp).padding(start = 18.dp, end = 22.dp),
        horizontalArrangement = Arrangement.spacedBy(Space.x2), verticalAlignment = Alignment.CenterVertically,
    ) {
        WikiIcon(R.drawable.ic_write, colors.onAccent, Modifier.size(20.dp))
        Text("쓰기", style = type.item, color = colors.onAccent)
    }
}

/** 방금 한 일을 알리고 취소할 기회를 준다. */
@Composable
fun MessageBar(modifier: Modifier = Modifier) {
    val model = ui.model
    val nav = ui.nav
    val message = model.message.collectAsStateWithLifecycle().value ?: return
    LaunchedEffect(message) {
        delay(7_000)
        model.message.compareAndSet(message, null)
    }
    Row(
        modifier.fillMaxWidth().padding(horizontal = Space.x4).background(colors.ink, Corner)
            .heightIn(min = 52.dp).padding(start = Space.x4, end = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(message.text, Modifier.weight(1f).padding(vertical = Space.x3), style = type.chip, color = colors.bg)
        message.undo?.let { TextAction(message.undoLabel, color = colors.bg, style = type.item) { model.undo(message) } }
        message.result?.let { id -> TextAction("보기", color = colors.bg, style = type.item) {
            model.message.value = null
            nav.open(resultRoute(id))
        } }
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
                        style = type.tab.copy(color = color, textAlign = TextAlign.Center),
                        maxLines = 1,
                        autoSize = TextAutoSize.StepBased(minFontSize = 6.sp, maxFontSize = type.tab.fontSize),
                    )
                }
            }
        }
    }
}
