package com.supervisor515.mywiki

import android.content.Context
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.supervisor515.mywiki.core.SampleWiki
import com.supervisor515.mywiki.core.wiki.saveMemo
import com.supervisor515.mywiki.data.Draft
import com.supervisor515.mywiki.data.Photos
import com.supervisor515.mywiki.data.WikiDatabase
import com.supervisor515.mywiki.data.WikiStore
import com.supervisor515.mywiki.data.openWikiDatabase
import com.supervisor515.mywiki.ui.Actions
import com.supervisor515.mywiki.ui.MainScreen
import com.supervisor515.mywiki.ui.NavState
import com.supervisor515.mywiki.ui.Navigator
import com.supervisor515.mywiki.ui.Route
import com.supervisor515.mywiki.ui.Sheet
import com.supervisor515.mywiki.ui.Tab
import com.supervisor515.mywiki.ui.WikiTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.TimeZone

private const val PHONE = "ko-rKR-w390dp-h844dp-xhdpi"

/** 예시 위키로 진짜 저장소와 화면을 이어 본다. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE)
class WikiScreenTest {
    @get:Rule val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var database: WikiDatabase
    private lateinit var model: WikiModel
    private lateinit var nav: Navigator
    private val wiki get() = model.wiki.value!!

    @Before fun seoul() = TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"))

    @After fun close() {
        scope.cancel()
        database.close()
    }

    private fun start(route: Route = Route.Root(Tab.HOME), sheet: Sheet? = null, sample: Boolean = true, before: suspend WikiStore.() -> Unit = {}) {
        database = openWikiDatabase(context, "screen.db")
        val store = WikiStore(database.dao(), { SampleWiki.now })
        runBlocking {
            if (sample) store.change { SampleWiki.change }
            store.before()
        }
        model = WikiModel(store, Photos(File(context.filesDir, "photos")), scope)
        nav = Navigator(NavState(sheet = sheet))
        if (route != Route.Root(Tab.HOME)) if (route is Route.Root) nav.root(route.tab) else nav.open(route)
        if (sheet != null) nav.open(sheet)
        compose.setContent {
            WikiTheme {
                MainScreen(
                    ConnectionState(account = AccountState.SignedIn("tester@example.com", planEnabled = true)),
                    TrialState(), "0.2.1", Actions(), model, navigator = nav, clock = { SampleWiki.now },
                )
            }
        }
        until { model.wiki.value != null && model.drafts.value != null }
    }

    private fun until(what: () -> Boolean) {
        compose.waitUntil(5_000) {
            compose.waitForIdle()
            what()
        }
        compose.waitForIdle()
    }

    private fun see(text: String) = until { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    private fun click(text: String) {
        see(text)
        compose.onNodeWithText(text).performClick()
    }

    private fun scrollTo(matcher: SemanticsMatcher) = compose.onNode(hasScrollToNodeAction()).performScrollToNode(matcher)

    private fun shot(name: String) {
        compose.waitForIdle()
        captureScreenRoboImage(
            "src/test/screenshots/$name.png",
            RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.005f)),
        )
    }

    private fun shoot(name: String, route: Route, wait: String, sheet: Sheet? = null) {
        start(route, sheet)
        see(wait)
        shot(name)
    }

    @Test fun home() = shoot("home", Route.Root(Tab.HOME), "최근 바뀜")
    @Test @Config(qualifiers = "+night") fun homeDark() = shoot("home_dark", Route.Root(Tab.HOME), "최근 바뀜")
    @Test fun homeEmpty() {
        start(sample = false)
        see("무엇이든 적어 보세요")
        shot("home_empty")
    }
    @Test @Config(qualifiers = "ko-rKR-w360dp-h780dp-xhdpi", fontScale = 2f)
    fun homeLarge() = shoot("home_large", Route.Root(Tab.HOME), "문서 찾기")
    @Test fun homeBottom() {
        start()
        see("알찬 글")
        scrollTo(hasText("요리 6"))
        shot("home_bottom")
    }
    @Test fun categories() = shoot("categories", Route.Root(Tab.CATEGORY), "모든 문서")
    @Test fun category() = shoot("category", Route.CategoryPage("요리"), "하위 분류")
    @Test fun missing() = shoot("missing", Route.Missing, "언급")
    @Test fun memos() = shoot("memos", Route.Memos(), "내 메모")
    @Test fun recent() = shoot("recent", Route.Root(Tab.RECENT), "문서를 새로 만듦")
    @Test fun doc() = shoot("doc", Route.Doc(1), "조리법")
    @Test @Config(qualifiers = "+night") fun docDark() = shoot("doc_dark", Route.Doc(7), "안목해변")
    @Test @Config(qualifiers = "ko-rKR-w360dp-h780dp-xhdpi", fontScale = 2f)
    fun docLarge() = shoot("doc_large", Route.Doc(1), "김치찌개")
    @Test fun docChanged() {
        start(Route.Doc(8, changedAt = 2))
        scrollTo(hasText("1년권이 끝나는", substring = true))
        shot("doc_changed")
    }
    @Test fun docOld() = shoot("doc_old", Route.Doc(1, rev = 1), "이 판으로 되돌리기")
    @Test fun noDoc() = shoot("doc_missing", Route.NoDoc("쌀뜨물"), "이 제목으로 쓰기")
    @Test fun history() = shoot("history", Route.History(1), "분류 ‘김치 요리’")
    @Test fun diff() = shoot("diff", Route.Diff(8, 1, 2), "끝나는 날: 2026년")
    @Test fun more() = shoot("sheet_more", Route.Doc(1), "문서 지우기", Sheet.More(1))
    @Test fun memoSource() = shoot("sheet_memo", Route.Doc(1), "쓰인 문서", Sheet.MemoSource(2))
    @Test fun categorySheet() = shoot("sheet_categories", Route.Doc(1), "새 분류 이름", Sheet.Categories(1))

    @Test fun search() {
        start(Route.Root(Tab.SEARCH))
        compose.onNode(hasSetTextAction()).performTextInput("ㄱㅊㅉㄱ")
        see("‘ㄱㅊㅉㄱ’ 문서 만들기")
        compose.onNodeWithText("김치찌개").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextReplacement("순두부")
        see("강릉으로 넘어감")
        see("‘순두부’ 문서 만들기")
        shot("search")
    }

    /** 쓰기 → 저장 → 문서에 넣기 → 취소 → 다시 적용 */
    @Test fun writePlaceUndo() {
        start()
        click("쓰기")
        until { compose.onAllNodesWithText("완료").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction()).performTextInput("김치찌개에 두부 넣음")
        see("저장됨")
        shot("write")
        assertEquals("김치찌개에 두부 넣음", runBlocking { model.store.drafts() }.getValue(Draft.NEW).text)
        click("완료")
        see("메모를 저장했어요")
        shot("saved")
        assertTrue(runBlocking { model.store.drafts() }.isEmpty())
        assertEquals("김치찌개에 두부 넣음", wiki.waiting.single().text)
        click("문서에 넣기")
        see("어느 문서에 넣을까요?")
        shot("sheet_place")
        compose.onNodeWithText("김치찌개").performClick()
        until { nav.top.route == Route.Doc(1) }
        assertTrue(wiki.byId.getValue(1).content.body.contains("## 새로 보탠 내용\n- 김치찌개에 두부 넣음[^13]"))
        click("취소")
        until { wiki.waiting.size == 1 }
        assertTrue("새로 보탠" !in wiki.byId.getValue(1).content.body)
        click("다시 적용")
        until { wiki.waiting.isEmpty() }
        assertTrue("새로 보탠" in wiki.byId.getValue(1).content.body)
    }

    @Test fun appendToDocument() {
        start(Route.Doc(6))
        click("이 문서에 보탤 내용 쓰기")
        see("‘팥죽’에 보태기")
        compose.onNodeWithContentDescription("보탤 내용").performTextInput("팥은 하룻밤 불림")
        shot("sheet_append")
        click("완료")
        until { nav.sheet == null }
        assertTrue(wiki.byId.getValue(6).content.body.endsWith("- 팥은 하룻밤 불림[^13]"))
    }

    @Test fun editSection() {
        start(Route.Doc(1))
        see("조리법")
        scrollTo(hasContentDescription("조리법 편집"))
        compose.onNodeWithContentDescription("조리법 편집").performClick()
        see("[^2]")
        shot("edit")
        compose.onNodeWithContentDescription("글").performTextReplacement("50분간 끓인다.")
        compose.waitForIdle()
        compose.onNodeWithContentDescription("닫기").performClick()
        see("고친 내용을 버릴까요?")
        click("계속 고치기")
        click("저장")
        until { nav.top.route is Route.Doc }
        assertEquals(listOf("50분간 끓인다.[^13]"), wiki.byId.getValue(1).sections[1].lines)
        assertEquals("50분간 끓인다.", wiki.memos.first().text)
    }

    @Test fun deleteAndRevive() {
        start(Route.Doc(6), Sheet.More(6))
        see("문서 지우기")
        compose.onNodeWithText("문서 지우기").performScrollTo().performClick()
        until { wiki.find("팥죽") == null }
        click("취소")
        until { wiki.find("팥죽") != null }
    }

    @Test fun renameRefusedInsideSheet() {
        start(Route.Doc(6), Sheet.Rename(6))
        see("바꾸기")
        compose.onNodeWithContentDescription("새 제목").performTextReplacement("강릉")
        compose.onNodeWithText("바꾸기").performClick()
        see("같은 제목의 문서가 있어요")
        compose.onNodeWithContentDescription("새 제목").performTextReplacement("동지 팥죽")
        compose.onNodeWithText("바꾸기").performClick()
        until { wiki.find("팥죽")?.title == "동지 팥죽" }
    }

    /** 쓰던 글이 있는데 다른 제목으로 쓰기 시작해도 앞의 글을 잃지 않는다. */
    @Test fun startingAnotherKeepsTheDraft() {
        start(Route.NoDoc("쌀뜨물")) { saveDraft(Draft.NEW, Draft("쓰다 만 글")) }
        click("이 제목으로 쓰기")
        until { nav.top.route == Route.Write }
        assertEquals("쓰다 만 글", wiki.waiting.single().text)
        assertEquals(Draft(title = "쌀뜨물"), model.drafts.value!![Draft.NEW])
        compose.onNodeWithContentDescription("글").performTextInput("국물이 진해짐")
        click("완료")
        until { wiki.find("쌀뜨물") != null }
        until { nav.top.route is Route.Doc }
    }

    @Test fun linkOpensDocument() {
        start(Route.Diff(1, 2, 3))
        click("문서 보기")
        until { nav.top.route == Route.Doc(1, changedAt = 3) }
        compose.onAllNodesWithText("목차").onFirst().assertExists()
    }

    @Test fun waitingMemoIsListed() {
        start { change { now -> saveMemo("아직 자리 없음", emptyList(), now) } }
        click("자리를 기다리는 메모")
        see("아직 자리 없음")
        click("문서에 넣기")
        see("어느 문서에 넣을까요?")
    }

    @Test fun tapOpensAndLongPressPeeks() {
        start(Route.Doc(1))
        see("상위 문서: 찌개")
        val line = compose.onNodeWithText("상위 문서: 찌개")
        // "찌개"의 가운데를 길게 누른다. 손을 떼도 문서가 열리면 안 된다.
        line.performTouchInput { longClick(Offset(72.dp.toPx(), centerY)) }
        until { nav.sheet == Sheet.Peek("찌개") }
        assertEquals(Route.Doc(1), nav.top.route)
        nav.open(null)
        compose.waitForIdle()
        line.performTouchInput { click(Offset(72.dp.toPx(), centerY)) }
        until { nav.top.route == Route.Doc(3) }
    }

    @Test fun foldingHidesSubsections() {
        start(Route.Doc(1))
        see("목차")
        scrollTo(hasText("3. 역사"))
        compose.onNodeWithText("3. 역사").performClick()
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("3.1. 참치 시대").fetchSemanticsNodes().isEmpty())
        nav.jumpTo = 3
        see("3.1. 참치 시대")
    }
}
