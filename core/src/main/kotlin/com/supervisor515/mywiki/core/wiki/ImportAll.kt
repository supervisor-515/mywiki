package com.supervisor515.mywiki.core.wiki

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/** @property path 맨 위 폴더부터 적은 자리 */
class WikiFile(val path: String, val text: String)

/** @property skipped 글이 아니거나 너무 길어서 읽지 않은 파일 */
class Unzipped(val files: List<WikiFile>, val skipped: List<String>)

internal val DOCUMENT = Regex("""\.(md|markdown|txt)$""", RegexOption.IGNORE_CASE)
private const val MAX_FILES = 5_000
private const val MAX_TOTAL = 64L * 1024 * 1024

/** 글자 파일을 읽는다. 오래된 한글 파일은 UTF-8이 아닐 수 있다. 글이 아니면 null */
fun decodeText(bytes: ByteArray): String? {
    if (bytes.any { it == 0.toByte() }) return null
    fun decode(charset: Charset) = try {
        charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        null
    }
    return (decode(Charsets.UTF_8) ?: korean?.let(::decode))?.removePrefix("\uFEFF")?.takeIf { it.isNotBlank() }
}

private val korean = runCatching { Charset.forName("MS949") }.getOrNull()

/** [limit]바이트까지 읽는다. 더 길면 그보다 조금 더 긴 것을 돌려준다. */
fun InputStream.readUpTo(limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    while (out.size() <= limit) {
        val n = read(buffer)
        if (n < 0) break
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}

/** zip 속의 글을 모두 읽는다. zip이 아니거나 깨졌으면 [ZipException] */
fun unzip(name: String, open: () -> InputStream): Unzipped = try {
    unzip(name, open, Charsets.UTF_8)
} catch (e: IllegalArgumentException) {
    // 윈도우에서 만든 zip은 한글 파일 이름이 UTF-8이 아닐 수 있다.
    unzip(name, open, korean ?: throw ZipException(e.message))
} catch (e: ZipException) {
    try {
        unzip(name, open, korean ?: throw e)
    } catch (_: IllegalArgumentException) {
        throw e
    }
}

private fun unzip(name: String, open: () -> InputStream, names: Charset): Unzipped {
    val files = ArrayList<WikiFile>()
    val skipped = ArrayList<String>()
    var total = 0L
    var count = 0
    ZipInputStream(open().buffered(), names).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            if (++count > MAX_FILES) throw ZipException("too many files")
            val parts = entry.name.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." && it != ".." }
            if (entry.isDirectory || parts.isEmpty() || parts.any { it.startsWith(".") || it == "__MACOSX" }) continue
            val path = parts.joinToString("/")
            // 한글은 한 글자가 3바이트다.
            val text = if (DOCUMENT.containsMatchIn(path)) decodeText(zip.readUpTo(MAX_TEXT * 4).also { total += it.size }) else null
            if (total > MAX_TOTAL) throw ZipException("too big")
            if (text == null || withFileName(path, text).length > MAX_TEXT - 200) skipped += path else files += WikiFile(path, text)
        }
    }
    if (count == 0) throw ZipException("empty")
    // 폴더 이름으로 문서를 가리킬 수 있게, 맨 위 폴더가 없으면 파일 이름을 폴더로 삼는다.
    val top = files.map { it.path.substringBefore('/', "") }.distinct()
    val whole = if (top.size == 1 && top[0].isNotEmpty()) files else files.map { WikiFile(name.removeSuffix(".zip").ifEmpty { "zip" } + "/" + it.path, it.text) }
    return Unzipped(whole.sortedBy { it.path }, skipped)
}

/**
 * @property added 새로 만든 문서 수
 * @property replaced 있던 문서에 새 글을 넣은 수
 * @property same 이미 똑같은 글이 있어서 넘어간 수
 * @property locked AI 수정 금지로 잠가 두어 넘어간 문서
 */
class Bundle(val change: Change, val added: Int, val replaced: Int, val same: Int, val locked: List<String>)

private val HEADER = Regex("""^<!-- 파일: .*? -->\n""")
private fun key(text: String) = text.replace(HEADER, "").trim()

/** 써 둔 문서들을 글은 그대로 둔 채 한꺼번에 넣는다. 폴더는 분류가 되고, 폴더의 대문은 상위 문서가 된다. */
fun Wiki.importAll(files: List<WikiFile>, now: Long): Bundle {
    var wiki = this
    var total = Change(undo = Undo(emptyMap()))
    fun add(change: Change) {
        wiki += change
        total = total + change
    }
    val known = memos.associateBy { key(it.text) }
    val fresh = LinkedHashMap<Long, Pair<WikiFile, String?>>()
    val locked = ArrayList<String>()
    var added = 0
    var same = 0
    for (file in files) {
        val folders = file.path.split('/').dropLast(1).drop(1).map(::cleanTitle).filter { it.isNotEmpty() }
        // 넣었다가 취소한 글이면 그 메모를 다시 쓴다.
        val old = known[key(file.text)]
        if (old != null && (usesOf(old).isNotEmpty() || wiki.usesOf(old).isNotEmpty())) {
            same++
            continue
        }
        val memo = old ?: wiki.newMemo(withFileName(file.path.replace("-->", ""), file.text), emptyList(), now).also { add(Change(memos = listOf(it.copy(waiting = false)))) }
        val whole = readDocument(memo.text, memo.id)
        val stem = cleanTitle(file.path.substringAfterLast('/').replace(DOCUMENT, "")).ifEmpty { "제목 없는 문서" }
        val wanted = whole.title ?: whole.alias ?: stem
        // 이번에 함께 넣은 다른 문서와 제목이 같으면 덮어쓰지 않게 구분한다.
        fun taken(title: String) = wiki.find(title)?.id in fresh
        val title = if (!taken(wanted)) wanted else (listOfNotNull(folders.lastOrNull(), stem) + (2..99).map { "$it" }).map { "$wanted ($it)" }.first { !taken(it) }
        val before = wiki.find(title)
        if (before?.locked == true) {
            locked += before.title
            continue
        }
        if (before == null) added++
        folders.forEachIndexed { i, folder -> if (folder !in wiki.categories) add(Change(categories = listOf(Category(folder, folders.getOrNull(i - 1))))) }
        val change = wiki.place(memo, title, now, Editor.ME, listOfNotNull(folders.lastOrNull()))
        // 취소하면 문서만 사라진다. 메모를 하나하나 다시 정리하게 하지 않는다.
        add(change.copy(undo = change.undo?.copy(waiting = emptyMap())))
        fresh[change.documents.last().id] = file to whole.parent
    }
    // 상위 문서는 모두 들어온 뒤에 잇는다.
    for ((id, from) in fresh) {
        val (file, parent) = from
        val doc = wiki.byId.getValue(id)
        val folders = file.path.split('/').dropLast(1)
        val above = listOfNotNull(parent) + folders.reversed().map(::cleanTitle)
        above.firstOrNull { name -> wiki.find(name).let { it != null && it.id != id } }?.let { add(wiki.connect(doc, it, emptyList())) }
    }
    return Bundle(total, added, fresh.size - added, same, locked)
}
