package com.supervisor515.mywiki.core.wiki

/** 가나다순. 유니코드의 한글 순서가 곧 가나다순이다. */
internal val KOREAN: Comparator<String> = String.CASE_INSENSITIVE_ORDER.thenBy { it }

/** 받침에 맞춰 "로"나 "으로"를 붙인다. 한글이 아니면 "로"로 둔다. */
fun String.withRo(): String {
    val last = lastOrNull()?.takeIf { it in '가'..'힣' } ?: return this + "로"
    val final = (last - '가') % 28
    return this + if (final == 0 || final == 8) "로" else "으로"
}

private const val INITIALS = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ"

fun initialOf(c: Char): Char = if (c in '가'..'힣') INITIALS[(c - '가') / 588] else c.uppercaseChar()

private fun initials(text: String) = String(CharArray(text.length) { initialOf(text[it]) })

/** 제목을 비교할 때는 대소문자와 띄어쓰기를 무시한다. */
private fun key(text: String) = text.lowercase().filterNot(Char::isWhitespace)

private class TitleQuery(query: String) {
    private val key = key(query)
    private val initialsOnly = key.isNotEmpty() && key.all { it in 'ㄱ'..'ㅎ' }

    fun matches(title: String): Boolean =
        key(title).let { key in it || (initialsOnly && key in initials(it)) }
}

data class TitleHit(val title: String, val doc: Document) {
    val viaRedirect get() = title != doc.title
}

/** @property match [snippet] 안에서 찾은 글의 자리 */
data class TextHit<T>(val item: T, val snippet: String, val match: IntRange)

data class SearchResults(
    val titles: List<TitleHit> = emptyList(),
    val bodies: List<TextHit<Document>> = emptyList(),
    val memos: List<TextHit<Memo>> = emptyList(),
) {
    val isEmpty get() = titles.isEmpty() && bodies.isEmpty() && memos.isEmpty()
}

/** 첫 검색이 느리지 않게, 문서마다 찾을 글을 미리 만들어 둔다. 고친 문서만 다시 만들면 된다. */
fun Wiki.prepareSearch() = documents.forEach { it.searchText }

fun Wiki.search(raw: String, limit: Int = 50): SearchResults {
    val query = raw.trim()
    if (query.isEmpty()) return SearchResults()
    val titles = suggest(query, limit)
    val lower = query.lowercase()
    val bodies = documents.asSequence().filter { lower in it.searchText }.take(limit)
        .mapNotNull { doc -> snippet(doc.bodyText(), lower)?.let { (text, at) -> TextHit(doc, text, at) } }.toList()
    val memos = this.memos.asSequence().filter { it.text.contains(query, ignoreCase = true) }.take(limit)
        .mapNotNull { memo -> snippet(memo.text.replace('\n', ' '), lower)?.let { (text, at) -> TextHit(memo, text, at) } }.toList()
    return SearchResults(titles, bodies, memos)
}

/** 제목과 넘겨주기에서만 찾는다. 짧은 제목부터 */
fun Wiki.suggest(query: String, limit: Int): List<TitleHit> {
    val match = TitleQuery(query)
    val found = documents.filter { match.matches(it.title) }
    val ids = found.mapTo(HashSet()) { it.id }
    val aliases = redirects.keys.filter(match::matches).mapNotNull { alias -> find(alias)?.let { TitleHit(alias, it) } }
        .filterNot { it.doc.id in ids }
    return (found.map { TitleHit(it.title, it) }.sortedBy { it.title.length } + aliases).take(limit)
}

private fun snippet(text: String, lower: String): Pair<String, IntRange>? {
    val at = text.indexOf(lower, ignoreCase = true)
    if (at < 0) return null
    val from = maxOf(0, at - 18)
    val lead = if (from > 0) "…" else ""
    val start = lead.length + at - from
    return lead + text.substring(from, minOf(text.length, at + lower.length + 40)) to (start until start + lower.length)
}

/** 첫 글자의 초성으로 묶은 색인 */
fun List<Document>.byInitial(): List<Pair<Char, List<Document>>> = groupBy { initialOf(it.title.first()) }.toList()

/** 제목이나 넘겨주기, 초성으로 문서 목록을 걸러낸다. */
fun List<Document>.filterByTitle(raw: String, wiki: Wiki): List<Document> {
    val query = raw.trim()
    if (query.isEmpty()) return this
    val match = TitleQuery(query)
    return filter { doc -> match.matches(doc.title) || wiki.aliasesOf(doc).any(match::matches) }
}
