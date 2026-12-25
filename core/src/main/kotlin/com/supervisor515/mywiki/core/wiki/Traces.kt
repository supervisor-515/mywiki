package com.supervisor515.mywiki.core.wiki

/*
 * 문서를 지우고 난 자리 치우기. 지운 문서를 가리키던 링크, 안내 문장, 상위 문서를 정리한다.
 */

/**
 * 지울 문서를 말하는 문장. 뜻을 알아야 고칠 수 있어 사람이나 AI에게 묻는다.
 * @property section 문서의 몇 번째 단락인지
 * @property at 그 줄의 몇 번째 문장인지
 * @property text 목록 기호까지 든 원래 문장
 */
data class Trace(val docId: Long, val section: Int, val line: Int, val at: Int, val text: String) {
    /** 목록 기호와 각주를 뺀, 고칠 글 */
    val core: String get() = REF.replace(text.removePrefix(leadOf(text)), "").trim()
    val row: Boolean get() = isRow(text)
}

/** 문장을 어떻게 할지. 정하지 않은 문장은 링크만 풀고 둔다. */
sealed interface Fix {
    data object Remove : Fix
    data class Rewrite(val text: String) : Fix
}

/**
 * @property names 지울 문서를 부르는 이름들
 * @property doc 지울 문서. 만든 적 없는 제목이면 null
 * @property links 이 문서를 가리키는 문서 수
 * @property auto 묻지 않고 치울 곳의 수
 * @property children 이 문서를 상위 문서로 둔 문서
 */
class Traces(
    val names: Set<String>, val doc: Document?, val links: Int, val auto: Int, val asks: List<Trace>, val children: List<Document>,
) {
    val empty get() = links == 0 && asks.isEmpty() && children.isEmpty()
}

private val LEAD = Regex("""^\s*(?:>\s*)?(?:[-*+]\s+(?:\[[ xX]\]\s+)?|\d{1,3}[.)]\s+)?""")
private fun leadOf(sentence: String) = if (isRow(sentence)) "" else LEAD.find(sentence)!!.value

/** 링크 옆에 이런 말만 있으면 안내일 뿐이다. */
private val LABEL = Regex("""^(상위\s?문서(로)?|상위|목차|대문|홈|처음으로|뒤로|돌아가기|돌아가기로|관련\s?문서|관련|참고|참조|같이\s?보기|함께\s?보기|더\s?보기|자세히|문서)?$""")

/** "상위 문서: [[가]] · 허브: [[나]]"처럼 이름표가 붙을 수 있는 링크 하나 */
private val LABELED = Regex("""^([^\[\]:]{1,20}:\**\s*)?(${LINK.pattern})$""")
private val DOT = Regex("""\s*·\s*""")

private enum class Kind { NONE, LINE, LIST, ASK, UNLINK }

/** @param files 링크에는 쓰이지 않지만 글에서 문서를 부르던 파일 이름 */
private class Names(val all: Set<String>, val files: Set<String>) {
    /** 링크 없이 글자로만 적은 것. 흔한 낱말일 수 있어 문서를 가리키는 말이 붙었을 때만 친다. */
    private val spoken: Regex? = (all + files).filter { it.length >= 3 }.ifEmpty { null }?.joinToString("|") { Regex.escape(it) }?.let { any ->
        Regex("""(?<![\p{L}\p{N}])(?:$any)(?:\.md|(?:\.md)?[`'"’”)\]*]*\s*(?:문서|파일|에\s?(?:있|정리|적|기록|모아|둔|둠|남|임시)|에서\s?(?:관리|확인|볼|다룬)|(?:을|를)?\s*(?:참고|참조|확인)))""", RegexOption.IGNORE_CASE)
    }

    fun has(link: MatchResult) = link.groupValues[1].trim() in all
    fun linked(text: String) = LINK.findAll(text).any(::has)
    fun spoken(text: String) = spoken?.containsMatchIn(LINK.replace(text, " ")) == true

    /** 링크만 풀고 글자는 남긴다. */
    fun unlink(text: String) = LINK.replace(text) { if (has(it)) it.groupValues[2].ifEmpty { it.groupValues[1] } else it.value }

    fun without(text: String) = LINK.replace(text) { if (has(it)) "" else it.value }

    fun labeled(core: String) = core.trim().split(DOT).all(LABELED::matches)

    /** 여러 링크를 늘어놓은 줄에서 하나만 뺀다. */
    fun dropFromList(text: String): String {
        val lead = leadOf(text)
        val core = REF.replace(text.removePrefix(lead), "").trim()
        if (labeled(core)) {
            // 뺀 링크에 이름표가 있었으면, 이름표 없이 이어지던 다음 링크가 물려받는다.
            var label = ""
            val kept = core.split(DOT).mapNotNull { part ->
                val own = LABELED.find(part)!!.groupValues[1]
                if (own.isNotEmpty()) label = ""
                if (linked(part)) null.also { if (own.isNotEmpty()) label = own } else (label + part).also { label = "" }
            }
            return withRefs(lead + kept.joinToString(" · "), refs(text)) + text.takeLastWhile(Char::isWhitespace)
        }
        val gone = LINK.replace(text) { if (has(it)) "\u0000" else it.value }
        return gone.replace(Regex("""\s*[,·/|]\s*\u0000|\u0000\s*[,·/|]\s*|\u0000"""), "").replace(Regex(""" {2,}"""), " ")
    }

    fun kind(sentence: String, kind: LineKind, header: Boolean): Kind {
        val linked = linked(sentence)
        return when (kind) {
            LineKind.PROSE, LineKind.QUOTE -> {
                val core = REF.replace(sentence.removePrefix(leadOf(sentence)), "")
                when {
                    !linked -> if (spoken(sentence)) Kind.ASK else Kind.NONE
                    LABEL.matches(plain(without(core)).filter { it.isLetterOrDigit() || it == ' ' }.trim()) -> Kind.LINE
                    onlyLinks(core) || labeled(core) -> if (LINK.findAll(core).all(::has)) Kind.LINE else Kind.LIST
                    else -> Kind.ASK
                }
            }
            LineKind.ROW -> if (!linked) Kind.NONE else if (header) Kind.UNLINK else Kind.ASK
            LineKind.CODE, LineKind.FENCE -> Kind.NONE
            else -> if (linked) Kind.UNLINK else Kind.NONE
        }
    }
}

/** [title]로 부르던 문서. 지웠어도 찾는다. */
private fun Wiki.named(title: String): Document? = findAny(title) ?: redirects[title]?.let(byId::get)

private fun Wiki.namesOf(title: String): Names {
    val doc = named(title)
    if (doc == null) return Names(setOf(title), emptySet())
    val files = doc.memoIds.mapNotNull { id -> memoById[id]?.let { fileNameOf(it.text) } }
        // 폴더마다 있는 이름이라 어느 문서인지 알 수 없다.
        .filterNot { it.equals("README", ignoreCase = true) }.toSet()
    return Names(setOf(title, doc.title) + aliasesOf(doc), files)
}

private inline fun Document.eachSentence(names: Names, use: (section: Int, line: Int, at: Int, text: String, kind: Kind) -> Unit) {
    sections.forEachIndexed { s, section ->
        val kinds = section.lines.kinds()
        section.lines.forEachIndexed { l, line ->
            val header = kinds.getOrNull(l + 1) == LineKind.DIVIDER
            val parts = if (kinds[l] == LineKind.PROSE || kinds[l] == LineKind.QUOTE) sentences(line) else listOf(line)
            parts.forEachIndexed { i, text -> use(s, l, i, text, names.kind(text, kinds[l], header)) }
        }
    }
}

/** 문서를 지우면 어디를 고쳐야 하는지 찾는다. */
fun Wiki.traces(title: String): Traces {
    val names = namesOf(title)
    val doc = named(title)
    val asks = ArrayList<Trace>()
    var auto = 0
    var links = 0
    for (other in documents) if (other.id != doc?.id) {
        if (other.links.any { it.trim() in names.all }) links++
        auto += other.content.info.count { names.linked(it.value) } + other.sections.count { names.linked(it.title) }
        other.eachSentence(names) { s, l, i, text, kind ->
            if (kind == Kind.ASK) asks += Trace(other.id, s, l, i, text) else if (kind != Kind.NONE) auto++
        }
    }
    return Traces(names.all + names.files, doc, links, auto, asks, documents.filter { doc != null && it.parentId == doc.id && it.id != doc.id })
}

/**
 * 문서를 지우고, 그 문서를 가리키던 곳을 함께 치운다. 이미 지운 문서면 가리키던 곳만 치운다.
 * @param fixes 문장마다 고른 것
 * @return 고칠 것이 없으면 null
 */
fun Wiki.retire(title: String, fixes: Map<Trace, Fix>, now: Long): Change? {
    val names = namesOf(title)
    val doc = named(title)
    val above = doc?.let(::firstAbove)
    var total = Change()
    for (other in documents) if (other.id != doc?.id) {
        val content = other.cleared(names, fixes)
        val orphan = doc != null && other.parentId == doc.id
        val moved = if (orphan) other.copy(parentId = above) else other
        if (content != other.content) total += revise(moved, Editor.ME, "‘${doc?.title ?: title}’ 문서를 가리키던 곳 정리", content, now)
        else if (orphan) total += Change(documents = listOf(moved))
        if (orphan) total += Change(undo = Undo(emptyMap(), parents = mapOf(other.id to doc.id)))
    }
    if (doc != null && !doc.gone) total += delete(doc.id, now)
    return total.takeIf { it.documents.isNotEmpty() }
}

/** 지울 문서의 이름을 [to] 문서로 넘긴다. 가리키던 글은 그대로 두어도 [to]가 열린다. */
fun Wiki.redirect(title: String, to: Long, now: Long): Change {
    val doc = named(title)
    val target = byId.getValue(to)
    val names = namesOf(title).all - target.title
    var total = Change(
        redirects = names.associateWith { to },
        undo = Undo(emptyMap(), redirects = names.associateWith { redirects[it] }),
    )
    if (doc != null) {
        val above = firstAbove(doc)
        for (child in documents) if (child.parentId == doc.id) {
            val parent = if (child.id == to || isAbove(child.id, target)) above else to
            total += Change(documents = listOf(child.copy(parentId = parent)), undo = Undo(emptyMap(), parents = mapOf(child.id to doc.id)))
        }
        if (!doc.gone) total += delete(doc.id, now)
    }
    return total
}

/** 지금 있는 가장 가까운 상위 문서 */
private fun Wiki.firstAbove(doc: Document): Long? {
    val seen = hashSetOf(doc.id)
    var current = doc.parentId?.let(byId::get)
    while (current != null && seen.add(current.id)) {
        if (!current.gone) return current.id
        current = current.parentId?.let(byId::get)
    }
    return null
}

private fun Document.cleared(names: Names, fixes: Map<Trace, Fix>): Content {
    val info = content.info.mapNotNull { row ->
        when {
            !names.linked(row.value) -> row
            names.without(row.value).none(Char::isLetterOrDigit) -> null
            onlyLinks(row.value) -> row.copy(value = names.dropFromList(row.value).trim())
            else -> row.copy(value = names.unlink(row.value))
        }
    }
    val done = sections.map { ArrayList<ArrayList<String?>>() }
    var changed = false
    eachSentence(names) { s, l, i, text, kind ->
        if (i == 0) done[s] += ArrayList<String?>()
        val lead = leadOf(text)
        val tail = text.takeLastWhile(Char::isWhitespace)
        val next = when (kind) {
            Kind.NONE -> text
            Kind.LINE -> null
            Kind.LIST -> names.dropFromList(text)
            Kind.UNLINK -> names.unlink(text)
            Kind.ASK -> when (val fix = fixes[Trace(id, s, l, i, text)]) {
                null -> names.unlink(text)
                Fix.Remove -> null
                is Fix.Rewrite -> withRefs(lead + fix.text.trim().replace('\n', ' '), refs(text)) + tail
            }
        }
        if (next != text) changed = true
        done[s][l] += next
    }
    if (!changed && sections.none { names.linked(it.title) }) return content.copy(info = info)
    val result = sections.mapIndexed { s, old -> old.copy(title = names.unlink(old.title), lines = joined(old, done[s])) }
    // 안내만 있던 단락은 제목도 지운다. 하위 단락이 있으면 남긴다.
    val kept = result.filterIndexed { s, section ->
        section.level == 0 || section.lines.any(String::isNotBlank) || sections[s].lines.none(String::isNotBlank) ||
            result.getOrNull(s + 1).let { it != null && it.level > section.level }
    }
    return content.copy(info = info, body = kept.toBody())
}

private fun refs(text: String) = REF.findAll(text).map { it.value }.toList()

private fun withRefs(line: String, refs: List<String>): String {
    val more = refs.distinct().filter { it !in line }.joinToString("")
    return if (more.isEmpty()) line else if (isRow(line)) line.trimEnd().removeSuffix("|").trimEnd() + "$more |" else line.trimEnd() + more
}

/** 남은 문장을 줄로 잇는다. 지운 문장에 붙었던 근거 번호는 같은 단락의 앞 글로 옮긴다. */
private fun joined(old: Section, done: List<List<String?>>): List<String> {
    val lines = ArrayList<String>()
    var last = -1
    val lost = ArrayList<String>()
    done.forEachIndexed { l, parts ->
        val was = old.lines[l]
        if (parts.none { it == null }) {
            lines += parts.joinToString("")
        } else {
            val gone = sentences(was).filterIndexed { i, _ -> parts.getOrNull(i) == null }.flatMap(::refs)
            var text = parts.filterNotNull().joinToString("").trimEnd()
            // 첫 문장을 지웠으면 목록 기호를 남은 글에 옮긴다.
            if (parts.first() == null && text.isNotBlank()) text = leadOf(was) + text.trimStart()
            if (text.isBlank()) {
                lost += gone
                return@forEachIndexed
            }
            lines += withRefs(text, gone)
        }
        if (lines.last().isNotBlank()) last = lines.lastIndex
    }
    // 줄이 모두 사라진 표는 머리도 지운다.
    val kinds = lines.kinds()
    val empty = lines.indices.filter { i ->
        kinds[i] == LineKind.DIVIDER && kinds.getOrNull(i + 1) != LineKind.ROW && old.lines.kinds().let { was -> was.indices.any { was[it] == LineKind.DIVIDER && was.getOrNull(it + 1) == LineKind.ROW } }
    }
    val whole = lines.joinToString("\n")
    val missing = lost.distinct().filter { it !in whole }
    if (missing.isNotEmpty() && last >= 0 && kinds[last] in setOf(LineKind.PROSE, LineKind.QUOTE, LineKind.ROW)) lines[last] = withRefs(lines[last], missing)
    return lines.filterIndexed { i, _ -> i !in empty && i + 1 !in empty }
}

/** 지울 문서에만 있는 줄. 다른 문서에 비슷한 글이 없는 것만 고른다. */
fun Wiki.onlyIn(doc: Document): List<String> {
    fun pairs(text: String) = text.lowercase().filter(Char::isLetterOrDigit).windowed(2).toSet()
    val others = documents.filter { it.id != doc.id }.flatMap { other ->
        other.sections.flatMap { it.lines }.map { pairs(plainLine(it)) }.filter { it.size >= 3 } + other.content.info.map { pairs(it.name + plain(it.value)) }
    }
    return doc.sections.flatMap { section -> section.lines.zip(section.lines.kinds()).withIndex()
        .filter { (i, it) -> it.second == LineKind.PROSE || it.second == LineKind.QUOTE || it.second == LineKind.ROW && section.lines.kinds().getOrNull(i + 1) != LineKind.DIVIDER }
        .map { it.value.first } }
        .filterNot { onlyLinks(REF.replace(it, "")) }
        .map { plainLine(it) }.distinct().filter { line ->
            val own = pairs(line)
            own.size >= 6 && others.none { other -> own.count(other::contains) >= own.size * 0.8 }
        }
}
