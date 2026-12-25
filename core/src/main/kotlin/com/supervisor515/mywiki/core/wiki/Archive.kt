package com.supervisor515.mywiki.core.wiki

import com.supervisor515.mywiki.core.tidy.TidyMode
import com.supervisor515.mywiki.core.tidy.TidyReport
import com.supervisor515.mywiki.core.tidy.TidyTask
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.ZoneId
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** 쓰던 글. 뜻은 앱의 Draft와 같다. */
@Serializable
data class SavedDraft(
    val id: Long, val text: String, val photos: List<String> = emptyList(), val title: String? = null,
    val rev: Int? = null, val section: Int? = null, val mode: TidyMode? = null,
)

/** 마친 정리의 결과. 아직 하지 않은 일은 담지 않는다. 되살렸을 때 저절로 ChatGPT를 쓰면 안 된다. */
@Serializable
data class SavedResult(val task: TidyTask, val failed: Boolean, val report: TidyReport? = null, val tries: Int = 0, val problem: String? = null)

/** 백업 파일이 아니거나 되살릴 수 없는 파일 */
class BadArchive(val reason: Reason, detail: String = "") : IOException("$reason $detail") {
    enum class Reason { NOT_ARCHIVE, DAMAGED, NEWER }
}

/** 위키 전부. 이것만 있으면 역사까지 그대로 되살릴 수 있다. */
@Serializable
data class Archive(
    val documents: List<Document>,
    val revisions: List<Revision>,
    val memos: List<Memo>,
    val redirects: Map<String, Long>,
    val categories: List<Category>,
    val format: Int = FORMAT,
    /** 사용자가 배치를 고쳐 준 기록. 오래된 것부터 */
    val rules: List<String> = emptyList(),
    val drafts: List<SavedDraft> = emptyList(),
    val results: List<SavedResult> = emptyList(),
) {
    /** 글에 넣은 사진의 파일 이름 */
    val photos: List<String> get() = (memos.flatMap { it.photos } + drafts.flatMap { it.photos }).distinct()

    /** 서로 어긋나는 곳이 있으면 [BadArchive]를 던진다. 되살리기 전에 확인한다. */
    fun check() {
        fun need(ok: Boolean, what: String) {
            if (!ok) throw BadArchive(BadArchive.Reason.DAMAGED, what)
        }
        val byId = documents.associateBy { it.id }
        val history = revisions.groupBy { it.docId }
        need(byId.size == documents.size && documents.distinctBy { it.title }.size == documents.size, "document")
        need(memos.distinctBy { it.id }.size == memos.size, "memo")
        need(history.keys == byId.keys, "revision")
        for (doc in documents) {
            val own = history.getValue(doc.id).sortedBy { it.n }
            need(own.map { it.n } == (1..doc.rev).toList(), "revision ${doc.id}")
            need(own.last().run { content == doc.content && gone == doc.gone && at == doc.updatedAt }, "current ${doc.id}")
            need(doc.parentId == null || doc.parentId in byId, "parent ${doc.id}")
        }
        need(redirects.values.all { it in byId }, "redirect")
        need(categories.distinctBy { it.name }.size == categories.size, "category")
        need(photos.all(SAFE_NAME::matches), "photo")
    }

    /**
     * 되살리는 데 쓰는 manifest.json과, 앱 없이 읽을 수 있는 마크다운을 함께 담는다.
     * @param photo 사진을 연다. 없으면 null
     * @return manifest.json의 지문. 위키가 그대로면 지문도 같다.
     */
    @OptIn(ExperimentalSerializationApi::class)
    fun writeTo(output: OutputStream, zone: ZoneId, photo: (String) -> InputStream?): String {
        val wiki = Wiki(documents, memos, redirects, categories)
        val dates = Dates(0, zone)
        val zip = ZipOutputStream(output)
        fun entry(name: String, write: () -> Unit) {
            zip.putNextEntry(ZipEntry(name))
            write()
            zip.closeEntry()
        }
        fun text(name: String, text: String) = entry(name) { zip.write(text.toByteArray()) }

        val digest = MessageDigest.getInstance("SHA-256")
        entry(MANIFEST) { JSON.encodeToStream(serializer(), this, DigestOutputStream(KeepOpen(zip), digest)) }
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
        for (name in photos) {
            photo(name)?.use { input -> entry("$PHOTOS$name") { input.copyTo(zip) } }
        }
        text(LAST, "")
        zip.finish()
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        private const val FORMAT = 2
        const val MANIFEST = "manifest.json"
        private const val PHOTOS = "사진/"

        /** 폴더 밖으로 나가지 못하는 이름 */
        private val SAFE_NAME = Regex("""[\w-]+(\.[\w-]+)*""")

        fun parse(manifest: String): Archive = JSON.decodeFromString(serializer(), manifest)

        /**
         * [writeTo]로 쓴 파일을 끝까지 읽어, 잘리거나 깨진 곳이 없고 앞뒤가 맞을 때만 돌려준다.
         * @param photo 사진을 받는다. 위키에서 쓰는 사진만 넘긴다.
         */
        @OptIn(ExperimentalSerializationApi::class)
        fun read(input: InputStream, photo: (String, InputStream) -> Unit = { _, _ -> }): Archive {
            var archive: Archive? = null
            var whole = false
            try {
                ZipInputStream(input.buffered()).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        if (archive == null) {
                            // 다른 zip이면 더 읽을 것도 없다.
                            if (entry.name != MANIFEST) throw BadArchive(BadArchive.Reason.NOT_ARCHIVE)
                            val read = JSON.decodeFromStream(serializer(), zip)
                            if (read.format > FORMAT) throw BadArchive(BadArchive.Reason.NEWER)
                            read.check()
                            archive = read
                        }
                        val name = entry.name.removePrefix(PHOTOS)
                        if (name != entry.name && name in archive.photos) photo(name, zip)
                        // 끝까지 읽어야 검사합이 맞는지 확인된다.
                        zip.closeEntry()
                        whole = entry.name == LAST
                    }
                }
            } catch (e: BadArchive) {
                throw e
            } catch (e: IOException) {
                throw BadArchive(if (archive == null) BadArchive.Reason.NOT_ARCHIVE else BadArchive.Reason.DAMAGED, e.javaClass.simpleName)
            } catch (e: SerializationException) {
                throw BadArchive(BadArchive.Reason.DAMAGED, e.javaClass.simpleName)
            } catch (e: IllegalArgumentException) {
                throw BadArchive(BadArchive.Reason.DAMAGED, e.javaClass.simpleName)
            }
            val read = archive ?: throw BadArchive(BadArchive.Reason.NOT_ARCHIVE)
            if (read.format >= 2 && !whole) throw BadArchive(BadArchive.Reason.DAMAGED, "cut")
            return read
        }

        /** 파일이 끝까지 쓰였다는 표시 */
        private const val LAST = "끝"
    }
}

/** JSON을 쓰는 쪽이 닫아도 zip은 이어서 쓴다. */
private class KeepOpen(output: OutputStream) : FilterOutputStream(output) {
    override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
    override fun close() = flush()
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
