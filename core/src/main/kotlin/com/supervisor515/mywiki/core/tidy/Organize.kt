package com.supervisor515.mywiki.core.tidy

import com.supervisor515.mywiki.core.wiki.Document
import com.supervisor515.mywiki.core.wiki.InfoRow
import com.supervisor515.mywiki.core.wiki.LineKind
import com.supervisor515.mywiki.core.wiki.Section
import com.supervisor515.mywiki.core.wiki.kinds
import com.supervisor515.mywiki.core.wiki.plain

/** 받아들이지 못한 단락과 그 까닭 */
internal data class Rejected(val part: WrittenSection, val problems: List<String>)

/** @property written 검사를 모두 넘는 답 */
internal class Salvaged(val written: Written, val rejected: List<Rejected>, val restored: List<String> = emptyList())

/**
 * 문서를 다시 짠 답에서 쓸 수 있는 단락을 모두 살린다. 한 단락이 잘못됐다고 나머지를 버리지 않는다.
 * 버린 단락의 자리에는 원래 글이 남는다.
 * @param problemsOf 이 답을 그대로 넣으면 생기는 문제
 */
internal class Organizer(private val wikiId: (String) -> Any, private val doc: Document, private val problemsOf: (Written) -> List<String>) {

    /** @param gone 이미 버린 단락. 전체를 다시 쓴 답이면 여기 담겼던 원래 글을 되살린다. */
    fun salvage(answer: Written, gone: List<WrittenSection> = emptyList()): Salvaged {
        val draft = answer.documents.firstOrNull() ?: return Salvaged(Written(), emptyList())
        fun with(parts: List<WrittenSection>, info: List<InfoRow> = emptyList(), rewrite: Boolean = false) =
            answer.copy(documents = listOf(draft.copy(title = doc.title, rewrite = rewrite, sections = parts, info = info)))

        // 정보상자는 줄마다 따로 본다. 있던 줄은 빠뜨려도 남긴다.
        val rows = draft.info.filter { problemsOf(with(emptyList(), listOf(it))).isEmpty() }
        val info = rows + doc.content.info.filter { old -> rows.none { it.name.trim() == old.name } }
        val parts = draft.sections.map(::sourced)

        if (draft.rewrite) {
            // 새로 쓴 글에 지어낸 것이 있는지는 원래 글 옆에 놓고 본다. 그러면 사라진 내용은 섞이지 않는다.
            val checked = parts.map { it to problemsOf(with(listOf(it.copy(at = null, after = null)))) }
            val good = checked.filter { it.second.isEmpty() }.map { it.first }
            val bad = checked.filter { it.second.isNotEmpty() }.map { Rejected(it.first, it.second) }
            if (good.isNotEmpty()) for (limit in listOf(2, 0)) {
                // 옮기다 빠뜨린 단락은 원래 글을 그대로 되살린다.
                val lost = doc.sections.filter { missing(it, good, gone + bad.map { b -> b.part }, limit) }
                val whole = with(relinked(good + lost.map { it.asWritten() }, whole = true), info, rewrite = true)
                if (problemsOf(whole).isEmpty()) return Salvaged(whole, bad, lost.map { it.title.ifEmpty { "첫머리" } })
            }
            // 전체를 바꾸지 못하면 원래 짜임을 두고, 제목이 같은 단락과 개요만 바꾼다.
            val matched = good.mapNotNull { part ->
                val at = doc.sections.singleOrNull { it.level > 0 && it.title == part.heading.trim() }?.number
                if (at != null || part.heading.trim() == "개요") part.copy(at = at, after = null) else null
            }
            val rest = salvage(answer.copy(documents = listOf(draft.copy(rewrite = false, info = info, sections = matched))))
            return Salvaged(rest.written, bad + rest.rejected)
        }

        val kept = LinkedHashSet<Int>()
        val why = HashMap<Int, List<String>>()
        fun now(more: Int? = null) = with(parts.filterIndexed { i, _ -> i in kept || i == more })
        if (problemsOf(with(parts)).isEmpty()) kept += parts.indices
        // 내용을 다른 단락으로 옮겼으면, 받는 단락이 들어간 뒤에야 보내는 단락도 넘는다. 그래서 두 번 돈다.
        else repeat(2) {
            for (i in parts.indices) if (i !in kept) {
                val problems = problemsOf(now(i))
                if (problems.isEmpty()) kept += i else why[i] = problems
            }
        }
        val good = parts.filterIndexed { i, _ -> i in kept }
        val result = with(relinked(good, whole = false), info).takeIf { problemsOf(it).isEmpty() } ?: with(good, info).orWithoutInfo()
        return Salvaged(result, parts.indices.filter { it !in kept }.map { Rejected(parts[it], why.getValue(it)) })
    }

    private fun Written.orWithoutInfo() =
        if (problemsOf(this).isEmpty()) this else copy(documents = documents.map { it.copy(info = doc.content.info) })

    /** [again]에서 다시 쓴 단락을 버렸던 자리에 넣는다. 이미 받아들인 단락은 바꾸지 않는다. */
    fun repaired(answer: Written, rejected: List<Rejected>, again: Written?): Written {
        val draft = answer.documents.first()
        val fresh = again?.documents?.firstOrNull()?.sections.orEmpty().toMutableList()
        fun same(a: WrittenSection, b: WrittenSection) = if (a.at != null && b.at != null) sameNumber(a.at, b.at) else a.heading.trim() == b.heading.trim()
        val bad = rejected.map { it.part }
        val parts = draft.sections.map(::sourced).mapNotNull { part ->
            if (part !in bad) part.also { fresh.removeAll { same(it, part) } }
            else fresh.firstOrNull { same(it, part) }?.also { fresh -= it }
        }
        return answer.copy(documents = listOf(draft.copy(sections = parts + fresh)), sums = answer.sums + again?.sums.orEmpty())
    }

    /** 검수자가 짚은 문장이 있는 단락. 원래 글에만 있는 문장이면 그 글을 고친 단락이다. */
    fun blamed(answer: Written, sentence: String): List<WrittenSection> {
        fun flat(text: String) = text.lineSequence().joinToString("") { plain(it) }.filter(Char::isLetterOrDigit)
        val wanted = flat(sentence).ifEmpty { return emptyList() }
        val parts = answer.documents.first().sections
        return parts.filter { wanted in flat(it.text) }.ifEmpty {
            val old = doc.sections.filter { wanted in flat(it.lines.joinToString("\n")) }
            parts.filter { part -> part.at != null && old.any { sameNumber(it.number, part.at) } }
        }
    }

    /** 원래 글의 근거가 하나뿐이면 앱이 직접 단다. AI가 빠뜨렸다고 글을 버릴 까닭이 없다. */
    private fun sourced(part: WrittenSection): WrittenSection {
        val id = doc.memoIds.singleOrNull() ?: return part
        val ref = "[^$id]"
        if (ref in part.text) return part
        val lines = part.text.trimEnd().split('\n').toMutableList()
        val kinds = lines.kinds()
        val at = lines.indices.lastOrNull { kinds[it] in listOf(LineKind.PROSE, LineKind.QUOTE, LineKind.ROW) } ?: return part
        val line = lines[at].trimEnd()
        lines[at] = if (kinds[at] == LineKind.ROW) line.removeSuffix("|").trimEnd() + "$ref |" else line + ref
        return part.copy(text = lines.joinToString("\n"))
    }

    /** 사라진 문서 링크를 되살린다. 같은 말이 글에 있으면 그 자리에, 없으면 "같이 보기"에 넣는다. */
    private fun relinked(parts: List<WrittenSection>, whole: Boolean): List<WrittenSection> {
        val untouched = if (whole) emptyList() else doc.sections.filter { s -> parts.none { it.at != null && sameNumber(it.at, s.number) } }
        val now = parts.map { it.text } + untouched.map { it.lines.joinToString("\n") }
        val have = now.flatMapTo(HashSet()) { text -> LINK.findAll(text).map { wikiId(it.groupValues[1].trim()) } }
        val result = parts.toMutableList()
        val rest = ArrayList<String>()
        for (match in LINK.findAll(doc.sections.joinToString("\n") { it.lines.joinToString("\n") })) {
            if (!have.add(wikiId(match.groupValues[1].trim()))) continue
            val label = match.groupValues[2].ifEmpty { match.groupValues[1] }
            val at = result.indices.firstOrNull { i -> spot(result[i].text, label) != null }
            if (at == null) rest += "- ${match.value}"
            else result[at] = result[at].let { part -> part.copy(text = part.text.replaceRange(spot(part.text, label)!!, match.value)) }
        }
        if (rest.isEmpty()) return result
        val see = result.indexOfFirst { it.heading.trim() == SEE }
        val old = doc.sections.firstOrNull { it.title == SEE }.takeUnless { whole }
        if (see >= 0) result[see] = result[see].let { it.copy(text = it.text.trimEnd() + "\n" + rest.joinToString("\n")) }
        else result += WrittenSection(at = old?.number, heading = SEE, text = (old?.lines.orEmpty().dropLastWhile(String::isBlank) + rest).joinToString("\n"))
        return result.map { if (it.heading.trim() == SEE) sourced(it) else it }
    }

    /** 링크나 코드 안이 아닌 곳에 [label]이 있는 자리 */
    private fun spot(text: String, label: String): IntRange? {
        if (label.length < 2) return null
        val closed = CLOSED.findAll(text).map { it.range }.toList()
        return Regex.fromLiteral(label).findAll(text).map { it.range }.firstOrNull { found -> closed.none { found.first <= it.last && it.first <= found.last } }
    }

    private fun Section.asWritten() = WrittenSection(level = level.coerceIn(2, 4), heading = title.ifEmpty { "옮긴 글" }, text = lines.joinToString("\n").trim('\n')).let(::sourced)

    /** 원래 단락의 내용이 새 글에 없는지 */
    private fun missing(section: Section, parts: List<WrittenSection>, gone: List<WrittenSection>, limit: Int): Boolean {
        val old = section.lines.filterNot { it.startsWith("[^") }
        val text = old.joinToString("\n")
        if (text.isBlank()) return false
        val now = parts.joinToString("\n") { it.heading + "\n" + it.text }
        val own = pairs(old.joinToString("") { plain(it) })
        val left = pairs(now.lineSequence().joinToString("") { plain(it) })
        // 버린 단락에 담겼던 글은 비슷한 말이 다른 곳에 있어도 남은 것으로 치지 않는다.
        val dropped = gone.any { it.heading.trim() == section.title && parts.none { part -> part.heading.trim() == section.title } } ||
            pairs(gone.joinToString("") { plain(it.text) }).let { bad -> own.count { it in bad && it !in left } > own.size * 0.05 }
        return dropped || own.count(left::contains) < own.size * 0.7 || (urls(text) - urls(now)).isNotEmpty() ||
            NAMED.findAll(text).any { it.value !in now } ||
            (digits(old.joinToString(" ") { plain(it) }) - digits(now.lineSequence().joinToString(" ") { plain(it) })).size > limit
    }

    private companion object {
        const val SEE = "같이 보기"
        val LINK = Regex("""\[\[([^\[\]|]+)(?:\|([^\[\]]+))?]]""")
        val NAMED = Regex("""\[\^[^\]\s]+]""")
        val CLOSED = Regex("""\[\[[^\[\]]*]]|\[[^\[\]]*]\([^)]*\)|```[\s\S]*?```|`[^`\n]*`|https?://\S+""")
    }
}
