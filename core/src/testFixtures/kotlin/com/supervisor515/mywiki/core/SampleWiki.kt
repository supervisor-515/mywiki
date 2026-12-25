package com.supervisor515.mywiki.core

import com.supervisor515.mywiki.core.wiki.Archive
import com.supervisor515.mywiki.core.wiki.Change
import java.time.LocalDateTime
import java.time.ZoneId

/** 디자인 시안과 같은 예시 위키. 모두 지어낸 메모다. */
object SampleWiki {
    /** 시안의 "지금": 2026년 12월 24일 오후 2시 50분 */
    val now: Long = LocalDateTime.of(2026, 12, 24, 14, 50).atZone(ZoneId.of("Asia/Seoul")).toInstant().toEpochMilli()

    val archive: Archive by lazy {
        Archive.parse(SampleWiki::class.java.getResource("/sample-wiki.json")!!.readText())
    }

    /** 빈 위키에 예시를 한꺼번에 넣는 변경 */
    val change: Change
        get() = Change(archive.documents, archive.revisions, archive.memos, archive.redirects, archive.categories)
}
