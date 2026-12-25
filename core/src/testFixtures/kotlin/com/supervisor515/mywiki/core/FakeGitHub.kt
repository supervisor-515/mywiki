package com.supervisor515.mywiki.core

import java.net.InetAddress
import java.time.Instant
import kotlinx.serialization.json.JsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest

/** 이 앱이 읽는 만큼만 흉내 낸 GitHub */
class FakeGitHub : AutoCloseable {
    class Item(val sha: String, val at: String, val message: String, val parents: List<String>, val bot: Boolean, val files: Map<String, String>)

    class Repo(val name: String, val private: Boolean = false) {
        val commits = LinkedHashMap<String, Item>()
        val branches = LinkedHashMap<String, String>()
        var pushed = ""

        /** [branch]에 커밋을 더한다. 처음 보는 브랜치는 main에서 갈라진다. */
        fun commit(sha: String, at: String, message: String, branch: String = "main", bot: Boolean = false, files: Map<String, String> = emptyMap(), merge: String? = null) {
            val full = sha.padEnd(40, '0')
            commits[full] = Item(full, at, message, listOfNotNull(branches[branch] ?: branches["main"], merge?.let(branches::getValue)), bot, files)
            branches[branch] = full
            pushed = at
        }

        fun reach(sha: String): Set<String> {
            val seen = LinkedHashSet<String>()
            val left = ArrayDeque(listOf(sha))
            while (left.isNotEmpty()) left.removeFirst().let { if (seen.add(it)) left += commits.getValue(it).parents }
            return seen
        }
    }

    private val server = MockWebServer()
    val url get() = server.url("/").toString().removeSuffix("/")
    val repos = ArrayList<Repo>()
    fun repo(name: String, private: Boolean = false) = Repo("tester/$name", private).also { repos += it }

    var token = "github_pat_test"
    var before: (RecordedRequest) -> MockResponse? = { null }
    val asked = ArrayList<String>()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = before(request) ?: route(request)
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    override fun close() = server.close()

    @Synchronized
    private fun route(request: RecordedRequest): MockResponse {
        if (request.headers["Authorization"] != "Bearer $token") return error(401)
        val path = request.url.encodedPath.trim('/').split('/')
        asked += path.joinToString("/")
        fun query(name: String) = request.url.queryParameter(name)
        val page = query("page")?.toInt() ?: 1
        val size = query("per_page")?.toInt() ?: 30
        fun <T> List<T>.page() = drop((page - 1) * size).take(size)
        if (path == listOf("user")) return FakeDrive.json("""{"login":"tester"}""").newBuilder()
            .addHeader("github-authentication-token-expiration", "2027-12-24 05:50:00 UTC").build()
        if (path == listOf("user", "repos")) return FakeDrive.json(repos.sortedByDescending { it.pushed }.page().joinToString(",", "[", "]") {
            """{"full_name":"${it.name}","default_branch":"main","private":${it.private},"pushed_at":"${it.pushed}","description":null}"""
        })
        val repo = repos.find { it.name == path[1] + "/" + path[2] } ?: return error(404)
        return when (path[3]) {
            "branches" -> FakeDrive.json(repo.branches.entries.toList().page().joinToString(",", "[", "]") { """{"name":"${it.key}","commit":{"sha":"${it.value}"}}""" })
            "contents" -> {
                val file = path.drop(4).joinToString("/")
                val text = (query("ref")?.let { ref -> repo.commits.values.filter { it.sha.startsWith(ref) } } ?: repo.commits.values.reversed()).firstNotNullOfOrNull { it.files[file] }
                MockResponse.Builder().body(text ?: return error(404)).build()
            }
            "git" -> FakeDrive.json("""{"tree":${repo.commits.values.flatMap { it.files.keys }.distinct().joinToString(",", "[", "]") { """{"type":"blob","path":"$it"}""" }}}""")
            "commits" -> if (path.size > 4) {
                val item = repo.commits.values.find { it.sha.startsWith(path[4]) } ?: return error(404)
                FakeDrive.json("""{"sha":"${item.sha}","files":${item.files.entries.show()}}""")
            } else {
                if (repo.commits.isEmpty()) return error(409)
                val all = repo.reach(repo.branches.getValue(query("sha")!!)).map(repo.commits::getValue).sortedByDescending { it.at }
                val since = query("since")?.let(Instant::parse)
                val until = query("until")?.let(Instant::parse)
                FakeDrive.json(all.filter { (since == null || Instant.parse(it.at) >= since) && (until == null || Instant.parse(it.at) <= until) }.page().joinToString(",", "[", "]") { it.show() })
            }
            "compare" -> {
                val (from, to) = path[4].split("...")
                if (from !in repo.commits) return error(404)
                val new = (repo.reach(to) - repo.reach(from)).map(repo.commits::getValue).sortedBy { it.at }
                val files = if (page > 1) emptyList() else new.flatMap { it.files.entries }
                FakeDrive.json("""{"commits":${new.page().joinToString(",", "[", "]") { it.show() }},"files":${files.show()}}""")
            }
            else -> error(404)
        }
    }

    private fun Collection<Map.Entry<String, String>>.show() = joinToString(",", "[", "]") {
        """{"filename":"${it.key}","additions":${it.value.lines().size},"deletions":0,"patch":${JsonPrimitive("@@ -0,0 +1 @@\n" + it.value.lines().joinToString("\n") { line -> "+$line" })}}"""
    }

    private fun Item.show() = """{"sha":"$sha","author":{"login":"${if (bot) "github-actions[bot]" else "tester"}","type":"${if (bot) "Bot" else "User"}"},
        "commit":{"message":${JsonPrimitive(message)},"author":{"name":"t","email":"t@example.com"},"committer":{"date":"$at"}},"parents":${parents.joinToString(",", "[", "]") { """{"sha":"$it"}""" }}}"""

    companion object {
        fun error(status: Int, vararg headers: Pair<String, String>) =
            MockResponse.Builder().code(status).body("""{"message":"no"}""").apply { headers.forEach { (k, v) -> addHeader(k, v) } }.build()
    }
}
