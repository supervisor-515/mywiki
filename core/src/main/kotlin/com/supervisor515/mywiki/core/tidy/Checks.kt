package com.supervisor515.mywiki.core.tidy

import com.supervisor515.mywiki.core.wiki.Document
import com.supervisor515.mywiki.core.wiki.Memo
import com.supervisor515.mywiki.core.wiki.fact
import com.supervisor515.mywiki.core.wiki.isJoke
import com.supervisor515.mywiki.core.wiki.onlyLinks
import com.supervisor515.mywiki.core.wiki.photoIn
import com.supervisor515.mywiki.core.wiki.plain
import com.supervisor515.mywiki.core.wiki.sentences
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/*
 * AI에게 묻지 않고 코드로 하는 검사. 숫자와 출처는 여기서 확실하게 막고,
 * 뜻이 달라졌는지는 AI 검수가 본다.
 */

private val DIGITS = Regex("""\d+""")
private val COMMA = Regex("""(?<=\d),(?=\d{3}(\D|$))""")
private val COUNT = Regex("""(\d+)\s*(?:번|회|차례|개|가지|곳|편|명|장)""")
private val URL = Regex("""https?://[^\s<>"'\])]+""")
private val BULLET = Regex("""(?m)^\s*\d+[.)]\s""")
/** "직접 끓인 찌개의 목록이다."처럼 문서 자체를 소개하는 문장 */
private val ABOUT = Regex("""(목록|문서|모음|기록)(이다|다)?\.?$""")
private val RELATIVE = Regex("""어제|그제|그저께|엊그제|내일|모레|지난|저번|이번|다음|며칠|주말|전에|작년|재작년|내년|올해|새해|월요일|화요일|수요일|목요일|금요일|토요일|일요일""")

private fun digits(text: String): Set<String> =
    DIGITS.findAll(COMMA.replace(text, "")).mapTo(HashSet()) { it.value.trimStart('0').ifEmpty { "0" } }

internal fun urls(text: String): Set<String> = URL.findAll(text).mapTo(LinkedHashSet()) { it.value.trimEnd('.', ',', ')') }

private fun Memo.date(zone: ZoneId): LocalDate = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()

/** 메모에 있는 숫자와, 쓴 날에서 알 수 있는 숫자 */
private fun numbersFrom(memo: Memo, zone: ZoneId): Set<String> = buildSet {
    val own = digits(memo.text)
    addAll(own)
    // "오후 3시"와 "15시"는 같은 말이다.
    if ("시" in memo.text || ":" in memo.text) own.mapNotNull { it.toIntOrNull() }.filter { it in 1..12 }.forEach { add("${it + 12}") }
    memo.days(zone).forEach {
        add("${it.year}")
        add("${it.monthValue}")
        add("${it.dayOfMonth}")
    }
}

/** 메모가 말하는 날일 수 있는 날들. "어제" 같은 말이 없으면 쓴 날뿐이다. */
private fun Memo.days(zone: ZoneId): List<LocalDate> {
    val day = date(zone)
    if (!RELATIVE.containsMatchIn(text)) return listOf(day)
    return (-14L..14L).map(day::plusDays) + listOf(-2L, -1, 1).map(day::plusYears) + listOf(-1L, 1).map(day::plusMonths)
}

private val MONTH_DAY = Regex("""(\d{1,2})월\s*(\d{1,2})일""")

/** 숫자는 모두 메모에 있어도 짝을 잘못 지은 날짜를 찾는다. */
private fun wrongDates(text: String, memos: List<Memo>, zone: ZoneId): List<String> = MONTH_DAY.findAll(text).filterNot { match ->
    val month = match.groupValues[1].toInt()
    val day = match.groupValues[2].toInt()
    memos.any { memo ->
        val own = digits(memo.text)
        val days = memo.days(zone)
        days.any { it.monthValue == month && it.dayOfMonth == day } ||
            "$day" in own && ("$month" in own || days.any { it.monthValue == month })
    }
}.map { it.value }.toList()

/**
 * 고친 문서 하나를 검사한다.
 * @param sources AI에게 보여 준 메모
 * @param correction 사용자가 바로잡은 것을 옮기는 중이면, 근거가 사라질 수 있는 메모들
 */
internal fun Edited.check(sources: Map<Long, Memo>, zone: ZoneId, correction: Set<Long>? = null): List<String> = buildList {
    val title = after.title
    val known = before?.let(::facts).orEmpty().mapTo(HashSet()) { it.text.trim() }
    val cited = after.memoIds.size

    val strangers = after.memoIds.filter { it !in sources && it !in before?.memoIds.orEmpty() }
    if (strangers.isNotEmpty()) add("‘$title’: 없는 메모 ${strangers.joinToString { "[^$it]" }}를 근거로 들었다.")

    for (fact in facts(after)) {
        if (fact.text.trim() in known) continue
        val shown = plain(fact.text).trim()
        val refs = fact.refs
        if (refs.isEmpty()) {
            if (ABOUT.containsMatchIn(shown) && digits(shown).isEmpty()) continue
            add("‘$title’: “$shown” 문장에 근거가 된 메모가 없다. 메모에 없는 말이면 빼라.")
            continue
        }
        val memos = refs.mapNotNull(sources::get)
        val allowed = memos.flatMapTo(HashSet()) { numbersFrom(it, zone) }
        val counts = COUNT.findAll(shown).map { it.groupValues[1] }.filter { n -> n.toIntOrNull()?.let { it <= cited } == true }.toSet()
        val wrong = digits(shown) - allowed - counts
        if (wrong.isNotEmpty()) add("‘$title’: “$shown” 문장의 ${wrong.joinToString()}은(는) 근거로 든 메모에 없는 숫자다.")
        val dates = if (wrong.isEmpty()) wrongDates(shown, memos, zone) else emptyList()
        if (dates.isNotEmpty()) add("‘$title’: “$shown” 문장의 날짜 ${dates.joinToString()}이 근거로 든 메모와 다르다.")
        val links = urls(shown) - memos.flatMapTo(HashSet()) { urls(it.text) }
        if (links.isNotEmpty()) add("‘$title’: 메모에 없는 주소 ${links.joinToString()}가 있다.")
    }

    val anywhere = sources.values.flatMapTo(HashSet()) { numbersFrom(it, zone) } + before?.let { digits(it.content.info.joinToString(" ") { row -> plain(row.value) }) }.orEmpty()
    for (row in after.content.info) {
        if (row in before?.content?.info.orEmpty()) continue
        val value = plain(row.value)
        val wrong = digits(value) - anywhere - COUNT.findAll(value).map { it.groupValues[1] }.filter { n -> n.toIntOrNull()?.let { it <= cited } == true }.toSet()
        if (wrong.isNotEmpty()) add("‘$title’: 정보상자의 “${row.name}: $value”에 메모에 없는 숫자가 있다.")
    }
    for (heading in after.sections.map { it.title } - before?.sections.orEmpty().map { it.title }.toSet()) {
        val wrong = digits(heading) - anywhere - digits(title)
        if (wrong.isNotEmpty()) add("‘$title’: 단락 제목 “$heading”에 메모에 없는 숫자가 있다.")
    }

    if (before != null) addAll(losses(before, after, correction))
}

/** 이미 있던 내용을 잃었는지 */
private fun losses(before: Document, after: Document, correction: Set<Long>?): List<String> = buildList {
    val lost = before.memoIds.toSet() - after.memoIds.toSet() - correction.orEmpty()
    if (lost.isNotEmpty()) add("‘${before.title}’: ${lost.joinToString { "[^$it]" }}에서 나온 내용이 사라졌다. 되살려라.")
    if (correction == null) {
        val counts = COUNT.findAll(before.bodyText()).map { it.groupValues[1] }.toSet()
        val numbers = digits(before.bodyText()) - digits(after.bodyText() + " " + after.content.info.joinToString(" ") { it.value }) - counts
        if (numbers.isNotEmpty()) add("‘${before.title}’: 있던 숫자 ${numbers.joinToString()}이(가) 사라졌다. 되살려라.")
    }
    val urls = urls(before.bodyText()) - urls(after.bodyText())
    if (urls.isNotEmpty()) add("‘${before.title}’: 있던 주소 ${urls.joinToString()}가 사라졌다. 되살려라.")
    if (after.content.size < before.content.size * 0.6) add("‘${before.title}’: 있던 내용을 너무 많이 줄였다.")
}

/** 메모의 숫자와 주소가 고친 문서 어딘가에 남아 있는지 */
internal fun missingFrom(memo: Memo, edited: List<Edited>, zone: ZoneId): List<String> = buildList {
    val text = edited.joinToString(" ") { it.after.title + " " + it.after.content.info.joinToString(" ") { row -> plain(row.value) } + " " + it.after.bodyText() + " " + it.after.sections.joinToString(" ") { s -> s.title } }
    val have = digits(text)
    val day = memo.date(zone)
    val lost = digits(BULLET.replace(memo.text.replace(URL, " "), "")).filter { n ->
        val half = n.toIntOrNull()?.takeIf { it in 1..12 && ("시" in memo.text || ":" in memo.text) }?.let { "${it + 12}" }
        n !in have && half !in have && n != "${day.year % 100}"
    }
    if (lost.isNotEmpty()) add("메모의 숫자 ${lost.joinToString()}이(가) 문서에 없다. 넣어라.")
    val urls = urls(memo.text) - urls(text)
    if (urls.isNotEmpty()) add("메모의 주소 ${urls.joinToString()}가 문서에 없다. 그대로 넣어라.")
}

/** @property refs 근거가 된 메모. 문장에 없으면 같은 줄에서 뒤따르는 문장의 것 */
internal class Fact(val text: String, val refs: List<Long>)

/** 농담, 사진, 링크만 있는 줄을 뺀 문장들 */
internal fun facts(doc: Document): List<Fact> = doc.sections.flatMap { section ->
    section.lines.filter { photoIn(it) == null }.flatMap { line ->
        val parts = sentences(line)
        parts.mapIndexed { i, text -> Fact(text, parts.drop(i).firstNotNullOfOrNull { refsIn(it).ifEmpty { null } }.orEmpty()) }
            .filterNot { isJoke(it.text) || fact(it.text).none(Char::isLetterOrDigit) || onlyLinks(it.text.trim().removePrefix("- ")) }
    }
}

/** 맞춤법만 고친 글이 원래 글과 충분히 같은지 */
internal fun sameWords(original: String, corrected: String): Boolean {
    if (digits(original) != digits(corrected) || urls(original) != urls(corrected)) return false
    fun letters(text: String) = text.lowercase().filter(Char::isLetterOrDigit)
    val a = letters(original)
    val b = letters(corrected)
    if (a.isEmpty() || kotlin.math.abs(a.length - b.length) > a.length * 0.2 + 2) return false
    return distance(a.take(2000), b.take(2000)) <= minOf(a.length, 2000) * 0.25 + 1
}

private fun distance(a: String, b: String): Int {
    var row = IntArray(b.length + 1) { it }
    for (i in a.indices) {
        val next = IntArray(b.length + 1)
        next[0] = i + 1
        for (j in b.indices) next[j + 1] = minOf(row[j + 1] + 1, next[j] + 1, row[j] + if (a[i] == b[j]) 0 else 1)
        row = next
    }
    return row[b.length]
}
