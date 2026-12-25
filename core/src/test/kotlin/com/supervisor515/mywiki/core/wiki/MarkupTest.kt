package com.supervisor515.mywiki.core.wiki

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class MarkupTest {
    @Test fun `단락에 번호를 붙인다`() {
        val sections = parseSections("머리말\n## 개요\n가\n## 역사\n### 참치 시대\n나\n### 돼지고기 시대\n다\n## 여담")
        assertEquals(listOf("", "1.", "2.", "2.1.", "2.2.", "3."), sections.map { it.number })
        assertEquals(listOf(0, 2, 2, 3, 3, 2), sections.map { it.level })
        assertEquals(listOf("나"), sections[3].lines)
    }

    @Test fun `단락으로 나눴다가 합치면 그대로다`() {
        val body = "## 개요\n가\n\n나\n## 역사\n### 참치 시대\n- 다\n- 라"
        assertEquals(body, parseSections(body).toBody())
    }

    @Test fun `해시태그는 제목이 아니다`() = assertEquals(0, parseSections("#맛집 다녀옴").single().level)

    @Test fun `링크와 각주와 취소선을 읽는다`() {
        assertEquals(
            listOf(
                Span("묵은지", link = "묵은지"), Span("로 끓이는 "), Span("국물 요리", link = "찌개"), Span(". "),
                Span("참치는 ", strike = true), Span("잘못", link = "잘못", strike = true), Span("이 없다", strike = true),
                Span("", ref = 12),
            ),
            parseInline("[[묵은지]]로 끓이는 [[찌개|국물 요리]]. ~~참치는 [[잘못]]이 없다~~[^12]"),
        )
    }

    @Test fun `짝이 없는 기호는 글자 그대로 둔다`() {
        assertEquals("아~~ 좋다 [[ 1] ** 3*4 [^", plain("아~~ 좋다 [[ 1] ** 3*4 [^"))
    }

    @Test fun `문장으로 나눈다`() {
        assertEquals(
            listOf("첫 문장이다.[^1][^2] ", "3.5km를 걸었다! ", "~~힘들었다.~~ ", "끝"),
            sentences("첫 문장이다.[^1][^2] 3.5km를 걸었다! ~~힘들었다.~~ 끝"),
        )
        assertEquals(listOf("1. 물을 끓인다. ", "넣는다"), sentences("1. 물을 끓인다. 넣는다"))
    }

    @Test fun `어떤 글이든 나눈 문장을 이으면 원래 글이다`() {
        val pieces = listOf("~~", "~", ".", "[^1]", "[[", "]]", " ", "가", "[[나|다]]", "!", "1", "…", "- ", "\u3000", "😀")
        val random = Random(1)
        repeat(20_000) {
            val line = List(random.nextInt(14)) { pieces.random(random) }.joinToString("")
            assertEquals(line, sentences(line).joinToString(""))
            plain(line)
        }
    }

    @Test fun `비교는 바뀐 문장만 짚는다`() {
        val rows = diff(listOf("가", "나", "다", "라", "마", "바"), listOf("가", "나", "다", "라", "새것", "바"))
        assertEquals(
            listOf(
                DiffLine(DiffKind.SAME, "", 3), DiffLine(DiffKind.SAME, "라"),
                DiffLine(DiffKind.REMOVED, "마"), DiffLine(DiffKind.ADDED, "새것"), DiffLine(DiffKind.SAME, "바"),
            ).toString(),
            rows.folded().toString().replace("DiffLine(kind=SAME, text=바, skipped=0)", DiffLine(DiffKind.SAME, "바").toString()),
        )
        assertEquals(emptyList<DiffLine>(), diff(listOf("가"), listOf("가")).folded())
    }

    @Test fun `비교 결과에서 양쪽을 되살릴 수 있다`() {
        val random = Random(2)
        repeat(3000) {
            val a = List(random.nextInt(9)) { "abcd".random(random).toString() }
            val b = List(random.nextInt(9)) { "abcd".random(random).toString() }
            val rows = diff(a, b)
            assertEquals(a, rows.filter { it.kind != DiffKind.ADDED }.map { it.text })
            assertEquals(b, rows.filter { it.kind != DiffKind.REMOVED }.map { it.text })
        }
    }

    @Test fun `글 안의 문법을 나눈다`() {
        val spans = parseInline("**굵게 [[문서|글]]** *기울임* `a*b` 3*4*5 [글](https://a.com/x_(y)) https://b.com/c. [^spec] ** \\| 2 * 3")
        assertEquals("굵게 글 기울임 a*b 3*4*5 글 https://b.com/c.  ** | 2 * 3", spans.joinToString("") { it.text })
        assertTrue(spans.first { it.link == "문서" }.bold && spans.first { it.text == "기울임" }.italic && spans.first { it.text == "a*b" }.code)
        assertEquals(listOf("https://a.com/x_(y)", "https://b.com/c"), spans.mapNotNull { it.url })
        assertEquals("spec", spans.single { it.note != null }.note)
    }

    @Test fun `표와 목록과 접는 글을 덩어리로 나눈다`() {
        val blocks = parseBlocks(
            """
            글
            | 이름 | 값 |
            |:---|---:|
            | [[가|나]] | `a|b` <br> 2 |
            | 짧은 줄 |
            - 하나
              - [x] 둘
            1. 셋
            2026. 겨울
            > 안내
            > 둘째
            ```text
            # 제목 아님
            | 표 아님 |
            ```
            <details>
            <summary>펼쳐 <b>보기</b></summary>
            | 가 |
            |---|
            </details>
            [^a]: 출처
            """.trimIndent().split('\n'),
        )
        assertEquals(Block.Table(listOf("이름", "값"), listOf(listOf("[[가|나]]", "`a|b` <br> 2"), listOf("짧은 줄", "")), listOf(false, true)), blocks[1])
        assertEquals(listOf(Block.Item(0, "•", "하나"), Block.Item(1, "•", "둘", true), Block.Item(0, "1.", "셋"), Block.Text("2026. 겨울")), blocks.subList(2, 6))
        assertEquals(Block.Quote(listOf("안내", "둘째")), blocks[6])
        assertEquals(Block.Code("# 제목 아님\n| 표 아님 |"), blocks[7])
        assertEquals(Block.Fold("펼쳐 <b>보기</b>", listOf(Block.Table(listOf("가"), emptyList(), listOf(false)))), blocks[8])
        assertEquals(9, blocks.size)
    }

    @Test fun `하위 단락은 세 단계까지 번호를 매기고 코드 안의 샵은 제목이 아니다`() {
        val sections = parseSections("## 가\n### 나\n#### 다\n#### 라\n```\n## 코드\n```\n## 마\n#### 바")
        assertEquals(listOf("1.", "1.1.", "1.1.1.", "1.1.2.", "2.", "2.1."), sections.map { it.number })
        assertEquals("## 가\n### 나\n#### 다\n#### 라\n```\n## 코드\n```\n## 마\n### 바", sections.toBody())
    }

    @Test fun `아무 글이나 넣어도 나눈 글이 사라지지 않고 멈추지 않는다`() {
        val random = kotlin.random.Random(5)
        val bits = listOf("|", "---", "```", "<details>", "</details>", "<summary>", "> ", "- ", "1. ", "**", "*", "`", "[[", "]]", "[^a]", "[^a]: ", "~~", "\n", "\n", "가나", " ", "# ", "](https://a.b)", "[", "\\")
        repeat(20_000) {
            val text = List(random.nextInt(25)) { bits[random.nextInt(bits.size)] }.joinToString("")
            parseBlocks(text.split('\n'))
            parseSections(text)
            text.split('\n').forEach { line -> assertEquals(line, sentences(line).joinToString("")) }
            Content(body = text).units()
            Document(1, "글", Content(body = readDocument(text, 1).body), 1, 0).bodyText()
        }
    }

    @Test fun `완성된 문서와 메모를 가린다`() {
        assertTrue(isDocument("# 제목\n| 가 | 나 |\n|---|---|\n| 1 | 2 |"))
        assertTrue(isDocument("## 하나\n글\n## 둘\n글"))
        assertFalse(isDocument("# 오늘 할 일\n빨래"))
        assertTrue(isDocument(withFileName("todo.md", "# 오늘 할 일\n빨래")))
        assertFalse(isDocument("김치찌개 끓임\n- 돼지고기\n- 묵은지"))
        assertFalse(isDocument("```\n## a\n## b\n```"))
    }
}
