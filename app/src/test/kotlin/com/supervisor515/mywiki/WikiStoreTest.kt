package com.supervisor515.mywiki

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.test.core.app.ApplicationProvider
import com.supervisor515.mywiki.core.SampleWiki
import com.supervisor515.mywiki.core.wiki.Change
import com.supervisor515.mywiki.core.wiki.EditRefused
import com.supervisor515.mywiki.core.wiki.Editor
import com.supervisor515.mywiki.core.wiki.Undo
import com.supervisor515.mywiki.core.wiki.delete
import com.supervisor515.mywiki.core.wiki.edit
import com.supervisor515.mywiki.core.wiki.editable
import com.supervisor515.mywiki.core.wiki.place
import com.supervisor515.mywiki.core.wiki.rename
import com.supervisor515.mywiki.core.wiki.saveMemo
import com.supervisor515.mywiki.core.tidy.TidyMode
import com.supervisor515.mywiki.core.tidy.TidyTask
import com.supervisor515.mywiki.data.Draft
import com.supervisor515.mywiki.data.TidyJob
import com.supervisor515.mywiki.data.WikiDatabase
import com.supervisor515.mywiki.data.WikiStore
import com.supervisor515.mywiki.data.openWikiDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
class WikiStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var database: WikiDatabase = openWikiDatabase(context, "test.db")
    private var now = SampleWiki.now
    private var store = open()

    private fun open() = WikiStore(database.dao(), { now.also { now += 60_000 } })

    /** 앱을 껐다 켠 것처럼 파일에서 다시 읽는다. */
    private fun reopen(): WikiStore {
        database.close()
        database = openWikiDatabase(context, "test.db")
        return open().also { store = it }
    }

    @After fun close() = database.close()

    @Test fun `다시 켜도 역사까지 그대로다`() = runBlocking {
        store.change { SampleWiki.change }
        assertEquals(SampleWiki.archive, reopen().archive())
        val recent = store.recent(Editor.entries, 3)
        assertEquals(listOf("문서를 새로 만듦", "올해 방문 횟수와 재등록 고민 추가", "연결을 끊는 순서 추가"), recent.map { it.summary })
        assertEquals(listOf(true, false, false), recent.map { it.fresh })
        assertEquals(listOf("가격 표기 고침"), store.recent(listOf(Editor.ME), 9).map { it.summary })
    }

    @Test fun `무작위로 고치고 되돌리고 껐다 켜도 화면과 파일이 같다`() = runBlocking {
        val random = Random(7)
        store.change { SampleWiki.change }
        var undo: Undo? = null
        repeat(250) { step ->
            try {
                val wiki = store.wiki.value!!
                val doc = wiki.documents.random(random)
                val change = when (random.nextInt(6)) {
                    0 -> store.change { t -> saveMemo("메모 $step [[${doc.title}]]", listOf("p$step.img"), t) }.also { undo = null }
                    1 -> store.change { t -> place(memos.random(random), listOf(doc.title, "새 문서 ${step % 9}").random(random), t) }
                    2 -> store.change { t -> edit(doc.id, doc.rev, null, doc.editable(null) + "\n덧붙임 $step.", t) }
                    3 -> store.change { t -> rename(doc.id, "제목 ${step % 12}", t) }
                    4 -> if (wiki.documents.size > 4) store.change { t -> delete(doc.id, t) } else null
                    else -> undo?.let { store.undo(it) }
                }
                undo = change?.undo
            } catch (_: EditRefused) {
                undo = null
            }
            if (step % 25 == 24) {
                val before = store.archive()
                assertEquals(before, reopen().archive())
            }
        }
    }

    @Test fun `쓰다가 실패하면 아무것도 바뀌지 않는다`() = runBlocking {
        store.change { SampleWiki.change }
        store.saveDraft(Draft.NEW, Draft("쓰던 글"))
        val before = store.archive()
        // 마지막에 이미 있는 판을 넣어 앞의 것까지 모두 취소되는지 본다.
        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking {
                store.change(finishDraft = Draft.NEW) { t ->
                    saveMemo("사라지면 안 되는 글", emptyList(), t).copy(revisions = SampleWiki.archive.revisions.take(1))
                }
            }
        }
        assertEquals(before, store.archive())
        assertEquals(before, reopen().archive())
        assertEquals("쓰던 글", store.drafts().getValue(Draft.NEW).text)
    }

    @Test fun `글을 저장하는 순간 초안은 사라진다`() = runBlocking {
        val draft = Draft("새 글", listOf("a.img", "b.img"), "제목")
        store.saveDraft(Draft.NEW, draft)
        store.saveDraft(-3, Draft("고치던 글", rev = 2, section = 1))
        assertEquals(mapOf(Draft.NEW to draft, -3L to Draft("고치던 글", rev = 2, section = 1)), reopen().drafts())
        store.change(finishDraft = Draft.NEW) { t -> saveMemo(draft.text, draft.photos, t) }
        assertEquals(setOf(-3L), reopen().drafts().keys)
        store.load()
        assertEquals(listOf("a.img", "b.img"), store.wiki.value!!.memos.single().photos)
    }

    @Test fun `앱이 꺼졌다 켜져도 무엇을 정리하던 중인지 안다`() = runBlocking {
        val jobs = listOf(TidyTask.organize(3), TidyTask(5, TidyMode.AUTO, target = "강릉", research = true), TidyTask(6, TidyMode.AUTO, wrong = "틀린 문장"))
            .map { TidyJob(it) }
        store.queue(jobs)
        reopen().load()
        assertEquals(jobs.toSet(), store.jobs.value.values.toSet())
    }

    @Test fun `바꿀 것이 없으면 판을 만들지 않는다`() = runBlocking {
        store.change { SampleWiki.change }
        val before = store.wiki.value
        assertEquals(null, store.change { null as Change? })
        assertTrue(before === store.wiki.value)
    }
}
