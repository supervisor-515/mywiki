package com.supervisor515.mywiki.core.wiki

/*
 * 본문 문법. 앱 없이도 읽을 수 있도록 마크다운과 최대한 같게 했다. 한 줄이 한 문단이다.
 *
 *   ## 큰 단락   ### 하위 단락   #### 더 작은 단락
 *   - 목록   1. 번호 목록   - [ ] 할 일   > 안내문   | 표 |   ``` 그대로 보이는 글 ```
 *   <details><summary>제목</summary> 접어 두는 글 </details>
 *   [[문서]]  [[문서|보이는 글]]  [글](https://…)  **굵게**  *기울임*  `코드`  ~~취소선~~
 *   [^12] (12번 메모에서 옴. 화면에는 보이지 않는다)   [^이름] (각주)   [^이름]: 각주의 내용
 *   ![사진](photo:파일이름)  (한 줄에 하나)
 */
internal val LINK = Regex("""\[\[([^\[\]|\n]+)(?:\|([^\[\]\n]*))?\]\]""")
internal val REF = Regex("""\[\^(\d{1,18})\]""")
internal val PHOTO = Regex("""!\[[^\]\n]*\]\(photo:([\w.-]+)\)""")

/** 숫자가 아닌 이름의 각주 */
internal val NOTE = Regex("""\[\^([^\]\s\d][^\]\s]*)\]""")
private val NOTE_LINE = Regex("""^\[\^([^\]\s\d][^\]\s]*)\]:\s*(.*)$""")
private val ANY_REF = Regex("""\[\^[^\]\s]+\]""")
private const val WEB = """https?://[^\s<>()\[\]]+(?:\([^\s<>()]*\)[^\s<>()\[\]]*)*"""
private val HEADING = Regex("""^(#{1,6})\s+(\S.*)$""")
private val TOKEN = Regex("""${LINK.pattern}|\[([^\[\]\n]+)\]\(($WEB)\)|($WEB)|${ANY_REF.pattern}|`([^`\n]+)`|\\([\\|*_~`\[\]])|~~|\*\*|\*""")
private val DIVIDER = Regex("""^\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)*\|?$""")
private val ITEM = Regex("""^(\s*)([-*+]|\d{1,3}[.)])\s+(.*)$""")
private val FOLD = Regex("""^</?details[^>]*>.*$|^<summary>.*$""")
private val TAG = Regex("""</?(details|summary)[^>]*>""")

enum class LineKind { BLANK, PROSE, QUOTE, ROW, DIVIDER, CODE, FENCE, NOTE, FOLD, PHOTO, HEADING }

private fun isFence(line: String) = line.trimStart().startsWith("```")

internal fun isRow(line: String) = line.trim().let { it.length > 2 && it.startsWith("|") && it.endsWith("|") }

/** 줄마다의 쓰임새. ``` 안의 글은 무엇이든 CODE다. */
fun List<String>.kinds(): List<LineKind> {
    var code = false
    return map { line ->
        when {
            isFence(line) -> LineKind.FENCE.also { code = !code }
            code -> LineKind.CODE
            line.isBlank() -> LineKind.BLANK
            HEADING.matches(line) -> LineKind.HEADING
            isRow(line) -> if (DIVIDER.matches(line.trim())) LineKind.DIVIDER else LineKind.ROW
            photoIn(line) != null -> LineKind.PHOTO
            NOTE_LINE.matches(line) -> LineKind.NOTE
            FOLD.matches(line.trim()) -> LineKind.FOLD
            line.startsWith(">") -> LineKind.QUOTE
            else -> LineKind.PROSE
        }
    }
}

/** @property level 2는 큰 단락, 3과 4는 하위 단락, 0은 첫 제목보다 앞에 있는 글 */
data class Section(val level: Int, val title: String, val number: String, val lines: List<String>)

fun parseSections(body: String): List<Section> {
    val sections = ArrayList<Section>()
    var level = 0
    var title = ""
    var number = ""
    var lines = ArrayList<String>()
    val counts = IntArray(3)
    var code = false
    fun close() {
        if (level > 0 || lines.any { it.isNotBlank() }) sections += Section(level, title, number, lines)
    }
    for (line in body.split('\n')) {
        if (isFence(line)) code = !code
        val heading = if (code) null else HEADING.find(line)
        if (heading == null) {
            lines += line
            continue
        }
        close()
        lines = ArrayList()
        title = heading.groupValues[2].trim()
        // 큰 단락 없이 나온 하위 단락은 한 단계 올려 본다.
        val depth = minOf(heading.groupValues[1].length.coerceIn(2, 4) - 2, if (counts[0] == 0) 0 else if (counts[1] == 0) 1 else 2)
        level = depth + 2
        counts[depth]++
        counts.fill(0, depth + 1)
        number = counts.take(depth + 1).joinToString("") { "$it." }
    }
    close()
    return sections
}

fun List<Section>.toBody(): String = joinToString("\n") { section ->
    val text = section.lines.joinToString("\n").trim('\n')
    val heading = if (section.level > 0) "#".repeat(section.level) + " " + section.title else ""
    listOf(heading, text).filter { it.isNotEmpty() }.joinToString("\n")
}

internal fun String.removeHeading() = HEADING.find(this)?.groupValues?.get(2) ?: this

/** 화면에 그릴 글 조각 */
data class Span(
    val text: String, val link: String? = null, val ref: Long? = null, val strike: Boolean = false,
    val bold: Boolean = false, val italic: Boolean = false, val code: Boolean = false, val url: String? = null, val note: String? = null,
)

fun parseInline(line: String): List<Span> {
    val spans = ArrayList<Span>()
    var strike = false
    var bold = false
    var italic = false
    var from = 0
    fun add(span: Span) {
        spans += span.copy(strike = strike, bold = bold, italic = italic)
    }
    fun text(until: Int) {
        if (until > from) add(Span(line.substring(from, until)))
    }
    for (token in TOKEN.findAll(line)) {
        val value = token.value
        val end = token.range.last + 1
        // 짝이 없는 기호는 글자 그대로 둔다.
        when (value) {
            "~~" -> if (!strike && line.indexOf("~~", end) < 0) continue
            "**" -> if (!bold && (line.indexOf("**", end) < 0 || line.getOrNull(end)?.isWhitespace() != false)) continue
            "*" -> if (if (italic) line[token.range.first - 1].isWhitespace() else !opensItalic(line, token.range.first)) continue
        }
        text(token.range.first)
        from = end
        val g = token.groupValues
        when {
            value == "~~" -> strike = !strike
            value == "**" -> bold = !bold
            value == "*" -> italic = !italic
            value.startsWith("[[") -> add(Span(g[2].ifEmpty { g[1] }, link = g[1]))
            value.startsWith("[^") -> value.substring(2, value.length - 1).let { name ->
                val memo = if (REF.matches(value)) name.toLong() else null
                add(if (memo != null) Span("", ref = memo) else Span("", note = name))
            }
            g[4].isNotEmpty() -> add(Span(g[3].replace("*", "").replace("`", ""), url = g[4]))
            g[5].isNotEmpty() -> {
                val url = g[5].trimEnd('.', ',', ';', ':', '!', '?', '*', '~')
                from = token.range.first + url.length
                add(Span(url, url = url))
            }
            g[6].isNotEmpty() -> add(Span(g[6], code = true))
            else -> add(Span(g[7]))
        }
    }
    text(line.length)
    return spans
}

private fun opensItalic(line: String, at: Int): Boolean {
    if (line.getOrNull(at - 1)?.isLetterOrDigit() == true || line.getOrNull(at + 1)?.isWhitespace() != false) return false
    val close = line.indexOf('*', at + 1)
    return close > at + 1 && !line[close - 1].isWhitespace() && line.getOrNull(close + 1) != '*'
}

/** 표 한 줄을 칸으로 나눈다. 링크와 코드 안의 |는 칸을 나누지 않는다. */
fun cells(row: String): List<String> {
    val text = row.trim().removePrefix("|").removeSuffix("|")
    val cells = ArrayList<String>()
    var start = 0
    var i = 0
    while (i < text.length) {
        val skip = when {
            text[i] == '\\' -> i + 2
            text.startsWith("[[", i) -> LINK.matchAt(text, i)?.let { it.range.last + 1 } ?: (i + 1)
            text[i] == '`' -> text.indexOf('`', i + 1).let { if (it < 0) i + 1 else it + 1 }
            else -> i + 1
        }
        if (text[i] == '|') {
            cells += text.substring(start, i).trim()
            start = i + 1
        }
        i = skip
    }
    cells += text.substring(minOf(start, text.length)).trim()
    return cells
}

/** 문법 기호와 각주를 뺀 글 */
fun plain(text: String): String = when {
    isRow(text) -> if (DIVIDER.matches(text.trim())) "" else cells(text).map(::plain).filter { it.isNotEmpty() }.joinToString(" · ")
    else -> parseInline(text).joinToString("") { it.text }.replace(BREAK, " ")
}

val BREAK = Regex("""<br\s*/?>""")

/** 목록이나 안내문 기호까지 뺀 글 */
fun plainLine(line: String): String = plain(content(line)).trim()

private fun content(line: String): String {
    val text = line.removeHeading().replace(TAG, "").removePrefix(">").trim()
    return ITEM.find(text)?.takeIf { it.groupValues[2].length == 1 }?.groupValues?.get(3)?.let { CHECK.replace(it, "") } ?: text
}

fun photoIn(line: String): String? = PHOTO.matchEntire(line.trim())?.groupValues?.get(1)

private val CHECK = Regex("""^\[([ xX])\]\s+""")

/** 출처로 적어 둔 줄. 이름과 내용 */
internal fun noteIn(line: String): Pair<String, String>? = NOTE_LINE.find(line)?.let { it.groupValues[1] to it.groupValues[2] }

/** 한 줄을 문장과 취소선 단위로 나눈다. 이어 붙이면 언제나 원래 줄과 같다. 표의 줄은 나누지 않는다. */
fun sentences(line: String): List<String> {
    if (isRow(line)) return listOf(line)
    val parts = ArrayList<String>()
    var start = 0
    var i = 0
    fun cut(end: Int) {
        if (end > start) parts += line.substring(start, end)
        start = end
        i = end
    }
    /** 각주와 뒤따르는 공백까지 지난 자리. 문장이 끝나지 않았으면 -1 */
    fun ending(from: Int): Int {
        var p = from
        while (true) p = ANY_REF.matchAt(line, p)?.let { it.range.last + 1 } ?: break
        if (p == line.length) return p
        if (!line[p].isWhitespace()) return -1
        while (p < line.length && line[p].isWhitespace()) p++
        return p
    }
    while (i < line.length) {
        if (line.startsWith("~~", i)) {
            val close = line.indexOf("~~", i + 2)
            if (close < 0) break
            if (i > start) cut(i)
            val end = ending(close + 2)
            if (end < 0) i = close + 2 else cut(end)
        } else if (line[i] in ".!?…" && !line.substring(start, i).trim().all(Char::isDigit)) {
            val end = ending(i + 1)
            if (end < 0) i++ else cut(end)
        } else {
            i++
        }
    }
    cut(line.length)
    return parts
}

fun isJoke(sentence: String) = sentence.trimStart().removePrefix("- ").startsWith("~~")

/** 비교할 때의 단위: 분류, 정보상자 한 줄, 제목, 문장, 표의 한 줄 */
fun Content.units(): List<String> = buildList {
    if (categories.isNotEmpty()) add("분류: " + categories.joinToString(", "))
    info.forEach { add("${it.name}: ${plain(it.value)}") }
    val lines = body.split('\n')
    lines.zip(lines.kinds()).forEach { (line, kind) ->
        when (kind) {
            LineKind.BLANK, LineKind.DIVIDER, LineKind.FENCE -> {}
            LineKind.PHOTO -> add("사진")
            LineKind.CODE -> add(line)
            LineKind.HEADING, LineKind.ROW, LineKind.FOLD -> plainLine(line).takeIf { it.isNotEmpty() }?.let(::add)
            LineKind.NOTE -> add("각주: " + plain(noteIn(line)!!.second))
            LineKind.PROSE, LineKind.QUOTE -> sentences(content(line)).mapNotNullTo(this) { s -> plain(s).trim().ifEmpty { null } }
        }
    }
}

// ── 화면에 그릴 덩어리 ──

sealed interface Block {
    data class Text(val text: String) : Block

    /** @property done 할 일이면 끝냈는지 */
    data class Item(val depth: Int, val marker: String, val text: String, val done: Boolean? = null) : Block
    data class Quote(val lines: List<String>) : Block

    /** @property right 오른쪽으로 맞출 칸 */
    data class Table(val head: List<String>, val rows: List<List<String>>, val right: List<Boolean>) : Block
    data class Code(val text: String) : Block
    data class Photo(val name: String) : Block
    data class Fold(val title: String, val blocks: List<Block>) : Block
}

fun parseBlocks(lines: List<String>): List<Block> = blocks(lines, lines.kinds())

private fun blocks(lines: List<String>, kinds: List<LineKind>): List<Block> = buildList {
    var i = 0
    fun run(vararg wanted: LineKind): List<String> {
        val from = i
        while (i < lines.size && kinds[i] in wanted) i++
        return lines.subList(from, i)
    }
    while (i < lines.size) {
        val line = lines[i]
        when (kinds[i]) {
            LineKind.BLANK, LineKind.NOTE -> i++
            LineKind.PHOTO -> add(Block.Photo(photoIn(line)!!)).also { i++ }
            LineKind.QUOTE -> add(Block.Quote(run(LineKind.QUOTE).map { it.removePrefix(">").trim() }.filter { it.isNotEmpty() }))
            LineKind.FENCE, LineKind.CODE -> {
                i++
                add(Block.Code(run(LineKind.CODE).joinToString("\n")))
                i++
            }
            LineKind.ROW, LineKind.DIVIDER -> {
                val rows = run(LineKind.ROW, LineKind.DIVIDER)
                val at = rows.indexOfFirst { DIVIDER.matches(it.trim()) }
                val table = rows.filterNot { DIVIDER.matches(it.trim()) }.map(::cells)
                if (table.isEmpty()) continue
                val width = table.maxOf { it.size }
                val full = table.map { row -> row + List(width - row.size) { "" } }
                val align = if (at < 0) emptyList() else cells(rows[at])
                val head = if (at == 1) full.first() else emptyList()
                add(Block.Table(head.takeIf { row -> row.any { it.isNotEmpty() } }.orEmpty(), if (at == 1) full.drop(1) else full, List(width) { c -> align.getOrNull(c)?.let { it.endsWith(":") && !it.startsWith(":") } == true }))
            }
            LineKind.FOLD -> {
                val start = i
                var depth = 0
                do {
                    depth += Regex("<details").findAll(lines[i]).count() - Regex("</details>").findAll(lines[i]).count()
                    i++
                } while (i < lines.size && depth > 0)
                val inside = lines.subList(start, i)
                val title = inside.firstNotNullOfOrNull { Regex("<summary>(.*?)(</summary>|$)").find(it)?.groupValues?.get(1) }.orEmpty()
                val rest = inside.map { it.replace(Regex("<summary>.*?(</summary>|$)"), "").replace(TAG, "") }
                if (title.isNotEmpty() || rest.any { it.isNotBlank() }) add(Block.Fold(plain(title).ifEmpty { "펼치기" }, parseBlocks(rest)))
            }
            LineKind.PROSE, LineKind.HEADING -> {
                i++
                val item = ITEM.find(line)
                when {
                    // "2026. 겨울"처럼 숫자로 시작하는 글은 목록이 아니다.
                    item == null -> add(Block.Text(line.trim()))
                    else -> {
                        val (space, marker, text) = item.destructured
                        val check = CHECK.find(text)
                        add(Block.Item((space.length + 1) / 2, if (marker[0].isDigit()) marker else "•", CHECK.replace(text, ""), check?.let { it.groupValues[1] != " " }))
                    }
                }
            }
        }
    }
}
