package com.supervisor515.mywiki.core.backup

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.IsoFields

/**
 * 드라이브에 있는 백업 하나
 * @property install 백업한 앱. 앱을 다시 설치하면 달라진다.
 */
data class Backup(val file: DriveFile, val at: Long, val documents: Int, val memos: Int, val install: String) {
    companion object {
        const val KIND = "backup"

        fun tags(at: Long, documents: Int, memos: Int, install: String) =
            mapOf("at" to "$at", "documents" to "$documents", "memos" to "$memos", "install" to install)

        /** 이름표가 이상하면 null */
        fun of(file: DriveFile): Backup? = Backup(
            file, file.tags["at"]?.toLongOrNull() ?: return null, file.tags["documents"]?.toIntOrNull() ?: 0,
            file.tags["memos"]?.toIntOrNull() ?: 0, file.tags["install"].orEmpty(),
        )
    }
}

/**
 * 치울 오래된 백업. 최근 7일, 4주, 12개월에서 가장 늦은 것을 하나씩 남긴다.
 * 백업이 있는 날만 세므로 오래 쉬었다고 지워지지 않는다. [install]이 만든 것만 고른다.
 * 그래서 앱을 새로 깔고 되살리기 전에 쌓인 백업이 예전 것을 밀어내지 못한다.
 */
fun expired(backups: List<Backup>, install: String, zone: ZoneId): List<Backup> {
    val own = backups.filter { it.install == install }.sortedByDescending { it.at }
    fun day(backup: Backup): LocalDate = Instant.ofEpochMilli(backup.at).atZone(zone).toLocalDate()
    fun newest(count: Int, period: (LocalDate) -> Any) = own.distinctBy { period(day(it)) }.take(count)
    val keep = newest(7) { it } +
        newest(4) { it.get(IsoFields.WEEK_BASED_YEAR) to it.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR) } +
        newest(12) { it.year to it.monthValue }
    return own - keep.toSet()
}

/** 같은 날 만든 백업인지. 바뀔 때마다 올리므로 그날의 앞선 것은 새것이 대신한다. */
fun Backup.sameDay(other: Backup, zone: ZoneId) =
    Instant.ofEpochMilli(at).atZone(zone).toLocalDate() == Instant.ofEpochMilli(other.at).atZone(zone).toLocalDate()

/** 마지막 백업에서 하루가 지났는지. 매일 같은 때 깨어나도 거르지 않게 조금 일찍 친다. */
fun isDue(last: Long?, now: Long) = last == null || now - last >= ChronoUnit.HOURS.duration.multipliedBy(20).toMillis() || last > now
