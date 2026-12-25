package com.supervisor515.mywiki.data

import com.supervisor515.mywiki.core.wiki.Archive
import com.supervisor515.mywiki.core.wiki.Change
import com.supervisor515.mywiki.core.wiki.Editor
import com.supervisor515.mywiki.core.wiki.Memo
import com.supervisor515.mywiki.core.wiki.Revision
import com.supervisor515.mywiki.core.wiki.Undo
import com.supervisor515.mywiki.core.wiki.Wiki
import com.supervisor515.mywiki.core.wiki.undo
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
) {
    val isBlank get() = text.isBlank() && photos.isEmpty()

    companion object {
        const val NEW = 0L
        fun editOf(docId: Long) = -docId
    }
}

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

    suspend fun load() = locked { loaded() }

    private suspend fun loaded(): Wiki = current.value ?: run {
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
     */
    suspend fun change(finishDraft: Long? = null, edit: suspend Wiki.(now: Long) -> Change?): Change? = locked {
        val wiki = loaded()
        val change = wiki.edit(clock()) ?: return@locked null
        dao.apply(change, finishDraft)
        current.value = wiki + change
        change
    }

    suspend fun undo(undo: Undo): Change? = change { now ->
        undo(undo, undo.revisions.mapNotNull { (id, n) -> revision(id, n - 1) }.associateBy { it.docId }, now)
    }

    suspend fun revision(docId: Long, n: Int): Revision? =
        withContext(dispatcher) { dao.revision(docId, n)?.toRevision() }

    suspend fun history(docId: Long): List<RevisionHead> = withContext(dispatcher) { dao.history(docId) }

    suspend fun recent(editors: Collection<Editor>, limit: Int): List<RevisionHead> =
        withContext(dispatcher) { dao.recent(editors.toList(), limit) }

    suspend fun drafts(): Map<Long, Draft> =
        withContext(dispatcher) { dao.drafts().associate { it.id to it.toDraft() } }

    suspend fun saveDraft(id: Long, draft: Draft?) = locked {
        if (draft == null) dao.dropDraft(id)
        else dao.putDraft(DraftRow(id, draft.text, draft.photos.toLines(), draft.title, draft.rev, draft.section))
    }

    suspend fun archive(): Archive = locked {
        val wiki = loaded()
        Archive(
            documents = wiki.byId.values.sortedBy { it.id },
            revisions = wiki.byId.keys.sorted().flatMap { dao.revisions(it) }.map(RevisionRow::toRevision),
            memos = wiki.memoById.values.sortedBy(Memo::id),
            redirects = wiki.redirects,
            categories = wiki.categories.values.toList(),
        )
    }

    /** 시작한 저장은 화면이 사라져도 끝까지 마친다. */
    private suspend fun <T> locked(block: suspend () -> T): T =
        withContext(dispatcher + NonCancellable) { lock.withLock { block() } }
}
