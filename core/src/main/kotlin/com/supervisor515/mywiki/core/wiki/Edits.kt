package com.supervisor515.mywiki.core.wiki

import kotlinx.serialization.Serializable

/** 위키에 한꺼번에 일어나는 일. 저장소는 이것을 통째로 저장하거나 하나도 저장하지 않는다. */
data class Change(
    val documents: List<Document> = emptyList(),
    val revisions: List<Revision> = emptyList(),
    val memos: List<Memo> = emptyList(),
    /** 값이 null이면 그 넘겨주기를 없앤다. */
    val redirects: Map<String, Long?> = emptyMap(),
    val categories: List<Category> = emptyList(),
    val undo: Undo? = null,
)

/** 방금 한 일을 취소하는 데 필요한 것. 취소를 다시 취소할 수도 있다. */
@Serializable
data class Undo(
    /** 문서와, 그 일로 만들어진 판 번호 */
    val revisions: Map<Long, Int>,
    val titles: Map<Long, String> = emptyMap(),
    val redirects: Map<String, Long?> = emptyMap(),
    /** 메모와, 되돌릴 대기 상태 */
    val waiting: Map<Long, Boolean> = emptyMap(),
    /** 문서와, 되돌릴 상위 문서 */
    val parents: Map<Long, Long?> = emptyMap(),
)

class EditRefused(val reason: Reason) : Exception(reason.name) {
    enum class Reason { TITLE_EMPTY, TITLE_TAKEN, TOO_LONG, CHANGED_MEANWHILE }
}

/** 안드로이드 데이터베이스가 한 줄로 읽을 수 있는 크기(2MB)를 넉넉히 밑도는 길이 */
const val MAX_TEXT = 200_000

/** 쓰는 중에는 조금 더 받아 두고, 저장할 때 너무 길다고 알려 준다. */
const val MAX_DRAFT = 300_000
const val MAX_TITLE = 100
const val APPENDED = "새로 보탠 내용"

/** 링크 문법과 부딪히는 글자를 뺀 제목 */
fun cleanTitle(raw: String): String =
    raw.replace(Regex("""[\[\]|#^]|~~+"""), "").replace(Regex("""\s+"""), " ").trim().take(MAX_TITLE).trim()

fun Wiki.newMemo(text: String, photos: List<String>, now: Long): Memo {
    if (text.length > MAX_TEXT) throw EditRefused(EditRefused.Reason.TOO_LONG)
    return Memo((memoById.keys.maxOrNull() ?: 0) + 1, now, text, photos, waiting = true)
}

fun Wiki.saveMemo(text: String, photos: List<String>, now: Long) = Change(memos = listOf(newMemo(text, photos, now)))

/** 메모를 쓴 그대로 [title] 문서에 넣는다. 없는 문서면 새로 만든다. */
fun Wiki.place(memo: Memo, title: String, now: Long, by: Editor = Editor.ME): Change = place(memo, title, now, by, emptyList())

/** @param categories 통째로 올린 문서에 분류가 없을 때 붙일 분류 */
internal fun Wiki.place(memo: Memo, title: String, now: Long, by: Editor, categories: List<String>): Change {
    val name = cleanTitle(title)
    if (name.isEmpty()) throw EditRefused(EditRefused.Reason.TITLE_EMPTY)
    val doc = find(name)
    val whole = if (isDocument(memo.text)) readDocument(memo.text, memo.id) else null
    val lines = memo.linesAsWritten()
    val change = if (whole != null) {
        val content = merged(doc, whole, memo.photos).let { if (it.categories.isEmpty()) it.copy(categories = categories) else it }
        val made = if (doc == null) create(name, by, "문서를 새로 만듦", content, now) else revise(doc, by, "올린 글을 옮김", content, now)
        made + (this + made).connect(made.documents.single(), whole.parent, listOfNotNull(whole.alias))
    } else if (doc == null) {
        create(name, by, "문서를 새로 만듦", Content(body = "## 개요\n" + lines.joinToString("\n")), now)
    } else {
        revise(doc, by, "새 메모 추가", doc.content.copy(body = appended(doc.content.body, memo)), now)
    }
    return change.copy(
        memos = listOf(memo.copy(waiting = false)),
        undo = change.undo?.copy(waiting = mapOf(memo.id to true)),
    )
}

private fun Memo.linesAsWritten() = text.split('\n').filter { it.isNotBlank() }.map { asWritten(it) + "[^$id]" } + photos.map { "![사진](photo:$it)" }

/** ‘새로 보탠 내용’ 단락에 메모를 쓴 그대로 붙인 글 */
internal fun appended(body: String, memo: Memo): String = memo.linesAsWritten().fold(body) { all, line ->
    if (photoIn(line) != null && line in all) all else addTo(all, APPENDED, if (photoIn(line) != null) line else "- " + line.removePrefix("- "))
}

/**
 * 올린 글을 문서에 넣는다. 같은 글을 고쳐서 다시 올린 것이면 새 글로 바꾸고, 그 사이 메모로 보탠 줄만 남긴다.
 * 올린 적이 없는 문서면 뒤에 붙인다.
 */
internal fun Wiki.merged(doc: Document?, whole: Imported, photos: List<String>): Content {
    val pictures = photos.map { "![사진](photo:$it)" }
    val uploaded = { id: Long -> memoById[id]?.let { isDocument(it.text) } == true }
    val again = doc != null && doc.memoIds.any(uploaded)
    val body = if (doc == null) whole.body else if (again) renewed(doc, whole.body) { id -> !uploaded(id) } else doc.content.body + "\n" + whole.body
    val old = doc?.content?.info.orEmpty()
    return Content(
        categories = doc?.content?.categories.orEmpty(),
        // 이름이 같은 줄은 새 값으로 바꾼다.
        info = old.map { row -> whole.info.find { it.name == row.name } ?: row } + whole.info.filter { row -> old.none { it.name == row.name } },
        body = (listOf(body) + pictures).joinToString("\n"),
    )
}

/** 다시 올린 [text]에, 옛 문서에서 [mine]인 메모로 보탠 줄을 제목이 같은 단락마다 옮겨 담는다. */
private fun renewed(doc: Document, text: String, mine: (Long) -> Boolean): String {
    fun refs(line: String) = REF.findAll(line).map { it.groupValues[1].toLong() }
    val fresh = parseSections(text).toMutableList()
    val have = fresh.flatMap { it.lines }.mapTo(HashSet()) { it.withoutRefs().trim() }
    for (section in doc.sections) {
        val kinds = section.lines.kinds()
        // 메모와 함께 넣은 사진은 바로 앞줄에 딸린 것이다.
        val kept = section.lines.indices.filter { i ->
            section.lines[i].withoutRefs().trim() !in have && (refs(section.lines[i]).any(mine) || kinds[i] == LineKind.PHOTO)
        }
        if (kept.isEmpty()) continue
        val at = fresh.indexOfFirst { it.title == section.title && it.level > 0 == section.level > 0 }
        if (at < 0) {
            val table = kept.firstOrNull { kinds[it] == LineKind.ROW }?.let { row -> (row downTo 1).firstOrNull { kinds[it] == LineKind.DIVIDER } }
            val lines = (kept + listOfNotNull(table?.minus(1), table)).distinct().sorted().map(section.lines::get)
            fresh += section.copy(lines = lines)
            continue
        }
        for (i in kept) {
            val lines = fresh[at].lines
            val line = section.lines[i]
            val width = cells(line).size
            val row = if (kinds[i] == LineKind.ROW) lines.indices.lastOrNull { isRow(lines[it]) && cells(lines[it]).size == width } else null
            fresh[at] = fresh[at].copy(
                lines = when {
                    row != null -> lines.take(row + 1) + line + lines.drop(row + 1)
                    kinds[i] == LineKind.ROW -> lines.dropLastWhile(String::isBlank) + ("- " + cells(line).filter(String::isNotBlank).joinToString(", "))
                    else -> lines.dropLastWhile(String::isBlank) + line
                },
            )
        }
    }
    // 옮겨 담은 줄이 가리키는 각주의 설명도 함께 옮긴다.
    val body = fresh.toBody()
    val notes = doc.notes.filterKeys { "[^$it]" in body && "[^$it]:" !in body }.map { "[^${it.key}]: ${it.value}" }
    return (listOf(body) + notes).joinToString("\n")
}

/** 상위 문서와 다른 이름을 잇는다. 이미 쓰는 이름이나 돌고 도는 상위 문서는 받아들이지 않는다. */
internal fun Wiki.connect(doc: Document, parent: String?, aliases: List<String>): Change {
    val above = parent?.let { find(cleanTitle(it)) }?.takeIf { doc.parentId == null && !isAbove(doc.id, it) }
    val names = aliases.map(::cleanTitle).filter { it.isNotEmpty() && it != doc.title }.distinct()
        .filter { name -> name !in redirects && byId.values.none { it.title == name } }
    return Change(
        documents = listOfNotNull(above?.let { doc.copy(parentId = it.id) }),
        redirects = names.associateWith { doc.id },
        undo = Undo(emptyMap(), redirects = names.associateWith { null }),
    )
}

/** [id] 문서가 [doc]이거나 그 위에 있는지 */
internal fun Wiki.isAbove(id: Long, doc: Document): Boolean {
    val seen = HashSet<Long>()
    var current: Document? = doc
    while (current != null && seen.add(current.id)) {
        if (current.id == id) return true
        current = current.parentId?.let(byId::get)
    }
    return false
}

internal operator fun Change.plus(next: Change) = Change(
    documents = (documents.associateBy { it.id } + next.documents.associateBy { it.id }).values.toList(),
    revisions = revisions + next.revisions,
    memos = memos + next.memos,
    redirects = redirects + next.redirects,
    categories = categories + next.categories,
    undo = Undo(
        revisions = undo?.revisions.orEmpty() + next.undo?.revisions.orEmpty(),
        redirects = undo?.redirects.orEmpty() + next.undo?.redirects.orEmpty(),
        waiting = undo?.waiting.orEmpty() + next.undo?.waiting.orEmpty(),
        parents = undo?.parents.orEmpty() + next.undo?.parents.orEmpty(),
    ),
)

/** 메모 속 글자가 단락 제목, 각주, 사진으로 바뀌지 않게 한다. 링크와 취소선은 그대로 쓸 수 있다. */
internal fun asWritten(line: String) =
    line.trim().removeHeading().replace(Regex("""\[\^(?=\d+\])"""), "[").replace("](photo:", "] (photo:")

private fun addTo(body: String, title: String, line: String): String {
    val sections = parseSections(body).toMutableList()
    val at = sections.indexOfFirst { it.title == title }
    if (at >= 0) {
        sections[at] = sections[at].let { it.copy(lines = it.lines.dropLastWhile(String::isBlank) + line) }
    } else {
        val end = sections.indexOfFirst { it.title == "같이 보기" }.takeIf { it > 0 } ?: sections.size
        sections.add(end, Section(2, title, "", listOf(line)))
    }
    return sections.toBody()
}

internal fun Wiki.create(title: String, by: Editor, summary: String, content: Content, now: Long): Change {
    val old = findAny(title)
    val doc = old?.copy(gone = false)
        ?: Document((byId.keys.maxOrNull() ?: 0) + 1, title, Content(), rev = 0, updatedAt = now)
    val change = revise(doc, by, summary, content, now, sizeBefore = 0)
    // 살아 있는 문서가 넘겨주기보다 먼저이므로 같은 이름의 넘겨주기는 필요 없다.
    if (title !in redirects) return change
    return change.copy(
        redirects = mapOf(title to null),
        undo = change.undo?.copy(redirects = mapOf(title to redirects[title])),
    )
}

internal fun revise(
    doc: Document,
    by: Editor,
    summary: String,
    content: Content,
    now: Long,
    gone: Boolean = false,
    sizeBefore: Int = if (doc.gone) 0 else doc.content.size,
): Change {
    if (content.body.length > MAX_TEXT) throw EditRefused(EditRefused.Reason.TOO_LONG)
    val n = doc.rev + 1
    val delta = (if (gone) 0 else content.size) - sizeBefore
    return Change(
        documents = listOf(doc.copy(content = content, rev = n, updatedAt = now, gone = gone)),
        revisions = listOf(Revision(doc.id, n, now, by, summary, delta, content, gone)),
        undo = Undo(mapOf(doc.id to n)),
    )
}

// ── 직접 고치기 ──

/** 고칠 때 보여 줄 글. 메모 표시는 빼고 보여 준다. [section]이 null이면 문서 전체 */
fun Document.editable(section: Int?): String {
    val text = if (section == null) content.body else sections[section].lines.joinToString("\n").trim('\n')
    return text.withoutRefs()
}

internal fun String.withoutRefs() = REF.replace(this, "")

/** 사람이 적은 [^1]이 메모 번호와 섞이지 않게 이름을 바꾼다. 설명을 적지 않은 것은 뺀다. [taken]은 이미 쓰는 이름 */
private fun named(lines: List<String>, taken: Set<String>): List<String> {
    val kinds = lines.kinds()
    val used = (taken + lines.flatMap { line -> NOTE.findAll(line).map { it.groupValues[1] } }).toMutableSet()
    val names = lines.filterIndexed { i, _ -> kinds[i] != LineKind.CODE }.mapNotNull { DEFINED.find(it)?.groupValues?.get(1) }.distinct()
        .associateWith { number -> generateSequence(number.toLong()) { it + 1 }.map { "주$it" }.first(used::add) }
    return lines.mapIndexed { i, line ->
        if (kinds[i] == LineKind.CODE) line else REF.replace(line) { match -> names[match.groupValues[1]]?.let { "[^$it]" }.orEmpty() }
    }
}

private val DEFINED = Regex("""^\[\^(\d{1,9})\]:""")

/**
 * [from]..[to]에 각주 표시를 넣고, 그 단락 끝에 설명을 적을 줄을 만든다.
 * @param others 같은 문서의 다른 단락. 거기서 쓴 이름은 피한다.
 * @return 새 글과, 설명을 적기 시작할 자리
 */
fun String.withFootnote(from: Int, to: Int, others: String): Pair<String, Int> {
    val name = generateSequence(1) { it + 1 }.map { "주$it" }.first { "[^$it]" !in this && "[^$it]" !in others }
    val text = replaceRange(from, to, "[^$name]")
    // 문서 전체를 고치는 중이면 다음 단락의 제목 앞이 이 단락의 끝이다.
    val lines = text.split('\n')
    val kinds = lines.kinds()
    val here = text.take(from).count { it == '\n' }
    val next = (here + 1 until lines.size).firstOrNull { kinds[it] == LineKind.HEADING } ?: lines.size
    val head = lines.take(next).joinToString("\n").trimEnd('\n') + "\n[^$name]: "
    return head + lines.drop(next).joinToString("") { "\n" + it } to head.length
}

/** 화면에서 뺐던 메모 표시를 고친 글에 되돌려 놓는다. 고친 문장은 가장 비슷한 옛 문장의 것을 잇는다. */
private class Marks(old: List<String>, typed: List<String>) {
    private val lines = old.filter { REF.containsMatchIn(it) }.groupByTo(HashMap()) { it.withoutRefs().trimEnd() }
    private val refs = HashMap<String, String>()
    private val gone: List<Pair<Set<String>, String>>

    init {
        val kept = typed.flatMap(::sentences).mapTo(HashSet(), ::fact)
        val left = ArrayList<Pair<Set<String>, String>>()
        for (sentence in old.flatMap(::sentences)) {
            val own = REF.findAll(sentence).joinToString("") { it.value }.ifEmpty { continue }
            val fact = fact(sentence)
            refs.putIfAbsent(fact, own)
            if (fact !in kept) left += pairs(fact) to own
        }
        gone = left
    }

    /** 고치지 않은 줄이면 원래 줄 */
    fun line(typed: String): String? = lines[typed.trimEnd()]?.removeFirstOrNull()

    fun of(fact: String): String = refs[fact].orEmpty()

    fun near(fact: String): String {
        val own = pairs(fact)
        return gone.map { (old, refs) -> old.count(own::contains) * 2.0 / (old.size + own.size).coerceAtLeast(1) to refs }
            .maxByOrNull { it.first }?.takeIf { it.first >= 0.4 }?.second.orEmpty()
    }

    private fun pairs(text: String) = text.filterNot(Char::isWhitespace).windowed(2).toSet()
}

/** 문장 끝에, 표의 줄이면 마지막 칸 끝에 [refs]를 붙인다. */
internal fun marked(sentence: String, refs: String, row: Boolean): String {
    if (refs.isEmpty()) return sentence
    val end = sentence.trimEnd()
    return if (row) end.removeSuffix("|").trimEnd() + "$refs |" else end + refs + sentence.substring(end.length)
}

/**
 * 고친 글을 저장한다. 새로 쓴 문장은 메모로도 남겨 근거로 삼는다.
 * @param rev 고치기 시작할 때의 판. 그 사이 문서가 바뀌었으면 거절한다.
 * @return 바뀐 것이 없으면 null
 */
fun Wiki.edit(docId: Long, rev: Int, section: Int?, text: String, now: Long): Change? {
    val doc = byId.getValue(docId)
    if (doc.rev != rev) throw EditRefused(EditRefused.Reason.CHANGED_MEANWHILE)
    if (text == doc.editable(section)) return null

    val known = doc.sections.flatMap { it.lines }.flatMap(::sentences).mapTo(HashSet(), ::fact)
    val memoId = (memoById.keys.maxOrNull() ?: 0) + 1
    val written = ArrayList<String>()
    val before = if (section == null) doc.content.body.split('\n') else doc.sections[section].lines
    val elsewhere = doc.sections.filterIndexed { i, _ -> section != null && i != section }.flatMap { it.lines }
    val typed = named(text.replace("\r\n", "\n").split('\n'), elsewhere.flatMapTo(HashSet()) { line -> NOTE.findAll(line).map { it.groupValues[1] } })
    val marks = Marks(before, typed)
    val lines = typed.zip(typed.kinds()).map { (line, kind) ->
        marks.line(line)?.let { return@map it }
        if (kind != LineKind.PROSE && kind != LineKind.QUOTE && kind != LineKind.ROW) return@map line.trimEnd()
        val row = kind == LineKind.ROW
        sentences(line.trimEnd()).joinToString("") { sentence ->
            val fact = fact(sentence)
            if (fact.isEmpty()) return@joinToString sentence
            if (fact in known || isJoke(sentence) || onlyLinks(sentence)) return@joinToString marked(sentence, marks.of(fact), row)
            written += fact
            marked(sentence, marks.near(fact) + "[^$memoId]", row)
        }
    }
    val body = if (section == null) {
        parseSections(lines.joinToString("\n")).toBody()
    } else {
        doc.sections.mapIndexed { i, old -> if (i == section) old.copy(lines = lines) else old }.toBody()
    }
    if (body == doc.content.body) return null
    val name = section?.let { doc.sections[it].title }.orEmpty()
    val summary = if (name.isEmpty()) "본문 고침" else "‘$name’ 단락 고침"
    val memos = if (written.isEmpty()) emptyList() else listOf(Memo(memoId, now, written.joinToString("\n")))
    return revise(doc, Editor.ME, summary, doc.content.copy(body = body), now).copy(memos = memos)
}

internal fun fact(sentence: String) = plainLine(sentence).removePrefix("-").trim()

internal fun onlyLinks(sentence: String) =
    parseInline(sentence).let { spans -> spans.any { it.link != null } && spans.all { it.link != null || it.text.none(Char::isLetterOrDigit) } }

fun Wiki.setCategories(docId: Long, categories: List<String>, now: Long): Change? {
    val doc = byId.getValue(docId)
    if (categories == doc.content.categories) return null
    val names = categories.map(::cleanTitle).filter { it.isNotEmpty() }.distinct()
    return revise(doc, Editor.ME, "분류 고침", doc.content.copy(categories = names), now)
        .copy(categories = names.filterNot { it in this.categories }.map(::Category))
}

fun Wiki.setLocked(docId: Long, locked: Boolean) = Change(documents = listOf(byId.getValue(docId).copy(locked = locked)))

fun Wiki.rename(docId: Long, title: String, now: Long): Change? {
    val doc = byId.getValue(docId)
    val name = cleanTitle(title)
    if (name.isEmpty()) throw EditRefused(EditRefused.Reason.TITLE_EMPTY)
    if (name == doc.title) return null
    if (byId.values.any { it.title == name }) throw EditRefused(EditRefused.Reason.TITLE_TAKEN)
    val change = revise(doc, Editor.ME, "제목을 ‘${doc.title}’에서 바꿈", doc.content, now)
    val moved = mapOf(doc.title to docId, name to null)
    return change.copy(
        documents = change.documents.map { it.copy(title = name) },
        redirects = moved,
        undo = change.undo?.copy(titles = mapOf(docId to doc.title), redirects = moved.mapValues { redirects[it.key] }),
    )
}

/** 지워도 역사는 남아 있어서 언제든 되살릴 수 있다. */
fun Wiki.delete(docId: Long, now: Long): Change {
    val doc = byId.getValue(docId)
    return revise(doc, Editor.ME, "문서를 지움", doc.content, now, gone = true)
}

/** [to]가 null이면 문서가 생기기 전으로 되돌린다. */
fun Wiki.revert(docId: Long, to: Revision?, now: Long): Change {
    val doc = byId.getValue(docId)
    val summary = when {
        to == null -> "새로 만든 문서를 되돌림"
        else -> "r${to.n}로 되돌림"
    }
    return revise(doc, Editor.REVERT, summary, to?.content ?: doc.content, now, gone = to?.gone ?: true)
}

/**
 * 방금 한 일을 취소한다.
 * @param before 각 문서의 바로 앞 판. 새로 만든 문서면 없다.
 */
fun Wiki.undo(undo: Undo, before: Map<Long, Revision>, now: Long): Change {
    if (undo.revisions.any { (id, n) -> byId[id]?.rev != n }) throw EditRefused(EditRefused.Reason.CHANGED_MEANWHILE)
    if (undo.titles.any { (id, title) -> byId.values.any { it.title == title && it.id != id } }) {
        throw EditRefused(EditRefused.Reason.TITLE_TAKEN)
    }
    val parts = undo.revisions.keys.map { revert(it, before[it], now) }
    return Change(
        documents = (undo.parents.keys.associateWith(byId::getValue) + parts.flatMap { it.documents }.associateBy { it.id }).values.map {
            it.copy(title = undo.titles[it.id] ?: it.title, parentId = if (it.id in undo.parents) undo.parents[it.id] else it.parentId)
        },
        revisions = parts.flatMap { it.revisions },
        memos = undo.waiting.map { (id, waiting) -> memoById.getValue(id).copy(waiting = waiting) },
        redirects = undo.redirects,
        undo = Undo(
            revisions = undo.revisions.mapValues { it.value + 1 },
            titles = undo.titles.mapValues { byId.getValue(it.key).title },
            redirects = undo.redirects.mapValues { redirects[it.key] },
            waiting = undo.waiting.mapValues { memoById.getValue(it.key).waiting },
            parents = undo.parents.mapValues { byId.getValue(it.key).parentId },
        ),
    )
}
