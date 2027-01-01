package com.supervisor515.mywiki

import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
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
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.supervisor515.mywiki.core.SampleWiki
import com.supervisor515.mywiki.core.ai.Answer
import com.supervisor515.mywiki.core.ai.WebLink
import com.supervisor515.mywiki.core.tidy.Lab
import com.supervisor515.mywiki.core.tidy.Shelved
import com.supervisor515.mywiki.core.tidy.WrittenDocument
import com.supervisor515.mywiki.core.tidy.WrittenSection
import com.supervisor515.mywiki.core.wiki.place
import com.supervisor515.mywiki.data.Draft
import androidx.compose.ui.test.swipeUp
import com.supervisor515.mywiki.core.tidy.Found
import com.supervisor515.mywiki.core.tidy.Review
import com.supervisor515.mywiki.core.tidy.Shortened
import com.supervisor515.mywiki.core.tidy.TidyMode
import com.supervisor515.mywiki.core.tidy.TidyStep
import com.supervisor515.mywiki.core.tidy.Written
import com.supervisor515.mywiki.core.tidy.label
import com.supervisor515.mywiki.core.wiki.edit
import com.supervisor515.mywiki.core.wiki.editable
import com.supervisor515.mywiki.core.wiki.saveMemo
import com.supervisor515.mywiki.data.Photos
import com.supervisor515.mywiki.data.WikiDatabase
import com.supervisor515.mywiki.data.WikiStore
import com.supervisor515.mywiki.data.toJob
import com.supervisor515.mywiki.data.toRow
import com.supervisor515.mywiki.data.openWikiDatabase
import com.supervisor515.mywiki.tidy.Tidying
import com.supervisor515.mywiki.ui.Actions
import com.supervisor515.mywiki.ui.MainScreen
import com.supervisor515.mywiki.ui.NavState
import com.supervisor515.mywiki.ui.Navigator
import com.supervisor515.mywiki.ui.Route
import com.supervisor515.mywiki.ui.Sheet
import com.supervisor515.mywiki.core.wiki.setLocked
import com.supervisor515.mywiki.ui.orders
import com.supervisor515.mywiki.ui.Tab
import com.supervisor515.mywiki.ui.WikiTheme
import java.io.File
import com.supervisor515.mywiki.core.wiki.delete
import com.supervisor515.mywiki.core.wiki.importAll
import com.supervisor515.mywiki.core.wiki.WikiFile
import com.supervisor515.mywiki.core.wiki.Wiki
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry
import androidx.compose.ui.test.onLast
import com.supervisor515.mywiki.data.TidyJob
import java.util.TimeZone
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val PHONE = "ko-rKR-w390dp-h844dp-xhdpi"

/** 예시 위키로 진짜 저장소와 화면을 이어 본다. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE)
class WikiScreenTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @get:Rule(order = 0) val closing: Closing = Closing(scope) { database }
    @get:Rule(order = 1) val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var database: WikiDatabase
    private lateinit var model: WikiModel
    private lateinit var nav: Navigator
    private val ai = FakeAssistant()
    private val wiki get() = model.wiki.value!!
    private val browsing = androidx.compose.runtime.mutableStateOf(Browsing())

    @Before fun seoul() = TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"))

    private fun start(
        route: Route = Route.Root(Tab.HOME),
        sheet: Sheet? = null,
        sample: Boolean = true,
        initialBrowsing: Browsing = Browsing(),
        before: suspend WikiStore.() -> Unit = {},
    ) {
        database = openWikiDatabase(context, "screen.db", closing.executor)
        val store = WikiStore(database.dao(), { SampleWiki.now })
        runBlocking {
            if (sample) store.change { SampleWiki.change }
            store.before()
        }
        browsing.value = initialBrowsing
        model = WikiModel(store, Photos(File(context.filesDir, "photos")), Tidying(store, ai, scope, clock = { SampleWiki.now }), scope)
        nav = Navigator(NavState(sheet = sheet))
        if (route != Route.Root(Tab.HOME)) if (route is Route.Root) nav.root(route.tab) else nav.open(route)
        if (sheet != null) nav.open(sheet)
        val actions = Actions(
            togglePin = { id ->
                val cur = browsing.value
                browsing.value = cur.copy(pinned = if (id in cur.pinned) cur.pinned - id else listOf(id) + cur.pinned)
            },
            recordView = { id ->
                val cur = browsing.value
                if (cur.recent.firstOrNull() != id) {
                    browsing.value = cur.copy(recent = (listOf(id) + cur.recent.filterNot { it == id }).take(20))
                }
            },
        )
        compose.setContent {
            WikiTheme {
                MainScreen(
                    ConnectionState(account = AccountState.SignedIn("tester@example.com", planEnabled = true)),
                    "0.2.1", actions, model, browsing = browsing.value, navigator = nav, clock = { SampleWiki.now },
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
        until { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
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

    @Test fun home() = shoot("home", Route.Root(Tab.HOME), "분류로 바로 찾기")
    @Test @Config(qualifiers = "+night") fun homeDark() = shoot("home_dark", Route.Root(Tab.HOME), "분류로 바로 찾기")
    @Test fun homeEmpty() {
        start(sample = false)
        see("무엇이든 적어 보세요")
        shot("home_empty")
    }
    @Test @Config(qualifiers = "ko-rKR-w360dp-h780dp-xhdpi", fontScale = 2f)
    fun homeLarge() = shoot("home_large", Route.Root(Tab.HOME), "문서 찾기")
    @Test fun homeBottom() {
        start()
        see("분류로 바로 찾기")
        scrollTo(hasText("오늘의 역사"))
        shot("home_bottom")
    }
    @Test fun categories() = shoot("categories", Route.Root(Tab.CATEGORY), "모든 문서")
    @Test fun category() = shoot("category", Route.CategoryPage("요리"), "하위 분류")
    @Test fun allDocuments() = shoot("all_documents", Route.AllDocuments(), "문서 10개")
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
        until { compose.onAllNodes(hasStateDescription("바뀜")).fetchSemanticsNodes().isNotEmpty() }
        shot("doc_changed")
    }
    @Test fun docOld() = shoot("doc_old", Route.Doc(1, rev = 1), "이 판으로 되돌리기")
    @Test fun noDoc() = shoot("doc_missing", Route.NoDoc("쌀뜨물"), "이 제목으로 쓰기")
    @Test fun history() = shoot("history", Route.History(1), "분류 ‘김치 요리’")
    @Test fun diff() = shoot("diff", Route.Diff(8, 1, 2), "끝나는 날: 2026년")
    @Test fun more() = shoot("sheet_more", Route.Doc(1), "문서 지우기", Sheet.More(1))
    @Test fun memoSource() = shoot("sheet_memo", Route.Doc(1), "쓰인 문서", Sheet.MemoSource(2))
    @Test fun categorySheet() = shoot("sheet_categories", Route.Doc(1), "새 분류 이름", Sheet.Categories(1))

    /** 지어낸 무거운 문서들. 표, 그래프, 할 일, 하위 단락이 있다. */
    private fun startHeavy(title: String, sheet: Sheet? = null, extra: String? = null) {
        start(Route.NoDoc(title), sheet, sample = false) {
            for (doc in Lab.wiki.documents) change { now ->
                val memo = saveMemo(Lab.wiki.memoById.getValue(doc.memoIds.single()).text, emptyList(), now).memos.single()
                place(memo, doc.title, now)
            }
            if (extra != null) change { now -> place(saveMemo(extra, emptyList(), now).memos.single(), title, now) }
        }
    }

    @Test fun heavy() {
        startHeavy("달리기")
        see("월별 기록")
        shot("doc_heavy")
        scrollTo(hasText("2. 월별 기록"))
        compose.onNode(hasScrollToNodeAction()).performTouchInput { swipeUp(centerY + 200f, centerY - 300f) }
        shot("doc_heavy_table")
    }

    @Test @Config(qualifiers = "+night") fun heavyDark() {
        startHeavy("오사카 여행 계획")
        see("개요")
        scrollTo(hasText("4. 숙소 후보"))
        shot("doc_heavy_dark")
    }

    @Test @Config(qualifiers = "ko-rKR-w360dp-h780dp-xhdpi", fontScale = 2f) fun heavyLarge() {
        startHeavy("커피 원두 기록")
        see("커피 원두 기록")
        scrollTo(hasText("2. 비교"))
        shot("doc_heavy_large")
    }

    /** 문법을 모두 쓴 문서 */
    @Test fun everyBlock() {
        startHeavy(
            "모두",
            extra = """
                # 모두
                ## 글
                **굵게**, *기울임*, `2026-12-24`, ~~지움~~, [바깥 링크](https://example.com/a), https://example.com/b 그리고 [[달리기]].[^spec]
                > 안내문이다. **중요**하다.
                > 둘째 줄이다.
                - 하나
                  - 둘
                1. 첫째
                - [ ] 할 일
                - [x] 끝낸 일
                <details><summary>접힌 이력</summary>

                - 숨은 글
                </details>
                #### 작은 단락
                | 제목 | |
                |---|---|
                | 여러 줄 | 첫 줄<br>둘째 줄 |

                [^spec]: [설명서](https://example.com/spec), 확인일 2026-12-01
            """.trimIndent(),
        )
        see("안내문이다. 중요하다.")
        shot("doc_blocks")
        assertTrue(compose.onAllNodesWithText("숨은 글").fetchSemanticsNodes().isEmpty())
        scrollTo(hasText("접힌 이력"))
        click("접힌 이력")
        see("숨은 글")
        scrollTo(hasText("설명서", substring = true))
        see("확인일 2026-12-01")
    }

    @Test fun researchFillsTheDocument() {
        ai.answer = { prompt ->
            when (prompt.name) {
                "research" -> Answer("구름 3의 무게는 270g이다.", null, listOf(WebLink(15, "제조사", "https://example.com/cloud3")))
                "review" -> Review()
                else -> Written(listOf(WrittenDocument("운동화", "공식 무게 추가", sections = listOf(WrittenSection(heading = "공식 사양", text = "제조사는 구름 3의 무게를 270g으로 적었다.[^웹8-1]")))))
            }
        }
        startHeavy("운동화")
        see("개요")
        nav.open(Sheet.More(wiki.find("운동화")!!.id))
        click("조사해서 채우기")
        see("비우면 아쉬운 몇 가지만 찾아요")
        shot("sheet_research")
        click("조사하기")
        see("조사한 내용으로 ‘운동화’ 문서를 채웠어요")
        see("공식 무게 추가")
        shot("result_research")
        assertEquals(mapOf("웹8-1" to "[제조사](https://example.com/cloud3), 확인일 2026-12-24"), wiki.find("운동화")!!.notes)
        assertTrue(wiki.waiting.isEmpty())
        click("되돌리기")
        until { "270g" !in wiki.find("운동화")!!.content.body }
        see("다시 조사하기")
        assertTrue("시킨 말은 문서에 넣을 메모가 아니다", wiki.waiting.isEmpty())
    }

    @Test fun editingTidiesOnlyWhatChanged() {
        val inputs = ArrayList<String>()
        ai.answer = { prompt ->
            inputs += prompt.input
            if (prompt.name == "review") Review()
            else Written(listOf(WrittenDocument("김치찌개", "문장 다듬음", sections = listOf(WrittenSection(at = "2", heading = "", old = "50분 끓임 더 진함[^13]", text = "50분간 끓이면 더 진하다.[^13]")))))
        }
        start(Route.Doc(1), Sheet.Section(1, 1))
        click("직접 고치기")
        until { nav.top.route is Route.Edit }
        compose.onNode(hasSetTextAction()).performTextReplacement("50분 끓임 더 진함")
        click("저장")
        until { "50분간 끓이면 더 진하다.[^13]" in wiki.byId.getValue(1).content.body }
        see("‘김치찌개’ 문서에서 고친 곳을 정리했어요")
        assertEquals(listOf("write", "review"), ai.asked)
        assertTrue(inputs.all { "참치 캔 하나가 들어갔다" !in it.substringAfter("<단락") && "앞다리살]] 300g" in it })
        val job = model.jobs.value.values.single { it.task.edit }
        assertEquals(job, job.toRow().toJob())
        assertTrue(wiki.waiting.isEmpty())
    }

    @Test fun askToEditOneSection() {
        startHeavy("운동화")
        see("개요")
        val doc = wiki.find("운동화")!!
        val index = doc.sections.indexOfFirst { it.level > 0 && it.lines.any(String::isNotBlank) }
        val old = doc.sections[index].lines.first(String::isNotBlank)
        var input = ""
        ai.answer = { prompt ->
            if (prompt.name == "review") Review() else {
                input = prompt.input
                Written(listOf(WrittenDocument("운동화", "첫 줄 지움", sections = listOf(WrittenSection(at = doc.sections[index].number, heading = "", old = old, text = "")))))
            }
        }
        nav.open(Sheet.Section(doc.id, index))
        click("AI에게 고쳐 달라고 하기")
        see("말하지 않은 곳은 고치지 않아요")
        shot("sheet_ask")
        compose.onNode(hasSetTextAction()).performTextInput("첫 줄은 지워 줘")
        click("고치기")
        see("‘운동화’ 문서를 말한 대로 고쳤어요")
        see("단락 1개를 읽고")
        shot("result_ask")
        assertTrue("첫 줄은 지워 줘" in input && doc.sections.last().lines.last(String::isNotBlank) !in input.substringAfter("<단락"))
        assertTrue(old !in wiki.find("운동화")!!.content.body)
        assertTrue("시킨 말은 문서에 넣을 메모가 아니다", wiki.waiting.isEmpty())
        val job = model.jobs.value.values.single { it.task.request }
        assertEquals(job, job.toRow().toJob())
        assertEquals(doc.sections[index].label(), job.task.section)
        click("되돌리기")
        until { wiki.find("운동화")!!.content == doc.content }
        see("다시 고치기")

        nav.open(Sheet.Ask(doc.id))
        see("문서를 모두 읽어서 토큰을 많이 써요")
        shot("sheet_ask_document")
    }

    /** 다 하지 못했으면 다 한 것처럼 말하지 않고, 시킨 말은 원본 메모로 치지 않는다. */
    @Test fun halfDoneRequestSaysSo() {
        val good = WrittenSection(at = "2", heading = "", old = "40분간", text = "50분간")
        val bad = WrittenSection(at = "2", heading = "", old = "300g을 넣고", text = "700g을 넣고")
        ai.answer = { if (it.name == "review") Review() else Written(listOf(WrittenDocument("김치찌개", "시간 고침", sections = listOf(good, bad)))) }
        start(Route.Doc(1), Sheet.Ask(1, 1))
        compose.onNode(hasSetTextAction()).performTextInput("50분으로 바꾸고 고기를 늘려 줘")
        click("고치기")
        see("‘김치찌개’ 문서를 일부만 고쳤어요")
        see("고치지 못한 곳")
        see("시간 고침")
        shot("result_ask_half")
        assertTrue("300g을 넣고 50분간" in wiki.byId.getValue(1).content.body)
        assertEquals(setOf(13L), model.jobs.value.orders())
        val memos = wiki.byId.getValue(1).memoIds.size
        nav.open(Sheet.More(1))
        see("메모 ${memos}개")
    }

    @Test fun lockedDocumentIsNotShortened() {
        start(Route.Doc(1)) { change { setLocked(1, true) } }
        see("개요")
        nav.open(Sheet.Section(1, 3))
        see("직접 고치기")
        assertTrue(compose.onAllNodesWithText("짧게 줄이기").fetchSemanticsNodes().isEmpty())
    }

    /** 지우기만 해도 남은 합계가 틀려지면 그것만 맞춘다. 메모는 생기지 않는다. */
    @Test fun deletingFixesTheTotal() {
        ai.answer = { prompt ->
            if (prompt.name == "review") Review()
            else Written(listOf(WrittenDocument("간식", "합계 맞춤", sections = listOf(WrittenSection(at = "1", heading = "", old = "모두 20,500원을 썼다.[^13]", text = "모두 12,000원을 썼다.[^13]")))))
        }
        start {
            val memo = change { now -> saveMemo("# 간식\n## 개요\n모두 20,500원을 썼다.\n## 지출\n| 것 | 값 |\n|---|---|\n| 김밥 | 12,000원 |\n| 우유 | 8,500원 |", emptyList(), now) }!!.memos.single()
            change { now -> place(memo, "간식", now) }
        }
        val id = wiki.find("간식")!!.id
        val memos = wiki.memos.size
        nav.open(Route.Doc(id))
        nav.open(Sheet.Section(id, 1))
        click("직접 고치기")
        until { nav.top.route is Route.Edit }
        compose.onNode(hasSetTextAction()).performTextReplacement("| 것 | 값 |\n|---|---|\n| 김밥 | 12,000원 |")
        click("저장")
        until { "모두 12,000원" in wiki.byId.getValue(id).content.body }
        see("‘간식’ 문서에서 고친 곳을 정리했어요")
        assertEquals(memos, wiki.memos.size)
        val job = model.jobs.value.values.single()
        assertEquals(job, job.toRow().toJob())
        nav.root(Tab.HOME)
        click("보기")
        until { nav.top.route == Route.Doc(id) }
    }

    @Test fun researchWithoutSourcesChangesNothing() {
        ai.answer = { if (it.name == "research") "아마 270g일 것이다." else error(it.name) }
        startHeavy("운동화")
        see("개요")
        val before = wiki.find("운동화")
        nav.open(Sheet.Research("운동화"))
        click("조사하기")
        see("출처가 있는 내용을 찾지 못했어요")
        assertEquals(before, wiki.find("운동화"))
        // 첫 결과의 글이 남아 있으므로 두 번째 조사가 정말 끝나기를 기다린다.
        val asked = ai.asked.size
        click("다시 조사하기")
        until { ai.asked.size > asked && model.jobs.value.values.none { it.state == TidyJob.State.QUEUED } }
        see("출처가 있는 내용을 찾지 못했어요")
    }

    @Test fun wholeDocumentIsKept() {
        ai.answer = { if (it.name == "shelve") Shelved(aliases = listOf("shoe-list")) else error(it.name) }
        start(Route.Write)
        val text = "# 새 문서\n\n| 항목 | 내용 |\n|---|---|\n| 값 | 1,234원 |\n\n## 개요\n그대로 둔다.\n\n## 표\n| 가 | 나 |\n|---|---:|\n| 1 | 2 |"
        val file = File(context.filesDir, "new-doc.md").apply { writeText(text) }
        see("마크다운이나 zip 파일 열기")
        shot("write_empty")
        model.openFile(android.net.Uri.fromFile(file), context.contentResolver) {}
        until { model.drafts.value!![Draft.NEW]?.text?.contains("그대로 둔다.") == true }
        click("완료")
        see("‘새 문서’ 문서를 만들었어요")
        val doc = wiki.find("shoe-list")!!
        assertEquals("새 문서", doc.title)
        assertEquals("## 개요\n그대로 둔다.[^13]\n## 표\n| 가 | 나 |\n|---|---:|\n| 1 | 2 |", doc.content.body)
    }

    private fun zipFile(vararg files: Pair<String, String>) = File(context.filesDir, "내 문서.zip").apply {
        ZipOutputStream(outputStream()).use { zip ->
            files.forEach { (name, text) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
            }
        }
    }

    /** zip으로 넣기 → 전체 정리 → 하나 되돌리기 → 모두 되돌리기 */
    @Test fun importZipThenOrganizeAll() {
        val names = listOf("달리기", "수영", "운동화", "자전거", "헬스장")
        ai.answer = { prompt ->
            val title = Regex("‘(.+?)’ 문서를 다시 짠다").find(prompt.input)?.groupValues?.get(1)
            when {
                prompt.name == "review" -> Review()
                title == "헬스장" -> Written()
                title == "자전거" -> Written(listOf(WrittenDocument("자전거", "x", rewrite = true, sections = listOf(WrittenSection(heading = "개요", text = "99km를 달렸다.[^4]")))))
                else -> {
                    val body = wiki.find(title!!)!!
                    Written(listOf(WrittenDocument(title, "개요를 갖춤", rewrite = true, sections = listOf(WrittenSection(heading = "개요", text = body.content.body)))))
                }
            }
        }
        start(Route.Root(Tab.SETTINGS), sample = false)
        see("문서 가져오기")
        val zip = zipFile(*names.map { "wiki/sports/$it.md" to "# $it\n\n$it 이야기를 적어 둔 글이다." }.toTypedArray(), "wiki/사진.png" to "x")
        model.openFile(android.net.Uri.fromFile(zip), context.contentResolver) {}
        see("문서 5개를 넣을까요?")
        shot("import_zip")
        click("넣기")
        until { wiki.documents.size == 5 && nav.top.route == Route.AllDocuments() }
        assertTrue(wiki.waiting.isEmpty() && ai.asked.isEmpty())
        val before = wiki.documents.associate { it.title to it.content }

        nav.open(Route.Organize)
        click("5개 정리하기")
        until { model.jobs.value.size == 5 && model.jobs.value.values.none { it.state == TidyJob.State.QUEUED } }
        see("고칠 것이 없었어요")
        see("바뀐 단락이 모두 검사에 걸려서 그대로 두었어요")
        shot("organize")
        compose.onNodeWithContentDescription("자전거 이유 보기").performClick()
        see("99")
        shot("organize_why")
        click("닫기")
        assertEquals("개요", wiki.find("수영")!!.sections.last().title)
        assertEquals(before["자전거"], wiki.find("자전거")!!.content)
        compose.onNodeWithContentDescription("수영 되돌리기").performClick()
        until { wiki.find("수영")!!.content == before["수영"] }
        click("모두 되돌리기")
        see("정리한 문서 2개를 되돌릴까요?")
        compose.onAllNodesWithText("모두 되돌리기").onLast().performClick()
        until { wiki.documents.associate { it.title to it.content } == before }
    }

    @Test fun organizingCanBeStoppedAndMemosGoFirst() {
        ai.answer = { FakeAssistant.problem(ProblemKind.USAGE_LIMIT) }
        startHeavy("달리기")
        nav.open(Route.Organize)
        click("짧은 3개만 먼저")
        see("3개 남았어요. ChatGPT 사용 한도에 닿았어요.")
        shot("organize_limit")
        nav.root(Tab.HOME)
        see("정리할 문서가 3개 남았어요.")
        nav.open(Route.Organize)
        val asked = ai.asked.size
        ai.answer = { if (it.name == "review") Review() else Written() }
        model.change(null) { now -> saveMemo("새 메모", emptyList(), now) }
        until { wiki.waiting.size == 1 }
        val memo = wiki.waiting.single().id
        click("그만두기")
        until { model.jobs.value.isEmpty() }
        model.organize(listOf(wiki.documents.first().id))
        model.tidy(listOf(memo))
        until { model.jobs.value.size == 2 && model.jobs.value.values.none { it.state == TidyJob.State.QUEUED } }
        assertTrue(ai.asked.size > asked)
    }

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

    /** 연결하지 않았을 때: 쓰기 → 저장 → 문서에 넣기 → 취소 → 다시 적용 */
    @Test fun writePlaceUndo() {
        ai.connected = false
        start()
        click("쓰기")
        until { compose.onAllNodesWithText("완료").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction()).performTextInput("김치찌개에 두부 넣음")
        see("저장됨")
        shot("write")
        assertEquals("김치찌개에 두부 넣음", runBlocking { model.store.drafts() }.getValue(Draft.NEW).text)
        click("완료")
        see("ChatGPT를 연결하면 정리할게요.")
        shot("saved")
        assertTrue(runBlocking { model.store.drafts() }.isEmpty())
        assertEquals("김치찌개에 두부 넣음", wiki.waiting.single().text)
        nav.open(Sheet.Place(13))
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
        ai.connected = false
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
        click("직접 고치기")
        assertEquals(0, compose.onAllNodesWithText("[^2]", substring = true).fetchSemanticsNodes().size)
        shot("edit")
        compose.onNodeWithContentDescription("글").performTextReplacement("50분간 끓인다.")
        compose.onNodeWithContentDescription("각주 넣기").performClick()
        see("[^주1]: ")
        compose.onNodeWithContentDescription("글").performTextInput("뚜껑을 덮은 시간이다.")
        compose.waitForIdle()
        compose.onNodeWithContentDescription("닫기").performClick()
        see("고친 내용을 버릴까요?")
        click("계속 고치기")
        click("저장")
        until { nav.top.route is Route.Doc }
        assertEquals(listOf("50분간 끓인다.[^주1][^13]", "[^주1]: 뚜껑을 덮은 시간이다."), wiki.byId.getValue(1).sections[1].lines)
        assertEquals("50분간 끓인다.", wiki.memos.first().text)
        scrollTo(hasText("각주"))
        see("[1]")
        see("뚜껑을 덮은 시간이다.")
    }

    @Test fun deleteAndRevive() {
        start(Route.Doc(6), Sheet.More(6))
        see("문서 지우기")
        compose.onNodeWithText("문서 지우기").performScrollTo().performClick()
        until { wiki.find("팥죽") == null }
        click("취소")
        until { wiki.find("팥죽") != null }
    }

    private fun startIndex(route: (Wiki) -> Route) {
        start(Route.Root(Tab.HOME), sample = false) {
            val files = listOf(
                "w/INDEX.md" to "# 전체 목차\n\n- [일정](plan.md)\n- 장마철에는 실내 달리기로 바꾸기로 했다.",
                "w/plan.md" to "# 일정\n\n> 상위 문서: [전체 목차](INDEX.md)\n\n3월에 휴가를 썼고, 자세한 건 [전체 목차](INDEX.md)에 있다.\n\n여행에 대한 내용은 INDEX.md에 있다.",
                "w/trip.md" to "# 휴가\n\n- [전체 목차](INDEX.md)\n- 처음에는 INDEX에 임시로 적어 두고 관리했다.\n- 강릉에 다녀왔다.",
            )
            change { now -> importAll(files.map { WikiFile(it.first, it.second) }, now).change }
        }
        nav.open(route(wiki))
    }

    /** 문서 지우기 → AI 추천 → 하나 고쳐 고르기 → 치우기 → 취소 */
    @Test fun retireClearsTraces() {
        ai.answer = { prompt ->
            if (prompt.name == "untangle") """{"fixes":[{"id":1,"action":"rewrite","text":"3월에 휴가를 썼다."},{"id":2,"action":"remove","text":""},{"id":3,"action":"remove","text":""}]}"""
            else Written()
        }
        startIndex { Route.Doc(it.find("전체 목차")!!.id) }
        nav.open(Sheet.More(wiki.find("전체 목차")!!.id))
        see("문서 지우기")
        compose.onNodeWithText("문서 지우기").performScrollTo().performClick()
        see("‘전체 목차’ 문서를 지울까요?")
        shot("sheet_retire")
        click("가리키는 곳도 정리하기")
        see("확인할 문장 3개")
        click("AI에게 추천받기")
        see("AI가 고른 거예요")
        shot("retire")
        compose.onAllNodesWithText("두기").onLast().performClick()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("장마철", substring = true))
        compose.onNodeWithText("장마철", substring = true).performClick()
        click("지우고 정리하기")
        until { wiki.find("전체 목차") == null && nav.top.route == Route.Root(Tab.HOME) }
        assertTrue(wiki.missing.isEmpty())
        assertTrue("3월에 휴가를 썼다." in wiki.find("일정")!!.content.body && "INDEX" !in wiki.find("일정")!!.content.body)
        assertTrue("INDEX에 임시로" in wiki.find("휴가")!!.content.body)
        until { wiki.memos.first().text == "- 장마철에는 실내 달리기로 바꾸기로 했다." && model.jobs.value.values.none { it.state == TidyJob.State.QUEUED } }
    }

    @Test fun retireLater() {
        startIndex { Route.Root(Tab.HOME) }
        val before = wiki.documents.associate { it.title to it.content }
        model.change("지움") { now -> delete(find("전체 목차")!!.id, now) }
        until { wiki.missing.isNotEmpty() }
        nav.open(Route.Missing)
        nav.open(Route.NoDoc(wiki.missing.first().first))
        click("가리키는 곳 정리하기")
        click("가리키는 곳도 정리하기")
        see("고르지 않은 문장은 링크만 풀고")
        click("정리하기")
        until { wiki.missing.isEmpty() && nav.top.route == Route.Missing }
        assertTrue(ai.asked.isEmpty())
        click("취소")
        until { wiki.missing.isNotEmpty() && wiki.find("일정")!!.content == before["일정"] }
        nav.open(Sheet.Redirect(wiki.missing.first().first))
        click("휴가")
        until { wiki.missing.isEmpty() && nav.top.route is Route.Doc }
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
        ai.connected = false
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
        until { nav.top.route == Route.Doc(1) }
        compose.onAllNodesWithText("목차").onFirst().assertExists()
        assertTrue(compose.onAllNodes(hasStateDescription("바뀜")).fetchSemanticsNodes().isEmpty())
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

    private fun write(text: String) {
        click("쓰기")
        until { compose.onAllNodesWithText("완료").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction()).performTextInput(text)
        click("완료")
    }

    /** 쓰기 → 정리 중 → 결과 → 문서 하나만 되돌리기 → 다시 적용 → 모두 되돌리기 */
    @Test fun tidyAndUndo() {
        ai.gate = CompletableDeferred()
        start()
        write(FakeAssistant.MEMO)
        see("메모를 정리하고 있어요")
        until { model.tidying.status.value.step == TidyStep.WRITE }
        shot("tidying")
        click("대문으로 가기")
        see("필요한 단락만 읽고 고치는 중")
        see("분류로 바로 찾기")
        shot("home_tidying")
        ai.gate!!.complete(Unit)
        click("보기")
        see("메모 하나로 문서 2개가 자랐어요")
        see("국물 이야기 추가")
        shot("result")
        compose.onNodeWithContentDescription("쌀뜨물 되돌리기").performScrollTo().performClick()
        until { wiki.find("쌀뜨물") == null }
        see("쌀뜨물, 되돌림")
        click("다시 적용")
        until { wiki.find("쌀뜨물") != null }
        click("모두 되돌리기")
        until { wiki.waiting.size == 1 }
        assertTrue("국물이 진해졌다" !in wiki.byId.getValue(1).content.body)
        see("다시 정리하기")
    }

    /** 정리한 뒤에 내가 고친 문서는 되돌리기 전에 묻는다. */
    @Test fun undoAsksAboutLaterEdits() {
        start()
        write(FakeAssistant.MEMO)
        see("국물 이야기 추가")
        model.change(null) { now -> edit(1, byId.getValue(1).rev, null, byId.getValue(1).editable(null) + "\n내가 덧붙임.", now) }
        until { "내가 덧붙임." in wiki.byId.getValue(1).content.body }
        click("모두 되돌리기")
        see("정리한 뒤에 고친 문서가 있어요")
        shot("sheet_conflict")
        click("이 문서는 두고 되돌리기")
        until { wiki.find("쌀뜨물") == null }
        assertTrue("내가 덧붙임." in wiki.byId.getValue(1).content.body)
    }

    @Test fun limitIsExplained() {
        ai.answer = { FakeAssistant.problem(ProblemKind.USAGE_LIMIT) }
        start()
        write("김치찌개 끓임")
        see("ChatGPT 사용 한도에 닿았어요.")
        shot("saved_limit")
        click("대문으로 가기")
        see("Manage usage")
        see("분류로 바로 찾기")
        shot("home_limit")
        ai.answer = { if (it.name == "review") Review() else Written() }
        click("다시 시도")
        until { wiki.waiting.isEmpty() }
        click("보기")
        see("새 메모 추가")
        shot("result_as_written")
    }

    @Test fun oldMemosAreTidiedTogether() {
        start(Route.Memos(waitingOnly = true)) { repeat(2) { i -> change { now -> saveMemo("김치찌개 메모 $i", emptyList(), now) } } }
        ai.answer = { if (it.name == "review") Review() else Written() }
        click("모두 정리하기")
        until { wiki.waiting.isEmpty() }
        assertEquals(2, model.jobs.value.size)
    }

    @Test fun modeIsRememberedForTheMemo() {
        ai.answer = { Found("김치찌개") }
        start(Route.Write)
        compose.onNodeWithContentDescription("글").performTextInput("그대로 넣을 글")
        click("정리 방식: 알아서")
        see("알맞은 문서에 넣기만 해요")
        shot("sheet_mode")
        click("원문 그대로")
        click("완료")
        until { wiki.waiting.isEmpty() && wiki.memos.first().text == "그대로 넣을 글" }
        assertEquals(TidyMode.RAW, model.jobs.value.values.single().task.mode)
        assertTrue("- 그대로 넣을 글[^13]" in wiki.byId.getValue(1).content.body)
    }

    @Test fun sectionCanBeTouchedUp() {
        ai.answer = { if (it.name == "shorten") Shortened("2026년 10월 3일 첫 김치찌개에는 참치를 넣었고 별로였다.[^1]") else Written() }
        start(Route.Doc(1), Sheet.Section(1, 3))
        see("짧게 줄이기")
        shot("sheet_section")
        click("농담 빼기")
        until { "참치는 잘못이 없다" !in wiki.byId.getValue(1).content.body }
        nav.open(Sheet.Section(1, 3))
        click("짧게 줄이기")
        until { "2026년 10월 3일 첫 김치찌개에는 참치를 넣었고 별로였다." in wiki.byId.getValue(1).content.body }
        until { nav.sheet == null }
        nav.open(Sheet.Section(1, 1))
        click("사실이 틀려요")
        see("어디가 틀렸나요?")
        compose.onNodeWithContentDescription("맞는 내용").performTextInput("한 포기를 넣고 50분간 끓인다")
        shot("sheet_fact")
        click("바로잡기")
        until { "한 포기를 넣고 50분간 끓인다[^13]" in wiki.byId.getValue(1).content.body }
        // 같은 메모로 쓴 다른 문서도 살펴본다.
        until { model.jobs.value[13]?.report != null }
    }

    @Test fun recentRowOpensPlainDocumentAndDiffButtonOpensDiff() {
        start(Route.Root(Tab.RECENT))
        see("문서를 새로 만듦")
        // 최근 바뀜에서 항목을 누르면 하이라이트 없는 일반 문서가 바로 열린다.
        compose.onAllNodesWithText("팥죽").onFirst().performClick()
        until { nav.top.route == Route.Doc(wiki.find("팥죽")!!.id) }
        assertTrue(compose.onAllNodes(hasStateDescription("바뀜")).fetchSemanticsNodes().isEmpty())

        // 뒤로 돌아가 옆의 비교 버튼을 누르면 비교 화면이 열린다.
        nav.back()
        see("문서를 새로 만듦")
        compose.onNodeWithContentDescription("헬스장 변경사항 비교").performClick()
        until { nav.top.route == Route.Diff(wiki.find("헬스장")!!.id, 1, 2) }
    }

    @Test fun pinAndRecentViewsShowOnHomeAndSearch() {
        start(Route.Doc(1), Sheet.More(1))
        click("대문에 고정")
        until { 1L in browsing.value.pinned && 1L in browsing.value.recent }
        nav.root(Tab.HOME)
        see("고정한 문서")
        see("최근 본 문서")

        nav.root(Tab.SEARCH)
        see("고정한 문서")
        see("최근 본 문서")
        see("분류로 바로 찾기")
    }

    @Test fun allDocumentsSupportsSortCategoryAndInitialFilter() {
        start(Route.AllDocuments())
        see("문서 10개")
        click("요리 6")
        see("문서 6개 · 요리")
        click("가나다")
        compose.onNodeWithContentDescription("문서 걸러 보기").performTextInput("ㄱㅊ")
        // 김치찌개, 김치전, 그리고 ‘김장 김치’로 넘어오는 묵은지까지 3개
        see("문서 3개 · 요리")
        see("김치찌개")
        see("김치전")
        see("묵은지")
    }
}
