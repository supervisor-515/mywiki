package com.supervisor515.mywiki.core.github

import com.supervisor515.mywiki.core.FakeGitHub
import com.supervisor515.mywiki.core.wiki.Wiki
import com.supervisor515.mywiki.core.wiki.WikiFile
import com.supervisor515.mywiki.core.wiki.importAll
import com.supervisor515.mywiki.core.wiki.saveMemo
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private val SEOUL = ZoneId.of("Asia/Seoul")

class CommitLogTest {
    private val server = FakeGitHub()
    @After fun close() = server.close()

    private fun hub(token: String = server.token) = GitHub(OkHttpClient(), token, server.url)
    private val start = Instant.parse("2026-12-12T15:00:00Z").toEpochMilli()

    private fun collect(seen: Seen? = null, known: (Commit) -> Boolean = { false }) = runBlocking {
        val hub = hub()
        hub.collect(hub.repos().first(), seen, start, SEOUL, known)
    }

    private fun duty() = server.repo("duty").apply {
        commit("aaaaaaa1", "2026-12-01T03:00:00Z", "첫 화면")
        commit("aaaaaaa2", "2026-12-20T16:30:00Z", "v2.0 근무표 다시 만들기\n\n## 까닭\n손으로 고치기 번거로웠다.\n\nCo-Authored-By: Bot <a@b.c>\nClaude-Session: https://claude.ai/code/x",
            files = mapOf("README.md" to "# 근무표\n이제 두 명씩 뽑는다", "app.js" to "a\nb\nc"))
    }

    @Test fun `멈춘 날 뒤의 커밋을 모아 적고, 다음에는 새것만 본다`() {
        val repo = duty()
        val first = collect()
        val text = first.text!!
        assertEquals("tester/duty", commitRepo(text))
        assertEquals(1, first.commits)
        assertTrue(text, "- 2026-12-21 aaaaaaa v2.0 근무표 다시 만들기\n  까닭\n  손으로 고치기 번거로웠다." in text)
        assertTrue(text, "- app.js (+3 -0)" in text && text.endsWith("[README에 새로 쓴 글]\n근무표\n이제 두 명씩 뽑는다"))
        assertFalse(text, "첫 화면" in text || "Co-Authored" in text || "claude.ai" in text || "a@b.c" in text)

        assertNull(collect(first.seen).text)
        repo.commit("bbbbbbb1", "2026-12-22T03:00:00Z", "글꼴 바꿈")
        val next = collect(first.seen)
        assertTrue("글꼴 바꿈" in next.text!! && "v2.0" !in next.text)
    }

    @Test fun `합치지 않은 브랜치도 보고, 합친 뒤에 되풀이하지 않는다`() {
        val repo = duty()
        repo.commit("ccccccc1", "2026-12-21T03:00:00Z", "위젯 만들기", "claude/widget")
        val first = collect()
        assertTrue(first.text!!, "[아직 합치지 않은 브랜치 claude/widget]\n- 2026-12-21 ccccccc 위젯 만들기" in first.text)
        repo.commit("ccccccc2", "2026-12-22T03:00:00Z", "위젯 색", "claude/widget")
        repo.commit("ddddddd1", "2026-12-23T03:00:00Z", "Merge pull request #3", merge = "claude/widget")
        // 합친 커밋은 날짜가 앞서도 놓치지 않는다. 전에 적은 것은 위키에 있으므로 뺀다.
        val wiki = Wiki().let { it + it.saveMemo(first.text, emptyList(), 0) }
        repo.commits.remove("x")
        val next = collect(first.seen) { it.sha.startsWith("ccccccc1") && wiki.knows()(it) }
        assertTrue(next.text!!, "위젯 색" in next.text && "위젯 만들기" !in next.text && "합치기 커밋 1개" in next.text)
    }

    @Test fun `자동 커밋은 세기만 한다`() {
        val repo = duty()
        val seen = collect().seen
        repeat(6) { repo.commit("e${it}eeeee", "2026-12-2${it + 1}T03:00:00Z", "자동 배정 2026-12-2${it + 1}") }
        repo.commit("fffffff1", "2026-12-28T03:00:00Z", "배정표 저장", bot = true)
        val quiet = collect(seen)
        assertNull(quiet.text)
        assertEquals(7, quiet.seen.auto)
        repo.commit("abcdef01", "2026-12-29T03:00:00Z", "규칙 고침")
        val next = collect(quiet.seen)
        assertEquals(1, next.commits)
        assertTrue(next.text!!, "커밋: 1개 (자동 커밋 7개는 따로)" in next.text)
    }

    @Test fun `덮어쓴 브랜치와 새 리포와 빈 리포도 읽는다`() {
        val repo = server.repo("fresh")
        assertNull(runBlocking { hub().collect(hub().repos().single(), null, start, SEOUL) { false } }.text)
        repo.commit("aaaaaaa1", "2026-12-14T03:00:00Z", "시작")
        assertEquals(1, collect().commits)
        repo.commit("aaaaaaa2", "2026-12-15T03:00:00Z", "다음")
        assertEquals(2, collect(Seen("", mapOf("main" to "9".repeat(40)))).commits)
    }

    @Test fun `커밋이 많아도 메모가 끝없이 길어지지 않는다`() {
        val repo = server.repo("many")
        repeat(250) { repo.commit("%07x".format(0xa000000 + it), Instant.ofEpochMilli(start + it * 60_000L).toString(), "${('가' + it)}${('각' + it * 3)} 기능 ${"설명".repeat(20)}\n\n${"자세한 말. ".repeat(200)}") }
        val done = collect()
        assertEquals(250, done.commits)
        assertTrue("${done.text!!.length}", done.text.length < 30_000)
    }

    @Test fun `고른 커밋과 파일만 보여 주고 비밀은 가린다`() {
        val repo = server.repo("app")
        repo.commit("a1aaaaa", "2026-12-14T03:00:00Z", "fix", files = mapOf(
            "rule.js" to "const pair = 2 // 두 명씩\nconst apiKey = \"abcd1234efgh\"\nconst mail = 'me@example.com'",
            ".env" to "KEY=verysecret", "people.json" to "[\"홍길동\"]", "src/a b.js" to "hello 010-1234-5678",
        ))
        val text = runBlocking {
            hub().look("tester/app", listOf(Want("commit", "a1aaaaa"), Want("file", path = "src/a b.js"), Want("file", path = "config/secrets.yml"), Want("file", path = "../../other/contents/x"), Want("list"), Want("commit", "b2bbbbb"), Want("commit", "../x")))
        }
        assertTrue(text, "두 명씩" in text && "src/a b.js" in text && "(없음)" in text && "커밋 번호가 아님" in text)
        for (hidden in listOf("abcd1234efgh", "me@example.com", "verysecret", "홍길동", "010-1234")) assertFalse(hidden, hidden in text)
        assertTrue("다른 리포로 벗어나지 않는다", server.asked.all { it.startsWith("repos/tester/app/") })
        assertFalse(server.asked.any { "secrets" in it })
        assertFalse("ghp_" + "a1".repeat(10) in withoutSecrets("x ghp_" + "a1".repeat(10)))
    }

    @Test fun `설명이 없는 커밋이 있는지 안다`() {
        duty()
        assertFalse(isThin(collect().text!!))
        server.repos[0].commit("bbbbbbb1", "2026-12-22T03:00:00Z", "fix")
        val text = collect().text!!
        assertTrue(isThin(text))
        assertEquals(setOf("aaaaaaa", "bbbbbbb"), commitsIn(text))
        assertFalse(isThin("$text\n\n$LOOKED\n- 봄"))
    }

    @Test fun `문제마다 까닭을 가른다`() {
        duty()
        fun kind(block: suspend () -> Unit) = assertThrows(GitHubProblem::class.java) { runBlocking { block() } }.kind
        assertEquals(GitHubProblem.Kind.TOKEN, kind { hub("wrong").owner() })
        server.before = { FakeGitHub.error(403, "x-ratelimit-remaining" to "0") }
        assertEquals(GitHubProblem.Kind.TEMPORARY, kind { hub().repos() })
        server.before = { FakeGitHub.error(403) }
        assertEquals(GitHubProblem.Kind.FORBIDDEN, kind { hub().repos() })
        server.before = { null }
        assertEquals(Owner("tester", Instant.parse("2027-12-24T05:50:00Z").toEpochMilli()), runBlocking { hub().owner() })
    }

    @Test fun `리포를 다루는 문서와 마지막 기록을 찾는다`() {
        val wiki = Wiki().let {
            it + it.importAll(
                listOf(
                    WikiFile("dev.md", "# 만든 것들\n\n## 목록\n\n[근무표](https://github.com/tester/duty) 2026-12-13, [일기](https://github.com/tester/diary), [게임](https://github.com/tester/game) 2027-03-01\n"),
                    WikiFile("dev/duty.md", "# 근무표 만들기\n\n## 기록\n\n[리포](https://github.com/tester/duty) `1a2b3c4` 2026-12-11\n"),
                    WikiFile("trip.md", "# 여행\n\n## 날짜\n\n2026-12-20에 다녀왔다.\n"),
                ), 0,
            ).change
        }
        assertEquals("근무표 만들기", wiki.docOf("tester/duty")?.title)
        assertNull(wiki.docOf("tester/none"))
        assertEquals(LocalDate.parse("2026-12-13"), wiki.lastRecorded(LocalDate.parse("2026-12-25")))
        assertTrue(wiki.knows()(Commit("1a2b3c4" + "0".repeat(33), 0, "", merge = false, auto = false)))
    }
}
