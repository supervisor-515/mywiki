package com.supervisor515.mywiki.core.wiki

import java.net.URLDecoder

/** 통째로 붙여 넣은 문서. 글은 한 글자도 줄이지 않고 이 앱의 문법으로만 바꾼다. */
class Imported(
    /** 문서에 제목이 없으면 null */
    val title: String?,
    /** 이 문서를 가리키던 파일 이름 */
    val alias: String?,
    /** "상위 문서"라고 적힌 첫 링크 */
    val parent: String?,
    val info: List<InfoRow>,
    val body: String,
) {
    val content get() = Content(info = info, body = body)
}

private val COMMENT = Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL)
private val FILE = Regex("""<!--\s*파일:\s*(.+?)\s*-->""")
private val MD_LINK = Regex("""(?<!!)\[((?:[^\[\]\n]|\[[^\[\]\n]*\])*)\]\((?!https?://|photo:)([^()\s]*(?:\([^()\s]*\))?[^()\s]*)\)""")
private val RULE = Regex("""^\s*(-{3,}|\*{3,}|_{3,})\s*$""")
private val DIGIT_NOTE = Regex("""\[\^(\d+)\]""")

/** 읽어 온 파일 앞에 이름을 적어 둔다. 다른 문서가 파일 이름으로 이 문서를 가리킬 수 있다. */
fun withFileName(name: String, text: String) = "<!-- 파일: $name -->\n$text"

/** 올린 파일의, 폴더와 확장자를 뺀 이름 */
internal fun fileNameOf(text: String): String? =
    FILE.matchAt(text, 0)?.groupValues?.get(1)?.substringAfterLast('/')?.replace(DOCUMENT, "")?.ifEmpty { null }

/** 메모가 아니라 완성된 문서로 보이는지. 마크다운 파일로 연 글은 짧아도 문서다. */
fun isDocument(text: String): Boolean {
    if (FILE.matchesAt(text, 0)) return true
    val lines = text.replace("\r\n", "\n").split('\n')
    val headings = lines.zip(lines.kinds()).filter { it.second == LineKind.HEADING }.map { it.first.takeWhile { c -> c == '#' }.length }
    return headings.count { it >= 2 } >= 2 || headings.firstOrNull() == 1 && (headings.size >= 2 || lines.any(::isRow))
}

/** @param memoId 이 글을 담은 메모. 첫 문단 끝에 근거로 남긴다. */
fun readDocument(text: String, memoId: Long): Imported {
    val path = FILE.matchAt(text, 0)?.groupValues?.get(1)
    val file = path?.let { slug(it) }
    val folder = path?.substringBeforeLast('/', "").orEmpty()
    val source = text.replace("\r\n", "\n").removePrefix("\uFEFF").outsideCode { COMMENT.replace(it, "") }.split('\n')
    var title: String? = null
    var headed = false
    var parent: String? = null
    val lines = ArrayList<String>()
    source.zip(source.kinds()).forEach { (raw, kind) ->
        if (kind == LineKind.CODE || kind == LineKind.FENCE) {
            lines += raw
            return@forEach
        }
        if (RULE.matches(raw)) return@forEach
        val line = DIGIT_NOTE.replace(linked(raw.trimEnd(), folder), "[^주$1]").replace("](photo:", "] (photo:")
        if (kind != LineKind.HEADING) {
            if (parent == null && !headed && "상위 문서" in line) {
                parent = LINK.find(line.substringAfter("상위 문서"))?.groupValues?.get(1)
            }
            lines += line
            return@forEach
        }
        val depth = line.takeWhile { it == '#' }.length
        val name = line.removeHeading()
        if (depth == 1 && title == null && !headed) {
            title = cleanTitle(plain(name)).ifEmpty { null }
            return@forEach
        }
        headed = true
        lines += "#".repeat(depth.coerceIn(2, 4)) + " " + plain(name).replace(Regex("""^\d{1,2}\.\s+"""), "").ifEmpty { name }
    }

    // 첫 단락보다 앞에 있는 두 칸짜리 표는 정보상자다.
    val kinds = lines.kinds()
    val first = kinds.indexOf(LineKind.HEADING).let { if (it < 0) lines.size else it }
    val from = kinds.indexOf(LineKind.ROW).takeIf { it in 0 until first } ?: -1
    var info = emptyList<InfoRow>()
    if (from >= 0 && kinds.getOrNull(from + 1) == LineKind.DIVIDER) {
        val to = (from until lines.size).firstOrNull { kinds[it] != LineKind.ROW && kinds[it] != LineKind.DIVIDER } ?: lines.size
        val rows = lines.subList(from + 2, to).map(::cells)
        if (rows.isNotEmpty() && rows.all { it.size == 2 && it[0].isNotEmpty() }) {
            info = rows.map { InfoRow(plain(it[0]).trim(), it[1]) }
            lines.subList(from, to).clear()
        }
    }
    val body = parseSections(lines.joinToString("\n")).map { it.copy(lines = squeeze(it.lines)) }.toBody().split('\n').toMutableList()
    val prose = body.kinds().indexOf(LineKind.PROSE)
    if (prose >= 0) body[prose] = body[prose] + "[^$memoId]" else body += "직접 쓴 문서를 옮겼다.[^$memoId]"
    return Imported(title, file, parent, info, body.joinToString("\n"))
}

/** 잇따른 빈 줄을 하나로 */
private fun squeeze(lines: List<String>): List<String> {
    val kinds = lines.kinds()
    return lines.filterIndexed { i, _ -> kinds[i] != LineKind.BLANK || i > 0 && kinds[i - 1] != LineKind.BLANK }
}

private fun String.outsideCode(change: (String) -> String): String =
    split(Regex("""(?m)(?=^\s*```)""")).mapIndexed { i, part -> if (i % 2 == 0) change(part) else part }.joinToString("")

/** @param folder 이 주소를 적은 파일이 있는 폴더. 모르면 빈 글 */
private fun slug(path: String, folder: String = ""): String? {
    val parts = ArrayList(folder.split('/').filter { it.isNotEmpty() })
    val link = path.substringBefore('#')
    val decoded = if ('%' in link) runCatching { URLDecoder.decode(link.replace("+", "%2B"), "UTF-8") }.getOrDefault(link) else link
    for (part in decoded.split('/')) when (part) {
        "", "." -> {}
        ".." -> parts.removeLastOrNull()
        else -> parts += part
    }
    val name = parts.lastOrNull()?.replace(DOCUMENT, "") ?: return null
    // 폴더의 대문은 폴더 이름으로 부른다.
    return (if (name.equals("README", true) || name.equals("index", true)) parts.getOrNull(parts.size - 2) else name)?.let(::cleanTitle)?.ifEmpty { null }
}

/** 다른 파일을 가리키는 링크를 문서 링크로 바꾼다. */
private fun linked(line: String, folder: String): String = MD_LINK.replace(line) { match ->
    val text = match.groupValues[1]
    val path = match.groupValues[2]
    val shown = plain(text).replace(Regex("""[\[\]|]"""), "").trim()
    if (!path.substringBefore('#').endsWith(".md") && !path.endsWith("/")) return@replace text
    val target = slug(path, folder) ?: cleanTitle(shown)
    if (target.isEmpty()) text else if (target == shown || shown.isEmpty()) "[[$target]]" else "[[$target|$shown]]"
}
