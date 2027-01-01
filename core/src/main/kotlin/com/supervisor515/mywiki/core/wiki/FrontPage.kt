package com.supervisor515.mywiki.core.wiki

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.random.Random

/** 대문에 뽑아 올리는 것들. 날마다 바뀌고, 하루 동안은 그대로다. */
data class FrontPage(
    val featured: Document?,
    /** 문서와 그 안의 한 문장 */
    val facts: List<Pair<Document, String>>,
    /** 지난 해 오늘 쓴 메모 */
    val onThisDay: List<Memo>,
)

/** @param hidden 메모가 아니라 AI에게 시킨 말이라 보여 주지 않을 것 */
fun Wiki.frontPage(today: LocalDate, zone: ZoneId, hidden: Set<Long> = emptySet()): FrontPage {
    val random = Random(today.toEpochDay())
    val featured = documents.sortedByDescending { it.content.body.length }.take(10)
        .filter { it.content.body.length > 60 }.randomOrNull(random)
    val facts = documents.shuffled(random).asSequence().filter { it.id != featured?.id }.mapNotNull { doc ->
        doc.sections.flatMap { s -> s.lines.zip(s.lines.kinds()).filter { it.second == LineKind.PROSE }.map { it.first } }.flatMap(::sentences)
            .filter { REF.containsMatchIn(it) && !isJoke(it) }
            .map { it.trim().removePrefix("- ") }
            .filter { plain(it).length in 12..70 && !it.startsWith("[[") }
            .randomOrNull(random)?.let { doc to it }
    }.take(3).toList()
    val onThisDay = memos.filter { memo ->
        val day = Instant.ofEpochMilli(memo.at).atZone(zone).toLocalDate()
        memo.id !in hidden && day.year < today.year && day.monthValue == today.monthValue && day.dayOfMonth == today.dayOfMonth
    }
    return FrontPage(featured, facts, onThisDay.take(5))
}

/** 대문 위에 보여 줄 위키 현황 요약 */
data class WikiStats(
    val documents: Int,
    val categories: Int,
    val memos: Int,
    val links: Int,
    val weekMemos: Int,
    val weekDocuments: Int,
)

private const val WEEK_MS = 7L * 24 * 60 * 60 * 1000

fun Wiki.stats(now: Long): WikiStats {
    val since = now - WEEK_MS
    return WikiStats(
        documents = documents.size,
        categories = categories.keys.count { countIn(it) > 0 },
        memos = memos.size,
        links = totalLinks,
        weekMemos = memos.count { it.at >= since },
        weekDocuments = documents.count { it.updatedAt >= since },
    )
}

/** 날짜 표기 */
class Dates(val now: Long, private val zone: ZoneId) {
    private fun at(time: Long) = Instant.ofEpochMilli(time).atZone(zone)

    val today: LocalDate = at(now).toLocalDate()

    fun day(time: Long): String = at(time).run { "${year}년 ${monthValue}월 ${dayOfMonth}일" }

    fun day(day: LocalDate): String = "${day.year}년 ${day.monthValue}월 ${day.dayOfMonth}일"

    fun clock(time: Long): String = at(time).run { "%02d:%02d".format(hour, minute) }

    fun full(time: Long): String = "${day(time)} ${clock(time)}"

    fun year(time: Long): Int = at(time).year

    /** 올해면 해를 뺀다. */
    fun short(time: Long): String =
        at(time).run { if (year == today.year) "${monthValue}월 ${dayOfMonth}일" else day(time) }

    /** 좁은 자리에 쓰는 짧은 날짜 */
    fun compact(time: Long): String =
        at(time).run { if (year == today.year) "${monthValue}월 ${dayOfMonth}일" else "$year.$monthValue.$dayOfMonth" }

    /** 최근 바뀜에서 날짜별로 묶는 제목 */
    fun heading(time: Long): String = if (at(time).toLocalDate() == today) "오늘" else day(time)

    fun ago(time: Long): String {
        val days = ChronoUnit.DAYS.between(at(time).toLocalDate(), today)
        val minutes = (now - time) / 60_000
        return when {
            days <= 0 && minutes < 1 -> "방금"
            days <= 0 && minutes < 60 -> "${minutes}분 전"
            days <= 0 -> "오늘 ${clock(time)}"
            days == 1L -> "어제"
            days < 8 -> "${days}일 전"
            else -> short(time)
        }
    }
}
