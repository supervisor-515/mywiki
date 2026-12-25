package com.supervisor515.mywiki.core.github

import com.supervisor515.mywiki.core.wiki.Document
import com.supervisor515.mywiki.core.wiki.Wiki
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.Serializable

/**
 * 리포 하나를 어디까지 읽었는지
 * @property heads 브랜치마다 마지막으로 본 커밋
 * @property auto 기록하지 않고 넘긴 자동 커밋 수. 다음 기록에 함께 적는다.
 */
@Serializable
data class Seen(val pushed: String = "", val heads: Map<String, String> = emptyMap(), val auto: Int = 0)

/** @property text 메모로 남길 글. 새로 적을 것이 없으면 null */
class Collected(val text: String?, val seen: Seen, val commits: Int)

private const val HEAD = "GitHub 커밋 기록: "

/** 커밋을 옮겨 적은 메모면 그 리포의 이름 */
fun commitRepo(text: String): String? = if (text.startsWith(HEAD)) text.lineSequence().first().removePrefix(HEAD).trim().ifEmpty { null } else null

/**
 * [repo]에서 [seen] 뒤로 생긴 커밋을 모은다. 합치지 않은 브랜치도 본다.
 * @param start 처음 읽는 리포에서 이때부터의 커밋을 가져온다.
 * @param known 위키에 이미 적힌 커밋
 */
suspend fun GitHub.collect(repo: Repo, seen: Seen?, start: Long, zone: ZoneId, known: (Commit) -> Boolean): Collected {
    val heads = heads(repo.name)
    val main = heads[repo.branch] ?: return Collected(null, Seen(repo.pushed, heads, seen?.auto ?: 0), 0)
    val files = LinkedHashMap<String, Changed>()
    fun List<Changed>.add() = forEach { file ->
        files.merge(file.path, file) { a, b -> Changed(a.path, a.added + b.added, a.removed + b.removed, a.patch + "\n" + b.patch) }
    }

    // 브랜치를 강제로 덮어썼으면 전에 본 커밋이 사라져 견줄 수 없다.
    suspend fun between(from: String, to: String): List<Commit>? = try {
        compare(repo.name, from, to).also { it.files.add() }.commits
    } catch (e: GitHubProblem) {
        if (e.kind == GitHubProblem.Kind.NOT_FOUND) null else throw e
    }

    val from = if (seen == null) lastBefore(repo.name, repo.branch, start) else seen.heads[repo.branch]
    val merged = when (from) {
        main -> emptyList()
        null -> since(repo.name, repo.branch, start)
        else -> between(from, main) ?: since(repo.name, repo.branch, start)
    }
    val branches = heads.filter { (name, sha) -> name != repo.branch && sha != main && sha != seen?.heads?.get(name) }.mapNotNull { (name, sha) ->
        val commits = seen?.heads?.get(name)?.let { between(it, sha) } ?: between(main, sha) ?: return@mapNotNull null
        name to if (seen == null) commits.filter { it.at >= start } else commits
    }

    val told = HashSet<String>()
    fun List<Commit>.fresh() = filter { told.add(it.sha) && !known(it) }
    val all = listOf<Pair<String?, List<Commit>>>(null to merged.fresh()) + branches.map { it.first to it.second.fresh() }
    val everything = all.flatMap { it.second }
    // 날짜나 번호만 바뀌며 되풀이되는 커밋은 사람이 하나씩 쓴 것이 아니다.
    val repeated = everything.filterNot { it.merge }.groupingBy { it.shape() }.eachCount().filter { (shape, n) -> n >= REPEATED && shape.count(Char::isLetter) >= 4 }.keys
    fun Commit.byHand() = !merge && !auto && shape() !in repeated
    val auto = everything.count { !it.merge && !it.byHand() } + (seen?.auto ?: 0)
    val kept = all.map { (branch, commits) -> branch to commits.filter { it.byHand() } }.filter { it.second.isNotEmpty() }
    val count = kept.sumOf { it.second.size }
    if (count == 0) return Collected(null, Seen(repo.pushed, heads, auto), 0)
    return Collected(write(repo, kept, everything.count { it.merge }, auto, files.values.toList(), zone), Seen(repo.pushed, heads), count)
}

private const val REPEATED = 5
private fun Commit.shape() = title.replace(Regex("""\d+"""), "0")

private const val MAX_LIST = 14_000
private const val MAX_BODY = 600
private const val MAX_FILES = 25
private const val MAX_README = 3_000

/** 도구가 붙이는 줄. 주소와 이메일이 섞여 있고 내용은 없다. */
private val TRAILER = Regex("""(?i)^\s*(co-authored-by|signed-off-by|claude-session|change-id|reviewed-by)\s*:.*|.*generated with \[?claude code.*|https://claude\.ai/\S*""")

private fun write(repo: Repo, branches: List<Pair<String?, List<Commit>>>, merges: Int, auto: Int, files: List<Changed>, zone: ZoneId): String {
    fun day(at: Long): LocalDate = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
    val commits = branches.flatMap { it.second }
    // 많으면 설명을 줄이고, 그래도 많으면 제목만 남긴다.
    val room = (MAX_LIST / commits.size - 60).coerceIn(0, MAX_BODY)
    fun body(commit: Commit): String {
        val lines = commit.message.lines().drop(1).filterNot { TRAILER.matches(it) || it.isBlank() }.map { it.trim().trimStart('#').trim() }
        val text = lines.joinToString("\n") { "  $it" }
        return if (text.isEmpty() || room < 40) "" else "\n" + if (text.length > room) text.take(room).trimEnd() + "…" else text
    }
    return buildString {
        appendLine("$HEAD${repo.name}")
        appendLine("주소: https://github.com/${repo.name}")
        repo.about?.takeIf { it.isNotBlank() }?.let { appendLine("설명: ${it.trim()}") }
        appendLine("기간: ${day(commits.minOf { it.at })} ~ ${day(commits.maxOf { it.at })}")
        appendLine("커밋: ${commits.size}개" + listOfNotNull("합치기 커밋 ${merges}개".takeIf { merges > 0 }, "자동 커밋 ${auto}개".takeIf { auto > 0 })
            .let { if (it.isEmpty()) "" else " (${it.joinToString()}는 따로)" })
        for ((branch, list) in branches) {
            appendLine(if (branch == null) "\n[커밋]" else "\n[아직 합치지 않은 브랜치 $branch]")
            list.forEach { appendLine("- ${day(it.at)} ${it.short} ${it.title.take(200)}${body(it)}") }
        }
        if (files.isNotEmpty()) {
            appendLine("\n[많이 바뀐 파일]")
            files.sortedByDescending { it.added + it.removed }.take(MAX_FILES).forEach { appendLine("- ${it.path} (+${it.added} -${it.removed})") }
            if (files.size > MAX_FILES) appendLine("- 그 밖에 ${files.size - MAX_FILES}개")
        }
        val readme = files.filter { it.path.substringBeforeLast('.').equals("readme", ignoreCase = true) }.flatMap { it.patch.lines() }
            .filter { it.startsWith("+") && it.length > 1 }.joinToString("\n") { it.drop(1).trimStart('#').trim() }
        if (readme.isNotBlank()) append("\n[README에 새로 쓴 글]\n${readme.take(MAX_README)}")
    }.trim()
}

private val LINK = Regex("""github\.com/([\w.-]+/[\w.-]*\w)""")
private val DAY = Regex("""\b20\d\d-[01]\d-[0-3]\d\b""")

private fun Document.text() = content.info.joinToString("\n") { it.value } + "\n" + content.body

/** 이 리포를 다루는 문서. 여러 리포를 함께 다루는 문서는 고르지 않는다. */
fun Wiki.docOf(repo: String): Document? {
    val name = repo.substringAfter('/')
    return documents.mapNotNull { doc ->
        val links = LINK.findAll(doc.text()).map { it.groupValues[1].removeSuffix(".git").lowercase() }.toList()
        if (repo.lowercase() !in links) null else Triple(doc, links.distinct().size, links.count { it == repo.lowercase() })
    }.filter { (doc, others, _) -> others == 1 || doc == find(name) || others <= 4 && repo.lowercase() in doc.text().take(2_500).lowercase() }
        .sortedWith(compareBy({ it.first != find(name) }, { it.second }, { -it.third })).firstOrNull()?.first ?: find(name)
}

/** 위키에 GitHub 작업이 마지막으로 적힌 날. 오늘보다 뒤의 날짜는 계획이므로 뺀다. */
fun Wiki.lastRecorded(today: LocalDate): LocalDate? {
    val docs = documents.filter { LINK.containsMatchIn(it.text()) }.map { it.text() }
    val logs = memos.mapNotNull { memo -> memo.text.takeIf { commitRepo(it) != null } }
    return (docs + logs).flatMap { text -> DAY.findAll(text).mapNotNull { runCatching { LocalDate.parse(it.value) }.getOrNull() } }.filter { it <= today }.maxOrNull()
}

/** 문서나 메모에 이미 적힌 커밋인지 */
fun Wiki.knows(): (Commit) -> Boolean {
    val hashes = Regex("""\b[0-9a-f]{7,40}\b""")
    val known = (documents.map { it.text() } + memos.filter { commitRepo(it.text) != null }.map { it.text })
        .flatMapTo(HashSet()) { text -> hashes.findAll(text).map { it.value.take(7) } }
    return { it.short in known }
}
