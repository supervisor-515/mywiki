package com.supervisor515.mywiki.core.tidy

import com.supervisor515.mywiki.core.ai.Answer
import com.supervisor515.mywiki.core.wiki.Fix
import com.supervisor515.mywiki.core.wiki.Trace
import com.supervisor515.mywiki.core.wiki.Traces
import com.supervisor515.mywiki.core.wiki.Wiki
import com.supervisor515.mywiki.core.wiki.cells
import com.supervisor515.mywiki.core.wiki.isRow
import com.supervisor515.mywiki.core.wiki.plain
import kotlinx.serialization.Serializable

/** 한 번에 물을 문장 수 */
private const val BATCH = 50

@Serializable
data class Untangled(val fixes: List<Item> = emptyList()) {
    /** @property action remove, rewrite, keep 가운데 하나 */
    @Serializable
    data class Item(val id: Int, val action: String, val text: String = "")
}

/**
 * 지울 문서를 말하는 문장마다 지울지 고칠지 고른다. 문서가 아니라 그 문장과 앞뒤 문장만 보낸다.
 * @return 맡겨도 되는 것만. 숫자나 다른 링크를 잃는 답은 빼서 사람이 보게 한다.
 */
suspend fun untangle(wiki: Wiki, traces: Traces, ask: suspend (Prompt) -> Answer): Map<Trace, Fix?> {
    val result = LinkedHashMap<Trace, Fix?>()
    for (batch in traces.asks.filter { wiki.byId[it.docId]?.locked == false }.chunked(BATCH)) {
        val answer = parseAnswer<Untangled>(ask(Prompts.untangle(wiki, traces.names, batch)).text) ?: throw TidyFailed("untangle_format")
        for (item in answer.fixes) {
            val trace = batch.getOrNull(item.id - 1) ?: continue
            when (item.action) {
                "keep" -> result[trace] = null
                "remove" -> if (nothingLost(trace.core, "", traces.names)) result[trace] = Fix.Remove
                "rewrite" -> if (sound(trace, item.text.trim(), traces.names)) result[trace] = Fix.Rewrite(item.text.trim())
            }
        }
    }
    return result
}

private val OTHER_LINK = Regex("""\[\[([^\[\]|]+)(?:\|[^\[\]]*)?]]""")

/** 고치면서 숫자, 주소, 다른 문서의 링크를 잃지 않았는지 */
private fun nothingLost(old: String, new: String, names: Set<String>): Boolean {
    fun links(text: String) = OTHER_LINK.findAll(text).map { it.groupValues[1].trim() }.toSet() - names
    return (digits(plain(old)) - digits(names.joinToString(" "))  - digits(plain(new))).isEmpty() && (urls(old) - urls(new)).isEmpty() && (links(old) - links(new)).isEmpty()
}

private fun sound(trace: Trace, new: String, names: Set<String>): Boolean {
    val old = trace.core
    if (new.isEmpty() || new.length > old.length + 20 || "[^" in new || '\n' in new) return false
    if (trace.row != isRow(new) || trace.row && cells(new).size != cells(old).size) return false
    val fresh = pairs(plain(new))
    val from = pairs(plain(old))
    return nothingLost(old, new, names) && (digits(plain(new)) - digits(plain(old))).isEmpty() && (urls(new) - urls(old)).isEmpty() &&
        OTHER_LINK.findAll(new).all { it.groupValues[1].trim() !in names && it.groupValues[1] in old } &&
        fresh.count { it !in from } <= maxOf(4, fresh.size * 3 / 10)
}
