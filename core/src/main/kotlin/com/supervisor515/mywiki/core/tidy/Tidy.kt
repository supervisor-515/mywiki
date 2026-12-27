package com.supervisor515.mywiki.core.tidy

import com.supervisor515.mywiki.core.github.Want
import com.supervisor515.mywiki.core.wiki.Change
import com.supervisor515.mywiki.core.wiki.Document
import com.supervisor515.mywiki.core.wiki.Revision
import com.supervisor515.mywiki.core.wiki.Undo
import com.supervisor515.mywiki.core.wiki.Wiki
import com.supervisor515.mywiki.core.wiki.undo
import kotlinx.serialization.Serializable

/** 농담의 양 */
enum class Tone { MILD, NORMAL, SPICY }

/** 글마다 고르는 정리 방식 */
enum class TidyMode {
    /** 고른 드립 수위에 맞춰 다듬는다. */
    AUTO,
    SERIOUS,

    /** 문장은 그대로 두고 맞춤법만 고친다. */
    SPELL,

    /** 알맞은 문서에 넣기만 한다. */
    RAW,

    /** 메모가 아니라 문서를 이렇게 고쳐 달라는 말이다. 말한 것만 고친다. 정리 방식으로는 고를 수 없다. */
    REQUEST,

    /** 사용자가 문서를 직접 고친 뒤다. 메모에는 새로 쓴 문장이 있고 이미 문서에 들어 있다. 고친 곳만 정리한다. */
    EDIT,
}

/**
 * 메모 하나를 정리하는 일
 * @property target 넣을 문서가 정해져 있으면 그 제목
 * @property wrong 사용자가 틀렸다고 한 문장. 있으면 메모는 이미 문서에 들어 있고, 다른 문서의 같은 내용만 고친다.
 * @property research 메모에 적힌 것을 웹에서 찾아 [target] 문서를 채운다. 사용자가 시켰을 때만 쓴다.
 * @property section [TidyMode.REQUEST]에서 고칠 단락의 "번호 제목". [WHOLE]이면 문서 전체, null이면 말한 곳을 찾는다.
 * @property removed [TidyMode.EDIT]에서 사용자가 지운 글
 * @property docId 메모가 없는 일이면 그 문서. 위키의 형식으로 다시 짜거나([organize]), 지운 글 때문에 틀려진 곳을 맞춘다([erased]).
 */
@Serializable
data class TidyTask(
    val memoId: Long, val mode: TidyMode, val target: String? = null, val wrong: String? = null, val research: Boolean = false,
    val docId: Long? = null, val section: String? = null, val removed: String? = null,
) {
    val request get() = mode == TidyMode.REQUEST
    val edit get() = mode == TidyMode.EDIT
    val organize get() = docId != null && !edit

    companion object {
        const val WHOLE = "*"
        private const val ERASED = 1L shl 40

        fun organize(docId: Long) = TidyTask(-docId, TidyMode.AUTO, docId = docId)
        fun erased(doc: Document, text: String) = TidyTask(-doc.id - ERASED, TidyMode.EDIT, doc.title, docId = doc.id, removed = text)

        /** 메모가 없는 일의 번호에서 문서를 알아낸다. */
        fun docOf(memoId: Long): Long? = if (memoId >= 0) null else if (memoId < -ERASED) -memoId - ERASED else -memoId
    }
}

/**
 * @property near 메모가 들어갈 문서 말고 이웃 문서도 고친다.
 * @property rules 사용자가 배치를 고쳐 준 기록
 */
data class TidyOptions(val tone: Tone = Tone.MILD, val near: Boolean = true, val rules: List<String> = emptyList())

/** [LOOK]은 커밋 기록만으로 모자라 코드를 더 보는 단계다. */
enum class TidyStep { FIND, LOOK, WRITE, REVIEW }

/** 여기까지 한 일. 중간에 끊기면 이어서 한다. */
@Serializable
data class TidyProgress(
    val step: TidyStep = TidyStep.FIND,
    /** AI에게 보여 줄 문서. 앞의 것일수록 메모와 가깝다. */
    val documents: List<String> = emptyList(),
    /** 찾기 단계에서 정한, 메모가 들어갈 제목 */
    val home: String? = null,
    val research: Research? = null,
    val written: Written? = null,
    /** [written]을 쓸 때 보여 준 문서의 판 */
    val base: Map<Long, Int> = emptyMap(),
    val rewritten: Boolean = false,
    /** AI에게 보여 준 단락과, 더 달라고 한 횟수 */
    val focus: Map<Long, Map<Int, Int>>? = null,
    val reads: Int = 0,
    /** 보여 준 단락의 글이 그대로인지 알아보는 값 */
    val marks: Map<Long, Int> = emptyMap(),
    /** [written]이 검수까지 넘었다. */
    val reviewed: Boolean = false,
    /** 코드를 볼지 물은 횟수, 다음에 보여 줄 것, 지금까지 알아낸 것 */
    val looks: Int = 0,
    val wants: List<Want> = emptyList(),
    val notes: List<String> = emptyList(),
    val calls: Int = 0,
    val tokens: Int = 0,
)

/** 정리하고 나서 화면에 보여 주고 되돌리는 데 필요한 것 */
@Serializable
data class TidyReport(
    val items: List<Item> = emptyList(),
    val redirects: List<String> = emptyList(),
    /** AI 수정 금지라서 고치지 않은 문서 */
    val skipped: List<String> = emptyList(),
    /** 검수를 넘지 못해 쓴 그대로 넣었다. */
    val asWritten: Boolean = false,
    val problems: List<String> = emptyList(),
    /** 문서를 다시 짜면서 원래 글로 남겨 둔 단락과 까닭 */
    val kept: List<Kept> = emptyList(),
    /** 커밋 기록을 정리하면서 코드까지 볼지 따져 보았다. */
    val looked: Boolean = false,
    /** AI에게 보여 준 단락의 수. 문서를 통째로 보여 줬으면 0 */
    val read: Int = 0,
    val undo: Undo = Undo(emptyMap()),
    val model: String = "",
    val prompt: Int = 0,
    val calls: Int = 0,
    val tokens: Int = 0,
) {
    @Serializable
    data class Item(val docId: Long, val n: Int, val fresh: Boolean, val undone: Boolean = false)

    @Serializable
    data class Kept(val section: String, val why: String)

    val live get() = items.filterNot { it.undone }
    val undone get() = items.isNotEmpty() && live.isEmpty()

    /** 정리한 뒤에 다시 바뀐 문서 */
    fun changedSince(wiki: Wiki): List<Item> = live.filter { wiki.byId[it.docId]?.rev != it.n }
}

class Tidied(val change: Change, val report: TidyReport)

/** 다른 때의 위키에서 만든 [change]를 지금 위키에 그대로 넣어도 되는지 */
fun Wiki.accepts(change: Change): Boolean =
    change.revisions.all { (byId[it.docId]?.rev ?: 0) == it.n - 1 } &&
        change.documents.all { doc -> doc.gone || find(doc.title).let { it == null || it.id == doc.id } } &&
        change.redirects.all { (title, id) -> id == null || find(title).let { it == null || it.id == id } } &&
        change.memos.all { it.id in memoById } &&
        change.documents.flatMap { it.content.categories }.all { name -> name in categories || change.categories.any { it.name == name } }

/**
 * 정리한 것을 되돌린다. 남는 문서가 없을 때만 메모와 넘겨주기도 되돌린다.
 * @param docIds 되돌릴 문서. 그 뒤에 고친 내용이 있으면 함께 사라진다.
 * @param before 각 문서의, 정리하기 바로 앞 판
 */
fun Wiki.undoTidy(report: TidyReport, docIds: Set<Long>, before: Map<Long, Revision>, now: Long): Tidied {
    val chosen = report.live.filter { it.docId in docIds }
    val all = chosen.size == report.live.size
    val undo = Undo(
        revisions = chosen.associate { it.docId to byId.getValue(it.docId).rev },
        redirects = if (all) report.undo.redirects else emptyMap(),
        waiting = if (all) report.undo.waiting else emptyMap(),
    )
    val items = report.items.map { if (it in chosen) it.copy(undone = true) else it }
    return Tidied(undo(undo, before, now), report.copy(items = items))
}
