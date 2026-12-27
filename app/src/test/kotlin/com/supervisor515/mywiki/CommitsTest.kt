package com.supervisor515.mywiki

import android.content.Context
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.supervisor515.mywiki.core.FakeGitHub
import com.supervisor515.mywiki.core.SampleWiki
import com.supervisor515.mywiki.core.github.GitHub
import com.supervisor515.mywiki.core.github.GitHubProblem
import com.supervisor515.mywiki.core.github.Want
import com.supervisor515.mywiki.core.github.commitRepo
import com.supervisor515.mywiki.core.tidy.Looked
import com.supervisor515.mywiki.core.tidy.Prompt
import com.supervisor515.mywiki.core.tidy.Review
import com.supervisor515.mywiki.core.tidy.Written
import com.supervisor515.mywiki.core.tidy.WrittenDocument
import com.supervisor515.mywiki.core.tidy.WrittenSection
import com.supervisor515.mywiki.core.wiki.WikiFile
import com.supervisor515.mywiki.core.wiki.importAll
import com.supervisor515.mywiki.data.Photos
import com.supervisor515.mywiki.data.TidyJob
import com.supervisor515.mywiki.data.WikiDatabase
import com.supervisor515.mywiki.data.WikiStore
import com.supervisor515.mywiki.data.openWikiDatabase
import com.supervisor515.mywiki.github.Commits
import com.supervisor515.mywiki.github.nextTime
import com.supervisor515.mywiki.tidy.Tidying
import com.supervisor515.mywiki.ui.Actions
import com.supervisor515.mywiki.ui.MainScreen
import com.supervisor515.mywiki.ui.Navigator
import com.supervisor515.mywiki.ui.Route
import com.supervisor515.mywiki.ui.WikiTheme
import com.supervisor515.mywiki.ui.headline
import java.io.File
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.TimeZone
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val HOUR = 3_600_000L
private val TOKEN = "github_pat_" + "A1".repeat(20)

/** 가짜 GitHub에서 밤마다 커밋을 가져와 문서에 정리한다. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "ko-rKR-w390dp-h844dp-xhdpi")
class CommitsTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @get:Rule(order = 0) val closing: Closing = Closing(scope) { database }
    @get:Rule(order = 1) val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val server = FakeGitHub().apply { token = TOKEN }
    private var now = SampleWiki.now
    private val database: WikiDatabase by lazy { openWikiDatabase(context, "commits.db", closing.executor) }
    private val store by lazy { WikiStore(database.dao(), { now }) }

    /** 메모 번호를 근거로 단 짧은 글을 써 주는 AI */
    private val ai = FakeAssistant { prompt ->
        val memo = Regex("""# 새 메모\n\[\^(\d+)]""").find(prompt.input)?.groupValues?.get(1)
        if (prompt.name == "review") Review()
        else if (prompt.name == "look") looked(prompt)
        else Written(listOf(WrittenDocument("근무표 만들기", "커밋 정리", sections = listOf(WrittenSection(null, null, 2, "새 작업", "두 명씩 뽑게 바꿨다.[^$memo]")))))
    }
    private var looked: (Prompt) -> Any = { Looked() }
    private val tidying by lazy { Tidying(store, ai, scope, looker = { commits }, clock = { now }) }
    private val model by lazy { WikiModel(store, Photos(File(context.filesDir, "photos")), tidying, scope) }
    private val secret = File(context.filesDir, "github.bin")
    private val scheduled = ArrayList<Boolean>()
    private lateinit var commits: Commits

    @Before fun set() {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"))
        server.repo("duty").apply {
            commit("a1aaaaa", "2026-12-01T03:00:00Z", "첫 화면")
            commit("a2aaaaa", "2026-12-13T03:00:00Z", "이미 적은 것")
            commit("a3aaaaa", "2026-12-20T03:00:00Z", "두 명씩 뽑기")
        }
        server.repo("secret-diary", private = true).commit("bbbbbbb1", "2026-12-21T03:00:00Z", "일기장 잠금")
        runBlocking {
            store.change { SampleWiki.change }
            store.change { importAll(listOf(WikiFile("duty.md", "# 근무표 만들기\n\n## 기록\n\n[리포](https://github.com/tester/duty) `a2aaaaa` 2026-12-13\n")), it).change }
        }
        launchApp()
    }

    @After fun stop() = server.close()

    private fun launchApp() {
        commits = Commits(
            context, store, tidying, EncryptedText(secret) { SecretKeySpec(ByteArray(32) { 7 }, "AES") }, { GitHub(OkHttpClient(), it, server.url) }, scope,
            schedule = { scheduled += it }, clock = { now },
        )
    }

    private fun idle(what: () -> Boolean = { true }) {
        val deadline = System.nanoTime() + 10_000_000_000
        while (commits.state.value.busy || !what()) {
            check(System.nanoTime() < deadline) { "끝나지 않는다: ${commits.state.value} ${store.jobs.value}" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(2)
        }
    }

    private fun connect() {
        commits.connect(" $TOKEN\n")
        idle { commits.state.value.login != null }
    }

    private fun logs() = store.wiki.value!!.memos.filter { commitRepo(it.text) != null }
    private fun tidied() = idle { store.jobs.value.values.none { it.state == TidyJob.State.QUEUED } && logs().none { it.waiting } }

    @Test fun `밀린 것을 가져와 정리하고, 다음 밤에는 새것만 가져온다`() {
        connect()
        assertEquals(LocalDate.parse("2026-12-13"), commits.state.value.last)
        assertTrue("고르기 전에는 가져오지 않는다", logs().isEmpty() && scheduled.isEmpty())
        assertFalse("토큰을 그대로 적어 두지 않는다", TOKEN in secret.readBytes().toString(Charsets.ISO_8859_1))
        assertFalse(TOKEN in File(context.dataDir, "shared_prefs/github.xml").readText())
        commits.setOff("tester/secret-diary", true)
        commits.start(LocalDate.parse("2026-12-13"))
        idle { commits.state.value.checkedAt != null }
        tidied()
        val memo = logs().single()
        assertFalse("끈 리포는 읽지도 않는다", server.asked.any { "secret-diary" in it } || "일기장" in memo.text)
        assertTrue(memo.text, "두 명씩 뽑기" in memo.text)
        assertFalse(memo.waiting)
        assertTrue(store.wiki.value!!.find("근무표 만들기")!!.sections.any { it.title.startsWith("새 작업") })

        // 앱을 껐다 켜도 밤 10시 전에는 다시 읽지 않는다.
        launchApp()
        assertTrue(commits.state.value.on)
        val asked = server.asked.size
        commits.runIfDue()
        idle()
        assertEquals(asked, server.asked.size)

        // 이틀을 걸러도 밀린 것까지 가져온다.
        server.repos[0].commit("a4aaaaa", "2026-12-25T03:00:00Z", "글꼴 바꿈")
        now += 48 * HOUR
        commits.runIfDue()
        idle { logs().size == 2 }
        assertEquals(1 to 1, commits.state.value.found)
        assertTrue("두 명씩" !in logs().maxBy { it.id }.text)
        now += 24 * HOUR
        commits.runIfDue()
        idle { commits.state.value.checkedAt == now }
        assertEquals(2, logs().size)
    }

    @Test fun `읽다가 끊기면 다음에 이어서 하고 되풀이하지 않는다`() {
        connect()
        var broken = true
        server.before = { if (broken && "/duty/" in it.url.encodedPath) FakeGitHub.error(502) else null }
        commits.start(LocalDate.parse("2026-12-13"))
        idle { commits.state.value.problem?.kind == GitHubProblem.Kind.TEMPORARY }
        assertNull(commits.state.value.checkedAt)
        assertEquals(1, logs().size)
        // 끝까지 읽지 못했어도 가져온 것은 정리한다.
        tidied()
        launchApp()
        assertEquals(GitHubProblem.Kind.TEMPORARY, commits.state.value.problem?.kind)
        broken = false
        commits.runIfDue()
        idle { commits.state.value.checkedAt != null }
        assertNull(commits.state.value.problem)
        assertEquals(setOf("tester/duty", "tester/secret-diary"), logs().map { commitRepo(it.text) }.toSet())
        assertEquals(2, logs().size)
    }

    @Test fun `커밋 글이 비면 코드를 가져다 보고, 전에 정리한 것도 다시 채운다`() {
        server.repos[0].commit("a5aaaaa", "2026-12-22T03:00:00Z", "fix", files = mapOf("rule.js" to "const pair = 45", ".env" to "TOP=hidden"))
        looked = { prompt ->
            if ("보여 달라고 한 것" !in prompt.input) Looked(requests = listOf(Want("commit", "a5aaaaa"))).takeIf { "a5aaaaa" in prompt.input } ?: Looked()
            else Looked(listOf(Looked.Note("a5aaaaa", "한 번에 45명을 뽑는다."))).also { assertTrue(prompt.input, "const pair = 45" in prompt.input && "hidden" !in prompt.input) }
        }
        connect()
        commits.setOff("tester/secret-diary", true)
        commits.setCode(false)
        commits.start(LocalDate.parse("2026-12-13"))
        idle { commits.state.value.checkedAt != null }
        tidied()
        assertFalse("끄면 코드를 보지 않는다", "look" in ai.asked || server.asked.any { "commits/a5aaaaa" in it })
        launchApp()
        assertFalse(commits.state.value.code)
        commits.setCode(true)

        val id = logs().single().id
        model.deepen(listOf(id))
        idle { "45명" in logs().single().text }
        tidied()
        val job = store.jobs.value.getValue(id)
        assertTrue(job.report!!.looked)
        assertEquals("근무표 만들기", job.task.target)
        assertTrue(server.asked.any { it.endsWith("commits/a5aaaaa") })
        assertTrue("커밋을" in job.headline(store.wiki.value!!))
        assertTrue("더 채울 것이 없었어요" in job.copy(report = job.report.copy(items = emptyList())).headline(store.wiki.value!!))
    }

    @Test fun `토큰이 틀리거나 기한이 지나면 알리고, 새것으로 바꾸면 이어진다`() {
        commits.connect("비밀번호 같은 것")
        idle { commits.state.value.problem?.code == "format" }
        assertTrue("이상한 글은 보내지 않는다", server.asked.isEmpty())
        connect()
        assertNull(commits.state.value.problem)
        commits.start(LocalDate.parse("2026-12-24"))
        idle { commits.state.value.checkedAt != null }
        server.token = TOKEN + "new"
        now += 24 * HOUR
        commits.runIfDue()
        idle { commits.state.value.problem?.kind == GitHubProblem.Kind.TOKEN }
        commits.connect(TOKEN + "new")
        idle { commits.state.value.checkedAt == now }
        assertNull(commits.state.value.problem)
        commits.disconnect()
        idle { commits.state.value.login == null }
        assertFalse(secret.exists())
        assertEquals(false, scheduled.last())
    }

    @Test fun `다음 밤 10시를 안다`() {
        fun next(text: String) = nextTime(ZonedDateTime.parse("$text+09:00[Asia/Seoul]")).toLocalDateTime().toString()
        assertEquals("2026-12-25T22:00", next("2026-12-25T21:59:00"))
        assertEquals("2026-12-26T22:00", next("2026-12-25T22:00:00"))
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        captureScreenRoboImage(
            "src/test/screenshots/$name.png",
            RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.005f)),
        )
    }

    private fun click(text: String) {
        compose.waitUntil(5_000) { compose.waitForIdle(); compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick)
    }

    @Test fun screens() {
        val nav = Navigator().apply { open(Route.Commits) }
        compose.setContent {
            WikiTheme {
                MainScreen(
                    ConnectionState(account = AccountState.SignedIn("tester@example.com", planEnabled = true)), "0.2.1",
                    Actions(), model, navigator = nav, commits = commits, clock = { now },
                )
            }
        }
        compose.waitUntil(5_000) { compose.waitForIdle(); model.wiki.value != null }
        shot("commits_off")
        compose.onNodeWithContentDescription("GitHub 토큰").performTextInput(TOKEN)
        compose.waitForIdle()
        val shown = compose.onNodeWithContentDescription("GitHub 토큰").fetchSemanticsNode().config
        assertTrue("화면 낭독기도 비밀번호로 안다", SemanticsProperties.Password in shown)
        shot("commits_token")
        click("연결")
        idle { commits.state.value.login != null }
        commits.setCode(false)
        compose.waitUntil(5_000) { compose.waitForIdle(); compose.onAllNodesWithText("언제부터 가져올까요?").fetchSemanticsNodes().isNotEmpty() }
        shot("commits_start")
        ai.gate = CompletableDeferred()
        click("가져오기 시작")
        idle { commits.state.value.checkedAt != null && tidying.status.value.memoId != null }
        compose.waitUntil(5_000) { compose.waitForIdle(); compose.onAllNodesWithText("차례를 기다려요").fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(5_000) { compose.waitForIdle(); compose.onAllNodesWithText("필요한 단락만 읽고 고치는 중").fetchSemanticsNodes().isNotEmpty() }
        shot("commits_tidying")
        ai.gate!!.complete(Unit)
        tidied()
        compose.waitUntil(5_000) { compose.waitForIdle(); compose.onAllNodesWithText("가져온 커밋을 모두", substring = true).fetchSemanticsNodes().isNotEmpty() }
        model.message.value = null
        commits.setCode(true)
        compose.waitUntil(5_000) { compose.waitForIdle(); compose.onAllNodesWithText("더 채우기", substring = true).fetchSemanticsNodes().isNotEmpty() }
        shot("commits")
        nav.open(Route.Saved(logs().minBy { it.id }.id))
        compose.waitUntil(5_000) { compose.waitForIdle(); compose.onAllNodesWithText("커밋 정리", substring = true).fetchSemanticsNodes().isNotEmpty() }
        shot("commits_result")
        click("확인")
        compose.waitForIdle()
        assertEquals("보던 목록으로 돌아간다", Route.Commits, nav.top.route)
    }
}
