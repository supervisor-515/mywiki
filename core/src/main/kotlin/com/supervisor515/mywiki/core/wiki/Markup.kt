package com.supervisor515.mywiki.core.wiki

/*
 * 본문 문법. 앱 없이도 읽을 수 있도록 마크다운과 최대한 같게 했다.
 *
 *   ## 큰 단락        ### 하위 단락        - 목록
 *   [[문서]]  [[문서|보이는 글]]  ~~취소선~~  [^12] (12번 메모가 근거)
 *   ![사진](photo:파일이름)  (한 줄에 하나)
 */
internal val LINK = Regex("""\[\[([^\[\]|\n]+)(?:\|([^\[\]\n]*))?\]\]""")
internal val REF = Regex("""\[\^(\d{1,18})\]""")
internal val PHOTO = Regex("""!\[[^\]\n]*\]\(photo:([\w.-]+)\)""")
private val HEADING = Regex("""^(#{1,6})\s+(\S.*)$""")
private val TOKEN = Regex("""${LINK.pattern}|${REF.pattern}|~~""")

/** @property level 2는 큰 단락, 3은 하위 단락, 0은 첫 제목보다 앞에 있는 글 */
data class Section(val level: Int, val title: String, val number: String, val lines: List<String>)

fun parseSections(body: String): List<Section> {
    val sections = ArrayList<Section>()
    var level = 0
    var title = ""
    var number = ""
    var lines = ArrayList<String>()
    var major = 0
    var minor = 0
    fun close() {
        if (level > 0 || lines.any { it.isNotBlank() }) sections += Section(level, title, number, lines)
    }
    for (line in body.split('\n')) {
        val heading = HEADING.find(line)
        if (heading == null) {
            lines += line
            continue
        }
        close()
        lines = ArrayList()
        title = heading.groupValues[2].trim()
        // 큰 단락 없이 나온 하위 단락은 큰 단락으로 본다.
        if (heading.groupValues[1].length > 2 && major > 0) {
            level = 3
            number = "$major.${++minor}."
        } else {
            level = 2
            minor = 0
            number = "${++major}."
        }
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
data class Span(val text: String, val link: String? = null, val ref: Long? = null, val strike: Boolean = false)

fun parseInline(line: String): List<Span> {
    val spans = ArrayList<Span>()
    var strike = false
    var from = 0
    fun text(until: Int) {
        if (until > from) spans += Span(line.substring(from, until), strike = strike)
    }
    for (token in TOKEN.findAll(line)) {
        val value = token.value
        // 짝이 없는 ~~는 글자 그대로 둔다.
        if (value == "~~" && !strike && line.indexOf("~~", token.range.last + 1) < 0) continue
        text(token.range.first)
        from = token.range.last + 1
        when {
            value == "~~" -> strike = !strike
            value.startsWith("[^") -> spans += Span("", ref = token.groupValues[3].toLong(), strike = strike)
            else -> {
                val title = token.groupValues[1]
                spans += Span(token.groupValues[2].ifEmpty { title }, link = title, strike = strike)
            }
        }
    }
    text(line.length)
    return spans
}

/** 문법 기호와 각주를 뺀 글 */
fun plain(text: String): String = parseInline(text).joinToString("") { it.text }

fun photoIn(line: String): String? = PHOTO.matchEntire(line.trim())?.groupValues?.get(1)

/** 한 줄을 문장과 취소선 단위로 나눈다. 이어 붙이면 언제나 원래 줄과 같다. */
fun sentences(line: String): List<String> {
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
        while (true) p = REF.matchAt(line, p)?.let { it.range.last + 1 } ?: break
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

internal fun isJoke(sentence: String) = sentence.trimStart().removePrefix("- ").startsWith("~~")

/** 비교할 때의 단위: 분류, 정보상자 한 줄, 제목, 문장 */
fun Content.units(): List<String> = buildList {
    if (categories.isNotEmpty()) add("분류: " + categories.joinToString(", "))
    info.forEach { add("${it.name}: ${plain(it.value)}") }
    for (line in body.split('\n')) {
        val heading = HEADING.find(line)
        when {
            heading != null -> add(heading.groupValues[2].trim())
            photoIn(line) != null -> add("사진")
            else -> sentences(line).mapNotNullTo(this) { s -> plain(s).trim().ifEmpty { null } }
        }
    }
}
