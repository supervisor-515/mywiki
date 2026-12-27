package com.supervisor515.mywiki.core.tidy

import com.supervisor515.mywiki.core.wiki.Category
import com.supervisor515.mywiki.core.wiki.Change
import com.supervisor515.mywiki.core.wiki.Content
import com.supervisor515.mywiki.core.wiki.Document
import com.supervisor515.mywiki.core.wiki.EditRefused
import com.supervisor515.mywiki.core.wiki.Imported
import com.supervisor515.mywiki.core.wiki.LineKind
import com.supervisor515.mywiki.core.wiki.appended
import com.supervisor515.mywiki.core.wiki.connect
import com.supervisor515.mywiki.core.wiki.kinds
import com.supervisor515.mywiki.core.wiki.merged
import com.supervisor515.mywiki.core.wiki.noteIn
import com.supervisor515.mywiki.core.wiki.parseSections
import com.supervisor515.mywiki.core.wiki.plus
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
import java.time.LocalDate

internal const val MAX_DOCUMENTS = 6
private const val MAX_NEW_CATEGORIES = 2
private const val MAX_DEPTH = 4
private const val MAX_ALIASES = 4

/** 이보다 긴 문서는 한꺼번에 다시 쓰지 못한다. 답이 길어지면 내용을 잃기 쉽다. */
internal const val MAX_REWRITE = 6_000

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
 * @param free 이 메모를 근거로 쓴 문장이 없어도 된다.
 * @param focus 문서마다 AI에게 보여 준 단락. 보여 주지 않은 단락은 고치지 못한다. null이면 모두 보여 준 것이다.
 * @param organize 있는 문서를 다시 짜는 일이다. 고칠 것이 없으면 그대로 두어도 된다.
 * @param raw 이 제목의 문서에는 메모를 쓴 그대로도 덧붙인다. 다 옮기지 못한 메모일 때 쓴다.
 * @param whole 통째로 올린 문서. 글은 AI의 답이 아니라 여기서 온다.
 */
internal fun Wiki.assemble(
    memo: Memo,
    written: Written,
    shown: Set<Long>,
    jokes: Boolean,
    target: String?,
    near: Boolean,
    free: Boolean,
    now: Long,
    today: LocalDate,
    whole: Imported? = null,
    research: Research? = null,
    organize: Boolean = false,
    focus: Focus? = null,
    raw: String? = null,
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
        if (whole == null && old == null && doc.sections.none { it.text.isNotBlank() }) {
            problems += "‘$title’ 문서에 내용이 없다."
            continue
        }
        var sections = if (whole != null) parseSections(wiki.merged(old, whole, memo.photos).body) else merge(old, doc, jokes, organize, focus?.let { it[old?.id].orEmpty() }, problems)
        if (research != null) sections = sections.withSources(research, today)
        val photos = memo.photos.filter { photo -> edited.none { photo in it.after.content.body } && sections.none { s -> s.lines.any { photo in it } } }
        if (photos.isNotEmpty()) sections = sections.withPhotos(photos, memo.id)
        val content = Content(
            // 이미 고른 분류는 AI가 바꾸지 않는다.
            categories = old?.content?.categories?.ifEmpty { null } ?: tree.accept(doc.categories),
            info = if (whole != null) wiki.merged(old, whole, emptyList()).info else doc.info.map { InfoRow(oneLine(it.name), oneLine(it.value)) }.filter { it.name.isNotEmpty() && it.value.isNotEmpty() }
                .ifEmpty { old?.content?.info.orEmpty() },
            body = sections.toBody().let { if (old == null || whole != null) it else carried(old.content.body, it, memo) }
                .let { if (raw != null && (old?.title ?: title) == raw) appended(it, memo) else it },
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
        val plan = planned.first { wiki.find(cleanTitle(it.title))?.id == edit.after.id }
        val linked = wiki.connect(edit.after, plan.parent, plan.aliases.take(MAX_ALIASES))
        add(linked)
        linked.documents.singleOrNull()?.let { edited[i] = Edited(edit.before, it) }
    }
    val used = edited.flatMapTo(HashSet()) { it.after.content.categories }
    val newCategories = tree.added.filter { added -> used.any { tree.isUnder(it, added.name) } }
    add(Change(categories = newCategories))
    if (memo.waiting) add(
        Change(memos = listOf(memo.copy(waiting = false)), undo = Undo(emptyMap(), waiting = mapOf(memo.id to memo.waiting))),
    )

    val main = edited.firstOrNull { memo.id in it.after.memoIds }
    if (main == null && !free && skipped.isEmpty()) problems += "이 메모를 근거로 쓴 글이 없다. 메모에서 온 문단과 표에 [^${memo.id}]를 붙인다."
    if (target != null && !organize && edited.none { it.after.title == target } && target !in skipped) problems += "‘$target’ 문서를 고치지 않았다. 메모는 이 문서에 넣어야 한다."
    return Assembly(total, edited, skipped, problems)
}

/** 옛 단락에 새 단락을 끼워 넣는다. 사진과 출처 목록은 AI가 빠뜨려도 남긴다. */
private fun merge(old: Document?, doc: WrittenDocument, jokes: Boolean, organize: Boolean, opened: Map<Int, Int>?, problems: MutableList<String>): List<Section> {
    val before = old?.sections.orEmpty()
    val known = before.flatMap { it.lines }.flatMap(::sentences).mapTo(HashSet()) { it.trim() }
    val keep = before.flatMap { it.lines.zip(it.lines.kinds()) }.filter { it.second == LineKind.PHOTO || it.second == LineKind.NOTE }.map { it.first.trim() }
    val names = old?.notes.orEmpty().keys
    val whole = doc.rewrite && old != null
    if (whole && !organize) {
        problems += "‘${doc.title}’ 문서를 통째로 다시 쓰지 않는다. rewrite를 false로 하고 바뀐 곳만 쓴다."
        return before
    }
    val replaced = HashMap<Int, Section>()
    val inserted = HashMap<Int, MutableList<Section>>()
    for (part in doc.sections) {
        val at = part.at?.takeUnless { whole }?.let(before::at)
        if (at == -1) {
            problems += "‘${doc.title}’ 문서에는 ${part.at} 단락이 없다."
            continue
        }
        if (at != null && opened != null && at !in opened) {
            problems += "‘${doc.title}’ 문서의 ${part.at} 단락은 보여 주지 않았다. 고치지 마라."
            continue
        }
        if (at != null && opened != null && part.old == null && before[at].text.length > opened.getValue(at)) {
            problems += "‘${doc.title}’ 문서의 ${part.at} 단락은 일부만 보여 주었다. old에 바꿀 줄을 적고 그 줄만 고친다."
            continue
        }
        val level = part.level.coerceIn(2, 4)
        val raw = part.text.replace("\r\n", "\n").trim('\n').split('\n').map(String::trimEnd)
        val lines = raw.zip(raw.kinds()).mapNotNull { (line, kind) ->
            when (kind) {
                LineKind.PHOTO -> line.takeIf { it.trim() in keep }
                // 짧은 설명 각주는 새로 달 수 있다. 있던 각주는 바꾸지 못하고, 웹 출처는 앱이 적는다.
                LineKind.NOTE -> line.takeIf { it.trim() in keep } ?: noteIn(line)!!.first.let { name ->
                    if (name in names) problems += "‘${doc.title}’ 문서에 [^$name] 각주가 이미 있다. 새 각주에는 다른 이름을 쓴다."
                    line.takeUnless { name in names || name.startsWith("웹") }
                }
                // 새로 쓰는 단락 안의 제목은 하위 단락이 된다.
                LineKind.HEADING -> if (at != null || level == 4) line.removeHeading() else "#".repeat(line.takeWhile { it == '#' }.length.coerceIn(level + 1, 4)) + " " + line.removeHeading()
                LineKind.PROSE, LineKind.QUOTE ->
                    if (jokes) line else sentences(line).filterNot { isJoke(it) && it.trim() !in known }.joinToString("").trimEnd()
                else -> line
            }
        }.let { if (it.count { line -> line.trimStart().startsWith("```") } % 2 == 1 && part.old == null) it + "```" else it }
        val heading = oneLine(part.heading).removeHeading().replace(NUMBERING, "").trim()
        if (at != null && part.old != null) {
            val now = replaced[at] ?: before[at]
            val patched = now.patched(part.old, lines)
            if (patched == null) problems += "‘${doc.title}’ 문서의 ${part.at} 단락에서 “${part.old.trim().take(60)}”을(를) 한 곳으로 찾을 수 없다. old에는 문서의 글을 글자 그대로, 한 곳만 가리키게 적는다."
            else replaced[at] = now.copy(lines = patched + now.lines.filter { it.trim() in keep && it !in patched })
            continue
        }
        if (at != null) {
            val kept = before[at].lines.filter { it.trim() in keep && it !in lines }
            replaced[at] = before[at].copy(title = if (before[at].level == 0) "" else heading.ifEmpty { before[at].title }, lines = lines + kept)
            continue
        }
        if (heading.isEmpty()) {
            problems += "‘${doc.title}’ 문서의 새 단락에 제목이 없다."
            continue
        }
        val after = part.after?.takeUnless { whole }?.let { number -> before.indexOfFirst { it.level > 0 && sameNumber(it.number, number) } }
        val place = when {
            after != null && after >= 0 -> endOf(before, after, level)
            // 개요는 맨 앞, 제목 없는 첫머리 바로 뒤에 둔다.
            heading == "개요" -> before.indexOfFirst { it.level > 0 }.let { if (it < 0) before.size else it } - 1
            else -> tail(before)
        }
        inserted.getOrPut(if (whole) 0 else place, ::ArrayList) += Section(level, heading, "", lines)
    }
    if (whole) {
        val fresh = inserted[0].orEmpty()
        val lost = keep.filterNot { line -> fresh.any { line in it.lines.map(String::trim) } }
        return if (fresh.isEmpty()) before else fresh.dropLast(1) + fresh.last().let { it.copy(lines = it.lines + lost) }
    }
    return buildList {
        addAll(inserted[-1].orEmpty())
        before.forEachIndexed { i, section ->
            add(replaced[i] ?: section)
            addAll(inserted[i].orEmpty())
        }
    }
}

/** [old]를 [new]로 바꾼 줄들. [old]가 없거나 여러 곳이면 null. [new]가 비었으면 지운다. */
private fun Section.patched(old: String, new: List<String>): List<String>? {
    val wanted = old.replace("\r\n", "\n").split('\n').map(String::trimEnd).dropWhile(String::isEmpty).dropLastWhile(String::isEmpty)
    if (wanted.isEmpty()) return null
    val text = lines.map(String::trimEnd)
    val fresh = if (new.all(String::isBlank)) emptyList() else new
    val whole = (0..text.size - wanted.size).filter { text.subList(it, it + wanted.size) == wanted }
    if (whole.size == 1) return lines.take(whole[0]) + fresh + lines.drop(whole[0] + wanted.size)
    // 줄 가운데의 한 문장만 적었을 수도 있다.
    val part = wanted.joinToString("\n").trim()
    val body = text.joinToString("\n")
    val from = body.indexOf(part)
    if (whole.isNotEmpty() || from < 0 || body.indexOf(part, from + 1) >= 0) return null
    return body.replaceRange(from, from + part.length, fresh.joinToString("\n").trim()).split('\n')
}

/** 글에서 가리킨 웹 출처를 맨 끝에 적는다. 주소는 AI가 아니라 검색 결과에서 온다. */
private fun List<Section>.withSources(research: Research, day: LocalDate): List<Section> {
    val body = toBody()
    val lines = research.sources.filter { "[^${it.name}]" in body && "[^${it.name}]:" !in body }
        .map { "[^${it.name}]: [${oneLine(it.title.replace(Regex("[\\[\\]|]"), " ")).ifEmpty { "웹 문서" }}](${it.url}), 확인일 $day" }
    return if (lines.isEmpty() || isEmpty()) this else dropLast(1) + last().let { it.copy(lines = it.lines + "" + lines) }
}

private val NUMBERING = Regex("""^\d{1,2}\.(\d{1,2}\.?){0,2}\s+""")

internal fun sameNumber(a: String, b: String) = a.trim('.', ' ') == b.trim('.', ' ')

/** 앞 단락에 딸린 하위 단락까지 지난 자리에 넣는다. */
private fun endOf(sections: List<Section>, at: Int, level: Int): Int {
    var end = at
    while (end + 1 < sections.size && sections[end + 1].level > level) end++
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
