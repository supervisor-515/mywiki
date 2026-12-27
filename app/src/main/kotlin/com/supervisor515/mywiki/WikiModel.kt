package com.supervisor515.mywiki

import android.content.ContentResolver
import android.database.SQLException
import android.net.Uri
import android.provider.OpenableColumns
import com.supervisor515.mywiki.core.tidy.TidyFailed
import com.supervisor515.mywiki.core.tidy.TidyMode
import com.supervisor515.mywiki.core.tidy.TidyTask
import com.supervisor515.mywiki.core.tidy.afterEdit
import com.supervisor515.mywiki.core.tidy.correct
import com.supervisor515.mywiki.core.tidy.refsIn
import com.supervisor515.mywiki.core.wiki.Archive
import com.supervisor515.mywiki.core.wiki.Change
import com.supervisor515.mywiki.core.wiki.EditRefused
import com.supervisor515.mywiki.core.wiki.MAX_DRAFT
import com.supervisor515.mywiki.core.wiki.MAX_TEXT
import com.supervisor515.mywiki.core.wiki.withFileName
import com.supervisor515.mywiki.core.wiki.Bundle
import com.supervisor515.mywiki.core.wiki.Fix
import com.supervisor515.mywiki.core.wiki.Trace
import com.supervisor515.mywiki.core.wiki.retire
import com.supervisor515.mywiki.core.wiki.WikiFile
import com.supervisor515.mywiki.core.wiki.decodeText
import com.supervisor515.mywiki.core.wiki.importAll
import com.supervisor515.mywiki.core.wiki.readUpTo
import com.supervisor515.mywiki.core.wiki.unzip
import com.supervisor515.mywiki.core.wiki.Memo
import com.supervisor515.mywiki.core.wiki.Undo
import com.supervisor515.mywiki.core.wiki.Wiki
import com.supervisor515.mywiki.core.wiki.edit
import com.supervisor515.mywiki.core.wiki.editable
import com.supervisor515.mywiki.core.wiki.place
import com.supervisor515.mywiki.core.wiki.prepareSearch
import com.supervisor515.mywiki.core.wiki.revert
import com.supervisor515.mywiki.core.wiki.saveMemo
import com.supervisor515.mywiki.core.wiki.setCategories
import com.supervisor515.mywiki.data.Draft
import com.supervisor515.mywiki.data.Photos
import com.supervisor515.mywiki.data.Records
import com.supervisor515.mywiki.data.TidyJob
import com.supervisor515.mywiki.data.WikiStore
import com.supervisor515.mywiki.tidy.AssistantProblem
import com.supervisor515.mywiki.tidy.Tidying
import com.supervisor515.mywiki.ui.message
import java.io.IOException
import java.util.zip.ZipException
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

/**
 * 아래쪽에 잠깐 뜨는 알림. [undo]가 있으면 취소 버튼이 함께 나온다.
 * @property undone 되돌린 정리 작업. 다시 적용할 때 쓴다.
 * @property result 이 메모를 정리한 결과를 볼 수 있다.
 */
class Message(
    val text: String, val undo: Undo? = null, val undoLabel: String = "취소", val undone: TidyJob? = null, val result: Long? = null,
)

/** 화면이 위키에 할 수 있는 일. 실패하면 [message]로 알리고, 쓰던 글은 그대로 둔다. */
class WikiModel(
    val store: WikiStore,
    val photos: Photos,
    val tidying: Tidying,
    private val scope: CoroutineScope,
    private val defaultMode: () -> TidyMode = { TidyMode.AUTO },
    private val tidyEdits: () -> Boolean = { true },
) {
    val wiki: StateFlow<Wiki?> = store.wiki
    val jobs: StateFlow<Map<Long, TidyJob>> = store.jobs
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
            if (jobs.value.values.any { it.state == TidyJob.State.QUEUED }) tidying.start()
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

    private suspend fun finish(
        id: Long, records: (Change) -> Records = { Records() }, edit: suspend Wiki.(now: Long) -> Change?,
    ): Change? {
        val change = store.change(finishDraft = id, records, edit)
        setDraft(id, null)
        return change
    }

    /**
     * 메모를 저장하고 같은 순간에 정리할 차례에 세운다.
     * 넣을 문서가 정해져 있고 AI가 필요 없으면 바로 넣는다.
     */
    private suspend fun submit(id: Long, draft: Draft, title: String?): Change? {
        val mode = draft.mode ?: defaultMode()
        val direct = tidying.jobFor(0, mode, title) == null
        val change = finish(id, records = { change ->
            Records(listOfNotNull(tidying.jobFor(change.memos.single().id, mode, title).takeUnless { direct }))
        }) { now ->
            val saved = saveMemo(draft.text, draft.photos, now)
            if (direct) (this + saved).place(saved.memos.single(), title!!, now) else saved
        }
        if (!direct) tidying.start()
        return change
    }

    /** 새 글을 저장한다. [onSaved]의 문서는 AI 없이 바로 넣었을 때만 있다. */
    fun submitNew(onSaved: (Memo, docId: Long?) -> Unit) = attempt {
        val draft = draft(Draft.NEW)?.takeUnless { it.isBlank } ?: return@attempt
        val change = submit(Draft.NEW, draft, draft.title) ?: return@attempt
        val doc = change.documents.singleOrNull()
        onSaved(change.memos.single(), doc?.id)
        if (doc != null) message.value = Message("‘${doc.title}’ 문서에 넣었어요", change.undo)
    }

    /** 읽던 문서에 한 줄 보탠다. */
    fun append(docId: Long, onSaved: () -> Unit) = attempt {
        val draft = draft(docId)?.takeUnless { it.isBlank } ?: return@attempt
        val change = submit(docId, draft, wiki.value!!.byId.getValue(docId).title) ?: return@attempt
        onSaved()
        message.value = if (change.documents.isEmpty()) Message("저장했어요. 알맞은 단락에 넣을게요") else Message("문서에 보탰어요", change.undo)
    }

    /** 이미 저장된 메모를 정리한다. */
    fun tidy(memoIds: List<Long>) = attempt {
        store.queue(memoIds.map { id -> TidyJob(jobs.value[id]?.task ?: TidyTask(id, defaultMode())) })
        tidying.start()
    }

    /** 커밋 글만 보고 정리했던 것을 코드까지 보고 다시 채운다. 넣었던 문서에 이어서 넣는다. */
    fun deepen(memoIds: List<Long>) = attempt {
        store.queue(
            memoIds.mapNotNull { id ->
                val job = jobs.value[id] ?: return@mapNotNull null
                val doc = job.report?.live?.firstOrNull()?.let { wiki.value?.byId?.get(it.docId) }?.takeUnless { it.gone }
                TidyJob(job.task.copy(target = doc?.title ?: job.task.target))
            },
        )
        tidying.start()
    }

    /** 사용자가 시킨 것을 웹에서 찾아 [title] 문서를 채운다. 시킨 말은 메모로 남는다. */
    fun research(title: String, question: String, onQueued: (memoId: Long) -> Unit) = attempt {
        val text = question.trim().ifEmpty { "‘$title’ 문서에 빠져 있는 내용을 조사하기" }
        val change = store.change(records = { change ->
            Records(listOf(TidyJob(TidyTask(change.memos.single().id, TidyMode.AUTO, title, research = true))))
        }) { now -> saveMemo(text, emptyList(), now).let { saved -> saved.copy(memos = saved.memos.map { it.copy(waiting = false) }) } } ?: return@attempt
        tidying.start()
        onQueued(change.memos.single().id)
    }

    /**
     * AI에게 [docId] 문서를 말한 대로 고치게 한다. 시킨 말은 메모로 남는다.
     * @param section 고칠 단락. [TidyTask.section]과 같다.
     */
    fun request(docId: Long, section: String?, text: String, onQueued: (memoId: Long) -> Unit) = attempt {
        val doc = wiki.value!!.byId.getValue(docId)
        val change = store.change(records = { change ->
            Records(listOf(TidyJob(TidyTask(change.memos.single().id, TidyMode.REQUEST, doc.title, section = section))))
        }) { now -> saveMemo(text.trim(), emptyList(), now).let { saved -> saved.copy(memos = saved.memos.map { it.copy(waiting = false) }) } } ?: return@attempt
        tidying.start()
        onQueued(change.memos.single().id)
    }

    /** 문서를 하나씩 위키의 형식으로 다시 짠다. */
    fun organize(docIds: List<Long>) = attempt {
        store.queue(docIds.map { TidyJob(TidyTask.organize(it)) })
        tidying.start()
    }

    fun stopOrganizing() = attempt { store.cancel { it.task.docId != null } }

    /** 새 형식으로 정리한 것을 모두 되돌린다. 그 뒤에 다시 바뀐 문서는 건드리지 않는다. */
    fun undoOrganized() = attempt {
        val wiki = wiki.value!!
        val done = jobs.value.values.filter { it.task.docId != null && it.report?.live?.isNotEmpty() == true }
        val (changed, still) = done.partition { it.report!!.changedSince(wiki).isNotEmpty() }
        still.forEach { job -> store.undoTidy(job.task.memoId, job.report!!.live.mapTo(HashSet()) { it.docId }) }
        message.value = Message("문서 ${still.size}개를 되돌렸어요" + if (changed.isEmpty()) "" else ". 그 뒤에 고친 ${changed.size}개는 그대로 두었어요")
    }

    /** 한도나 연결 때문에 멈춘 정리를 다시 해 본다. */
    fun retryTidying() {
        tidying.start()
    }

    /** 정리한 문서 가운데 [docIds]를 되돌린다. */
    fun undoTidy(memoId: Long, docIds: Set<Long>, onDone: () -> Unit = {}) = attempt {
        val job = jobs.value[memoId] ?: return@attempt
        val change = store.undoTidy(memoId, docIds) ?: return@attempt
        onDone()
        val rest = jobs.value[memoId]?.report?.live.orEmpty().isNotEmpty()
        message.value = Message(if (rest) "고른 문서를 되돌렸어요" else "되돌렸어요", change.undo, "다시 적용", undone = job)
    }

    fun shorten(docId: Long, section: Int, onDone: () -> Unit) = scope.launch {
        guard {
            message.value = try {
                val change = tidying.shorten(docId, section)
                if (change == null) Message("그 사이 문서가 바뀌었어요. 확인하고 다시 해 주세요") else Message("짧게 줄였어요", change.undo)
            } catch (_: TidyFailed) {
                Message("내용을 잃지 않고 더 줄이지 못했어요")
            } catch (e: AssistantProblem) {
                Message(e.problem.message())
            }
        }
        onDone()
    }

    /** 지울 문서를 말하는 문장을 AI에게 물어본다. 추천만 받고 바꾸지는 않는다. */
    fun askFixes(title: String, onDone: (Map<Trace, Fix?>?) -> Unit) = scope.launch {
        var fixes: Map<Trace, Fix?>? = null
        guard {
            try {
                fixes = tidying.untangle(title)
            } catch (_: TidyFailed) {
                message.value = Message("추천을 읽지 못했어요. 다시 해 주세요")
            } catch (e: AssistantProblem) {
                message.value = Message(e.problem.message())
            }
        }
        onDone(fixes)
    }

    /**
     * 문서를 지우고 그 문서를 가리키던 곳을 치운다.
     * @param keep 지울 문서에만 있어서 다른 문서로 옮길 줄. 새 메모로 남겨 정리하게 한다.
     */
    fun retire(title: String, fixes: Map<Trace, Fix>, keep: List<String>, onDone: () -> Unit) = attempt {
        val change = store.change { now -> retire(title, fixes, now) }
        val memo = if (keep.isEmpty()) null else store.change { now -> saveMemo(keep.joinToString("\n") { "- $it" }, emptyList(), now) }?.memos?.single()
        onDone()
        if (memo != null && tidying.connected) tidy(listOf(memo.id))
        val rest = if (memo == null) "" else if (tidying.connected) ". 고른 내용은 옮기고 있어요" else ". 고른 내용은 메모로 남겼어요"
        message.value = Message("‘$title’의 흔적을 정리했어요$rest", change?.undo)
    }

    /** 틀린 문장을 바로잡고, 같은 메모로 쓴 다른 문서도 살펴보게 한다. */
    fun correct(docId: Long, section: Int, wrong: String, right: String, onDone: () -> Unit) = attempt {
        val doc = wiki.value!!.byId.getValue(docId)
        val refs = refsIn(wrong).toSet()
        val others = wiki.value!!.documents.any { it.id != docId && !it.locked && it.memoIds.any(refs::contains) }
        val follow = others && tidying.connected
        val change = store.change(records = { change ->
            Records(if (follow) listOf(TidyJob(TidyTask(change.memos.single().id, TidyMode.AUTO, doc.title, wrong))) else emptyList())
        }) { now -> correct(docId, section, wrong, right, now) }
        onDone()
        if (follow) tidying.start()
        message.value = Message(if (follow) "바로잡았어요. 다른 문서도 살펴볼게요" else "바로잡았어요", change?.undo)
    }

    fun place(memoId: Long, title: String, onDone: (docId: Long) -> Unit) = attempt {
        val old = jobs.value[memoId]?.report?.items?.firstOrNull()?.let { wiki.value?.byId?.get(it.docId)?.title }
        val change = store.change(records = { change ->
            // AI가 고른 자리를 되돌리고 다른 곳에 넣었으면 다음에 참고하게 적어 둔다.
            val to = change.documents.single().title
            val text = wiki.value!!.memoById.getValue(memoId).text.lineSequence().first().take(60)
            Records(dropJob = memoId, rule = if (old != null && old != to) "“$text” 메모를 ‘$old’ 대신 ‘$to’ 문서에 넣었다." else null)
        }) { now -> place(memoById.getValue(memoId), title, now) } ?: return@attempt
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
        uris.singleOrNull()?.takeIf { resolver.getType(it)?.startsWith("image/") != true }?.let {
            open(it, resolver, onReady)
            return@attempt
        }
        val names = uris.mapNotNull { photos.add(resolver, it) }
        val old = draft(Draft.NEW) ?: Draft()
        val joined = listOf(old.text.trimEnd(), text.trim()).filter { it.isNotEmpty() }.joinToString("\n\n")
        if (joined.length > MAX_DRAFT) throw EditRefused(EditRefused.Reason.TOO_LONG)
        setDraft(Draft.NEW, old.copy(text = joined, photos = old.photos + names))
        onReady()
        if (names.size < uris.size) message.value = Message("읽지 못한 사진이 있어요")
    }

    /** 넣을지 묻고 있는 zip */
    val bundle = MutableStateFlow<Pending?>(null)

    class Pending(val name: String, val files: List<WikiFile>, val skipped: List<String>, val preview: Bundle)

    private suspend fun openZip(name: String, uri: Uri, resolver: ContentResolver) {
        message.value = Message("파일을 읽고 있어요")
        val wiki = store.wiki.filterNotNull().first()
        val pending = try {
            withContext(Dispatchers.IO) {
                val read = unzip(name) { resolver.openInputStream(uri) ?: throw IOException("열지 못함") }
                Pending(name, read.files, read.skipped, wiki.importAll(read.files, 0))
            }
        } catch (_: ZipException) {
            message.value = Message("zip 파일을 읽지 못했어요")
            return
        }
        message.value = when {
            pending.skipped.any { it == Archive.MANIFEST } -> Message("이 앱에서 내보낸 파일이에요. 설정의 백업에서 되살려 주세요")
            pending.files.isEmpty() -> Message("zip 안에 글로 된 문서가 없어요")
            pending.preview.added + pending.preview.replaced == 0 && pending.preview.same > 0 -> Message("모두 이미 있는 문서예요")
            else -> null.also { bundle.value = pending }
        }
    }

    fun importBundle(onDone: () -> Unit) = attempt {
        val files = bundle.value?.files ?: return@attempt
        bundle.value = null
        lateinit var done: Bundle
        val change = store.change { now -> importAll(files, now).also { done = it }.change } ?: return@attempt
        onDone()
        message.value = Message("문서 ${done.added + done.replaced}개를 넣었어요", change.undo)
    }

    /** 써 둔 문서 파일을 읽어 쓰기 화면에 펼친다. 쓰던 글은 메모로 저장해 둔다. zip이면 한꺼번에 넣을지 묻는다. */
    fun openFile(uri: Uri, resolver: ContentResolver, onReady: () -> Unit) = attempt { open(uri, resolver, onReady) }

    private suspend fun open(uri: Uri, resolver: ContentResolver, onReady: () -> Unit) {
        val name = withContext(Dispatchers.IO) { nameOf(uri, resolver) }
        if (name.endsWith(".zip", ignoreCase = true) || resolver.getType(uri) in ZIP_TYPES) {
            openZip(name, uri, resolver)
            return
        }
        val file = withContext(Dispatchers.IO) { readText(uri, resolver) }?.let { name.replace("-->", "") to it }
        if (file == null) {
            message.value = Message("글로 된 파일만 열 수 있어요")
            return
        }
        val text = if (file.first.endsWith(".md", ignoreCase = true)) withFileName(file.first, file.second) else file.second
        if (text.length > MAX_TEXT) throw EditRefused(EditRefused.Reason.TOO_LONG)
        val old = draft(Draft.NEW)
        if (old != null && !old.isBlank) {
            finish(Draft.NEW) { now -> saveMemo(old.text, old.photos, now) }
            message.value = Message("쓰던 글은 내 메모에 저장했어요")
        }
        setDraft(Draft.NEW, Draft(text))
        onReady()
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

    /** 직접 고친 글을 저장한다. 새로 쓴 것이 있으면 AI가 고친 단락만 이어서 정리한다. */
    fun saveEdit(docId: Long, onSaved: () -> Unit) = attempt {
        val id = Draft.editOf(docId)
        val draft = draft(id) ?: return@attempt
        var task: TidyTask? = null
        val change = finish(id, records = { change ->
            if (tidyEdits() && tidying.connected) task = wiki.value!!.afterEdit(change)
            Records(listOfNotNull(task?.let(::TidyJob)))
        }) { now -> edit(docId, draft.rev!!, draft.section, draft.text, now) }
        onSaved()
        if (task != null) tidying.start()
        if (change != null) message.value = Message(if (task == null) "저장했어요" else "저장했어요. 고친 곳만 정리할게요", change.undo)
    }

    fun revert(docId: Long, n: Int, onDone: () -> Unit = {}) = attempt {
        val change = store.change { now -> revert(docId, store.revision(docId, n), now) }
        onDone()
        message.value = Message("r${n}로 되돌렸어요", change?.undo)
    }

    fun setCategories(docId: Long, categories: List<String>, onDone: () -> Unit) = attempt {
        val doc = wiki.value!!.byId.getValue(docId)
        fun names(list: List<String>) = list.joinToString(", ").ifEmpty { "없음" }
        val change = store.change(records = {
            Records(rule = "‘${doc.title}’ 문서의 분류를 ‘${names(doc.content.categories)}’에서 ‘${names(categories)}’(으)로 고쳤다.")
        }) { now -> setCategories(docId, categories, now) }
        onDone()
        if (change != null) message.value = Message("분류를 고쳤어요", change.undo)
    }

    /** 그 밖의 한 번에 끝나는 일 */
    fun change(text: String?, onDone: () -> Unit = {}, edit: Wiki.(now: Long) -> Change?) = attempt {
        val change = store.change { now -> edit(now) }
        onDone()
        if (change != null && text != null) message.value = Message(text, change.undo)
    }

    fun undo(message: Message) = attempt {
        val undo = message.undo ?: return@attempt
        if (message.undone != null) {
            store.redoTidy(undo, message.undone)
            this.message.value = Message("다시 적용했어요")
        } else {
            val change = store.undo(undo)
            this.message.value = Message("취소했어요", change?.undo, "다시 적용")
        }
    }

    /** 위키를 통째로 되살린 뒤, 들고 있던 초안과 알림을 버리고 새로 읽는다. */
    suspend fun reload() {
        val stored = store.drafts()
        savedState.value = stored
        draftState.value = stored
        message.value = null
        withContext(Dispatchers.Default) { wiki.value?.prepareSearch() }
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

private val ZIP_TYPES = setOf("application/zip", "application/x-zip-compressed")

private fun nameOf(uri: Uri, resolver: ContentResolver): String = try {
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
} catch (_: RuntimeException) {
    null
} ?: uri.lastPathSegment.orEmpty().substringAfterLast('/')

/** 글이 아니거나 읽을 수 없으면 null */
private fun readText(uri: Uri, resolver: ContentResolver): String? = try {
    // 한글은 한 글자가 3바이트다. 그보다 크면 어차피 너무 길다.
    resolver.openInputStream(uri)?.use { it.readUpTo(MAX_TEXT * 4) }?.let(::decodeText)
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
}
