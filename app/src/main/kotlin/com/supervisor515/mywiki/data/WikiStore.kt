package com.supervisor515.mywiki.data

import com.supervisor515.mywiki.core.tidy.Tidied
import com.supervisor515.mywiki.core.tidy.TidyMode
import com.supervisor515.mywiki.core.tidy.TidyProgress
import com.supervisor515.mywiki.core.tidy.TidyReport
import com.supervisor515.mywiki.core.tidy.TidyTask
import com.supervisor515.mywiki.core.tidy.accepts
import com.supervisor515.mywiki.core.tidy.undoTidy
import com.supervisor515.mywiki.core.wiki.Archive
import com.supervisor515.mywiki.core.wiki.Change
import com.supervisor515.mywiki.core.wiki.Editor
import com.supervisor515.mywiki.core.wiki.Memo
import com.supervisor515.mywiki.core.wiki.Revision
import com.supervisor515.mywiki.core.wiki.SavedDraft
import com.supervisor515.mywiki.core.wiki.Undo
import com.supervisor515.mywiki.core.wiki.Wiki
import com.supervisor515.mywiki.core.wiki.undo
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 아직 저장을 누르지 않은 글. 자리마다 하나씩 있다.
 * [NEW]는 새 글, 문서 번호는 그 문서에 보태는 글, 문서 번호의 음수([editOf])는 그 문서를 고치는 글이다.
 */
data class Draft(
    val text: String = "",
    val photos: List<String> = emptyList(),
    /** 정해 둔 제목. 없으면 자리를 정하지 않은 메모가 된다. */
    val title: String? = null,
    /** 고치기 시작할 때의 판과 단락 */
    val rev: Int? = null,
    val section: Int? = null,
    /** 정리 방식. null이면 설정을 따른다. */
    val mode: TidyMode? = null,
) {
    val isBlank get() = text.isBlank() && photos.isEmpty()

    companion object {
        const val NEW = 0L
        fun editOf(docId: Long) = -docId
    }
}

/**
 * 메모 하나를 정리하는 일. 메모마다 마지막 것 하나만 남긴다.
 * @property progress 여기까지 한 일. 앱이 꺼져도 이어서 한다.
 * @property report 끝난 뒤의 결과
 * @property problem 멈춘 까닭을 찾을 때 쓰는 진단 문자열
 */
data class TidyJob(
    val task: TidyTask,
    val state: State = State.QUEUED,
    val progress: TidyProgress = TidyProgress(),
    val report: TidyReport? = null,
    val tries: Int = 0,
    val problem: String? = null,
) {
    enum class State { QUEUED, DONE, FAILED }
}

/** 앱을 켠 뒤로 저장한 횟수. 백업할 것이 생겼는지 안다. */
data class Saves(val wiki: Int = 0, val drafts: Int = 0)

/** 위키를 바꾸면서 같은 순간에 함께 적을 것 */
class Records(val jobs: List<TidyJob> = emptyList(), val dropJob: Long? = null, val rule: String? = null)

/**
 * 위키의 유일한 저장소. 지금 내용은 모두 메모리에 올려 두고, 바꿀 때는 데이터베이스에 먼저 쓴다.
 * 역사는 필요할 때만 읽는다.
 */
class WikiStore(
    private val dao: WikiDao,
    private val clock: () -> Long = System::currentTimeMillis,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val lock = Mutex()
    private val current = MutableStateFlow<Wiki?>(null)

    /** 아직 읽는 중이면 null */
    val wiki: StateFlow<Wiki?> = current

    private val jobState = MutableStateFlow<Map<Long, TidyJob>>(emptyMap())

    /** 메모 번호마다의 정리 작업 */
    val jobs: StateFlow<Map<Long, TidyJob>> = jobState

    private val saveState = MutableStateFlow(Saves())
    val saves: StateFlow<Saves> = saveState

    suspend fun load() = locked { loaded() }

    private suspend fun loaded(): Wiki = current.value ?: run {
        jobState.value = dao.jobs().associate { it.memoId to it.toJob() }
        val revisions = dao.currentRevisions().associateBy { it.docId }
        Wiki(
            documents = dao.documents().map { it.toDocument(revisions.getValue(it.id).toRevision()) },
            memos = dao.memos().map(MemoRow::toMemo),
            redirects = dao.redirects().associate { it.title to it.docId },
            categories = dao.categories().map(CategoryRow::toCategory),
        ).also { current.value = it }
    }

    /**
     * 위키를 바꾼다. 데이터베이스에 다 쓴 뒤에만 화면이 바뀌고, 쓰다가 실패하면 아무것도 바뀌지 않는다.
     * @param finishDraft 쓰던 글을 같은 순간에 지운다. 글이 둘 다에 없거나 둘 다에 있는 때가 생기지 않는다.
     * @param records 바꾼 내용과 함께 적을 정리 작업
     */
    suspend fun change(
        finishDraft: Long? = null,
        records: (Change) -> Records = { Records() },
        edit: suspend Wiki.(now: Long) -> Change?,
    ): Change? = locked {
        val wiki = loaded()
        val change = wiki.edit(clock()) ?: return@locked null
        val also = records(change)
        dao.apply(change, finishDraft, also)
        jobState.update { jobs -> (also.dropJob?.let { jobs - it } ?: jobs) + also.jobs.associateBy { it.task.memoId } }
        current.value = wiki + change
        saveState.update { it.copy(wiki = it.wiki + 1) }
        change
    }

    suspend fun undo(undo: Undo): Change? = change { now -> undo(undo, before(undo), now) }

    private suspend fun before(undo: Undo) =
        undo.revisions.mapNotNull { (id, n) -> revision(id, n - 1) }.associateBy { it.docId }

    /** 이미 저장된 메모를 정리할 차례에 세운다. */
    suspend fun queue(jobs: List<TidyJob>) = locked {
        loaded()
        dao.putJobs(jobs.map(TidyJob::toRow))
        jobState.update { it + jobs.associateBy { job -> job.task.memoId } }
    }

    /** 기다리는 작업 가운데 [which]를 그만둔다. */
    suspend fun cancel(which: (TidyJob) -> Boolean) = locked {
        loaded()
        val ids = jobState.value.filterValues { it.state == TidyJob.State.QUEUED && which(it) }.keys.toList()
        ids.chunked(500).forEach { dao.dropJobs(it) }
        jobState.update { it - ids.toSet() }
    }

    /** 아직 기다리는 작업만 고친다. 그 사이 사용자가 직접 넣은 메모면 아무것도 하지 않는다. */
    suspend fun updateJob(memoId: Long, edit: (TidyJob) -> TidyJob): TidyJob? = locked {
        val next = jobState.value[memoId]?.takeIf { it.state == TidyJob.State.QUEUED }?.let(edit) ?: return@locked null
        dao.putJobs(listOf(next.toRow()))
        jobState.update { it + (memoId to next) }
        // 기다리는 작업은 백업에 담지 않는다.
        if (next.state != TidyJob.State.QUEUED) saveState.update { it.copy(wiki = it.wiki + 1) }
        next
    }

    /** 정리한 것을 반영한다. 그 사이 위키가 달라져 그대로 넣을 수 없으면 null */
    suspend fun finish(memoId: Long, tidied: Tidied): Change? = change(
        records = { Records(listOf(TidyJob(jobState.value.getValue(memoId).task, TidyJob.State.DONE, report = tidied.report))) },
    ) { tidied.change.takeIf { jobState.value[memoId]?.state == TidyJob.State.QUEUED && accepts(it) } }

    /** 조금 전의 위키로 만든 변경을 넣는다. 그 사이 위키가 달라졌으면 null */
    suspend fun applyLater(change: Change): Change? = change { change.takeIf { accepts(it) } }

    /** 정리한 문서 가운데 [docIds]를 되돌린다. */
    suspend fun undoTidy(memoId: Long, docIds: Set<Long>): Change? {
        lateinit var next: TidyJob
        return change(records = { Records(listOf(next)) }) { now ->
            val job = jobState.value[memoId]
            val report = job?.report ?: return@change null
            val before = report.live.filter { it.docId in docIds && it.n > 1 }.mapNotNull { revision(it.docId, it.n - 1) }.associateBy { it.docId }
            val undone = undoTidy(report, docIds, before, now)
            next = job.copy(report = undone.report)
            undone.change
        }
    }

    /** 되돌린 것을 다시 적용한다. [job]은 되돌리기 전의 작업이다. */
    suspend fun redoTidy(undo: Undo, job: TidyJob): Change? = change(
        records = { change ->
            val revs = change.documents.associate { it.id to it.rev }
            val report = job.report!!
            Records(listOf(job.copy(report = report.copy(items = report.items.map { it.copy(n = revs[it.docId] ?: it.n) }))))
        },
    ) { now -> undo(undo, before(undo), now) }

    /** 사용자가 배치를 고쳐 준 기록. 최근 것부터 */
    suspend fun rules(): List<String> = withContext(dispatcher) { dao.rules(30) }

    suspend fun revision(docId: Long, n: Int): Revision? =
        withContext(dispatcher) { dao.revision(docId, n)?.toRevision() }

    suspend fun history(docId: Long): List<RevisionHead> = withContext(dispatcher) { dao.history(docId) }

    suspend fun recent(editors: Collection<Editor>, limit: Int): List<RevisionHead> =
        withContext(dispatcher) { dao.recent(editors.toList(), limit) }

    suspend fun drafts(): Map<Long, Draft> =
        withContext(dispatcher) { dao.drafts().associate { it.id to it.toDraft() } }

    suspend fun saveDraft(id: Long, draft: Draft?) = locked {
        if (draft == null) dao.dropDraft(id)
        else dao.putDraft(DraftRow(id, draft.text, draft.photos.toLines(), draft.title, draft.rev, draft.section, draft.mode?.name))
        saveState.update { it.copy(drafts = it.drafts + 1) }
    }

    suspend fun archive(): Archive = locked {
        val wiki = loaded()
        Archive(
            documents = wiki.byId.values.sortedBy { it.id },
            revisions = wiki.byId.keys.sorted().flatMap { dao.revisions(it) }.map(RevisionRow::toRevision),
            memos = wiki.memoById.values.sortedBy(Memo::id),
            redirects = wiki.redirects.toSortedMap(),
            categories = wiki.categories.values.toList(),
            rules = dao.allRules(),
            drafts = dao.drafts().sortedBy { it.id }.map { row ->
                row.toDraft().run { SavedDraft(row.id, text, photos, title, rev, section, mode) }
            },
            results = jobState.value.values.filter { it.state != TidyJob.State.QUEUED }.sortedBy { it.task.memoId }.map(TidyJob::toSaved),
        )
    }

    /** 위키를 통째로 [archive]로 바꾼다. 확인을 마친 것만 넘긴다. */
    suspend fun replace(archive: Archive) = locked {
        dao.replace(archive)
        current.value = null
        loaded()
        saveState.update { it.copy(wiki = it.wiki + 1) }
    }

    /** 시작한 저장은 화면이 사라져도 끝까지 마친다. */
    private suspend fun <T> locked(block: suspend () -> T): T =
        withContext(dispatcher + NonCancellable) { lock.withLock { block() } }
}
