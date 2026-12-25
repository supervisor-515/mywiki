package com.supervisor515.mywiki.core.tidy

import com.supervisor515.mywiki.core.wiki.Change
import com.supervisor515.mywiki.core.wiki.Memo
import com.supervisor515.mywiki.core.wiki.Wiki
import com.supervisor515.mywiki.core.wiki.place
import com.supervisor515.mywiki.core.wiki.readDocument
import com.supervisor515.mywiki.core.wiki.saveMemo
import kotlinx.serialization.Serializable
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 품질을 재는 예시 메모. 모두 지어낸 글이다.
 * @property homes 들어가야 할 문서. 이 가운데 하나면 맞다. 비었으면 새 문서를 만들어야 한다.
 */
@Serializable
data class LabCase(val id: Int, val memo: String, val homes: List<String> = emptyList())

/** 메모 하나를 정리해 본 결과. 재미와 지어낸 내용은 사람이 [better], [wrong]에 적는다. */
@Serializable
data class LabResult(
    val id: Int,
    val placed: Boolean,
    val asWritten: Boolean,
    /** 문서마다 제목과 새로 쓴 글 */
    val pages: List<Page>,
    val problems: List<String> = emptyList(),
    val calls: Int = 0,
    val tokens: Int = 0,
    /** 원문보다 AI가 쓴 것이 낫다. 아직 보지 않았으면 null */
    val better: Boolean? = null,
    /** 메모와 다르거나 메모에 없는 사실이 있다. */
    val wrong: Boolean = false,
) {
    @Serializable data class Page(val title: String, val fresh: Boolean, val text: String)
}

/** 예시 위키에 예시 메모를 하나씩 넣어 본다. 사용자의 위키는 건드리지 않는다. */
object Lab {
    private val zone = ZoneId.of("Asia/Seoul")
    private val now = LocalDateTime.of(2026, 12, 24, 14, 50).atZone(zone).toInstant().toEpochMilli()

    private fun read(name: String) = Lab::class.java.getResource(name)!!.readText()

    val wiki: Wiki by lazy {
        read("/lab-wiki.md").split("<!-- 다음 문서 -->").foldIndexed(Wiki()) { i, wiki, text ->
            val memo = Memo(i + 1L, now - 86_400_000L * (30 - i), text.trim())
            val saved = wiki + Change(memos = listOf(memo))
            saved + saved.place(memo, readDocument(memo.text, memo.id).title!!, memo.at)
        }
    }
    val cases: List<LabCase> by lazy { lenient.decodeFromString<List<LabCase>>(read("/lab.json")) }

    suspend fun run(case: LabCase, tidier: Tidier, tone: Tone): LabResult {
        val saved = wiki.saveMemo(case.memo, emptyList(), now)
        val before = wiki + saved
        val done = tidier.run(before, TidyTask(saved.memos.single().id, TidyMode.AUTO), TidyOptions(tone), now)
        val pages = done.change.documents.map { doc ->
            val old = before.byId[doc.id]?.sections.orEmpty().map { it.lines }.toSet()
            val info = doc.content.info.filter { it !in before.byId[doc.id]?.content?.info.orEmpty() }.map { "${it.name}: ${it.value}" }
            val text = doc.sections.filter { it.lines !in old }.joinToString("\n") { "#".repeat(maxOf(it.level, 2)) + " ${it.title}\n${it.lines.joinToString("\n")}" }
            LabResult.Page(doc.title, doc.id !in before.byId, (info + text).filter(String::isNotEmpty).joinToString("\n"))
        }
        val homes = done.change.documents.filter { "[^${saved.memos.single().id}]" in it.content.body }
        val placed = if (case.homes.isEmpty()) homes.any { it.id !in before.byId } else homes.any { it.title in case.homes }
        return LabResult(case.id, placed, done.report.asWritten, pages, done.report.problems, done.report.calls, done.report.tokens)
    }

    /** 결과를 한눈에 볼 수 있는 글로 만든다. 예시 메모와 답만 들어 있다. */
    fun report(results: List<LabResult>, model: String): String = buildString {
        val seen = results.filter { it.better != null }
        appendLine("품질 시험 · 모델 $model · 프롬프트 $PROMPT_VERSION")
        appendLine("정리한 메모 ${results.size}/${cases.size}")
        appendLine("알맞은 자리 ${results.count { it.placed }}/${results.size}")
        appendLine("쓴 그대로 넣음 ${results.count { it.asWritten }}")
        appendLine("AI본 선호 ${seen.count { it.better == true }}/${seen.size}")
        appendLine("메모와 다름 ${results.count { it.wrong }}")
        appendLine("호출 ${results.sumOf { it.calls }}번, 토큰 ${results.sumOf { it.tokens }}개")
        for (result in results.sortedBy { it.id }) {
            val case = cases.find { it.id == result.id } ?: continue
            val marks = listOfNotNull(
                "자리 틀림".takeUnless { result.placed }, "쓴 그대로".takeIf { result.asWritten }, "메모와 다름".takeIf { result.wrong },
                result.better?.let { if (it) "AI본 선호" else "원문 선호" },
            )
            appendLine("\n#${case.id} ${marks.joinToString(", ")}")
            appendLine("메모: ${case.memo}")
            result.pages.forEach { appendLine("[${it.title}${if (it.fresh) ", 새 문서" else ""}]\n${it.text}") }
            result.problems.forEach { appendLine("! $it") }
        }
    }
}
