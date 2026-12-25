package com.supervisor515.mywiki.core.wiki

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportAllTest {
    private fun zip(vararg files: Pair<String, String>, charset: Charset = Charsets.UTF_8): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out, charset).use { zip ->
            files.forEach { (name, text) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
    }.toByteArray()

    private fun read(bytes: ByteArray, name: String = "모음.zip") = unzip(name) { ByteArrayInputStream(bytes) }

    private val sample = zip(
        "wiki/INDEX.md" to "# 대문\n\n- [신발](./shoes/README.md)\n- [달리기](run.md)\n- [폴더](shoes/)",
        "wiki/run.md" to "# 달리기\n\n[구름 3](shoes/cloud%203.md)을 신는다.\n\n## 기록\n| 날 | km |\n|---|---:|\n| 1일 | 5 |",
        "wiki/shoes/README.md" to "# 신발\n\n[대문](../INDEX.md)으로 간다.",
        "wiki/shoes/cloud 3.md" to "# 구름 3\n\n가볍다. [달리기](../run.md)용이다.",
        "wiki/shoes/run.md" to "# 달리기\n\n신발 폴더의 다른 글이다.",
        "wiki/shoes/photo.png" to "그림",
        "__MACOSX/wiki/._run.md" to "x",
    )

    @Test fun `폴더째 넣으면 서로 이어진 문서가 된다`() {
        val read = read(sample)
        assertEquals(listOf("wiki/shoes/photo.png"), read.skipped)
        val bundle = Wiki().importAll(read.files, 0)
        assertEquals(5, bundle.added)
        val wiki = Wiki() + bundle.change
        assertEquals(emptyList<Any>(), wiki.missing)
        assertEquals(setOf("대문", "달리기", "신발", "구름 3", "달리기 (shoes)"), wiki.documents.mapTo(HashSet()) { it.title })
        assertEquals(wiki.find("신발")!!.id, wiki.find("구름 3")!!.parentId)
        assertEquals(wiki.find("대문")!!.id, wiki.find("신발")!!.parentId)
        assertNull(wiki.find("대문")!!.parentId)
        assertEquals(listOf("shoes"), wiki.find("구름 3")!!.content.categories)
        assertTrue(wiki.waiting.isEmpty())
        assertEquals("| 1일 | 5 |", wiki.find("달리기")!!.sections.last().lines.last { it.isNotBlank() })

        val again = wiki.importAll(read.files, 1)
        assertEquals(listOf(0, 0, 5), listOf(again.added, again.replaced, again.same))
        assertTrue(again.change.documents.isEmpty() && again.change.memos.isEmpty())
    }

    @Test fun `취소했다가 다시 넣어도 메모가 늘지 않는다`() {
        val files = read(sample).files
        val first = Wiki().importAll(files, 0).change
        var wiki = Wiki() + first
        wiki += wiki.undo(first.undo!!, emptyMap(), 1)
        assertTrue(wiki.documents.isEmpty() && wiki.redirects.isEmpty() && wiki.waiting.isEmpty())
        val again = wiki.importAll(files, 2)
        wiki += again.change
        assertEquals(5, wiki.documents.size)
        assertEquals(5, wiki.memos.size)
        assertEquals(emptyList<Any>(), wiki.missing)
    }

    @Test fun `고친 글을 다시 넣으면 새 판이 되고 잠근 문서는 두어 둔다`() {
        var wiki = Wiki() + Wiki().importAll(read(sample).files, 0).change
        wiki += wiki.setLocked(wiki.find("신발")!!.id, true)
        val next = wiki.importAll(read(zip("wiki/run.md" to "# 달리기\n\n새 글", "wiki/shoes/README.md" to "# 신발\n\n새 글")).files, 1)
        assertEquals(listOf(0, 1), listOf(next.added, next.replaced))
        assertEquals(listOf("신발"), next.locked)
        assertEquals(2, (wiki + next.change).find("달리기")!!.rev)
    }

    @Test fun `한글 파일 이름과 맨 위 폴더가 없는 zip도 읽는다`() {
        val read = read(zip("가계부.md" to "# 가계부\n글", "다른 것.txt" to "그냥 글", charset = Charset.forName("MS949")))
        assertEquals(listOf("모음/가계부.md", "모음/다른 것.txt"), read.files.map { it.path })
        val wiki = Wiki() + Wiki().importAll(read.files, 0).change
        assertEquals(setOf("가계부", "다른 것"), wiki.documents.mapTo(HashSet()) { it.title })
        assertThrows(ZipException::class.java) { read("zip이 아님".toByteArray()) }
        assertThrows(ZipException::class.java) { read(ByteArray(0)) }
    }
}
