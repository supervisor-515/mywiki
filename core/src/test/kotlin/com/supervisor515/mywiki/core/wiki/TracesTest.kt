package com.supervisor515.mywiki.core.wiki

import com.supervisor515.mywiki.core.ai.Answer
import com.supervisor515.mywiki.core.tidy.untangle
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TracesTest {
    private val files = listOf(
        "w/INDEX.md" to "# 전체 목차\n\n전체를 묶는 글이다.\n\n- [일정](plan.md)\n- 급하게 적어 둔 비밀번호 힌트는 고양이 이름이다.\n- [휴가](trip.md)",
        "w/plan.md" to "# 일정\n\n> 상위 문서: [전체 목차](INDEX.md)\n\n## 개요\n3월에 휴가를 썼고, 자세한 건 [전체 목차](INDEX.md)에 있다. 다음은 5월이다.\n\n일정에 대한 내용은 INDEX.md에 있다.\n\n" +
            "## 같이 보기\n- [전체 목차](INDEX.md)\n\n## 표\n| 문서 | 뜻 |\n|---|---|\n| [전체 목차](INDEX.md) | 모두 묶음 |\n| [휴가](trip.md) | 쉰 날 |",
        "w/trip.md" to "# 휴가\n\n> 상위 문서: [전체 목차](INDEX.md)\n\n- [전체 목차](INDEX.md), [일정](plan.md)\n- 처음에는 INDEX에 임시로 적어 두고 관리했다.\n- INDEX라는 낱말은 그냥 나온 말이다.",
    ).map { WikiFile(it.first, it.second) }
    private val wiki = Wiki().let { it + it.importAll(files, 0).change }
    private val index = wiki.find("전체 목차")!!

    private fun Wiki.body(title: String) = find(title)!!.content.body

    @Test fun `가리키던 곳을 모두 치우고 한 번에 되돌린다`() {
        assertEquals(index.id, wiki.find("일정")!!.parentId)
        val traces = wiki.traces("전체 목차")
        assertEquals(2, traces.links)
        assertEquals(2, traces.children.size)
        assertEquals(
            listOf("3월에 휴가를 썼고, 자세한 건 [[w|전체 목차]]에 있다.", "일정에 대한 내용은 INDEX.md에 있다.", "| [[w|전체 목차]] | 모두 묶음 |", "처음에는 INDEX에 임시로 적어 두고 관리했다."),
            traces.asks.map { it.core },
        )
        val (mixed, pointer, row) = traces.asks
        val change = wiki.retire("전체 목차", mapOf(mixed to Fix.Rewrite("3월에 휴가를 썼다."), pointer to Fix.Remove, row to Fix.Remove), 1)!!
        val after = wiki + change
        assertNull(after.find("전체 목차"))
        assertEquals(emptyList<Any>(), after.missing)
        assertTrue(after.documents.all { it.parentId == null })
        val ref = "[^${wiki.find("일정")!!.memoIds.single()}]"
        assertTrue(ref in after.body("일정"))
        assertEquals("## 개요\n3월에 휴가를 썼다. 다음은 5월이다.\n## 표\n| 문서 | 뜻 |\n|---|---|\n| [[휴가]] | 쉰 날 |", after.body("일정").replace(ref, "").replace("[[trip|", "[[").replace(Regex("\n{2,}"), "\n").trim())
        assertTrue("- [[plan|일정]]" in after.body("휴가") && "처음에는 INDEX에 임시로" in after.body("휴가"))

        val before = change.undo!!.revisions.keys.map(wiki.byId::getValue).associate { it.id to Revision(it.id, it.rev, 0, Editor.ME, "", 0, it.content) }
        val back = after + after.undo(change.undo, before, 2)
        for (doc in wiki.documents) {
            assertEquals(doc.content, back.byId.getValue(doc.id).content)
            assertEquals(doc.parentId, back.byId.getValue(doc.id).parentId)
            assertEquals(false, back.byId.getValue(doc.id).gone)
        }
    }

    @Test fun `이미 지운 문서도 치울 수 있고 고르지 않으면 글자는 남는다`() {
        val gone = wiki + wiki.delete(index.id, 1)
        // 파일 이름으로 남은 링크로도 찾는다.
        val after = gone + gone.retire("w", emptyMap(), 2)!!
        assertEquals(emptyList<Any>(), after.missing)
        assertTrue("자세한 건 전체 목차에 있다." in after.body("일정"))
        assertTrue(after.documents.all { it.parentId == null })
        assertNull(after.retire("전체 목차", emptyMap(), 3))
    }

    @Test fun `다른 문서로 돌린다`() {
        val to = wiki.find("일정")!!.id
        val after = wiki + wiki.redirect("전체 목차", to, 1)
        assertEquals(to, after.find("전체 목차")!!.id)
        assertEquals(emptyList<Any>(), after.missing)
        assertNull(after.byId.getValue(to).parentId)
        assertEquals(to, after.find("휴가")!!.parentId)
        assertEquals(wiki.body("휴가"), after.body("휴가"))
    }

    @Test fun `이름표가 붙은 링크 줄에서는 그 링크만 빠진다`() {
        val lines = listOf("상위 문서: [[목차]] · [[가]] · 허브: [[나]]", "> 상위 문서: [[가]] · 허브: [[목차]]", "관련 문서: [[목차]]", "켜는 법은 server/README.md에 적었다.")
        val files = listOf(WikiFile("w/목차.md", "# 목차\n\n글"), WikiFile("w/다.md", "# 다\n\n앞글\n\n" + lines.joinToString("\n\n")))
        val old = Wiki().let { it + it.importAll(files, 0).change }
        assertEquals(emptyList<Trace>(), old.traces("목차").asks)
        val body = (old + old.retire("목차", emptyMap(), 1)!!).body("다")
        assertEquals(
            listOf("앞글", "상위 문서: [[가]] · 허브: [[나]]", "> 상위 문서: [[가]]", lines[3]),
            REF.replace(body, "").lines().filter(String::isNotBlank).map(String::trim),
        )
    }

    @Test fun `지울 문서에만 있는 내용을 찾는다`() {
        assertEquals(listOf("전체를 묶는 글이다.", "급하게 적어 둔 비밀번호 힌트는 고양이 이름이다."), wiki.onlyIn(index))
    }

    @Test fun `AI는 문장만 보고 고르고 내용을 잃는 답은 받지 않는다`() = runBlocking {
        val traces = wiki.traces("전체 목차")
        var sent = ""
        val fixes = untangle(wiki, traces) { prompt ->
            sent = prompt.input
            Answer("""{"fixes":[{"id":1,"action":"remove","text":""},{"id":2,"action":"remove","text":""},{"id":3,"action":"rewrite","text":"| 모두 묶음 |"},{"id":4,"action":"keep","text":""},{"id":9,"action":"remove","text":""}]}""", null)
        }
        assertTrue("쉰 날" in sent && "비밀번호" !in sent)
        // 1번은 "3월"을 잃고, 3번은 칸 수가 달라 받지 않는다.
        assertEquals(mapOf(traces.asks[1] to Fix.Remove, traces.asks[3] to null), fixes)
        val good = untangle(wiki, traces) { Answer("""{"fixes":[{"id":1,"action":"rewrite","text":"3월에 휴가를 썼다."}]}""", null) }
        assertEquals(mapOf(traces.asks[0] to Fix.Rewrite("3월에 휴가를 썼다.")), good)
    }
}
