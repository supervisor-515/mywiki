package com.supervisor515.mywiki.core.github

import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * AI가 더 보겠다고 고른 것
 * @property kind commit(커밋이 바꾼 내용), file(파일 하나), list(파일 목록)
 * @property ref 커밋 번호. file에서 비우면 지금의 파일이다.
 */
@Serializable
data class Want(val kind: String, val ref: String = "", val path: String = "")

/** 커밋 글만으로 모자랄 때 리포를 더 들여다보는 길 */
interface Looker {
    /** 이 리포의 코드를 보아도 되는지 */
    suspend fun allowed(repo: String): Boolean

    /** 볼 수 없는 것은 볼 수 없다고 적어 돌려준다. */
    suspend fun look(repo: String, wants: List<Want>): String
}

private const val MAX_LOOK = 40_000
private const val MAX_ITEM = 12_000
private const val MAX_FILE = 3_500
private const val MAX_PATHS = 400

private val HASH = Regex("[0-9a-f]{7,40}")

/** 비밀이 들어 있기 쉬운 파일. 내용을 읽지도 보내지도 않는다. */
private val SECRET_FILE = Regex(
    """(?i)(^|/)(\.env[^/]*|\.netrc|\.npmrc|\.pypirc|id_[a-z0-9]+|[^/]*(secret|credential|password|keystore|service-?account)[^/]*|google-services\.json|local\.properties|[^/]*\.(pem|key|p12|pfx|jks|keystore|crt|der))$""",
)

/** 코드가 아니라 자료이거나 기계가 만든 파일. 이름만 보여 준다. */
private val DATA_FILE = Regex(
    """(?i)(^|/)([^/]*\.(csv|tsv|xlsx?|db|sqlite3?|sql|log|txt|ics|lock|map|min\.js|min\.css|png|jpe?g|gif|webp|svg|ico|pdf|zip|apk|jar|woff2?|ttf|otf|mp[34]|bin)|(package-lock|pnpm-lock|yarn)[^/]*)$|(^|/)(node_modules|dist|build|vendor|data)/""",
)
private val CONFIG = Regex("""(?i)(^|/)(package|manifest|tsconfig|app|vercel|firebase)\.json$""")

/** 내용을 보여 주지 않는 까닭. 보여 줘도 되면 null */
private fun closed(path: String): String? = when {
    SECRET_FILE.containsMatchIn(path) -> "비밀이 있을 수 있는 파일이라 보여 주지 않음"
    DATA_FILE.containsMatchIn(path) || path.endsWith(".json", ignoreCase = true) && !CONFIG.containsMatchIn(path) -> "자료 파일이라 보여 주지 않음"
    else -> null
}

private val KEYS = Regex(
    """-----BEGIN [A-Z ]*PRIVATE KEY-----[\s\S]*?(-----END [A-Z ]*PRIVATE KEY-----|$)|\b(gh[pousr]_|github_pat_|sk-|sk_live_|AKIA|AIza|xox[a-z]-|ya29\.|eyJ)[A-Za-z0-9_\-./+=]{12,}""",
)
private val ASSIGNED = Regex("""(?i)([\w-]*(?:password|passwd|secret|token|api[_-]?key|private[_-]?key|credential)[\w-]*["']?\s*(?:=>|[:=])\s*)(["'`])[^"'`\n]{4,}\2""")
private val EMAIL = Regex("""[\w.+-]+@[\w-]+\.[\w.-]+""")
private val PHONE = Regex("""\b01\d[- ]?\d{3,4}[- ]?\d{4}\b""")

/** 코드에 박힌 열쇠, 이메일, 전화번호를 가린다. */
fun withoutSecrets(text: String): String =
    PHONE.replace(EMAIL.replace(ASSIGNED.replace(KEYS.replace(text, "(가림)")) { "${it.groupValues[1]}\"(가림)\"" }, "(가림)"), "(가림)")

private fun String.cut(max: Int) = if (length > max) take(max).trimEnd() + "\n…(${length - max}자 줄임)" else this

/** 고른 것을 읽어 온다. 하나를 읽지 못해도 나머지는 보여 준다. */
suspend fun GitHub.look(repo: String, wants: List<Want>): String {
    val room = (MAX_LOOK / wants.size.coerceAtLeast(1)).coerceAtMost(MAX_ITEM)
    return wants.map { want ->
        val name = listOf(want.kind, want.ref.take(7), want.path).filter { it.isNotBlank() }.joinToString(" ")
        val text = try {
            when (want.kind) {
                "commit" -> if (HASH.matches(want.ref)) show(changes(repo, want.ref), room) else "(커밋 번호가 아님)"
                "file" -> closed(want.path)?.let { "($it)" } ?: file(repo, want.path, want.ref.takeIf(HASH::matches))?.cut(room) ?: "(글이 아닌 파일)"
                "list" -> paths(repo).filterNot { DATA_FILE.containsMatchIn(it) }.let { all ->
                    all.take(MAX_PATHS).joinToString("\n") + if (all.size > MAX_PATHS) "\n…그 밖에 ${all.size - MAX_PATHS}개" else ""
                }
                else -> "(알 수 없는 요청)"
            }
        } catch (e: GitHubProblem) {
            if (e.kind == GitHubProblem.Kind.NOT_FOUND) "(없음)" else "(지금은 가져올 수 없음)"
        }
        "## $name\n" + withoutSecrets(text)
    }.joinToString("\n\n")
}

private fun show(files: List<Changed>, room: Int): String {
    var left = room
    return files.sortedBy { closed(it.path) != null }.joinToString("\n") { file ->
        val head = "### ${file.path} (+${file.added} -${file.removed})"
        val why = closed(file.path) ?: "바뀐 내용이 길어 줄임".takeIf { left < 200 } ?: "바뀐 줄을 볼 수 없음".takeIf { file.patch.isBlank() }
        if (why != null) "$head ($why)" else head + "\n" + file.patch.cut(minOf(MAX_FILE, left)).also { left -= it.length }
    }.ifEmpty { "(바뀐 파일이 없음)" }
}

/** 리포 안의 경로를 주소에 넣을 수 있게 바꾼다. "../"로 다른 곳을 가리킬 수 없다. */
internal fun safePath(path: String): String = "http://x/".toHttpUrl().newBuilder().addPathSegments(path.trimStart('/')).build().encodedPath.trimStart('/')

private val LISTED = Regex("""^- \d{4}-\d\d-\d\d ([0-9a-f]{7}) """)

/** 커밋 기록 메모에 적힌 커밋 번호 */
fun commitsIn(log: String): Set<String> = log.lineSequence().mapNotNullTo(LinkedHashSet()) { LISTED.find(it)?.groupValues?.get(1) }

const val LOOKED = "[코드에서 확인한 것]"

/** 제목뿐이거나 설명이 잘린 커밋이 있어 기록만으로는 내용을 다 알기 어려운지 */
fun isThin(log: String): Boolean {
    val lines = log.substringBefore("\n[많이 바뀐 파일]").lines()
    return LOOKED !in log && lines.indices.any { i ->
        LISTED.containsMatchIn(lines[i]) && (lines.getOrNull(i + 1)?.startsWith("  ") != true || lines.drop(i + 1).takeWhile { it.startsWith("  ") }.last().endsWith("…"))
    }
}
