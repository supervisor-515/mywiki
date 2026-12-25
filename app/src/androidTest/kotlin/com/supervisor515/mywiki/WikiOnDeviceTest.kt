package com.supervisor515.mywiki

import android.content.Context
import android.content.Intent
import android.os.Process
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.supervisor515.mywiki.core.tidy.Prompt
import com.supervisor515.mywiki.core.wiki.Change
import com.supervisor515.mywiki.core.wiki.Content
import com.supervisor515.mywiki.core.wiki.Document
import com.supervisor515.mywiki.core.wiki.Editor
import com.supervisor515.mywiki.core.wiki.Memo
import com.supervisor515.mywiki.core.wiki.Revision
import com.supervisor515.mywiki.core.wiki.edit
import com.supervisor515.mywiki.core.wiki.editable
import com.supervisor515.mywiki.core.wiki.prepareSearch
import com.supervisor515.mywiki.core.wiki.search
import com.supervisor515.mywiki.data.Draft
import com.supervisor515.mywiki.data.Photos
import com.supervisor515.mywiki.data.Records
import com.supervisor515.mywiki.data.WikiStore
import com.supervisor515.mywiki.data.openWikiDatabase
import com.supervisor515.mywiki.tidy.Assistant
import com.supervisor515.mywiki.tidy.AssistantProblem
import com.supervisor515.mywiki.tidy.TidyWorker
import com.supervisor515.mywiki.tidy.Tidying
import com.supervisor515.mywiki.ui.Actions
import com.supervisor515.mywiki.ui.MainScreen
import com.supervisor515.mywiki.ui.Navigator
import com.supervisor515.mywiki.ui.Route
import com.supervisor515.mywiki.ui.WikiTheme
import java.io.File
import kotlin.random.Random
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WikiOnDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext

    /** 쓰는 도중 아무 때나 강제로 끝내도, 저장했다고 알린 글은 모두 남아 있어야 한다. */
    @Test fun killedWhileWriting() = runBlocking {
        context.deleteDatabase(VictimService.DATABASE)
        val log = File(context.filesDir, VictimService.LOG).apply { delete() }
        // 화면이 떠 있어야 뒤에서 도는 서비스를 시작할 수 있다.
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        val random = Random(5)
        repeat(12) { round ->
            // 켜지는 도중에 죽은 서비스는 시스템이 재시작을 점점 길게 미루고, 그동안의 시작 요청은 무시한다.
            // 멈춰서 미뤄 둔 것을 거둔 뒤에 켠다.
            val service = Intent(activity, VictimService::class.java)
            withTimeout(20_000) {
                while (log.pids().size <= round) {
                    activity.stopService(service)
                    activity.startService(service)
                    withTimeoutOrNull(2_000) { while (log.pids().size <= round) delay(20) }
                }
            }
            // 앱을 켜는 도중, 첫 글을 쓰는 도중, 한창 쓰는 도중을 두루 겪게 한다.
            delay(random.nextLong(0, 900))
            Process.killProcess(log.pids().last())
            withTimeout(10_000) { while (File("/proc/${log.pids().last()}").exists()) delay(20) }

            val database = openWikiDatabase(context, VictimService.DATABASE)
            val store = WikiStore(database.dao())
            store.load()
            val wiki = store.wiki.value!!
            val lines = log.readLines()
            val texts = wiki.memos.map { it.text }
            assertEquals("같은 글이 두 번 저장됨", texts.size, texts.toSet().size)
            lines.filter { it.startsWith("memo ") }.forEach { assertTrue("$it 사라짐", it.removePrefix("memo ") in texts) }
            val placed = wiki.memos.filterNot { it.waiting }.map { it.text }
            lines.filter { it.startsWith("placed ") }.forEach { assertTrue("$it 안 들어감", it.removePrefix("placed ") in placed) }
            // 마지막 초안은 초안이나 메모 중 한 곳에는 있어야 한다.
            lines.lastOrNull { it.startsWith("draft ") }?.removePrefix("draft ")?.let { text ->
                assertTrue("$text 초안 사라짐", text in texts || store.drafts()[Draft.NEW]?.text == text)
            }
            wiki.memos.filterNot { it.waiting }.forEach { assertEquals("반만 저장됨", 1, wiki.usesOf(it).size) }
            assertEquals(wiki.byId.values.sumOf { it.rev }, store.archive().revisions.size)
            database.close()
        }
        activity.finish()
        val saved = log.readLines().count { it.startsWith("memo ") }
        Log.i("mywiki", "강제 종료 12번, 확인한 글 ${saved}개")
        assertTrue("시험이 글을 거의 쓰지 못했다: $saved", saved > 20)
    }

    private fun File.pids() =
        if (exists()) readLines().filter { it.startsWith("pid ") }.map { it.removePrefix("pid ").toInt() } else emptyList()

    /** 뒤에서 이어 하는 일이 실제 폰에서 만들어지고 끝까지 돈다. */
    @Test fun backgroundWorkRuns() = runBlocking {
        val app = context.applicationContext
        val manager = WorkManager.getInstance(app)
        TidyWorker.schedule(app, Duration.ZERO)
        val done = withTimeout(60_000) {
            manager.getWorkInfosForUniqueWorkFlow("tidy").first { works -> works.isNotEmpty() && works.all { it.state.isFinished } }
        }
        // 할 일이 없으면 스스로 거두므로 취소로 끝나기도 한다. 만들지 못했으면 실패로 끝난다.
        assertTrue(done.toString(), done.none { it.state == WorkInfo.State.FAILED })
    }

    @Test fun fastWithFiveThousandDocuments() = runBlocking {
        context.deleteDatabase("large.db")
        val database = openWikiDatabase(context, "large.db")
        val words = "김치 묵은지 바다 커피 자전거 산책 여름 겨울 도서관 연결 순두부 노을 기차 시장 저녁".split(' ')
        val random = Random(3)
        val revisions = (1L..5000).map { id ->
            val body = (1..6).joinToString("\n") {
                "## 단락 $it\n" + List(16) { words.random(random) }.joinToString(" ") + " [[${words.random(random)} ${random.nextInt(6000)}]].[^$id]"
            }
            Revision(id, 1, id, Editor.ME, "", 0, Content(listOf("분류${id % 40}"), body = body))
        }
        val memos = (1L..5000).map { Memo(it, it, List(20) { words.random(random) }.joinToString(" ")) }
        database.dao().apply(
            Change(revisions.map { Document(it.docId, "${words.random(random)} ${it.docId}", it.content, 1, it.at) }, revisions, memos),
            null, Records(),
        )
        val store = WikiStore(database.dao())
        suspend fun time(block: suspend () -> Unit): Long {
            val started = System.nanoTime()
            block()
            return (System.nanoTime() - started) / 1_000_000
        }
        val load = time { store.load() }
        val wiki = store.wiki.filterNotNull().first()
        val prepare = time { wiki.prepareSearch() }
        val first = time { wiki.search("ㄱㅊ") }
        val search = List(5) { time { wiki.search("노을 기차 시장 저녁") } }.sorted()[2]
        // 누른 때부터 본문이 화면에 뜰 때까지
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val model = WikiModel(store, Photos(File(context.filesDir, "photos")), Tidying(store, NoAssistant, scope), scope)
        val nav = Navigator()
        compose.setContent {
            WikiTheme { MainScreen(ConnectionState(), "0", Actions(), model, navigator = nav) }
        }
        compose.waitUntil(20_000) { model.drafts.value != null }
        compose.waitForIdle()
        val opens = List(6) { i ->
            val id = 4000L + i
            val title = wiki.byId.getValue(id).title
            val took = time {
                compose.runOnUiThread { nav.open(Route.Doc(id)) }
                compose.waitUntil(20_000) {
                    compose.onAllNodesWithText("단락 1", substring = true).fetchSemanticsNodes().isNotEmpty() &&
                        compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty()
                }
            }
            compose.runOnUiThread { nav.back() }
            compose.waitForIdle()
            took
        }
        val open = opens.drop(1).sorted()[2]
        val edit = List(5) { i ->
            time { store.change { now -> byId.getValue(1L + i).let { edit(it.id, it.rev, 0, it.editable(0) + " 고침.", now) } } }
        }.sorted()[2]
        Log.i("mywiki", "문서 5천 개: 읽기 ${load}ms, 검색 준비 ${prepare}ms, 첫 검색 ${first}ms, 검색 ${search}ms, 문서 열기 $opens, 저장 ${edit}ms")
        scope.cancel()
        database.close()
        assertTrue("첫 검색 ${first}ms", first < 200)
        assertTrue("검색 ${search}ms", search < 200)
        assertTrue("문서 열기 ${open}ms", open < 300)
        assertTrue("저장 ${edit}ms", edit < 1_000)
    }

    @Test fun receivesSharedText() = runBlocking {
        val model = (context.applicationContext as MyWikiApp).container.model
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "공유한 글").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        withTimeout(10_000) { model.savedDrafts.first { "공유한 글" in it[Draft.NEW]?.text.orEmpty() } }
        activity.finish()
        model.setDraft(Draft.NEW, null)
    }
}

/** 로그인하지 않은 상태 */
private object NoAssistant : Assistant {
    override val connected = false
    override suspend fun model() = throw AssistantProblem(Problem(ProblemKind.SIGN_IN_AGAIN, "signed_out"))
    override suspend fun ask(model: String, prompt: Prompt) = model()
}
