package com.supervisor515.mywiki.ui

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.supervisor515.mywiki.Browsing
import com.supervisor515.mywiki.WikiModel
import com.supervisor515.mywiki.core.wiki.Dates
import com.supervisor515.mywiki.core.wiki.Document
import com.supervisor515.mywiki.core.wiki.Wiki
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class DocSort { RECENT, TITLE, LINKS, SIZE }

/** 화면 하나. 앱이 종료됐다가 돌아와도 그대로 열 수 있게 저장할 수 있는 값만 가진다. */
@Serializable
sealed interface Route {
    @Serializable data class Root(val tab: Tab) : Route
    @Serializable data object Search : Route
    @Serializable data class CategoryPage(val name: String) : Route
    @Serializable data class AllDocuments(val category: String? = null, val sort: DocSort = DocSort.RECENT) : Route
    @Serializable data object Uncategorized : Route
    @Serializable data object Missing : Route
    /** @property docId 이 문서의 근거가 된 메모만 */
    @Serializable data class Memos(val docId: Long? = null, val waitingOnly: Boolean = false) : Route
    /**
     * @property rev 지난 판을 볼 때의 판 번호
     * @property changedAt 이 판에서 바뀐 곳을 표시한다.
     */
    @Serializable data class Doc(val id: Long, val rev: Int? = null, val changedAt: Int? = null) : Route
    @Serializable data class NoDoc(val title: String) : Route
    @Serializable data class History(val docId: Long) : Route
    @Serializable data class Diff(val docId: Long, val before: Int, val after: Int) : Route
    @Serializable data object Write : Route
    @Serializable data class Edit(val docId: Long) : Route
    @Serializable data class Saved(val memoId: Long) : Route
    @Serializable data object Lab : Route
    @Serializable data object Backup : Route
    @Serializable data object Commits : Route

    /** 위키 전체를 새 형식으로 정리하기 */
    @Serializable data object Organize : Route

    /** 문서를 지우면서 가리키던 곳 치우기. 이미 지운 제목도 된다. */
    @Serializable data class Retire(val title: String) : Route
}

/** 아래에서 올라오는 화면 */
@Serializable
sealed interface Sheet {
    @Serializable data class MemoSource(val memoId: Long) : Sheet
    /** @property note 웹에서 온 내용의 출처 */
    @Serializable data class Footnote(val number: Int, val text: String) : Sheet
    @Serializable data class Research(val title: String) : Sheet
    @Serializable data class Peek(val title: String) : Sheet
    @Serializable data class More(val docId: Long) : Sheet
    @Serializable data class Backlinks(val docId: Long) : Sheet
    @Serializable data class Contents(val docId: Long) : Sheet
    @Serializable data class Append(val docId: Long) : Sheet
    /** AI에게 고쳐 달라고 한다. [index]가 null이면 문서에서 말한 곳을 찾는다. */
    @Serializable data class Ask(val docId: Long, val index: Int? = null) : Sheet
    @Serializable data class Categories(val docId: Long) : Sheet
    @Serializable data class Rename(val docId: Long) : Sheet
    /** 지울 때 가리키던 곳을 어떻게 할지 */
    @Serializable data class Retire(val title: String) : Sheet
    @Serializable data class Redirect(val title: String) : Sheet
    @Serializable data class RevisionMenu(val docId: Long, val n: Int) : Sheet
    @Serializable data class Place(val memoId: Long) : Sheet
    @Serializable data class Section(val docId: Long, val index: Int) : Sheet
    @Serializable data class Fact(val docId: Long, val index: Int) : Sheet
    @Serializable data class Conflict(val memoId: Long, val docIds: List<Long>) : Sheet
    /** 새 글의 정리 방식 */
    @Serializable data object Mode : Sheet
    @Serializable data object FontLicense : Sheet
}

@Serializable
data class Entry(val key: Int, val route: Route)

@Serializable
data class NavState(val stack: List<Entry> = listOf(Entry(0, Route.Root(Tab.HOME))), val sheet: Sheet? = null)

class Navigator(initial: NavState = NavState()) {
    var state by mutableStateOf(initial)
        private set

    /** 목차에서 고른 단락. 문서 화면이 그 자리로 옮긴 뒤 비운다. */
    var jumpTo by mutableStateOf<Int?>(null)

    val top get() = state.stack.last()
    val sheet get() = state.sheet
    val canGoBack get() = state.stack.size > 1 || top.route != Route.Root(Tab.HOME)

    private fun next() = state.stack.maxOf { it.key } + 1

    fun open(route: Route) {
        state = NavState(if (top.route == route) state.stack else state.stack + Entry(next(), route))
    }

    /** 지금 화면을 없애고 그 자리에 연다. */
    fun replace(route: Route) {
        state = NavState(state.stack.dropLast(1) + Entry(next(), route))
    }

    fun root(tab: Tab) {
        // 대문은 늘 맨 아래에 두어 스크롤 위치를 지킨다.
        val home = state.stack.first()
        state = NavState(if (tab == Tab.HOME) listOf(home) else listOf(home, Entry(next(), Route.Root(tab))))
    }

    fun back() {
        state = if (state.stack.size > 1) NavState(state.stack.dropLast(1)) else NavState()
    }

    fun open(sheet: Sheet?) {
        state = state.copy(sheet = sheet)
    }

    companion object {
        val Saver = Saver<Navigator, String>(
            save = { Json.encodeToString(NavState.serializer(), it.state) },
            // 앱을 새 버전으로 바꾼 뒤에는 옛 화면을 모를 수 있다.
            restore = { saved -> Navigator(runCatching { Json.decodeFromString(NavState.serializer(), saved) }.getOrDefault(NavState())) },
        )
    }
}

/** 화면마다 필요한 것을 한데 묶었다. */
class WikiUi(
    val model: WikiModel,
    val nav: Navigator,
    val wiki: Wiki,
    val dates: Dates,
    val browsing: Browsing = Browsing(),
    val togglePin: (Long) -> Unit = {},
    val recordView: (Long) -> Unit = {},
) {
    /** 대문에 고정한 문서 목록 (지운 문서는 뺀다) */
    val pinnedDocs: List<Document> by lazy {
        browsing.pinned.mapNotNull { wiki.byId[it]?.takeUnless { d -> d.gone } }
    }

    /** 최근 열어본 문서 목록 (지운 문서는 뺀다) */
    val recentDocs: List<Document> by lazy {
        browsing.recent.mapNotNull { wiki.byId[it]?.takeUnless { d -> d.gone } }
    }

    /** 있는 문서면 열고, 없으면 새로 쓸 수 있는 화면을 연다. */
    fun openTitle(title: String) {
        val doc = wiki.find(title)
        nav.open(if (doc != null) Route.Doc(doc.id) else Route.NoDoc(title))
    }

    fun open(doc: Document) = nav.open(Route.Doc(doc.id))

    fun write() = nav.open(Route.Write)

    fun write(title: String) = model.startWriting(title) { write() }
}

private val LocalUi = staticCompositionLocalOf<WikiUi> { error("위키를 아직 읽지 않았다") }

val ui: WikiUi
    @Composable get() = LocalUi.current

@Composable
fun ProvideUi(value: WikiUi, content: @Composable () -> Unit) =
    androidx.compose.runtime.CompositionLocalProvider(LocalUi provides value, content = content)
