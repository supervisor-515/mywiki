package com.supervisor515.mywiki

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.supervisor515.mywiki.FakeAssistant.Companion.BROTH
import com.supervisor515.mywiki.FakeAssistant.Companion.MEMO
import com.supervisor515.mywiki.core.SampleWiki
import com.supervisor515.mywiki.core.tidy.Review
import com.supervisor515.mywiki.core.tidy.TidyMode
import com.supervisor515.mywiki.core.tidy.TidyStep
import com.supervisor515.mywiki.core.tidy.TidyTask
import com.supervisor515.mywiki.core.tidy.Written
import com.supervisor515.mywiki.core.wiki.edit
import com.supervisor515.mywiki.core.wiki.editable
import com.supervisor515.mywiki.core.wiki.place
import com.supervisor515.mywiki.core.wiki.saveMemo
import com.supervisor515.mywiki.data.Draft
import com.supervisor515.mywiki.data.Records
import com.supervisor515.mywiki.data.TidyJob
import com.supervisor515.mywiki.data.WikiStore
import com.supervisor515.mywiki.data.openWikiDatabase
import com.supervisor515.mywiki.tidy.Hold
import com.supervisor515.mywiki.tidy.Tidying
import java.io.File
import java.time.ZoneId
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TidyingTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var database = openWikiDatabase(context, "tidy.db")
    private var store = WikiStore(database.dao(), { SampleWiki.now })
    private val ai = FakeAssistant()
    private val scheduled = ArrayList<Duration?>()
    private var online = true

    @After fun close() = database.close()

    private fun CoroutineScope.tidying() = Tidying(
        store, ai, this, online = { online }, schedule = { scheduled += it }, clock = { SampleWiki.now }, zone = ZoneId.of("Asia/Seoul"),
    )

    private fun reopen() {
        database.close()
        database = openWikiDatabase(context, "tidy.db")
        store = WikiStore(database.dao(), { SampleWiki.now })
    }

    private suspend fun sample() = store.change { SampleWiki.change }

    private suspend fun memo(text: String = MEMO, mode: TidyMode = TidyMode.AUTO, target: String? = null): Long =
        store.change(records = { Records(listOf(TidyJob(TidyTask(it.memos.single().id, mode, target)))) }) { now -> saveMemo(text, emptyList(), now) }!!.memos.single().id

    private fun job(id: Long) = store.jobs.value.getValue(id)
    private suspend fun contents() = store.archive().documents.filterNot { it.gone }.map { it.title to it.content }

    @Test fun `정리하고 되돌리고 다시 적용한 것이 껐다 켜도 그대로다`() = runBlocking {
        sample()
        val before = contents()
        val id = memo()
        tidying().run().join()
        assertEquals(listOf("write", "review"), ai.asked)
        assertNull(scheduled.last())
        val after = contents()
        assertTrue(after.any { it.first == "쌀뜨물" })
        reopen()
        store.load()
        assertEquals(after, contents())
        assertEquals("fake", job(id).report!!.model)
        assertEquals(300, job(id).report!!.tokens)

        val done = job(id)
        val undo = store.undoTidy(id, setOf(1))!!.undo!!
        assertFalse(job(id).report!!.undone)
        store.redoTidy(undo, done)
        assertEquals(after, contents())
        val all = store.undoTidy(id, done.report!!.items.map { it.docId }.toSet())!!.undo!!
        assertEquals(before, contents())
        assertTrue(job(id).report!!.undone && store.wiki.value!!.memoById.getValue(id).waiting)
        store.redoTidy(all, done)
        assertEquals(after, contents())
        assertEquals(1L, store.wiki.value!!.find("김치 찌개")!!.id)
        // 다시 적용한 것도 또 되돌릴 수 있어야 한다.
        store.undoTidy(id, done.report.items.map { it.docId }.toSet())
        reopen()
        store.load()
        assertEquals(before, contents())
    }

    @Test fun `막히면 까닭을 알리고 풀리면 이어서 한다`() = runBlocking {
        sample()
        val id = memo()
        val tidying = tidying()
        val good = ai.answer
        for ((kind, connected, hold) in listOf(
            Triple(ProblemKind.USAGE_LIMIT, true, Hold.USAGE_LIMIT), Triple(ProblemKind.NOT_ALLOWED, true, Hold.NOT_ALLOWED),
            Triple(ProblemKind.SIGN_IN_AGAIN, true, Hold.SIGNED_OUT), Triple(ProblemKind.TEMPORARY, false, Hold.OFFLINE),
            Triple(ProblemKind.TEMPORARY, true, Hold.TEMPORARY), Triple(ProblemKind.TEMPORARY, true, Hold.TEMPORARY),
        )) {
            online = connected
            ai.answer = { FakeAssistant.problem(kind) }
            tidying.run().join()
            assertEquals(hold, tidying.status.value.hold)
            assertEquals(TidyJob.State.QUEUED, job(id).state)
        }
        assertEquals(listOf(1.hours, null, null, Duration.ZERO, 1.minutes, 2.minutes), scheduled)
        ai.answer = good
        tidying.run().join()
        assertEquals(TidyJob.State.DONE, job(id).state)
        assertNull(tidying.status.value.hold)
    }

    @Test fun `쓰기까지 하고 꺼지면 검수부터 이어서 한다`() = runBlocking {
        sample()
        val id = memo()
        ai.answer = { if (it.name == "write") BROTH else FakeAssistant.problem(ProblemKind.TEMPORARY) }
        tidying().run().join()
        reopen()
        store.load()
        assertEquals(TidyStep.REVIEW, job(id).progress.step)
        ai.asked.clear()
        ai.answer = { Review() }
        tidying().run().join()
        assertEquals(listOf("review"), ai.asked)
        assertEquals(TidyJob.State.DONE, job(id).state)
    }

    @Test fun `정리하는 사이에 사용자가 직접 고치거나 넣으면 그것이 이긴다`() = runBlocking {
        sample()
        val id = memo()
        ai.gate = CompletableDeferred()
        val tidying = tidying()
        val run = tidying.run()
        withTimeout(5_000) { while (ai.asked.isEmpty()) delay(5) }
        store.change { now -> edit(1, byId.getValue(1).rev, null, byId.getValue(1).editable(null) + "\n내가 덧붙인 줄.", now) }
        ai.gate!!.complete(Unit)
        run.join()
        assertTrue("내가 덧붙인 줄." in store.wiki.value!!.byId.getValue(1).content.body)
        assertTrue("국물이 진해졌다" in store.wiki.value!!.byId.getValue(1).content.body)
        assertEquals(TidyJob.State.DONE, job(id).state)

        // 정리를 기다리던 메모를 직접 넣으면 AI의 답은 버린다.
        val second = memo()
        ai.asked.clear()
        ai.gate = CompletableDeferred()
        val again = tidying.run()
        withTimeout(5_000) { while (ai.asked.isEmpty()) delay(5) }
        val placed = store.change(records = { Records(dropJob = second, rule = "규칙") }) { now -> place(memoById.getValue(second), "내 문서", now) }!!
        ai.gate!!.complete(Unit)
        again.join()
        assertFalse(second in store.jobs.value)
        assertEquals(placed.documents.single(), store.wiki.value!!.find("내 문서"))
        assertEquals(listOf("규칙"), store.rules())
    }

    @Test fun `한 메모가 안 되어도 다음 메모는 정리한다`() = runBlocking {
        sample()
        val bad = memo("이상한 메모")
        val good = memo("김치찌개 간단히", TidyMode.RAW, "김치찌개")
        ai.answer = { FakeAssistant.problem(ProblemKind.BUG) }
        tidying().run().join()
        assertEquals(TidyJob.State.FAILED to "code_1", job(bad).let { it.state to it.problem })
        assertEquals(TidyJob.State.DONE, job(good).state)
        // 끊긴 답은 세 번까지만 다시 해 본다.
        val cut = memo("또 다른 메모")
        ai.asked.clear()
        ai.answer = { FakeAssistant.problem(ProblemKind.INCOMPLETE) }
        tidying().run().join()
        assertEquals(TidyJob.State.FAILED, job(cut).state)
        assertEquals(3, ai.asked.size)
    }

    @Test fun `부른 쪽이 취소돼도 정리는 끝까지 한다`() = runBlocking {
        sample()
        val id = memo()
        val tidying = tidying()
        ai.gate = CompletableDeferred()
        val waiting = launch { tidying.run().join() }
        withTimeout(5_000) { while (ai.asked.isEmpty()) delay(5) }
        waiting.cancelAndJoin()
        ai.gate!!.complete(Unit)
        tidying.run().join()
        assertEquals(TidyJob.State.DONE, job(id).state)
        assertEquals(1, ai.asked.count { it == "write" })
    }

    /** 예전 버전에서 쓰던 데이터베이스를 새 버전에서 연다. */
    @Test fun `버전 1의 데이터가 그대로 열린다`() = opensOld(1)
    @Test fun `버전 2의 데이터가 그대로 열린다`() = opensOld(2)

    private fun opensOld(version: Int) = runBlocking {
        sample()
        store.saveDraft(Draft.NEW, Draft("쓰던 글", listOf("a.jpg"), "제목"))
        val expected = store.archive()
        val drafts = store.drafts()
        database.close()

        val schema = Json.parseToJsonElement(File("schemas/com.supervisor515.mywiki.data.WikiDatabase/$version.json").readText()).jsonObject.getValue("database").jsonObject
        val old = context.getDatabasePath("old.db")
        SQLiteDatabase.openOrCreateDatabase(old, null).use { db ->
            db.execSQL("ATTACH '${context.getDatabasePath("tidy.db").path}' AS new")
            for (entity in schema.getValue("entities").jsonArray.map { it.jsonObject }) {
                val table = entity.getValue("tableName").jsonPrimitive.content
                fun sql(text: String) = db.execSQL(text.replace("\${TABLE_NAME}", table))
                sql(entity.getValue("createSql").jsonPrimitive.content)
                entity["indices"]?.jsonArray?.forEach { sql(it.jsonObject.getValue("createSql").jsonPrimitive.content) }
                val columns = entity.getValue("fields").jsonArray.joinToString { "`" + it.jsonObject.getValue("columnName").jsonPrimitive.content + "`" }
                db.execSQL("INSERT INTO main.`$table` ($columns) SELECT $columns FROM new.`$table`")
            }
            schema.getValue("setupQueries").jsonArray.forEach { db.execSQL(it.jsonPrimitive.content) }
            db.version = version
        }
        database = openWikiDatabase(context, "old.db")
        store = WikiStore(database.dao(), { SampleWiki.now })
        assertEquals(expected, store.archive())
        assertEquals(drafts, store.drafts())
        val id = memo()
        tidying().run().join()
        assertEquals(TidyJob.State.DONE, job(id).state)
    }

    @Test fun `빈 답이어도 메모는 문서에 들어간다`() = runBlocking {
        sample()
        val id = memo()
        ai.answer = { if (it.name == "review") Review() else Written() }
        tidying().run().join()
        assertTrue(job(id).report!!.asWritten)
        assertFalse(store.wiki.value!!.memoById.getValue(id).waiting)
    }
}
