package com.supervisor515.mywiki

import android.content.Context
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.supervisor515.mywiki.backup.BackupNews
import com.supervisor515.mywiki.backup.Backups
import com.supervisor515.mywiki.backup.DriveAccess
import com.supervisor515.mywiki.core.FakeDrive
import com.supervisor515.mywiki.core.SampleWiki
import com.supervisor515.mywiki.core.backup.Backup
import com.supervisor515.mywiki.core.backup.Drive
import com.supervisor515.mywiki.core.backup.DriveProblem
import com.supervisor515.mywiki.core.tidy.TidyMode
import com.supervisor515.mywiki.core.tidy.TidyReport
import com.supervisor515.mywiki.core.tidy.TidyTask
import com.supervisor515.mywiki.core.wiki.Archive
import com.supervisor515.mywiki.core.wiki.saveMemo
import com.supervisor515.mywiki.data.Draft
import com.supervisor515.mywiki.data.Photos
import com.supervisor515.mywiki.data.Records
import com.supervisor515.mywiki.data.TidyJob
import com.supervisor515.mywiki.data.WikiDatabase
import com.supervisor515.mywiki.data.WikiStore
import com.supervisor515.mywiki.data.openWikiDatabase
import com.supervisor515.mywiki.tidy.Tidying
import com.supervisor515.mywiki.ui.Actions
import com.supervisor515.mywiki.ui.MainScreen
import com.supervisor515.mywiki.ui.Navigator
import com.supervisor515.mywiki.ui.Route
import com.supervisor515.mywiki.ui.Tab
import com.supervisor515.mywiki.ui.WikiTheme
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.time.Duration
import java.util.TimeZone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

private const val DAY = 24 * 3_600_000L

/** 가짜 드라이브에 백업하고, 앱을 지웠다 새로 깔아 되살려 본다. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "ko-rKR-w390dp-h844dp-xhdpi")
class BackupsTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @get:Rule(order = 0) val closing: Closing = Closing(scope) { database }
    @get:Rule(order = 1) val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val server = FakeDrive()
    private lateinit var database: WikiDatabase
    private lateinit var store: WikiStore
    private lateinit var photos: Photos
    private lateinit var model: WikiModel
    private lateinit var backups: Backups
    private var now = SampleWiki.now
    private var installs = 0
    private var soons = 0
    private var allowed = true
    private val scheduled = ArrayList<Boolean>()

    @Before fun seoul() = TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"))
    @After fun stop() = server.close()

    /** 앱을 새로 깐 것처럼 폰에 있던 것을 모두 지우고 켠다. */
    private fun install() {
        if (installs++ > 0) database.close()
        context.getSharedPreferences("backup", Context.MODE_PRIVATE).edit(commit = true) { clear() }
        context.filesDir.deleteRecursively()
        database = openWikiDatabase(context, "install$installs.db", closing.executor)
        photos = Photos(File(context.filesDir, "photos"))
        store = WikiStore(database.dao(), { now })
        model = WikiModel(store, photos, Tidying(store, FakeAssistant(connected = false), scope, clock = { now }), scope)
        launchApp()
    }

    private fun launchApp() {
        val access = object : DriveAccess {
            override suspend fun token(account: String?, rejected: String?): String {
                assertEquals("tester@example.com", account)
                if (!allowed || rejected != null) throw DriveProblem(DriveProblem.Kind.SIGN_IN, "consent")
                return server.token
            }
        }
        backups = Backups(
            context, store, photos, { token -> Drive(OkHttpClient(), server.url, token = token) }, access, scope,
            restored = { model.reload() }, schedule = { scheduled += it }, soon = { soons++ }, clock = { now },
        )
    }

    private fun idle(what: () -> Boolean = { true }) {
        // 화면을 띄우지 않은 시험도 있어 화면 대신 주 스레드의 할 일을 돌린다.
        val deadline = System.nanoTime() + 10_000_000_000
        while (backups.state.value.busy != null || !what()) {
            check(System.nanoTime() < deadline) { "끝나지 않는다: ${backups.state.value} ${(backups.news.value as? BackupNews.Failed)?.problem}" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(2)
        }
    }

    private fun news(): BackupNews {
        idle { backups.news.value != null }
        return backups.news.value!!.also { backups.news.value = null }
    }

    private fun connect() {
        backups.connect(server.token)
        idle { backups.state.value.list != null }
    }

    /** 예시 위키에 사진, 초안, 정리 결과를 더한다. */
    private fun fill() = runBlocking {
        store.change { SampleWiki.change }
        for (name in listOf("a-1.img", "b-2.img")) photos.save(name, "사진 $name".byteInputStream())
        store.change(records = { Records(listOf(TidyJob(TidyTask(it.memos.single().id, TidyMode.AUTO), TidyJob.State.DONE, report = TidyReport(tokens = 5))), rule = "규칙") }) { t ->
            saveMemo("사진 메모", listOf("a-1.img"), t)
        }
        store.saveDraft(Draft.NEW, Draft("쓰던 글", listOf("b-2.img"), "제목"))
        model.reload()
        store.archive()
    }

    @Test fun `앱을 지웠다 깔아도 모두 그대로 돌아온다`() {
        install()
        val before = fill()
        connect()
        assertEquals(listOf(true), scheduled)
        assertEquals(1, server.live("backup").size)
        assertEquals(setOf("a-1.img", "b-2.img"), server.live("photo").map { it.name }.toSet())

        now += 40 * DAY
        install()
        connect()
        // 빈 위키로 백업을 덧쓰지 않는다.
        assertEquals(1, server.live("backup").size)
        assertNull(backups.state.value.checkedAt)
        val found = backups.state.value.list!!.single()
        assertEquals(before.documents.count { !it.gone } to before.memos.size, found.documents to found.memos)
        backups.prepare(found)
        idle { backups.pending.value != null }
        assertEquals(0, backups.pending.value!!.missing)
        assertTrue(store.wiki.value!!.documents.isEmpty())
        backups.restore {}
        assertTrue(news() is BackupNews.Restored)
        assertEquals(before, runBlocking { store.archive() })
        assertEquals("사진 a-1.img", photos.file("a-1.img").readText())
        assertEquals("쓰던 글", model.drafts.value!!.getValue(Draft.NEW).text)
        assertFalse(backups.state.value.canReturn)
    }

    @Test fun `바뀐 것이 있을 때만 올린다`() {
        install()
        fill()
        connect()
        backups.sync()
        now += DAY
        backups.sync()
        idle { backups.state.value.checkedAt == now }
        assertEquals(1, server.live("backup").size)
        runBlocking { store.change { t -> saveMemo("새 메모", emptyList(), t) } }
        now += DAY
        backups.sync()
        idle { server.live("backup").size == 2 && backups.state.value.checkedAt == now }
        // 앱을 껐다 켜도 기억한다.
        launchApp()
        assertEquals(now, backups.state.value.checkedAt)
        // 드라이브에서 지웠으면 바뀐 것이 없어도 다시 올린다.
        server.live("backup").forEach { it.trashed = true }
        backups.backUpNow()
        assertTrue(news() is BackupNews.BackedUp)
        assertEquals(1, server.live("backup").size)
    }

    /** 시계와 화면의 시간을 함께 보낸다. */
    private fun pass(seconds: Long) {
        now += seconds * 1000
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))
        idle()
    }

    private fun memo(text: String) = runBlocking { store.change { t -> saveMemo(text, emptyList(), t) } }
    private fun saved() = server.live("backup").maxBy { it.tags.getValue("at").toLong() }.tags.getValue("memos").toInt()

    @Test fun `글을 저장하면 몇 초 안에 올린다`() {
        install()
        fill()
        connect()
        pass(60)
        val first = saved()
        val trashedBefore = server.items.values.count { it.trashed }
        memo("하나")
        idle { backups.state.value.waiting }
        assertTrue(soons > 0)
        pass(3)
        assertEquals(first, saved())
        pass(3)
        idle { !backups.state.value.waiting }
        assertEquals(first + 1, saved())
        // 같은 날의 앞선 백업은 휴지통에도 쌓이지 않는다.
        assertEquals(1, server.live("backup").size)
        assertEquals(trashedBefore, server.items.values.count { it.trashed })

        // 이어서 쓰면 모아서 올린다.
        memo("둘")
        idle { backups.state.value.waiting }
        pass(6)
        memo("셋")
        assertEquals(first + 1, saved())
        pass(20)
        idle { !backups.state.value.waiting }
        assertEquals(first + 3, saved())

        // 쓰는 중인 글은 조금 늦게, 앱을 벗어나면 바로 올린다.
        pass(60)
        val before = server.live("backup").single().id
        runBlocking { store.saveDraft(Draft.NEW, Draft("쓰는 중")) }
        idle { backups.state.value.waiting }
        pass(10)
        assertEquals(before, server.live("backup").single().id)
        backups.flush()
        idle { !backups.state.value.waiting }
        assertTrue(before != server.live("backup").single().id)
        pass(60)

        // 날이 바뀌면 어제 것은 남긴다.
        pass(24 * 3600)
        memo("다음 날")
        idle { backups.state.value.waiting }
        pass(30)
        idle { !backups.state.value.waiting }
        assertEquals(2, server.live("backup").size)
    }

    @Test fun `올리는 사이에 쓴 글도 빠뜨리지 않는다`() {
        install()
        fill()
        connect()
        pass(60)
        val first = saved()
        memo("하나")
        idle { backups.state.value.waiting }
        var late = false
        server.before = { if (it.method == "PUT" && !late) { late = true; memo("올리는 사이") }; null }
        pass(6)
        idle { late }
        idle()
        assertTrue(backups.state.value.waiting)
        pass(60)
        idle { !backups.state.value.waiting }
        assertEquals(first + 2, saved())
    }

    @Test fun `인터넷이 없으면 앱을 껐다 켜도 기억했다가 올린다`() {
        install()
        fill()
        connect()
        pass(60)
        val first = saved()
        server.before = { FakeDrive.error(503, "backendError") }
        memo("지하철에서")
        idle { backups.state.value.waiting }
        pass(10)
        idle { backups.state.value.problem != null }
        assertTrue(backups.state.value.waiting)
        launchApp()
        assertTrue(backups.state.value.waiting)
        server.before = { null }
        backups.sync()
        idle { !backups.state.value.waiting }
        assertNull(backups.state.value.problem)
        assertEquals(first + 1, saved())
    }

    @Test fun `되살리다가 무슨 일이 생겨도 지금 위키는 그대로다`() {
        install()
        fill()
        connect()
        runBlocking { store.change { t -> saveMemo("백업한 뒤에 쓴 메모", emptyList(), t) } }
        val mine = runBlocking { store.archive() }
        val backup = backups.state.value.list!!.single()
        val item = server.live("backup").single()
        val bytes = item.bytes

        fun fails(why: String) {
            backups.prepare(backup)
            assertTrue(why, news() is BackupNews.Failed)
            assertNull(backups.pending.value)
            assertEquals(why, mine, runBlocking { store.archive() })
        }
        item.bytes = bytes.copyOf(bytes.size / 2)
        fails("잘린 파일")
        item.bytes = bytes
        server.before = { FakeDrive.cut(ByteArray(500_000)) }
        fails("받다가 끊김")
        server.before = { null }
        photos.file("a-1.img").delete()
        server.live("photo").first { it.name == "a-1.img" }.bytes = "망가짐".toByteArray()
        fails("망가진 사진")
        backups.prepare { "그냥 글".byteInputStream() }
        assertTrue(news() is BackupNews.Failed)
        backups.prepare { throw IOException("없음") }
        assertTrue(news() is BackupNews.Failed)

        // 데이터베이스에 쓰다가 실패하면 하나도 바뀌지 않는다.
        val twice = SampleWiki.archive.run { copy(revisions = revisions + revisions.first()) }
        assertTrue(runCatching { runBlocking { store.replace(twice) } }.isFailure)
        assertEquals(mine, runBlocking { WikiStore(database.dao()).archive() })
        assertEquals(mine, runBlocking { store.archive() })
    }

    @Test fun `되살리기 전으로 돌아간다`() {
        install()
        fill()
        connect()
        runBlocking { store.change { t -> saveMemo("백업한 뒤에 쓴 메모", emptyList(), t) } }
        val mine = runBlocking { store.archive() }
        backups.prepare(backups.state.value.list!!.single())
        idle { backups.pending.value != null }
        backups.restore {}
        assertTrue(news() is BackupNews.Restored)
        assertEquals(mine.memos.size - 1, store.wiki.value!!.memos.size)
        launchApp()
        assertTrue(backups.state.value.canReturn)
        backups.prepareReturn()
        idle { backups.pending.value != null }
        backups.restore {}
        assertTrue(news() is BackupNews.Restored)
        assertEquals(mine, runBlocking { store.archive() })
    }

    @Test fun `드라이브 없이 내보낸 파일로 되살린다`() {
        install()
        val before = fill()
        val out = ByteArrayOutputStream()
        var done: Archive? = null
        backups.export({ out }) { done = it }
        idle { done != null }
        install()
        backups.prepare { out.toByteArray().inputStream() }
        idle { backups.pending.value != null }
        assertEquals(0, backups.pending.value!!.missing)
        backups.restore {}
        assertTrue(news() is BackupNews.Restored)
        assertEquals(before, runBlocking { store.archive() })
        assertEquals("사진 b-2.img", photos.file("b-2.img").readText())
    }

    @Test fun `문제를 기억했다가 풀리면 지운다`() {
        install()
        fill()
        connect()
        runBlocking { store.change { t -> saveMemo("새 메모", emptyList(), t) } }
        now += DAY
        allowed = false
        backups.sync()
        idle { backups.state.value.problem?.kind == DriveProblem.Kind.SIGN_IN }
        launchApp()
        assertEquals(DriveProblem.Kind.SIGN_IN, backups.state.value.problem?.kind)
        allowed = true
        connect()
        idle { backups.state.value.problem == null && server.live("backup").size == 2 }
        // 올리다가 끊기면 반쪽 백업이 남지 않고, 다음에 다시 한다.
        runBlocking { store.change { t -> saveMemo("또 새 메모", emptyList(), t) } }
        now += DAY
        server.before = { if (it.method == "PUT") FakeDrive.error(503, "backendError") else null }
        backups.sync()
        idle { backups.state.value.problem?.kind == DriveProblem.Kind.TEMPORARY }
        assertEquals(2, server.live("backup").size)
        server.before = { null }
        backups.sync()
        idle { backups.state.value.problem == null && server.live("backup").size == 3 }
    }

    @Test fun `연결을 끊어도 드라이브의 백업은 남는다`() {
        install()
        fill()
        connect()
        backups.disconnect()
        now += 5 * DAY
        backups.sync()
        idle()
        assertNull(backups.state.value.account)
        assertEquals(listOf(true, false), scheduled)
        assertEquals(1, server.live("backup").size)
        assertNotNull(Backup.of(runBlocking { Drive(OkHttpClient(), server.url) { server.token }.list("backup").single() }))
    }

    private fun shot(name: String) {
        // 알림은 뜬 때에 따라 있을 수도 없을 수도 있다.
        compose.waitForIdle()
        model.message.value = null
        compose.waitForIdle()
        captureScreenRoboImage(
            "src/test/screenshots/$name.png",
            RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.005f)),
        )
    }

    private fun screen(route: Route): Navigator {
        val nav = Navigator().apply { if (route is Route.Root) root(route.tab) else open(route) }
        compose.setContent {
            WikiTheme {
                MainScreen(
                    ConnectionState(account = AccountState.SignedIn("tester@example.com", planEnabled = true)), "0.2.1",
                    Actions(connectDrive = { backups.connect(server.token) }), model, navigator = nav, backups = backups, clock = { now },
                )
            }
        }
        compose.waitUntil(5_000) { compose.waitForIdle(); model.wiki.value != null }
        return nav
    }

    private fun click(text: String) {
        compose.waitUntil(5_000) { compose.waitForIdle(); compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        // 손가락으로 누르면 안드로이드의 물결 효과가 실제 시간으로 움직여 그림이 매번 달라진다.
        compose.onAllNodesWithText(text).onFirst().performSemanticsAction(SemanticsActions.OnClick)
    }

    @Test fun screens() {
        install()
        fill()
        val nav = screen(Route.Root(Tab.HOME))
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("구글 드라이브 백업"))
        click("구글 드라이브 백업")
        assertEquals(Route.Backup, nav.top.route)
        shot("backup_off")
        click("구글 드라이브 연결")
        idle { backups.state.value.list?.size == 1 }
        now += 2 * DAY
        runBlocking { store.change { t -> saveMemo("이틀 뒤에 쓴 메모", emptyList(), t) } }
        click("지금 백업")
        idle { backups.state.value.list?.size == 2 }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("드라이브에 백업했어요").fetchSemanticsNodes().isNotEmpty() }
        shot("backup")
        click("2026년 12월 24일 14:50")
        idle { backups.pending.value != null }
        shot("backup_restore")
        // 뒤 화면에도 같은 제목이 있다.
        compose.onAllNodesWithText("되살리기").onLast().performSemanticsAction(SemanticsActions.OnClick)
        idle { nav.top.route == Route.Root(Tab.HOME) }
        assertTrue(store.wiki.value!!.memos.none { it.text == "이틀 뒤에 쓴 메모" })
        nav.open(Route.Backup)
        click("되살리기 전으로 돌아가기")
        idle { backups.pending.value != null }
        backups.dismiss()
        allowed = false
        click("지금 백업")
        compose.waitUntil(5_000) { compose.waitForIdle(); compose.onAllNodesWithText("다시 연결").fetchSemanticsNodes().isNotEmpty() }
        shot("backup_stopped")
    }
}
