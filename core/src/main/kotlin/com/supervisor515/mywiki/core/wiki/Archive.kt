package com.supervisor515.mywiki.core.wiki

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.InputStream
import java.io.OutputStream
import java.time.ZoneId
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 위키 전부. 이것만 있으면 역사까지 그대로 되살릴 수 있다. */
@Serializable
data class Archive(
    val documents: List<Document>,
    val revisions: List<Revision>,
    val memos: List<Memo>,
    val redirects: Map<String, Long>,
    val categories: List<Category>,
    val format: Int = 1,
) {
    /**
     * 되살리는 데 쓰는 manifest.json과, 앱 없이 읽을 수 있는 마크다운을 함께 담는다.
     * @param photo 사진을 연다. 없으면 null
     */
    fun writeTo(output: OutputStream, zone: ZoneId, photo: (String) -> InputStream?) {
        val wiki = Wiki(documents, memos, redirects, categories)
        val dates = Dates(0, zone)
        val zip = ZipOutputStream(output)
        fun entry(name: String, write: () -> Unit) {
            zip.putNextEntry(ZipEntry(name))
            write()
            zip.closeEntry()
        }
        fun text(name: String, text: String) = entry(name) { zip.write(text.toByteArray()) }

        text("manifest.json", JSON.encodeToString(serializer(), this))
        val names = HashSet<String>()
        for (doc in wiki.documents) {
            val base = doc.title.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_").trim('.', ' ').ifEmpty { "문서" }
            val name = if (names.add(base.lowercase())) base else "$base (${doc.id})".also { names += it.lowercase() }
            text("문서/$name.md", markdown(wiki, doc, dates))
        }
        text("내 메모.md", wiki.memos.joinToString("\n\n", "# 내 메모\n\n") { memo ->
            "## ${dates.full(memo.at)}\n\n${memo.text}" +
                memo.photos.joinToString("") { "\n\n![사진](사진/$it)" }
        })
        for (name in memos.flatMap { it.photos }.distinct()) {
            photo(name)?.use { input -> entry("사진/$name") { input.copyTo(zip) } }
        }
        zip.finish()
    }

    companion object {
        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        fun parse(manifest: String): Archive = JSON.decodeFromString(serializer(), manifest)
    }
}

private fun markdown(wiki: Wiki, doc: Document, dates: Dates): String {
    val content = doc.content
    val blocks = ArrayList<String>()
    blocks += "# ${doc.title}"
    if (content.categories.isNotEmpty()) blocks += "분류: ${content.categories.joinToString(", ")}"
    if (content.info.isNotEmpty()) {
        blocks += "| 항목 | 내용 |\n| --- | --- |" +
            content.info.joinToString("") { "\n| ${it.name} | ${it.value.replace("|", "\\|")} |" }
    }
    for (section in doc.sections) {
        if (section.level > 0) blocks += "${"#".repeat(section.level)} ${section.title}"
        // 문단 사이는 한 줄 띄우고 목록, 표, 코드는 붙여 쓴다.
        var before: String? = null
        section.lines.zip(section.lines.kinds()).filter { it.second != LineKind.BLANK || before == "code" }.forEach { (line, kind) ->
            val group = when (kind) {
                LineKind.ROW, LineKind.DIVIDER -> "table"
                LineKind.CODE, LineKind.FENCE -> "code"
                LineKind.QUOTE, LineKind.NOTE, LineKind.FOLD -> kind.name
                else -> if (Regex("""^\s*([-*+]|\d{1,3}[.)])\s.*""").matches(line)) "list" else null
            }
            val text = line.replace("](photo:", "](../사진/")
            if (group != null && group == before) blocks[blocks.lastIndex] += "\n$text" else blocks += text
            before = group
        }
    }
    blocks += doc.memoIds.mapNotNull(wiki.memoById::get).joinToString("\n") { memo ->
        "[^${memo.id}]: ${dates.full(memo.at)}, ${memo.text.replace(Regex("""\s*\n\s*"""), " / ")}"
    }
    return blocks.joinToString("\n\n").trimEnd() + "\n"
}
