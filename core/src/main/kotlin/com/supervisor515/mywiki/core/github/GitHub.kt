package com.supervisor515.mywiki.core.github

import com.supervisor515.mywiki.core.json
import com.supervisor515.mywiki.core.obj
import com.supervisor515.mywiki.core.parseObject
import com.supervisor515.mywiki.core.send
import com.supervisor515.mywiki.core.str
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** @property code 진단에 쓰는 문자열. 개인 정보는 담지 않는다. */
class GitHubProblem(val kind: Kind, val code: String) : IOException(code) {
    enum class Kind {
        /** 토큰이 틀렸거나 기한이 지났다. */
        TOKEN,

        /** 토큰에 이 리포를 읽을 권한이 없다. */
        FORBIDDEN,
        NOT_FOUND,

        /** 인터넷이나 GitHub 쪽 문제. 나중에 다시 하면 된다. */
        TEMPORARY,
    }
}

/** @property pushed 마지막으로 올린 때. 그대로면 새 커밋이 없다. */
data class Repo(val name: String, val branch: String, val private: Boolean, val pushed: String, val about: String?)

/**
 * @property message 첫 줄은 제목이다.
 * @property auto 사람이 아니라 봇이 만들었다.
 */
data class Commit(val sha: String, val at: Long, val message: String, val merge: Boolean, val auto: Boolean) {
    val short get() = sha.take(7)
    val title get() = message.lineSequence().first().trim()
}

data class Changed(val path: String, val added: Int, val removed: Int, val patch: String)

/** 두 커밋 사이에 생긴 것 */
class Compared(val commits: List<Commit>, val files: List<Changed>)

/** 토큰의 주인과 기한. 기한이 없거나 모르면 null */
data class Owner(val login: String, val expires: Long?)

private const val PAGE = 100
private const val MAX_PAGES = 10
private const val MAX_BYTES = 200_000L

/** GitHub에서 읽기만 한다. */
class GitHub(
    private val http: OkHttpClient,
    private val token: String,
    private val base: String = "https://api.github.com",
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun owner(): Owner = call("user") { response ->
        val login = parseObject(response.body.string())?.str("login") ?: throw notJson()
        Owner(login, response.header("github-authentication-token-expiration")?.let(::expiry))
    }

    /** 토큰으로 읽을 수 있는 내 리포. 최근에 올린 것부터 */
    suspend fun repos(): List<Repo> = pages("user/repos", "affiliation" to "owner", "sort" to "pushed").mapNotNull { repo ->
        Repo(
            repo.str("full_name") ?: return@mapNotNull null, repo.str("default_branch") ?: return@mapNotNull null,
            repo.str("private") == "true", repo.str("pushed_at").orEmpty(), repo.str("description"),
        )
    }

    /** 브랜치마다 마지막 커밋 */
    suspend fun heads(repo: String): Map<String, String> = pages("repos/$repo/branches").mapNotNull { branch ->
        (branch.str("name") ?: return@mapNotNull null) to (branch.obj("commit")?.str("sha") ?: return@mapNotNull null)
    }.toMap()

    /** [branch]에서 [at] 전의 마지막 커밋. 그때는 없던 리포면 null */
    suspend fun lastBefore(repo: String, branch: String, at: Long): String? =
        call("repos/$repo/commits", "sha" to branch, "until" to Instant.ofEpochMilli(at - 1_000).toString(), "per_page" to "1") { it.list() }.firstOrNull()?.str("sha")

    suspend fun since(repo: String, branch: String, at: Long): List<Commit> =
        pages("repos/$repo/commits", "sha" to branch, "since" to Instant.ofEpochMilli(at).toString()).mapNotNull(::commit).asReversed()

    /** [from]에는 없고 [to]에는 있는 커밋과, 그동안 바뀐 파일. 오래된 것부터 */
    suspend fun compare(repo: String, from: String, to: String): Compared {
        val commits = ArrayList<Commit>()
        var files = emptyList<Changed>()
        for (page in 1..MAX_PAGES) {
            val body = call("repos/$repo/compare/$from...$to", "per_page" to "$PAGE", "page" to "$page") { parseObject(it.body.string()) ?: throw notJson() }
            if (page == 1) files = body.files()
            val read = body.objects("commits")
            read.mapNotNullTo(commits, ::commit)
            if (read.size < PAGE) break
        }
        return Compared(commits, files)
    }

    /** 커밋 하나가 바꾼 파일 */
    suspend fun changes(repo: String, sha: String): List<Changed> =
        call("repos/$repo/commits/$sha") { parseObject(it.body.string()) ?: throw notJson() }.files()

    /** 파일의 글. 글이 아니면 null */
    suspend fun file(repo: String, path: String, sha: String?): String? {
        val query = listOfNotNull(sha?.let { "ref" to it }).toTypedArray()
        return call("repos/$repo/contents/${safePath(path)}", *query, accept = "application/vnd.github.raw+json") { response ->
            val source = response.body.source()
            source.request(MAX_BYTES)
            source.buffer.readUtf8(minOf(source.buffer.size, MAX_BYTES))
        }.takeIf { '\u0000' !in it }
    }

    /** 지금 리포에 있는 파일의 경로 */
    suspend fun paths(repo: String): List<String> =
        call("repos/$repo/git/trees/HEAD", "recursive" to "1") { parseObject(it.body.string()) ?: throw notJson() }
            .objects("tree").filter { it.str("type") == "blob" }.mapNotNull { it.str("path") }

    private fun commit(item: JsonObject): Commit? {
        val commit = item.obj("commit") ?: return null
        val at = commit.obj("committer")?.str("date") ?: return null
        val login = item.obj("author")?.str("login").orEmpty()
        val auto = item.obj("author")?.str("type") == "Bot" || login.endsWith("[bot]") ||
            commit.obj("author").let { it?.str("name").orEmpty() + it?.str("email").orEmpty() }.let { "[bot]" in it || "github-actions" in it }
        return Commit(
            item.str("sha") ?: return null, Instant.parse(at).toEpochMilli(), commit.str("message").orEmpty().trim(),
            ((item["parents"] as? JsonArray)?.size ?: 0) > 1, auto,
        )
    }

    private suspend fun pages(path: String, vararg query: Pair<String, String>): List<JsonObject> {
        val all = ArrayList<JsonObject>()
        for (page in 1..MAX_PAGES) {
            val read = call(path, *query, "per_page" to "$PAGE", "page" to "$page") { it.list() }
            all += read
            if (read.size < PAGE) break
        }
        return all
    }

    private suspend fun <T> call(path: String, vararg query: Pair<String, String>, accept: String = "application/vnd.github+json", read: (Response) -> T): T {
        val url = "$base/$path".toHttpUrl().newBuilder().apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        val request = Request.Builder().url(url).header("Authorization", "Bearer $token")
            .header("Accept", accept).header("X-GitHub-Api-Version", "2022-11-28").build()
        try {
            return http.send(request, io) { response ->
                if (!response.isSuccessful) throw problem(response)
                read(response)
            }
        } catch (e: GitHubProblem) {
            throw e
        } catch (e: IOException) {
            throw GitHubProblem(GitHubProblem.Kind.TEMPORARY, "network_${e.javaClass.simpleName}")
        }
    }

    private companion object {
        fun notJson() = GitHubProblem(GitHubProblem.Kind.TEMPORARY, "not_json")

        fun JsonObject.objects(key: String) = (this[key] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

        fun JsonObject.files() = objects("files").map {
            Changed(it.str("filename").orEmpty(), it.str("additions")?.toIntOrNull() ?: 0, it.str("deletions")?.toIntOrNull() ?: 0, it.str("patch").orEmpty())
        }

        fun Response.list(): List<JsonObject> {
            val parsed: JsonElement = try {
                json.parseToJsonElement(body.string())
            } catch (_: SerializationException) {
                throw notJson()
            }
            return (parsed as? JsonArray ?: throw notJson()).filterIsInstance<JsonObject>()
        }

        fun problem(response: Response): GitHubProblem {
            val limited = response.code == 429 || response.header("x-ratelimit-remaining") == "0" || response.header("retry-after") != null
            val kind = when {
                response.code == 401 -> GitHubProblem.Kind.TOKEN
                limited || response.code == 408 || response.code >= 500 -> GitHubProblem.Kind.TEMPORARY
                response.code == 403 -> GitHubProblem.Kind.FORBIDDEN
                // 빈 리포는 409, 사라진 커밋은 404나 422다.
                else -> GitHubProblem.Kind.NOT_FOUND
            }
            return GitHubProblem(kind, "http_${response.code}")
        }

        /** "2027-01-24 12:00:00 UTC"나 "2027-01-24 12:00:00 +0900" */
        fun expiry(text: String): Long? = runCatching {
            val (day, time, zone) = text.trim().split(' ')
            OffsetDateTime.parse("${day}T$time" + if (zone == "UTC") "Z" else ZoneOffset.of(zone).id).toInstant().toEpochMilli()
        }.getOrNull()
    }
}
