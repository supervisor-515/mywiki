package com.supervisor515.mywiki.core.tidy

import com.supervisor515.mywiki.core.wiki.Change
import com.supervisor515.mywiki.core.wiki.Document
import com.supervisor515.mywiki.core.wiki.LineKind
import com.supervisor515.mywiki.core.wiki.Section
import com.supervisor515.mywiki.core.wiki.Wiki
import com.supervisor515.mywiki.core.wiki.isRow
import com.supervisor515.mywiki.core.wiki.kinds
import com.supervisor515.mywiki.core.wiki.plain

/*
 * AI에게는 문서를 통째로 보내지 않는다. 목차와, 이번 일과 닿은 단락만 보내고
 * 모자라면 AI가 단락을 골라 더 달라고 한다. 보여 주지 않은 단락은 고칠 수도 없다.
 */

/** 문서마다 보여 줄 단락의 차례와, 그 단락에서 보여 줄 글자 수 */
internal typealias Focus = Map<Long, Map<Int, Int>>

/** 처음에 보여 줄 단락의 수와 크기 */
private const val SEEDS = 3
private const val SEED = 2_500

/** AI가 달라고 한 단락의 크기와, 한 번의 일에서 보여 줄 전체 크기 */
private const val ASKED = 12_000
private const val MAX_READ = 24_000
private const val MAX_NEEDS = 6

private const val HEAD = 3
private const val TAIL = 3
private const val GIST = 40
private const val LONG_CONTENTS = 60

private fun words(text: String) =
    text.lowercase().split(Regex("""[^\p{L}\p{N}]+""")).filter { it.length >= 2 }.flatMapTo(HashSet()) { it.windowed(2) }

internal val Section.text get() = lines.joinToString("\n").trim('\n')

/** 단락 번호로 찾는다. 제목 없는 첫머리는 0이다. */
internal fun List<Section>.at(number: String): Int = number.trim('.', ' ').let { wanted ->
    indexOfFirst { if (it.level == 0) wanted == "0" else sameNumber(it.number, wanted) }
}

/** AI와 앱이 단락을 가리키는 말 */
fun Section.label() = if (level == 0) "0 (첫머리)" else "${number.trimEnd('.')} $title"

/** [query]와 가장 가까운 단락 몇 개 */
internal fun Document.aim(query: String): Map<Int, Int> {
    val wanted = words(query)
    val flat = query.lowercase().filterNot(Char::isWhitespace)
    val found = sections.map { section -> words(section.title + "\n" + plain(section.text)).filterTo(HashSet()) { it in wanted } }
    val common = HashMap<String, Int>()
    found.forEach { set -> set.forEach { common.merge(it, 1, Int::plus) } }
    val scores = sections.mapIndexed { i, section ->
        val name = section.title.lowercase().filterNot(Char::isWhitespace)
        i to if (section.text.isBlank()) 0.0 else found[i].sumOf { 1.0 / common.getValue(it) } + if (name.length >= 2 && name in flat) name.length * 2.0 else 0.0
    }
    val best = scores.maxOfOrNull { it.second } ?: 0.0
    return scores.filter { it.second > 0 && it.second >= best / 2 }.sortedByDescending { it.second }.take(SEEDS).associate { it.first to SEED }
}

/** 문서의 요약. 새 메모로 틀려지기 쉬우므로 늘 함께 보여 준다. */
internal fun Document.overview(): Int? = sections.indices.firstOrNull { sections[it].title == OVERVIEW && sections[it].text.isNotBlank() }
    ?: sections.indices.firstOrNull { sections[it].level == 0 && sections[it].text.isNotBlank() }

private const val OVERVIEW = "개요"

/** "7만 원", "40분"처럼 단위까지 붙은 값. "70,000원"은 "7만 원"과 같다. 날짜와 횟수는 어디에나 있어서 뺀다. */
private val VALUE = Regex("""\d[\d,.]*\d\s?[가-힣a-zA-Z%]?|\d\s?[가-힣a-zA-Z%]""")
private fun values(text: String) = VALUE.findAll(flat(plain(text))).map { it.value.filterNot { c -> c.isWhitespace() || c == ',' } }.filter { it.last() !in "년월일회번개" }.toSet()

/** 셈하거나 견준 말. 기록을 고치면 틀려지기 쉽다. */
private val SUMMARY = Regex("""합계|총|평균|모두|누적|가장|최고|최저|최근|지금까지|\d\s?(회|번|개|곳|차례)|[한두세네]\s(번|개|곳|차례)""")

private val WORD = Regex("""[\p{L}\p{N}]{2,}""")
private fun terms(text: String) = WORD.findAll(plain(text)).map { it.value }.toSet()

/** [old]를 [new]로 고친 뒤에도 옛 값이나, 그것으로 셈한 말이 남아 있는 줄인지 */
private class Stale(old: String, new: String) {
    private val gone = values(old) - values(new)
    private val words = terms(old) - terms(new)
    private val counted = digits(plain(old)) != digits(plain(new))

    /** @param near 고친 기록을 요약한 말이 있을 만한 곳 */
    fun hits(line: String, near: Boolean): Boolean =
        values(line).any(gone::contains) || near && (counted && SUMMARY.containsMatchIn(plain(line)) || terms(line).any(words::contains))
}

/** 고친 내용과 어긋날 수 있는 단락. [memoId]가 붙은 줄은 방금 고친 글이다. */
internal fun Document.stale(old: String, new: String, memoId: Long): Map<Int, Int> {
    val stale = Stale(old, new)
    val overview = overview()
    val widths = old.split('\n').filter(::isRow).mapTo(HashSet()) { it.count { c -> c == '|' } }
    return sections.indices.filter { i ->
        // 고친 줄이 있던 표
        val home = sections[i].lines.any { isRow(it) && it.count { c -> c == '|' } in widths }
        sections[i].lines.any { "[^$memoId]" !in it && stale.hits(it, near = i == overview || home && (!isRow(it) || SUMMARY.containsMatchIn(it))) }
    }.take(SEEDS).associateWith { SEED }
}

internal fun Document.staleInfo(old: String, new: String): Boolean = Stale(old, new).let { stale -> content.info.any { stale.hits(it.name + " " + it.value, near = true) } }

/** 틀렸다고 한 문장과 비슷한 말이 있고 같은 메모를 근거로 한 단락. 바로잡은 메모가 [memoId]다. */
internal fun Document.saying(wrong: String, memoId: Long, own: Boolean): Map<Int, Int> {
    val refs = refsIn(wrong).toSet()
    val wanted = pairs(plain(wrong))
    if (wanted.isEmpty()) return emptyMap()
    return sections.withIndex().filter { (_, section) ->
        // 표에 덧붙여 둔 맞는 내용은 알맞은 칸으로 옮겨야 한다.
        section.lines.any { isRow(it) && "[^$memoId]" in it && FIXED in it } || (own || refsIn(section.text).any(refs::contains)) && section.lines.any { line ->
            // 같은 사실을 짧게 적은 곳도 있으므로 짧은 쪽을 기준으로 견준다.
            val said = pairs(title + plain(line))
            line.isNotBlank() && "[^$memoId]" !in line && said.count(wanted::contains).let { it >= 3 && it >= minOf(said.size, wanted.size) * 0.25 }
        }
    }.take(MAX_NEEDS).associate { it.index to SEED }
}

/** 표의 틀린 줄 끝에 맞는 내용을 덧붙일 때 쓰는 말 */
internal const val FIXED = "바로잡음:"

/** [memoId]를 근거로 단 단락. 사용자가 방금 고친 곳이다. */
internal fun Document.touched(memoId: Long): Map<Int, Int> =
    sections.indices.filter { memoId in refsIn(sections[it].text) }.take(MAX_NEEDS).associateWith { SEED }

/** 보여 준 단락의 번호와 글이 같으면 같은 값 */
internal fun Document.mark(opened: Map<Int, Int>): Int = opened.keys.sorted().map { i -> sections.getOrNull(i)?.let { it.number to it.lines } }.hashCode()

/** 이만큼도 달라지지 않았으면 오타를 고친 것으로 본다. */
private const val TYPO = 6

/**
 * 사용자가 직접 고친 뒤에 AI가 정리할 것이 있으면 그 일을 돌려준다. 고친 곳은 코드로 찾으므로 여기서는 AI를 쓰지 않는다.
 * 지우기만 했으면 남은 합계나 요약이 틀려질 수 있을 때만 맡긴다.
 * @param change [Wiki.edit]의 결과. 지우기만 했으면 메모가 없다.
 */
fun Wiki.afterEdit(change: Change): TidyTask? {
    val memo = change.memos.singleOrNull()
    val after = change.documents.single()
    val before = byId[after.id] ?: return null
    if (after.locked) return null
    fun Document.lines() = content.body.split('\n').filter(String::isNotBlank)
    val removed = before.lines() - after.lines().toSet()
    val text = removed.joinToString("\n").take(MAX_REMOVED)
    if (memo == null) {
        val moved = after.lines() - before.lines().toSet()
        val left = digits(plain(text)).isNotEmpty() && (after.stale(text, moved.joinToString("\n"), 0).isNotEmpty() || after.staleInfo(text, moved.joinToString("\n")))
        return if (left) TidyTask.erased(after, text) else null
    }
    val added = after.lines().filter { memo.id in refsIn(it) }
    val new = added.joinToString("\n")
    // 짧게 고쳤어도 요약에 옛말이 남으면 오타가 아니다.
    val typos = after.stale(text, new, memo.id).isEmpty() && !after.staleInfo(text, new) && added.all { line ->
        removed.any { old -> digits(plain(old)) == digits(plain(line)) && pairs(plain(old)).let { a -> pairs(plain(line)).let { b -> (a - b).size + (b - a).size <= TYPO } } }
    }
    return if (typos) null else TidyTask(memo.id, TidyMode.EDIT, after.title, removed = text.ifEmpty { null })
}

private const val MAX_REMOVED = 1_500

/** 문서 전체. 사용자가 전체를 고치라고 했을 때만 쓴다. */
internal fun Document.everything(): Map<Int, Int> = sections.indices.associateWith { Int.MAX_VALUE }

/** AI가 더 달라고 한 단락을 연다. 더 열 것이 없으면 [this]와 같다. */
internal fun Focus.open(needs: List<Pair<Document, Int>>): Focus {
    val next = mapValues { it.value.toMutableMap() }.toMutableMap()
    fun Document.cost() = next[id].orEmpty().entries.sumOf { (i, room) -> minOf(sections.getOrNull(i)?.text?.length ?: 0, room).toLong() }
    val documents = needs.map { it.first }.distinctBy { it.id }
    for ((doc, at) in needs.distinctBy { it.first.id to it.second }.take(MAX_NEEDS)) {
        val opened = next.getOrPut(doc.id, ::HashMap)
        val had = opened[at] ?: 0
        val room = MAX_READ - documents.sumOf { it.cost() } + had
        val size = minOf(doc.sections[at].text.length.toLong(), ASKED.toLong(), room).toInt()
        if (had < ASKED && size >= minOf(doc.sections[at].text.length, 300) && size >= had) opened[at] = if (size == doc.sections[at].text.length) ASKED else size
    }
    return next
}

/** 긴 단락에서 앞뒤와 [query]에 가까운 줄만 남긴다. 표의 줄이면 머리줄도 함께 둔다. */
internal fun Section.excerpt(room: Int, query: String): String {
    if (text.length <= room) return text
    val kept = text.split('\n')
    val kinds = kept.kinds()
    val wanted = words(query)
    val solid = kept.indices.filter { kept[it].isNotBlank() }
    val near = solid.map { it to words(plain(kept[it])).count(wanted::contains) }.filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }
    val chosen = sortedSetOf<Int>()
    var left = room
    for (i in (solid.take(HEAD) + near.take(HEAD) + solid.takeLast(TAIL) + near).distinct()) {
        if (kept[i].length > left && chosen.isNotEmpty()) continue
        chosen += i
        left -= kept[i].length + 1
    }
    for (i in chosen.toList()) if (kinds[i] == LineKind.ROW) (i downTo 1).firstOrNull { kinds[it] == LineKind.DIVIDER }?.let { chosen += listOf(it - 1, it) }
    return buildString {
        var last = -1
        for (i in chosen + kept.size) {
            val gap = (last + 1 until i).count { kept[it].isNotBlank() }
            if (gap > 0) append("(… ${gap}줄 줄임 …)\n")
            if (i < kept.size) appendLine(kept[i])
            last = i
        }
    }.trimEnd()
}

/** 문서의 얼개와 고른 단락. [opened]가 null이면 문서 전체를 보여 준다. */
internal fun Document.show(wiki: Wiki, opened: Map<Int, Int>?, query: String = ""): String = buildString {
    append("## ‘$title’")
    if (locked) append(" (고칠 수 없음)")
    val aliases = wiki.aliasesOf(this@show)
    if (aliases.isNotEmpty()) append("\n다른 이름: ${aliases.joinToString()}")
    append("\n분류: ${content.categories.joinToString().ifEmpty { "(없음)" }}")
    parentId?.let(wiki.byId::get)?.let { append("\n상위 문서: ${it.title}") }
    if (content.info.isNotEmpty()) append("\n정보상자: " + content.info.joinToString(" / ") { "${it.name} = ${it.value}" })
    if (opened != null && sections.isNotEmpty()) {
        append("\n목차 (번호 제목, 글자 수: 첫머리)")
        sections.forEachIndexed { i, section ->
            append("\n- ${section.label()}, ${section.text.length}자")
            if (i in opened) append(" [아래에 보여 줌]")
            else if (section.text.isNotBlank() && sections.size <= LONG_CONTENTS) append(": " + plain(section.text).replace(Regex("""\s+"""), " ").trim().take(GIST))
        }
    }
    sections.forEachIndexed { i, section ->
        val room = if (opened == null) Int.MAX_VALUE else opened[i] ?: return@forEachIndexed
        append("\n<단락 ${section.label()}${if (section.text.length > room) ", 일부만" else ""}>\n")
        append(section.excerpt(room, query))
    }
}
