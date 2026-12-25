package com.supervisor515.mywiki

import android.content.ContentResolver
import android.database.SQLException
import android.net.Uri
import com.supervisor515.mywiki.core.wiki.Change
import com.supervisor515.mywiki.core.wiki.EditRefused
import com.supervisor515.mywiki.core.wiki.MAX_DRAFT
import com.supervisor515.mywiki.core.wiki.Memo
import com.supervisor515.mywiki.core.wiki.prepareSearch
import com.supervisor515.mywiki.core.wiki.Undo
import com.supervisor515.mywiki.core.wiki.Wiki
import com.supervisor515.mywiki.core.wiki.editable
import com.supervisor515.mywiki.core.wiki.edit
import com.supervisor515.mywiki.core.wiki.place
import com.supervisor515.mywiki.core.wiki.revert
import com.supervisor515.mywiki.core.wiki.saveMemo
import com.supervisor515.mywiki.data.Draft
import com.supervisor515.mywiki.data.Photos
import com.supervisor515.mywiki.data.WikiStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.OutputStream
import java.time.ZoneId

/** 아래쪽에 잠깐 뜨는 알림. [undo]가 있으면 취소 버튼이 함께 나온다. */
class Message(val text: String, val undo: Undo? = null, val undoLabel: String = "취소")

/** 화면이 위키에 할 수 있는 일. 실패하면 [message]로 알리고, 쓰던 글은 그대로 둔다. */
class WikiModel(
    val store: WikiStore,
    val photos: Photos,
    private val scope: CoroutineScope,
) {
    val wiki: StateFlow<Wiki?> = store.wiki
    val message = MutableStateFlow<Message?>(null)

    /** 아직 읽는 중이면 null */
    private val draftState = MutableStateFlow<Map<Long, Draft>?>(null)
    val drafts: StateFlow<Map<Long, Draft>?> = draftState

    /** 폰에 실제로 저장된 초안. [drafts]와 같아야 "저장됨"이다. */
    private val savedState = MutableStateFlow<Map<Long, Draft>>(emptyMap())
    val savedDrafts: StateFlow<Map<Long, Draft>> = savedState

    init {
        scope.launch {
            store.load()
            withContext(Dispatchers.Default) { wiki.value?.prepareSearch() }
        }
        scope.launch {
            val stored = store.drafts()
            savedState.value = stored
            draftState.value = stored
            // 저장하는 동안 더 고치면 마지막 것만 이어서 저장한다.
            draftState.filterNotNull().collect { wanted -> saveDrafts(wanted) }
        }
    }

    private suspend fun saveDrafts(wanted: Map<Long, Draft>) {
        val saved = savedState.value
        for (id in (saved.keys + wanted.keys).filter { saved[it] != wanted[it] }) {
            guard {
                store.saveDraft(id, wanted[id])
                savedState.update { map -> wanted[id]?.let { map + (id to it) } ?: (map - id) }
            }
        }
    }

    fun setDraft(id: Long, draft: Draft?) = draftState.update { drafts ->
        when {
            drafts == null -> null
            draft == null || (id >= 0 && draft.isBlank && draft.title == null) -> drafts - id
            else -> drafts + (id to draft)
        }
    }

    private fun draft(id: Long) = draftState.value?.get(id)

    private suspend fun finish(id: Long, edit: suspend Wiki.(now: Long) -> Change?): Change? {
        val change = store.change(finishDraft = id, edit)
        setDraft(id, null)
        return change
    }

    /** 새 글을 저장한다. 제목이 정해져 있으면 문서에 넣고, 아니면 자리를 기다리는 메모로 둔다. */
    fun submitNew(onSaved: (Memo, title: String?) -> Unit) = attempt {
        val draft = draft(Draft.NEW)?.takeUnless { it.isBlank } ?: return@attempt
        val change = finish(Draft.NEW) { now -> write(draft, draft.title, now) } ?: return@attempt
        onSaved(change.memos.single(), draft.title)
        draft.title?.let { message.value = Message("‘${change.documents.single().title}’ 문서에 넣었어요", change.undo) }
    }

    /** 읽던 문서에 한 줄 보탠다. */
    fun append(docId: Long, onSaved: () -> Unit) = attempt {
        val draft = draft(docId)?.takeUnless { it.isBlank } ?: return@attempt
        val change = finish(docId) { now -> write(draft, byId.getValue(docId).title, now) }
        onSaved()
        message.value = Message("문서에 보탰어요", change?.undo)
    }

    private fun Wiki.write(draft: Draft, title: String?, now: Long): Change {
        val saved = saveMemo(draft.text, draft.photos, now)
        return if (title == null) saved else (this + saved).place(saved.memos.single(), title, now)
    }

    fun place(memoId: Long, title: String, onDone: (docId: Long) -> Unit) = attempt {
        val change = store.change { now -> place(memoById.getValue(memoId), title, now) } ?: return@attempt
        val doc = change.documents.single()
        onDone(doc.id)
        message.value = Message("‘${doc.title}’ 문서에 넣었어요", change.undo)
    }

    /** [title]로 새 글을 시작한다. 쓰던 글이 있으면 메모로 저장해 두고 자리를 비운다. */
    fun startWriting(title: String, onReady: () -> Unit) = attempt {
        val old = draft(Draft.NEW)
        if (old != null && !old.isBlank && old.title != title) {
            finish(Draft.NEW) { now -> saveMemo(old.text, old.photos, now) }
            message.value = Message("쓰던 글은 내 메모에 저장했어요")
        }
        if (old?.title != title || old.isBlank) setDraft(Draft.NEW, Draft(title = title))
        onReady()
    }

    /** 다른 앱에서 받은 글과 사진. 쓰던 글이 있으면 그 뒤에 붙인다. */
    fun receive(text: String, uris: List<Uri>, resolver: ContentResolver, onReady: () -> Unit) = attempt {
        draftState.filterNotNull().first()
        val names = uris.mapNotNull { photos.add(resolver, it) }
        val old = draft(Draft.NEW) ?: Draft()
        val joined = listOf(old.text.trimEnd(), text.trim()).filter { it.isNotEmpty() }.joinToString("\n\n")
        if (joined.length > MAX_DRAFT) throw EditRefused(EditRefused.Reason.TOO_LONG)
        setDraft(Draft.NEW, old.copy(text = joined, photos = old.photos + names))
        onReady()
        if (names.size < uris.size) message.value = Message("읽지 못한 사진이 있어요")
    }

    fun addPhotos(uris: List<Uri>, resolver: ContentResolver) = attempt {
        val names = uris.mapNotNull { photos.add(resolver, it) }
        val old = draft(Draft.NEW) ?: Draft()
        setDraft(Draft.NEW, old.copy(photos = old.photos + names))
        if (names.size < uris.size) message.value = Message("읽지 못한 사진이 있어요")
    }

    /** 고치기를 시작한다. 고치다 만 글이 같은 자리에 있으면 이어서 고친다. */
    fun startEditing(docId: Long, section: Int?) {
        val doc = wiki.value?.byId?.get(docId) ?: return
        val old = draft(Draft.editOf(docId))
        if (old == null || old.rev != doc.rev || old.section != section) {
            setDraft(Draft.editOf(docId), Draft(doc.editable(section), rev = doc.rev, section = section))
        }
    }

    fun saveEdit(docId: Long, onSaved: () -> Unit) = attempt {
        val id = Draft.editOf(docId)
        val draft = draft(id) ?: return@attempt
        val change = finish(id) { now -> edit(docId, draft.rev!!, draft.section, draft.text, now) }
        onSaved()
        if (change != null) message.value = Message("저장했어요", change.undo)
    }

    fun revert(docId: Long, n: Int, onDone: () -> Unit = {}) = attempt {
        val change = store.change { now -> revert(docId, store.revision(docId, n), now) }
        onDone()
        message.value = Message("r${n}로 되돌렸어요", change?.undo)
    }

    /** 그 밖의 한 번에 끝나는 일 */
    fun change(text: String?, onDone: () -> Unit = {}, edit: Wiki.(now: Long) -> Change?) = attempt {
        val change = store.change { now -> edit(now) }
        onDone()
        if (change != null && text != null) message.value = Message(text, change.undo)
    }

    fun undo(undo: Undo) = attempt {
        val change = store.undo(undo)
        message.value = Message("취소했어요", change?.undo, "다시 적용")
    }

    fun export(open: () -> OutputStream?) = attempt {
        message.value = Message("파일을 만들고 있어요")
        val archive = store.archive()
        withContext(Dispatchers.IO) {
            val output = open() ?: throw IOException("열지 못함")
            output.use { archive.writeTo(it, ZoneId.systemDefault()) { name -> photos.file(name).takeIf { it.exists() }?.inputStream() } }
        }
        message.value = Message("문서 ${archive.documents.count { !it.gone }}개와 메모 ${archive.memos.size}개를 파일로 저장했어요")
    }

    private fun attempt(block: suspend () -> Unit): Job = scope.launch { guard(block) }

    private suspend fun guard(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: EditRefused) {
            message.value = Message(
                when (e.reason) {
                    EditRefused.Reason.TITLE_EMPTY -> "제목을 적어 주세요"
                    EditRefused.Reason.TITLE_TAKEN -> "같은 제목의 문서가 있어요. 지운 문서일 수도 있어요"
                    EditRefused.Reason.TOO_LONG -> "글이 너무 길어요. 둘로 나눠 주세요"
                    EditRefused.Reason.CHANGED_MEANWHILE -> "그 사이 문서가 바뀌었어요. 확인하고 다시 해 주세요"
                },
            )
        } catch (_: SQLException) {
            message.value = Message("저장하지 못했어요. 폰의 저장 공간을 확인해 주세요")
        } catch (_: IOException) {
            message.value = Message("파일을 저장하지 못했어요")
        }
    }
}
