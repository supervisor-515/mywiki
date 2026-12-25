package com.supervisor515.mywiki.core.wiki

import org.junit.Assert.assertEquals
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
        assertEquals("아~~ 좋다 [[ 1] [^a]", plain("아~~ 좋다 [[ 1] [^a]"))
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
}
