package com.supervisor515.mywiki.core.tidy

import com.supervisor515.mywiki.core.wiki.Category
import com.supervisor515.mywiki.core.wiki.Change
import com.supervisor515.mywiki.core.wiki.Content
import com.supervisor515.mywiki.core.wiki.Document
import com.supervisor515.mywiki.core.wiki.EditRefused
import com.supervisor515.mywiki.core.wiki.Editor
import com.supervisor515.mywiki.core.wiki.InfoRow
import com.supervisor515.mywiki.core.wiki.Memo
import com.supervisor515.mywiki.core.wiki.REF
import com.supervisor515.mywiki.core.wiki.Section
import com.supervisor515.mywiki.core.wiki.Undo
import com.supervisor515.mywiki.core.wiki.Wiki
import com.supervisor515.mywiki.core.wiki.cleanTitle
import com.supervisor515.mywiki.core.wiki.create
import com.supervisor515.mywiki.core.wiki.isJoke
import com.supervisor515.mywiki.core.wiki.photoIn
import com.supervisor515.mywiki.core.wiki.removeHeading
import com.supervisor515.mywiki.core.wiki.revise
import com.supervisor515.mywiki.core.wiki.sentences
import com.supervisor515.mywiki.core.wiki.toBody

internal const val MAX_DOCUMENTS = 6
private const val MAX_NEW_CATEGORIES = 2
private const val MAX_DEPTH = 4
private const val MAX_ALIASES = 3

/** 문서 하나의 전과 후 */
internal class Edited(val before: Document?, val after: Document)

/** AI의 답을 위키에 넣을 수 있는 모양으로 바꾼 것. [problems]가 있으면 넣지 않는다. */
internal class Assembly(
    val change: Change,
    val edited: List<Edited>,
    val skipped: List<String>,
    val problems: List<String>,
)

/**
 * AI의 답으로 [Change]를 만든다. 문서를 지우거나 제목을 바꾸는 일은 여기서 할 수 없다.
 * @param shown AI에게 보여 준 문서. 보지 않은 문서를 고치면 내용을 잃을 수 있어 거절한다.
 * @param jokes 농담을 넣어도 되는지
 * @param target 꼭 고쳐야 하는 문서의 제목
 * @param near 거짓이면 문서를 하나만 고친다.
 */
internal fun Wiki.assemble(
    memo: Memo,
    written: Written,
    shown: Set<Long>,
    jokes: Boolean,
    target: String?,
    near: Boolean,
    correcting: Boolean,
    now: Long,
): Assembly {
    val problems = ArrayList<String>()
    val skipped = ArrayList<String>()
    val edited = ArrayList<Edited>()
    val tree = CategoryTree(categories, written.newCategories)
    var wiki = this
    var total = Change(undo = Undo(emptyMap()))
    fun add(change: Change) {
        wiki += change
        total = total + change
    }

    val planned = written.documents.distinctBy { cleanTitle(it.title) }
    if (planned.size > MAX_DOCUMENTS) problems += "문서를 ${planned.size}개나 고쳤다. $MAX_DOCUMENTS 개까지만 고친다."
    val chosen = when {
        near -> planned
        target != null -> planned.filter { cleanTitle(it.title) == target }
        else -> planned.take(1)
    }
    for (doc in chosen.take(MAX_DOCUMENTS)) {
        val title = cleanTitle(doc.title)
        if (title.isEmpty()) {
            problems += "제목이 빈 문서가 있다."
            continue
        }
        val old = wiki.find(title)
        if (old != null && old.locked) {
            skipped += old.title
            continue
        }
        if (old != null && old.id !in shown) {
            problems += "‘${old.title}’ 문서는 이미 있지만 보여 주지 않았다. 고치지 마라."
            continue
        }
        // 오래전에 지운 문서와 같은 제목으로 쓰면 그 문서의 역사에 이어 붙인다.
        if (old == null && doc.sections.none { it.text.isNotBlank() }) {
            problems += "‘$title’ 문서에 내용이 없다."
            continue
        }
        var sections = merge(old, doc, jokes, problems)
        val photos = memo.photos.filter { photo -> edited.none { photo in it.after.content.body } && sections.none { s -> s.lines.any { photo in it } } }
        if (photos.isNotEmpty()) sections = sections.withPhotos(photos, memo.id)
        val content = Content(
            categories = old?.content?.categories?.ifEmpty { null } ?: tree.accept(doc.categories),
            info = doc.info.map { InfoRow(oneLine(it.name), oneLine(it.value)) }.filter { it.name.isNotEmpty() && it.value.isNotEmpty() }
                .ifEmpty { old?.content?.info.orEmpty() },
            body = sections.toBody(),
        )
        val summary = oneLine(doc.summary).take(80).ifEmpty { if (old == null) "문서를 새로 만듦" else "새 메모 반영" }
        val change = try {
            when {
                old == null -> wiki.create(title, Editor.AI, summary, content, now)
                content == old.content -> null
                else -> revise(old, Editor.AI, summary, content, now)
            }
        } catch (_: EditRefused) {
            problems += "‘$title’ 문서가 너무 길어졌다."
            null
        } ?: continue
        add(change)
        edited += Edited(old, change.documents.single())
    }

    // 상위 문서와 넘겨주기는 문서가 모두 만들어진 뒤에 잇는다.
    for ((i, edit) in edited.withIndex()) {
        val doc = edit.after
        val plan = planned.first { wiki.find(cleanTitle(it.title))?.id == doc.id }
        val parent = plan.parent?.let { wiki.find(cleanTitle(it)) }
        if (parent != null && doc.parentId == null && !wiki.isAbove(doc.id, parent)) {
            val linked = doc.copy(parentId = parent.id)
            add(Change(documents = listOf(linked)))
            edited[i] = Edited(edit.before, linked)
        }
        val names = plan.aliases.map(::cleanTitle).filter { it.isNotEmpty() && it != doc.title }.distinct().take(MAX_ALIASES)
            .filter { name -> name !in wiki.redirects && wiki.byId.values.none { it.title == name } }
        if (names.isNotEmpty()) add(
            Change(redirects = names.associateWith { doc.id }, undo = Undo(emptyMap(), redirects = names.associateWith { null })),
        )
    }
    val used = edited.flatMapTo(HashSet()) { it.after.content.categories }
    val newCategories = tree.added.filter { added -> used.any { tree.isUnder(it, added.name) } }
    add(Change(categories = newCategories))
    if (memo.waiting) add(
        Change(memos = listOf(memo.copy(waiting = false)), undo = Undo(emptyMap(), waiting = mapOf(memo.id to true))),
    )

    val main = edited.firstOrNull { memo.id in it.after.memoIds }
    if (main == null && !correcting && skipped.isEmpty()) problems += "이 메모를 근거로 쓴 문장이 없다. 사실마다 [^${memo.id}]를 붙인다."
    if (target != null && edited.none { it.after.title == target } && target !in skipped) problems += "‘$target’ 문서를 고치지 않았다. 메모는 이 문서에 넣어야 한다."
    return Assembly(total, edited, skipped, problems)
}

private operator fun Change.plus(next: Change) = Change(
    documents = (documents.associateBy { it.id } + next.documents.associateBy { it.id }).values.toList(),
    revisions = revisions + next.revisions,
    memos = memos + next.memos,
    redirects = redirects + next.redirects,
    categories = categories + next.categories,
    undo = Undo(
        revisions = undo?.revisions.orEmpty() + next.undo?.revisions.orEmpty(),
        redirects = undo?.redirects.orEmpty() + next.undo?.redirects.orEmpty(),
        waiting = undo?.waiting.orEmpty() + next.undo?.waiting.orEmpty(),
    ),
)

/** [id] 문서가 [doc]이거나 그 위에 있는지 */
private fun Wiki.isAbove(id: Long, doc: Document): Boolean {
    val seen = HashSet<Long>()
    var current: Document? = doc
    while (current != null && seen.add(current.id)) {
        if (current.id == id) return true
        current = current.parentId?.let(byId::get)
    }
    return false
}

/** 옛 단락에 새 단락을 끼워 넣는다. 사진은 AI가 빠뜨려도 남긴다. */
private fun merge(old: Document?, doc: WrittenDocument, jokes: Boolean, problems: MutableList<String>): List<Section> {
    val before = old?.sections.orEmpty()
    val known = before.flatMap { it.lines }.flatMap(::sentences).mapTo(HashSet()) { it.trim() }
    val replaced = HashMap<Int, Section>()
    val inserted = HashMap<Int, MutableList<Section>>()
    for (part in doc.sections) {
        val lines = part.text.replace("\r\n", "\n").trim('\n').split('\n').map { line ->
            val text = line.trimEnd().removeHeading()
            if (jokes) text else sentences(text).filterNot { isJoke(it) && it.trim() !in known }.joinToString("").trimEnd()
        }.filterNot { photoIn(it) != null && it.trim() !in before.flatMap(Section::lines).map(String::trim) }
        val heading = oneLine(part.heading).removeHeading().replace(NUMBERING, "").trim()
        val level = if (part.level >= 3) 3 else 2
        val at = part.at?.let { number -> before.indexOfFirst { it.level > 0 && sameNumber(it.number, number) } }
        if (at == -1) {
            problems += "‘${doc.title}’ 문서에는 ${part.at} 단락이 없다."
            continue
        }
        if (at != null) {
            val photos = before[at].lines.filter { photoIn(it) != null && it !in lines }
            replaced[at] = before[at].copy(title = heading.ifEmpty { before[at].title }, lines = lines + photos)
            continue
        }
        if (heading.isEmpty()) {
            problems += "‘${doc.title}’ 문서의 새 단락에 제목이 없다."
            continue
        }
        val section = Section(level, heading, "", lines)
        val after = part.after?.let { number -> before.indexOfFirst { it.level > 0 && sameNumber(it.number, number) } }
        val place = if (after != null && after >= 0) endOf(before, after, level) else tail(before)
        inserted.getOrPut(place, ::ArrayList) += section
    }
    return buildList {
        addAll(inserted[-1].orEmpty())
        before.forEachIndexed { i, section ->
            add(replaced[i] ?: section)
            addAll(inserted[i].orEmpty())
        }
    }
}

private val NUMBERING = Regex("""^\d+\.(\d+\.?)?\s+""")

private fun sameNumber(a: String, b: String) = a.trim('.', ' ') == b.trim('.', ' ')

/** 큰 단락을 넣을 때는 앞 단락의 하위 단락까지 지난 자리에 넣는다. */
private fun endOf(sections: List<Section>, at: Int, level: Int): Int {
    var end = at
    if (level == 2) while (end + 1 < sections.size && sections[end + 1].level == 3) end++
    return end
}

/** 새 단락은 맨 뒤에 넣되 "같이 보기"보다는 앞에 둔다. */
private fun tail(sections: List<Section>): Int {
    val see = sections.indexOfFirst { it.title == "같이 보기" }
    return if (see >= 0) see - 1 else sections.size - 1
}

private fun oneLine(text: String) = text.replace(Regex("""\s+"""), " ").trim()

/** 사진은 메모를 근거로 쓴 첫 단락 끝에 둔다. 그런 단락이 없으면 넣지 않는다. */
private fun List<Section>.withPhotos(photos: List<String>, memoId: Long): List<Section> {
    val at = indexOfFirst { section -> section.lines.any { "[^$memoId]" in it } }
    return mapIndexed { i, section ->
        if (i == at) section.copy(lines = section.lines.dropLastWhile(String::isBlank) + photos.map { "![사진](photo:$it)" }) else section
    }
}

/** 비슷한 분류가 있으면 새로 만들지 않고, 너무 깊거나 돌고 도는 분류를 막는다. */
private class CategoryTree(private val existing: Map<String, Category>, wanted: List<NewCategory>) {
    private val all = LinkedHashMap(existing)
    val added = ArrayList<Category>()

    init {
        for (new in wanted) {
            val name = cleanTitle(new.name)
            if (added.size == MAX_NEW_CATEGORIES || name.isEmpty() || similar(name) != null) continue
            val parent = new.parent?.let { similar(cleanTitle(it)) }
            if (parent != null && depth(parent) >= MAX_DEPTH) continue
            val category = Category(name, parent, oneLine(new.description))
            all[name] = category
            added += category
        }
    }

    private fun key(name: String) = name.lowercase().filter(Char::isLetterOrDigit)

    private fun similar(name: String): String? = if (name in all) name else all.keys.find { key(it) == key(name) }

    private fun depth(name: String): Int = above(name).size

    /** 자신부터 맨 위 분류까지 */
    private fun above(name: String): Set<String> {
        val seen = LinkedHashSet<String>()
        var current: String? = name
        while (current != null && seen.add(current)) current = all[current]?.parent
        return seen
    }

    fun isUnder(name: String, top: String) = top in above(name)

    /** 있는 분류만 받아들인다. */
    fun accept(names: List<String>): List<String> = names.mapNotNull { similar(cleanTitle(it)) }.distinct().take(3)
}

/** 문서가 근거로 삼는 메모 번호를 글에서 찾는다. */
fun refsIn(text: String): List<Long> = REF.findAll(text).map { it.groupValues[1].toLong() }.distinct().toList()
