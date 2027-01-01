package com.supervisor515.mywiki.core.wiki

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.ZoneId
import java.util.zip.ZipInputStream
import kotlin.random.Random

private val SEOUL = ZoneId.of("Asia/Seoul")

/** 폰의 저장소처럼 바뀐 것을 차곡차곡 쌓는다. */
private class Desk {
    var wiki = Wiki()
    val revisions = LinkedHashMap<Pair<Long, Int>, Revision>()
    var now = 1_000_000_000_000

    fun apply(change: Change?): Undo? {
        change ?: return null
        change.revisions.forEach { check(revisions.put(it.docId to it.n, it) == null) { "판을 덮어썼다" } }
        wiki += change
        now += 60_000
        return change.undo
    }

    fun memo(text: String, photos: List<String> = emptyList()): Memo {
        apply(wiki.saveMemo(text, photos, now))
        return wiki.memos.first()
    }

    fun write(title: String, text: String) = apply(wiki.place(memo(text), title, now))
    fun undo(undo: Undo) =
        apply(wiki.undo(undo, undo.revisions.mapNotNull { (id, n) -> revisions[id to n - 1] }.associateBy { it.docId }, now))

    fun doc(title: String) = wiki.find(title)!!
    fun archive() = Archive(wiki.byId.values.toList(), revisions.values.toList(), wiki.memoById.values.toList(), wiki.redirects, wiki.categories.values.toList())
}

class EditsTest {
    private val desk = Desk()

    @Test fun `메모를 새 문서와 있는 문서에 쓴 그대로 넣는다`() {
        val memo = desk.memo("묵은지 반 포기\n## 제목 아님\n[^9] 각주 아님", listOf("a.jpg"))
        assertEquals(listOf(memo), desk.wiki.waiting)
        desk.apply(desk.wiki.place(memo, " 김치\n찌개 ", desk.now))
        assertEquals(
            "## 개요\n묵은지 반 포기[^1]\n제목 아님[^1]\n[9] 각주 아님[^1]\n![사진](photo:a.jpg)",
            desk.doc("김치 찌개").content.body,
        )
        assertTrue(desk.wiki.waiting.isEmpty())
        desk.write("김치 찌개", "- 40분 끓임")
        desk.write("김치 찌개", "참치는 별로")
        assertTrue(desk.doc("김치 찌개").content.body.endsWith("## 새로 보탠 내용\n- 40분 끓임[^2]\n- 참치는 별로[^3]"))
        assertEquals("묵은지 반 포기\n## 제목 아님\n[^9] 각주 아님", desk.wiki.memoById.getValue(1).text)
        assertEquals(listOf(1L, 2L, 3L), desk.doc("김치 찌개").memoIds)
    }

    @Test fun `고친 문장만 새 메모로 남고 각주가 붙는다`() {
        desk.write("김치찌개", "묵은지를 넣는다. 40분 끓인다.")
        desk.write("김치찌개", "[[묵은지]]")
        val doc = desk.doc("김치찌개")
        assertEquals("묵은지를 넣는다. 40분 끓인다.", doc.editable(0))
        desk.apply(desk.wiki.edit(doc.id, doc.rev, 0, "묵은지를 넣는다. 50분 끓인다. ~~오래도 끓인다~~\n[[앞다리살]] · [[쌀뜨물]]", desk.now))
        assertEquals(
            "묵은지를 넣는다. 50분 끓인다.[^1][^3] ~~오래도 끓인다~~\n[[앞다리살]] · [[쌀뜨물]]",
            desk.doc("김치찌개").sections[0].lines.joinToString("\n"),
        )
        assertEquals("50분 끓인다.", desk.wiki.memos.first().text)
        assertEquals("‘개요’ 단락 고침", desk.revisions.values.last().summary)
    }

    @Test fun `숨긴 메모 표시는 고친 뒤에도 남는다`() {
        val body = "## 표\n| 날 | 값 |\n|---|---|\n| 1일 | 600m[^1] |\n| 2일 | 700m[^2] |\n같은 줄이다.[^1]\n같은 줄이다.[^2]\n[^1]마지막 문장[^주1]이다.[^1] 뒤 문장이다.[^2]\n[^주1]: 설명"
        repeat(2) { desk.memo("메모 $it") }
        desk.apply(desk.wiki.create("기록", Editor.AI, "", Content(body = body), desk.now))
        val doc = desk.doc("기록")
        for (section in listOf(null, 0)) assertTrue(!Regex("""\[\^\d""").containsMatchIn(doc.editable(section)))
        fun edit(section: Int?, change: (String) -> String) = (desk.wiki + desk.wiki.edit(doc.id, doc.rev, section, change(doc.editable(section)), desk.now)!!).find("기록")!!.content.body

        // 표의 한 칸을 고치면 옛 메모와 새 메모가 함께 남고, 나머지는 글자 하나 바뀌지 않는다.
        for (section in listOf(null, 0)) assertEquals(body.replace("700m[^2]", "750m[^2][^3]"), edit(section) { it.replace("700m", "750m") })
        // 줄을 옮기거나 지워도 저마다의 표시를 따라간다.
        val moved = edit(0) { text -> text.split('\n').let { it.filterNot { line -> "2일" in line || "1일" in line } + "| 1일 | 600m |" }.joinToString("\n") }
        assertTrue(moved.endsWith("| 1일 | 600m[^1] |") && "같은 줄이다.[^1]\n같은 줄이다.[^2]\n" in moved && "700m" !in moved)
        // 한 문장만 고치면 그 줄의 다른 문장은 원래 표시를 지킨다.
        assertTrue("뒤 문장이 아니다.[^2][^3]" in edit(0) { it.replace("뒤 문장이다", "뒤 문장이 아니다") })
        assertEquals(listOf("주1" to "설명"), doc.footnotes)
    }

    @Test fun `손으로 쓴 각주는 메모 번호와 섞이지 않는다`() {
        desk.write("커피", "산미가 좋다.")
        val doc = desk.doc("커피")
        desk.apply(desk.wiki.edit(doc.id, doc.rev, 0, "산미[^1]가 좋다.[^2] 고소하다[^주1].\n[^1]: 신맛이다.\n[^주1]: 견과 맛이다.", desk.now))
        val now = desk.doc("커피")
        assertEquals(listOf("주2" to "신맛이다.", "주1" to "견과 맛이다."), now.footnotes)
        assertTrue("[^2]가" !in now.content.body && now.content.body.lines().any { it == "[^주2]: 신맛이다." })
        // 버튼은 쓰지 않는 이름을 고르고, 같은 단락의 끝에 설명 줄을 만든다.
        val (text, at) = "가나\n## 다음\n글[^주1]".withFootnote(1, 1, "[^주2]")
        assertEquals("가[^주3]나\n[^주3]: \n## 다음\n글[^주1]", text)
        assertEquals("\n## 다음", text.substring(at).take(6))
    }

    @Test fun `고쳐서 다시 올린 문서는 새 글로 바뀌고 메모로 보탠 것만 남는다`() {
        fun file(price: String, more: String = "") = "# 공유기\n| 항목 | 내용 |\n|---|---|\n| 가격 | $price |\n## 개요\n$price 짜리다.\n## 기록\n| 날 | 속도 |\n|---|---|\n| 1일 | 90Mbps |$more\n## 옛 단락\n지울 글이다."
        desk.write("공유기", file("7만 원"))
        assertEquals(listOf(InfoRow("가격", "7만 원")), desk.doc("공유기").content.info)
        val id = desk.memo("2일 80Mbps").id
        fun add(change: (String) -> String) {
            val doc = desk.doc("공유기")
            desk.apply(Change(documents = listOf(doc.copy(content = doc.content.copy(info = doc.content.info + InfoRow("색", "흰색"), body = change(doc.content.body))))))
        }
        add { it.replace("| 1일 | 90Mbps |", "| 1일 | 90Mbps |\n| 2일 | 80Mbps[^$id] |") + "\n## 새로 보탠 내용\n- 안방에서 끊김[^$id]" }
        desk.write("공유기", file("5만 원").replace("## 옛 단락\n지울 글이다.", "끝이다."))
        val doc = desk.doc("공유기")
        assertEquals(listOf("개요", "기록", "새로 보탠 내용"), doc.sections.map { it.title }.filter(String::isNotEmpty))
        assertTrue("| 1일 | 90Mbps |\n| 2일 | 80Mbps[^$id] |\n끝이다." in doc.content.body)
        assertTrue("7만" !in doc.content.body && "지울 글" !in doc.content.body && "- 안방에서 끊김[^$id]" in doc.content.body)
        assertEquals(listOf(InfoRow("가격", "5만 원"), InfoRow("색", "흰색")), doc.content.info)
        // 올린 적이 없는 문서에는 뒤에 붙인다.
        desk.write("메모로 쓴 것", "직접 쓴 글이다.")
        desk.write("메모로 쓴 것", file("5만 원"))
        assertTrue(desk.doc("메모로 쓴 것").content.body.let { it.indexOf("직접 쓴 글이다") in 0 until it.indexOf("짜리다") })
    }

    @Test fun `고친 것이 없으면 판을 만들지 않고, 그 사이 바뀌었으면 거절한다`() {
        desk.write("강릉", "KTX로 감")
        val doc = desk.doc("강릉")
        assertNull(desk.wiki.edit(doc.id, doc.rev, null, doc.editable(null), desk.now))
        desk.write("강릉", "커피")
        val refused = assertThrows(EditRefused::class.java) { desk.wiki.edit(doc.id, doc.rev, null, "다름", desk.now) }
        assertEquals(EditRefused.Reason.CHANGED_MEANWHILE, refused.reason)
    }

    @Test fun `제목을 바꾸면 옛 제목이 넘겨주기가 되고 취소할 수 있다`() {
        desk.write("김치찌개", "묵은지")
        desk.write("요리", "[[김치찌개]]")
        val undo = desk.apply(desk.wiki.rename(1, "묵은지찌개", desk.now))!!
        assertEquals("묵은지찌개", desk.wiki.find("김치찌개")!!.title)
        assertEquals(listOf("요리"), desk.wiki.linksTo(desk.doc("묵은지찌개")).map { it.title })
        assertThrows(EditRefused::class.java) { desk.wiki.rename(1, "요리", desk.now) }
        val redo = desk.undo(undo)!!
        assertEquals("김치찌개", desk.wiki.byId.getValue(1).title)
        assertTrue(desk.wiki.redirects.isEmpty())
        desk.undo(redo)
        assertEquals("묵은지찌개", desk.wiki.find("김치찌개")!!.title)
    }

    @Test fun `새로 만든 문서를 취소하면 메모는 다시 대기한다`() {
        val undo = desk.write("팥죽", "새알심이 컸음")!!
        val redo = desk.undo(undo)!!
        assertNull(desk.wiki.find("팥죽"))
        assertEquals(1, desk.wiki.waiting.size)
        assertEquals(EditRefused.Reason.CHANGED_MEANWHILE, assertThrows(EditRefused::class.java) { desk.undo(undo) }.reason)
        desk.undo(redo)
        assertNotNull(desk.wiki.find("팥죽"))
        assertTrue(desk.wiki.waiting.isEmpty())
    }

    @Test fun `지운 문서와 같은 제목으로 쓰면 같은 역사를 잇는다`() {
        desk.write("팥죽", "첫 글")
        desk.apply(desk.wiki.delete(1, desk.now))
        assertNull(desk.wiki.find("팥죽"))
        desk.write("팥죽", "둘째 글")
        assertEquals(1L, desk.doc("팥죽").id)
        assertEquals(3, desk.doc("팥죽").rev)
        assertEquals("## 개요\n둘째 글[^2]", desk.doc("팥죽").content.body)
        assertEquals(listOf(5, -5, 6), desk.revisions.values.map { it.delta })
    }

    @Test fun `분류를 고치면 없던 분류가 생기고 하위 분류까지 센다`() {
        desk.write("김치찌개", "가")
        desk.write("파전", "나")
        desk.apply(Change(categories = listOf(Category("요리"), Category("찌개", "요리"))))
        desk.apply(desk.wiki.setCategories(1, listOf("찌개", "요리"), desk.now))
        assertEquals(1, desk.wiki.countIn("요리"))
        desk.apply(desk.wiki.setCategories(2, listOf("전"), desk.now))
        assertEquals(setOf("요리", "찌개", "전"), desk.wiki.categories.keys)
        assertTrue(desk.wiki.uncategorized.isEmpty())
    }

    @Test fun `너무 긴 글은 저장하기 전에 거절한다`() {
        assertThrows(EditRefused::class.java) { desk.memo("가".repeat(MAX_TEXT + 1)) }
        desk.write("긴 글", "가".repeat(MAX_TEXT - 100))
        assertThrows(EditRefused::class.java) { desk.write("긴 글", "나".repeat(200)) }
        assertEquals("거절한 글도 메모로는 남는다", 2, desk.wiki.memos.size)
    }

    /** 무엇을 어떤 순서로 하든 판과 메모가 사라지지 않고, 취소는 정확히 앞 상태로 돌아간다. */
    @Test fun `무작위로 고치고 되돌려도 어긋나지 않는다`() {
        repeat(150) { seed ->
            val random = Random(seed)
            val desk = Desk()
            val titles = listOf("가", "나", "다", "라", "마")
            var undo: Undo? = null
            var before: Wiki? = null
            val written = HashMap<Long, String>()
            repeat(80) {
                val wiki = desk.wiki
                val doc = wiki.documents.randomOrNull(random)
                val wasUndo = undo
                val target = before
                try {
                    var next: Undo? = null
                    when (random.nextInt(9)) {
                        0, 1 -> {
                            val memo = desk.memo("글 $it. [[${titles.random(random)}]] 다음.\n- 목록 ~~농담~~")
                            before = desk.wiki
                            next = desk.apply(desk.wiki.place(memo, titles.random(random), desk.now))
                        }
                        2 -> doc?.let { d ->
                            before = wiki
                            val section = d.sections.indices.toList().plus(null).random(random)
                            next = desk.apply(wiki.edit(d.id, d.rev, section, d.editable(section) + "\n고침 $it.\n### 하위 $it", desk.now))
                        }
                        3 -> doc?.let { d -> before = wiki; next = desk.apply(wiki.rename(d.id, titles.random(random), desk.now)) }
                        4 -> doc?.let { d -> before = wiki; next = desk.apply(wiki.delete(d.id, desk.now)) }
                        5 -> wiki.byId.values.randomOrNull(random)?.let { d ->
                            before = wiki
                            next = desk.apply(wiki.revert(d.id, desk.revisions[d.id to random.nextInt(d.rev + 1)], desk.now))
                        }
                        6 -> doc?.let { d -> before = wiki; next = desk.apply(wiki.setCategories(d.id, listOf("분류${random.nextInt(3)}"), desk.now)) }
                        else -> if (wasUndo != null && target != null) {
                            before = wiki
                            next = desk.undo(wasUndo)
                            for (id in wasUndo.revisions.keys) {
                                val restored = desk.wiki.byId.getValue(id)
                                val old = target.byId[id]
                                assertEquals(old?.gone ?: true, restored.gone)
                                if (old != null) assertEquals(old.title to old.content, restored.title to restored.content)
                            }
                            assertEquals(target.redirects, desk.wiki.redirects)
                            assertEquals(target.waiting, desk.wiki.waiting)
                        }
                    }
                    undo = next
                } catch (_: EditRefused) {
                    undo = null
                }
                check(desk, written)
            }
            assertEquals(desk.archive(), Archive.parse(manifestOf(desk.archive())))
        }
    }

    private fun check(desk: Desk, written: HashMap<Long, String>) {
        val docs = desk.wiki.byId.values
        assertEquals("제목이 겹친다", docs.size, docs.map { it.title }.toSet().size)
        for (doc in docs) {
            val revisions = (1..doc.rev).map { desk.revisions.getValue(doc.id to it) }
            assertEquals(doc.content, revisions.last().content)
            assertEquals(doc.gone, revisions.last().gone)
            assertEquals("증감을 더하면 지금 크기다", if (doc.gone) 0 else doc.content.size, revisions.sumOf { it.delta })
            assertTrue("근거 없는 각주", desk.wiki.memoById.keys.containsAll(doc.memoIds))
        }
        desk.wiki.memos.forEach { assertEquals(written.getOrPut(it.id) { it.text }, it.text) }
        assertEquals(written.size, desk.wiki.memos.size)
    }

    @Test fun `내보낸 파일은 앱 없이도 읽을 수 있다`() {
        desk.write("AC/DC", "공연 봄\n둘째 줄")
        desk.write("ac/dc", "대소문자만 다름")
        desk.apply(desk.wiki.place(desk.memo("사진", listOf("p.jpg", "none.jpg")), "AC/DC", desk.now))
        val files = unzip(desk.archive()) { if (it == "p.jpg") ByteArrayInputStream(byteArrayOf(1, 2)) else null }
        assertEquals(setOf("manifest.json", "문서/AC_DC.md", "문서/ac_dc (2).md", "내 메모.md", "사진/p.jpg", "끝"), files.keys)
        assertEquals(
            """
            # AC/DC

            ## 개요

            공연 봄

            둘째 줄

            ## 새로 보탠 내용

            - 사진

            ![사진](../사진/p.jpg)

            ![사진](../사진/none.jpg)
            """.trimIndent() + "\n",
            files.getValue("문서/AC_DC.md").decodeToString(),
        )
        assertTrue("공연 봄\n둘째 줄" in files.getValue("내 메모.md").decodeToString())
    }

    private fun manifestOf(archive: Archive) = unzip(archive) { null }.getValue("manifest.json").decodeToString()

    private fun unzip(archive: Archive, photo: (String) -> ByteArrayInputStream?): Map<String, ByteArray> {
        val bytes = ByteArrayOutputStream().also { archive.writeTo(it, SEOUL, photo) }.toByteArray()
        val zip = ZipInputStream(ByteArrayInputStream(bytes))
        return generateSequence { zip.nextEntry }.associate { it.name to zip.readBytes() }
    }
}

class SearchTest {
    private val desk = Desk().apply {
        write("김치찌개", "묵은지 반 포기. [[쌀뜨물]]을 넣음")
        write("TCP 연결", "SYN, SYN-ACK. [[쌀뜨물]] [[앞다리살]]")
        write("강릉", "초당순두부를 먹으려고 40분을 기다렸다")
        apply(Change(redirects = mapOf("초당순두부" to 3L)))
    }

    @Test fun `초성, 띄어쓰기, 대소문자와 상관없이 제목을 찾는다`() {
        assertEquals("김치찌개", desk.wiki.search("ㄱㅊㅉㄱ").titles.single().title)
        assertEquals("TCP 연결", desk.wiki.search("tcp연").titles.single().title)
        val alias = desk.wiki.search("초당").titles.single()
        assertEquals("초당순두부" to "강릉", alias.title to alias.doc.title)
        assertTrue(desk.wiki.search("없는말").isEmpty)
    }

    @Test fun `본문과 메모에서 찾은 자리를 짚는다`() {
        val results = desk.wiki.search("syn-ack")
        assertEquals("SYN-ACK", results.bodies.single().let { it.snippet.substring(it.match) })
        assertEquals("SYN-ACK", results.memos.single().let { it.snippet.substring(it.match) })
    }

    @Test fun `없는 문서는 많이 언급한 것부터`() =
        assertEquals(listOf("쌀뜨물" to 2, "앞다리살" to 1), desk.wiki.missing)

    @Test fun `대문은 하루 동안 그대로다`() {
        val today = LocalDate.of(2002, 9, 9)
        val page = desk.wiki.frontPage(today, SEOUL)
        assertEquals(page, desk.wiki.frontPage(today, SEOUL))
        assertEquals(3, page.onThisDay.size)
        assertTrue(desk.wiki.frontPage(today.plusDays(1), SEOUL).onThisDay.isEmpty())
        assertTrue("시킨 말은 보이지 않는다", desk.wiki.frontPage(today, SEOUL, page.onThisDay.mapTo(HashSet()) { it.id }).onThisDay.isEmpty())
    }

    @Test fun `문서 5천 개에서도 바로 찾는다`() {
        val words = "김치 묵은지 바다 커피 자전거 산책 여름 겨울 도서관 연결 순두부 노을 기차 시장 저녁".split(' ')
        val random = Random(3)
        val docs = (1L..5000).map { id ->
            val body = (1..12).joinToString("\n") { "## 단락 $it\n" + List(12) { words.random(random) }.joinToString(" ") + " [[${words.random(random)} ${random.nextInt(6000)}]].[^$id]" }
            Document(id, "${words.random(random)} $id", Content(listOf("분류${id % 40}"), body = body), 1, id)
        }
        val memos = (1L..5000).map { Memo(it, it, List(30) { words.random(random) }.joinToString(" ")) }
        var wiki = Wiki(docs, memos)
        wiki.search("준비")
        fun time(block: () -> Unit) = List(5) { val t = System.nanoTime(); block(); (System.nanoTime() - t) / 1e6 }.min()
        val search = time { wiki.search("노을 기차 시장 저녁 산책") }
        val change = time { wiki += Change(documents = listOf(docs[7].copy(rev = 2))) }
        println("검색 ${search}ms, 고친 뒤 다시 엮기 ${change}ms")
        assertTrue("검색 ${search}ms", search < 200)
        assertTrue("다시 엮기 ${change}ms", change < 200)
    }

    @Test fun `하위 분류 문서와 중심 문서와 현황 요약을 계산한다`() {
        val d = Desk()
        d.apply(Change(categories = listOf(Category("요리"), Category("찌개", parent = "요리"))))
        d.write("찌개", "[[김치찌개]]와 [[순두부찌개]]를 모은다.")
        d.write("김치찌개", "[[묵은지]]로 끓인다.")
        d.write("순두부찌개", "[[김치찌개]]보다 부드럽다.")
        d.write("묵은지", "[[김치찌개]]에 쓴다.")
        val stew = d.doc("찌개")
        val kimchi = d.doc("김치찌개")
        val soft = d.doc("순두부찌개")
        d.apply(d.wiki.setCategories(stew.id, listOf("요리"), d.now))
        d.apply(d.wiki.setCategories(kimchi.id, listOf("찌개"), d.now))
        d.apply(d.wiki.setCategories(soft.id, listOf("찌개"), d.now))

        assertEquals(listOf("김치찌개", "순두부찌개", "찌개"), d.wiki.documentsInTree("요리").map { it.title })
        assertEquals(3, d.wiki.countIn("요리"))
        assertEquals("김치찌개", d.wiki.hubs(3).first().title)
        assertEquals(5, d.wiki.totalLinks)
        val summary = d.wiki.stats(d.now)
        assertEquals(4, summary.documents)
        assertEquals(5, summary.links)
        assertEquals(4, summary.weekDocuments)
        assertEquals(listOf("김치찌개"), d.wiki.documents.filterByTitle("ㄱㅊ", d.wiki).map { it.title })
    }
}

class DatesTest {
    @Test fun `받침에 맞춰 조사를 붙인다`() =
        assertEquals(listOf("강릉으로", "서울로", "김치찌개로", "TCP로"), listOf("강릉", "서울", "김치찌개", "TCP").map { it.withRo() })

    @Test fun `지난 시간을 말로 적는다`() {
        fun at(text: String) = java.time.LocalDateTime.parse(text).atZone(SEOUL).toInstant().toEpochMilli()
        val dates = Dates(at("2026-12-24T14:50"), SEOUL)
        assertEquals("방금", dates.ago(at("2026-12-24T14:50")))
        assertEquals("9분 전", dates.ago(at("2026-12-24T14:41")))
        assertEquals("오늘 09:05", dates.ago(at("2026-12-24T09:05")))
        assertEquals("어제", dates.ago(at("2026-12-23T23:59")))
        assertEquals("4일 전", dates.ago(at("2026-12-20T10:06")))
        assertEquals("11월 8일", dates.ago(at("2026-11-08T21:16")))
        assertEquals("2025년 12월 24일", dates.ago(at("2025-12-24T19:03")))
    }

    @Test fun `표를 고쳐도 모양이 깨지지 않는다`() {
        var wiki = Wiki()
        val memo = wiki.newMemo("# 표\n## 값\n| 가 | 나 |\n|---|---|\n| 1 | 2 |", emptyList(), 0)
        wiki += Change(memos = listOf(memo))
        wiki += wiki.place(memo, "표", 0)
        val doc = wiki.find("표")!!
        val change = wiki.edit(doc.id, doc.rev, 0, doc.editable(0).replace("| 1 | 2 |", "| 1 | 2 |\n| 3 | 4 |"), 0)!!
        val table = parseBlocks(change.documents.single().sections[0].lines).filterIsInstance<Block.Table>().single()
        assertEquals(listOf(listOf("1", "2"), listOf("3", "4[^2]")), table.rows)
        assertEquals("3 · 4", change.memos.single().text)
    }
}
