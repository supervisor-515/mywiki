package com.supervisor515.mywiki.core.tidy

import com.supervisor515.mywiki.core.wiki.Document
import com.supervisor515.mywiki.core.wiki.LineKind
import com.supervisor515.mywiki.core.wiki.Memo
import com.supervisor515.mywiki.core.wiki.NOTE
import com.supervisor515.mywiki.core.wiki.marked
import com.supervisor515.mywiki.core.wiki.cells
import com.supervisor515.mywiki.core.wiki.fact
import com.supervisor515.mywiki.core.wiki.isJoke
import com.supervisor515.mywiki.core.wiki.isRow
import com.supervisor515.mywiki.core.wiki.kinds
import com.supervisor515.mywiki.core.wiki.onlyLinks
import com.supervisor515.mywiki.core.wiki.plain
import com.supervisor515.mywiki.core.wiki.sentences
import java.math.BigDecimal
import java.math.MathContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/*
 * AI에게 묻지 않고 코드로 하는 검사. 숫자, 주소, 출처는 여기서 확실하게 막고,
 * 뜻이 달라졌는지는 AI 검수가 본다.
 */

private val DIGITS = Regex("""\d+(?:\.\d+)?""")
private val DOT_DATE = Regex("""(?<![\d.])(\d{2,4})\.\s?(\d{1,2})\.\s?(\d{1,2})(?!\d)""")
private val COMMA = Regex("""(?<=\d),(?=\d{3}(\D|$))""")
private val COUNT = Regex("""(\d+)\s*(?:번|회|차례|개|가지|곳|편|명|장|건|권|대|종|끼|잔)""")
private val URL = Regex("""https?://[^\s<>"'\])]+""")
private val BULLET = Regex("""(?m)^\s*\d+[.)]\s""")
private val RELATIVE = Regex("""어제|그제|그저께|엊그제|내일|모레|지난|저번|이번|다음|며칠|주말|전에|작년|재작년|내년|올해|새해|월요일|화요일|수요일|목요일|금요일|토요일|일요일""")
private val UNITS = mapOf("억" to 100_000_000L, "천만" to 10_000_000L, "백만" to 1_000_000L, "만" to 10_000L, "천" to 1_000L, "백" to 100L)
private val KOREAN = Regex("""\d+(?:\.\d+)?(?:억|천만|백만|만|천|백)(?:\s?\d+(?:\.\d+)?(?:천만|백만|만|천|백))*(?:\d+)?""")
private val KOREAN_PART = Regex("""(\d+(?:\.\d+)?)(억|천만|백만|만|천|백)?""")

/** "3만 2천", "3.2만", "32,000"을 모두 "32000"으로 */
internal fun flat(text: String): String = KOREAN.replace(COMMA.replace(text, "")) { match ->
    KOREAN_PART.findAll(match.value).fold(BigDecimal.ZERO) { sum, part ->
        sum + part.groupValues[1].toBigDecimal() * BigDecimal(UNITS[part.groupValues[2]] ?: 1)
    }.stripTrailingZeros().toPlainString()
}

internal fun digits(text: String): Set<String> =
    DIGITS.findAll(DOT_DATE.replace(flat(text), "$1 $2 $3")).mapTo(HashSet()) { match ->
        val whole = match.value.substringBefore('.').trimStart('0').ifEmpty { "0" }
        val rest = match.value.substringAfter('.', "").trimEnd('0')
        if (rest.isEmpty()) whole else "$whole.$rest"
    }

/** "12.24"가 12월 24일일 수 있을 때의 달과 날 */
private fun asDate(number: String): List<String> = number.split('.').map { it.trimStart('0') }
    .takeIf { (m, d) -> m.toIntOrNull() in 1..12 && d.toIntOrNull() in 1..31 }.orEmpty()

private fun counts(text: String, limit: Int): Set<String> =
    COUNT.findAll(text).map { it.groupValues[1] }.filter { n -> n.toIntOrNull()?.let { it <= limit } == true }.toSet()

internal fun urls(text: String): Set<String> = URL.findAll(text).mapTo(LinkedHashSet()) { it.value.trimEnd('.', ',', ')') }

private fun Memo.date(zone: ZoneId): LocalDate = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()

/** 메모에 있는 숫자와, 쓴 날에서 알 수 있는 숫자 */
private fun numbersFrom(memo: Memo, zone: ZoneId): Set<String> = buildSet {
    val own = digits(memo.text)
    addAll(own)
    // "오후 3시"와 "15시", "24년"과 "2024년"은 같은 말이다.
    if ("시" in memo.text || ":" in memo.text) own.mapNotNull { it.toIntOrNull() }.filter { it in 1..12 }.forEach { add("${it + 12}") }
    own.filter { it.length == 2 }.forEach { add("20$it") }
    own.filter { '.' in it }.forEach { addAll(asDate(it)) }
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

private val MONTH_DAY = Regex("""(?:(\d{1,2})월\s*(\d{1,2})일|\d{4}-(\d{2})-(\d{2}))""")
private fun dates(text: String): List<Triple<Int, Int, String>> = MONTH_DAY.findAll(text).map { m ->
    val (a, b, c, d) = m.destructured
    Triple((a + c).toInt(), (b + d).toInt(), m.value)
}.toList()

/** 글을 확인할 때 견주어 볼 것들 */
internal class Evidence(
    /** AI에게 보여 준 메모 */
    val sources: Map<Long, Memo>,
    val zone: ZoneId,
    val research: Research? = null,
    sums: List<Sum> = emptyList(),
    /** 사용자가 바로잡은 것을 옮기는 중이면, 근거가 사라질 수 있는 메모들 */
    val correction: Set<Long>? = null,
    shown: Collection<Document> = emptyList(),
    /** 지금 정리하는 메모. 이 메모로 바뀐 옛 내용은 사라져도 된다. */
    val memo: Memo? = null,
    /** 사용자가 방금 지운 글. 합계를 다시 셈할 때 쓸 수 있다. */
    removed: String? = null,
) {
    private val seen = removed.orEmpty() + "\n" + shown.joinToString("\n") { it.title + "\n" + it.content.info.joinToString("\n") { row -> row.value } + "\n" + it.content.body } + "\n" + research?.text.orEmpty()
    private val given = sources.values.flatMapTo(HashSet()) { numbersFrom(it, zone) } + digits(seen)
    val urls = sources.values.flatMapTo(HashSet()) { urls(it.text) } + urls(seen) + research?.sources.orEmpty().map { it.url }
    val notes = research?.sources.orEmpty().mapTo(HashSet()) { it.name }

    /** 계산이 맞지 않는 것 */
    val wrongSums: List<String>
    val numbers: Set<String>

    init {
        val good = HashSet<String>()
        wrongSums = sums.mapNotNull { sum ->
            val operands = DECIMAL.findAll(flat(sum.formula)).map { it.value }.toList()
            val strangers = operands.filterNot { n -> n in PLAIN || n.toIntOrNull()?.let { it <= 31 } == true || digits(n).all(given::contains) }
            val wanted = DECIMAL.find(flat(sum.number))?.value
            val value = calculate(flat(sum.formula))
            when {
                wanted == null || value == null || operands.size < 2 -> "‘${sum.number}’의 계산식 “${sum.formula}”을 읽을 수 없다. 숫자와 + - * / ( )만 쓴다."
                strangers.isNotEmpty() -> "‘${sum.number}’의 계산식에 쓴 ${strangers.joinToString()}은(는) 메모에 없는 숫자다."
                (value - wanted.toBigDecimal()).abs() > BigDecimal.ONE.movePointLeft(wanted.substringAfter('.', "").length) * HALF ->
                    "‘${sum.number}’은(는) 계산이 틀렸다. ${sum.formula} = ${value.round(MathContext(8)).stripTrailingZeros().toPlainString()}"
                else -> null.also { good += digits(sum.number) }
            }
        }
        numbers = given + good
    }

    fun hasDate(month: Int, day: Int, text: String): Boolean = text in seen || dates(seen).any { it.first == month && it.second == day } ||
        sources.values.any { memo ->
            val own = digits(memo.text).let { all -> all + all.filter { '.' in it }.flatMap(::asDate) }
            val days = memo.days(zone)
            days.any { it.monthValue == month && it.dayOfMonth == day } ||
                "$day" in own && ("$month" in own || days.any { it.monthValue == month })
        }

    private companion object {
        val DECIMAL = Regex("""\d+(?:\.\d+)?""")
        val HALF = BigDecimal("0.501")

        /** 단위를 바꿀 때 쓰는 수 */
        val PLAIN = setOf("60", "100", "365", "1000", "1024", "3600", "10000")
    }
}

/** 더하기, 빼기, 곱하기, 나누기, 괄호만 있는 식의 값. 읽을 수 없으면 null */
internal fun calculate(formula: String): BigDecimal? {
    val text = formula.replace('×', '*').replace('÷', '/').replace('−', '-').filterNot(Char::isWhitespace)
    var at = 0
    fun fail(): Nothing = throw NumberFormatException()
    fun sum(depth: Int): BigDecimal {
        fun value(): BigDecimal {
            if (text.getOrNull(at) == '(') {
                at++
                if (depth > 20) fail()
                return sum(depth + 1).also { if (text.getOrNull(at++) != ')') fail() }
            }
            val from = at
            while (text.getOrNull(at)?.let { it.isDigit() || it == '.' } == true) at++
            return text.substring(from, at).toBigDecimal()
        }
        fun product(): BigDecimal {
            var left = value()
            while (text.getOrNull(at).let { it == '*' || it == '/' }) {
                left = if (text[at++] == '*') left * value() else left.divide(value(), MathContext.DECIMAL64)
            }
            return left
        }
        var left = product()
        while (text.getOrNull(at).let { it == '+' || it == '-' }) left = if (text[at++] == '+') left + product() else left - product()
        return left
    }
    return try {
        sum(0).takeIf { at == text.length }
    } catch (_: ArithmeticException) {
        null
    } catch (_: NumberFormatException) {
        null
    }
}

/**
 * 고친 문서 하나를 검사한다.
 * @param sourced 단락마다 근거 번호가 있어야 한다.
 * @param whole 있던 내용이 모두 남아 있어야 한다.
 */
internal fun Edited.check(evidence: Evidence, sourced: Boolean = true, whole: Boolean = true): List<String> = buildList {
    val title = after.title
    val known = before?.let(::facts).orEmpty().mapTo(HashSet()) { it.text.trim() }
    val limit = maxOf(after.memoIds.size, facts(after).size)

    val strangers = after.memoIds.filter { it !in evidence.sources && it !in before?.memoIds.orEmpty() }
    if (strangers.isNotEmpty()) add("‘$title’: 없는 메모 ${strangers.joinToString { "[^$it]" }}를 근거로 들었다.")
    val names = NOTE.findAll(after.content.body).map { it.groupValues[1] }.toSet() - after.notes.keys - before?.notes?.keys.orEmpty() - evidence.notes -
        NOTE.findAll(before?.content?.body.orEmpty()).map { it.groupValues[1] }.toSet()
    if (names.isNotEmpty()) add("‘$title’: 없는 출처 ${names.joinToString { "[^$it]" }}를 적었다.")

    val new = facts(after).filterNot { it.text.trim() in known }
    if (sourced) for ((section, facts) in new.groupBy { it.section }) {
        if (facts.any { !it.sourced && !it.about }) {
            val first = plain(facts.first { !it.sourced && !it.about }.text).trim().take(60)
            add("‘$title’: “${after.sections[section].title.ifEmpty { "첫머리" }}” 단락의 “$first”에 근거가 없다. 메모에서 온 글이면 [^번호]를 붙이고, 아니면 뺀다.")
        }
    }
    for (fact in new) {
        val shown = plain(fact.text).trim()
        val wrong = digits(shown) - evidence.numbers - counts(shown, limit)
        if (wrong.isNotEmpty()) add("‘$title’: “$shown”의 ${wrong.joinToString()}은(는) 메모에 없는 숫자다. 계산한 값이면 sums에 식을 적는다.")
        val dates = if (wrong.isEmpty()) dates(shown).filterNot { (m, d, text) -> evidence.hasDate(m, d, text) } else emptyList()
        if (dates.isNotEmpty()) add("‘$title’: “$shown”의 날짜 ${dates.joinToString { it.third }}이 메모와 다르다.")
        val links = urls(fact.text) - evidence.urls
        if (links.isNotEmpty()) add("‘$title’: 메모에 없는 주소 ${links.joinToString()}가 있다.")
    }
    for (row in after.content.info) {
        if (row in before?.content?.info.orEmpty()) continue
        val value = plain(row.value)
        val wrong = digits(value) - evidence.numbers - counts(value, limit)
        if (wrong.isNotEmpty()) add("‘$title’: 정보상자의 “${row.name}: $value”에 메모에 없는 숫자가 있다.")
        if ((urls(row.value) - evidence.urls).isNotEmpty()) add("‘$title’: 정보상자에 메모에 없는 주소가 있다.")
    }
    for (heading in after.sections.map { it.title } - before?.sections.orEmpty().map { it.title }.toSet()) {
        val wrong = digits(heading) - evidence.numbers - digits(title) - counts(heading, limit)
        if (wrong.isNotEmpty()) add("‘$title’: 단락 제목 “$heading”에 메모에 없는 숫자가 있다.")
    }

    addAll(footnotes(before, after, evidence))
    if (before == null) return@buildList
    addAll(overwritten(before, after, evidence))
    if (whole) addAll(losses(settled(evidence.memo), after, evidence.correction))
}

/** 설명 각주는 한두 문장이면 된다. */
private const val MAX_NOTE_TEXT = 200
private const val MAX_NEW_NOTES = 3

/** 새로 쓴 각주를 검사한다. 웹 출처는 앱이 적으므로 보지 않는다. */
private fun footnotes(before: Document?, after: Document, evidence: Evidence): List<String> = buildList {
    val title = after.title
    val new = after.notes.filterKeys { it !in before?.notes.orEmpty() && it !in evidence.notes }
    if (new.size > MAX_NEW_NOTES) add("‘$title’: 각주를 ${new.size}개나 새로 달았다. 꼭 필요한 것만 $MAX_NEW_NOTES 개까지 둔다.")
    val used = after.footnotes.mapTo(HashSet()) { it.first }
    for ((name, text) in new) {
        if (name !in used) add("‘$title’: 각주 [^$name]의 설명만 있고 본문에 표시가 없다.")
        if (text.length > MAX_NOTE_TEXT || text.isBlank()) add("‘$title’: 각주 [^$name]의 설명은 $MAX_NOTE_TEXT 자 안에서 한두 문장으로 쓴다.")
        val shown = plain(text)
        val wrong = digits(shown) - evidence.numbers
        if (wrong.isNotEmpty()) add("‘$title’: 각주 “$shown”의 ${wrong.joinToString()}은(는) 메모에 없는 숫자다.")
        val dates = if (wrong.isEmpty()) dates(shown).filterNot { (m, d, value) -> evidence.hasDate(m, d, value) } else emptyList()
        if (dates.isNotEmpty()) add("‘$title’: 각주 “$shown”의 날짜 ${dates.joinToString { it.third }}이 메모와 다르다.")
        val links = urls(text) - evidence.urls
        if (links.isNotEmpty()) add("‘$title’: 각주에 메모에 없는 주소 ${links.joinToString()}가 있다.")
    }
}

/** 글의 한 조각. 표는 한 줄, 나머지는 한 문장이다. */
private class Piece(val line: Int, val at: Int, val text: String, val row: Boolean) {
    val fact = fact(text)
    val pairs = pairs(fact)
    val cells = if (row) cells(text).map { plain(it).filterNot(Char::isWhitespace) } else emptyList()

    /** 같은 것을 두고 한 말인지. 표는 첫 칸이나 칸의 절반이 같아야 한다. 그래야 새 기록이 옛 기록의 줄을 지우지 못한다. */
    fun about(new: Piece): Double = when {
        row != new.row -> 0.0
        row -> if (cells.size != new.cells.size) 0.0 else cells.zip(new.cells).count { (a, b) -> a == b && a.isNotEmpty() }.let { same ->
            if (cells[0].isNotEmpty() && cells[0] == new.cells[0] || same > 0 && same * 2 >= cells.size) 0.5 + same else 0.0
        }
        else -> pairs.count(new.pairs::contains).let { same -> if (same < 2) 0.0 else same.toDouble() / minOf(pairs.size, new.pairs.size) }
    }
}

private fun pieces(lines: List<String>): List<Piece> = lines.zip(lines.kinds()).flatMapIndexed { i, (line, kind) ->
    when (kind) {
        LineKind.PROSE, LineKind.QUOTE -> sentences(line).mapIndexed { at, text -> Piece(i, at, text, false) }
        LineKind.ROW -> listOf(Piece(i, 0, line, true))
        else -> emptyList()
    }.filter { it.fact.any(Char::isLetterOrDigit) }
}

/** 이 메모에서 온 글에 붙는 표시. 웹에서 찾은 것이면 이름으로 붙는다. */
private fun Memo.marks() = if (id <= 0) emptyList() else listOf("[^$id]", "[^웹$id-")

/** 새 메모로 바뀐 옛 조각과, 그것을 대신하는 새 글의 줄 */
private fun replaced(before: List<String>, after: List<String>, memo: Memo?): Map<Piece, Int> {
    val marks = memo?.marks().orEmpty().ifEmpty { return emptyMap() }
    val old = pieces(before)
    val new = pieces(after)
    val kept = new.mapTo(HashSet()) { it.fact }
    val known = old.mapTo(HashSet()) { it.fact }
    val fresh = new.filter { it.fact !in known && marks.any { mark -> mark in after[it.line] } }
    return old.filter { it.fact !in kept }.mapNotNull { piece ->
        fresh.map { it to piece.about(it) }.maxByOrNull { it.second }?.takeIf { it.second >= 0.3 }?.let { piece to it.first.line }
    }.toMap()
}

/** 새 메모로 바뀐 옛 내용을 뺀 고치기 전 문서. 여기 남은 것은 고친 뒤에도 있어야 한다. */
internal fun Edited.settled(memo: Memo?): Document {
    val old = before!!
    val lines = old.content.body.split('\n')
    val gone = replaced(lines, after.content.body.split('\n'), memo).keys.groupBy({ it.line }, { it.at })
    if (gone.isEmpty()) return old
    val left = lines.mapIndexedNotNull { i, line ->
        val at = gone[i] ?: return@mapIndexedNotNull line
        val rest = sentences(line).filterIndexed { n, _ -> n !in at }
        if (rest.isEmpty() || isRow(line)) null else rest.joinToString("")
    }
    val info = old.content.info.filter { row -> row in after.content.info || after.content.info.none { it.name == row.name } }
    return old.copy(content = old.content.copy(body = left.joinToString("\n"), info = info))
}

/** 바뀐 줄이 어느 옛 메모에서 왔는지 잃지 않게, 문서에서 사라진 표시를 대신 들어간 줄에 이어 붙인다. */
internal fun carried(before: String, after: String, memo: Memo): String {
    val old = before.split('\n')
    val lines = after.split('\n').toMutableList()
    for ((piece, at) in replaced(old, lines, memo)) {
        val lost = refsIn(piece.text) - refsIn(lines.joinToString("\n")).toSet()
        lines[at] = marked(lines[at], lost.joinToString("") { "[^$it]" }, piece.row)
    }
    return lines.joinToString("\n")
}

/** 먼저 쓴 메모를 나중에 정리하면서 더 최신인 값을 덮었는지 */
private fun overwritten(before: Document, after: Document, evidence: Evidence): List<String> {
    val memo = evidence.memo ?: return emptyList()
    val lines = after.content.body.split('\n')
    return replaced(before.content.body.split('\n'), lines, memo).mapNotNull { (piece, at) ->
        val newer = refsIn(piece.text).mapNotNull(evidence.sources::get).filter { it.at > memo.at }.maxByOrNull { it.at } ?: return@mapNotNull null
        val lost = digits(piece.fact) - lines.filter { "[^${newer.id}]" in it }.flatMap { digits(plain(it)) }.toSet()
        if (lost.isEmpty() || (digits(plain(lines[at])) - digits(piece.fact)).none(digits(memo.text)::contains)) null
        else "‘${before.title}’: “${piece.fact.take(60)}”은(는) 더 나중에 쓴 [^${newer.id}]의 내용이다. 먼저 쓴 메모로 덮지 말고 되살려라."
    }
}

/** 이미 있던 내용을 잃었는지 */
private fun losses(before: Document, after: Document, correction: Set<Long>?): List<String> = buildList {
    val lost = before.memoIds.toSet() - after.memoIds.toSet() - correction.orEmpty()
    if (lost.isNotEmpty()) add("‘${before.title}’: ${lost.joinToString { "[^$it]" }}에서 나온 내용이 사라졌다. 되살려라. 새 메모로 바뀐 내용이면 바뀐 문장에 이 번호도 함께 붙인다.")
    val numbers = lostNumbers(before, after)
    if (correction == null && numbers.size > MAX_LOST) add("‘${before.title}’: 있던 숫자 ${numbers.joinToString()}이(가) 사라졌다. 되살려라.")
    val names = before.notes.keys - NOTE.findAll(after.content.body.lineSequence().filterNot { it.startsWith("[^") }.joinToString("\n")).map { it.groupValues[1] }.toSet()
    val used = NOTE.findAll(before.content.body.lineSequence().filterNot { it.startsWith("[^") }.joinToString("\n")).map { it.groupValues[1] }.toSet()
    if ((names intersect used).isNotEmpty()) add("‘${before.title}’: 출처 ${(names intersect used).joinToString { "[^$it]" }}를 단 내용이 사라졌다. 되살려라.")
    val urls = urls(before.content.body) - urls(after.content.body + after.content.info.joinToString("\n") { it.value })
    if (urls.isNotEmpty()) add("‘${before.title}’: 있던 주소 ${urls.joinToString()}가 사라졌다. 되살려라.")
    if (correction == null) {
        val left = pairs(after.bodyText() + after.content.info.joinToString("") { it.name + plain(it.value) } + after.sections.joinToString("") { it.title })
        for (section in before.sections) {
            val own = pairs(section.lines.filterNot { it.startsWith("[^") }.joinToString("") { plain(it) })
            if (own.size >= 12 && own.count(left::contains) < own.size * 0.5) add("‘${before.title}’: 있던 ‘${section.title}’ 단락의 내용이 사라졌다. 되살려라.")
        }
    }
    if (after.content.size < before.content.size * 0.6) add("‘${before.title}’: 있던 내용을 너무 많이 줄였다.")
}

/** 이어진 두 글자의 모음. 글이 얼마나 남아 있는지 어림잡는다. */
internal fun pairs(text: String): Set<String> = text.lowercase().filter(Char::isLetterOrDigit).windowed(2).toSet()

/** 합계처럼 새로 계산해 바뀔 수 있는 숫자는 조금 있을 수 있다. 그보다 많으면 내용을 잃은 것이다. */
private const val MAX_LOST = 5

/** 고치면서 사라진 숫자. 정말 없어도 되는지는 AI 검수가 본다. */
internal fun lostNumbers(before: Document, after: Document): Set<String> {
    fun Document.all() = bodyText() + " " + content.info.joinToString(" ") { plain(it.value) } + " " + title
    val old = before.all()
    return digits(old) - digits(after.all()) - COUNT.findAll(old).map { it.groupValues[1] }.toSet()
}

/** 메모의 주소가 고친 문서 어딘가에 남아 있는지 */
internal fun missingFrom(memo: Memo, edited: List<Edited>): List<String> {
    val urls = urls(memo.text) - urls(edited.joinToString("\n") { it.after.content.info.joinToString("\n") { row -> row.value } + "\n" + it.after.content.body })
    return if (urls.isEmpty()) emptyList() else listOf("메모의 주소 ${urls.joinToString()}가 문서에 없다. 그대로 넣어라.")
}

/** 문서에 없는 메모의 숫자. "7만 원 말고 5만 원"처럼 스스로 버린 값일 수 있으므로, 빠져도 되는지는 AI 검수가 본다. */
internal fun missingNumbers(memo: Memo, edited: List<Edited>, zone: ZoneId): Set<String> {
    val have = digits(edited.joinToString(" ") { it.after.title + " " + it.after.content.info.joinToString(" ") { row -> row.name + " " + plain(row.value) } + " " + it.after.bodyText() + " " + it.after.notes.values.joinToString(" ", transform = ::plain) })
    val day = memo.date(zone)
    return digits(BULLET.replace(memo.text.replace(URL, " "), "")).filter { n ->
        val half = n.toIntOrNull()?.takeIf { it in 1..12 && ("시" in memo.text || ":" in memo.text) }?.let { "${it + 12}" }
        n !in have && half !in have && "20$n" !in have && !('.' in n && asDate(n).let { it.isNotEmpty() && have.containsAll(it) }) && n != "${day.year % 100}"
    }.toSet()
}

/**
 * @property sourced 같은 줄이나 같은 단락에 근거가 있다.
 * @property about 뒤따르는 하위 단락이나 표를 소개하는 말이라 근거가 없어도 된다.
 */
internal class Fact(val text: String, val section: Int, val sourced: Boolean, val about: Boolean)

/** 문서를 소개하거나 다른 단락을 안내하는 말 */
private val ABOUT = Regex("""(목록|문서|모음|기록|다음과 같다|아래와 같다|정리한다|정리했다)(이다|다)?\.?$|^본문:|^상위 문서|^관련 문서""")

/** 농담, 사진, 출처 목록, 링크만 있는 줄을 뺀 글. 표는 한 줄이 하나다. */
internal fun facts(doc: Document): List<Fact> = doc.sections.flatMapIndexed { i, section ->
    val lines = section.lines.zip(section.lines.kinds())
    val sourced = lines.any { (line, kind) -> kind != LineKind.NOTE && (refsIn(line).isNotEmpty() || NOTE.containsMatchIn(line)) }
    lines.flatMapIndexed { at, (line, kind) ->
        when (kind) {
            LineKind.PROSE, LineKind.QUOTE -> sentences(line)
            LineKind.CODE, LineKind.FOLD -> listOf(line)
            // 표의 머리줄은 이름일 뿐이다.
            LineKind.ROW -> if (lines.getOrNull(at + 1)?.second == LineKind.DIVIDER) emptyList() else listOf(line)
            else -> emptyList()
        }.filterNot { isJoke(it) || fact(it).none(Char::isLetterOrDigit) || onlyLinks(it.trim().removePrefix("- ")) }
            .map { text -> Fact(text, i, sourced, ABOUT.containsMatchIn(fact(text)) && digits(plain(text)).isEmpty()) }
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
