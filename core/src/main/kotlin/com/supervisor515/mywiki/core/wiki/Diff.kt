package com.supervisor515.mywiki.core.wiki

enum class DiffKind { SAME, ADDED, REMOVED }

data class DiffRow(val kind: DiffKind, val text: String)

/** 비교 화면의 한 줄. [skipped]가 0보다 크면 그만큼의 같은 줄을 접었다는 뜻이다. */
data class DiffLine(val kind: DiffKind, val text: String, val skipped: Int = 0)

fun diff(before: List<String>, after: List<String>): List<DiffRow> {
    var head = 0
    while (head < before.size && head < after.size && before[head] == after[head]) head++
    var tail = 0
    while (tail < before.size - head && tail < after.size - head &&
        before[before.size - 1 - tail] == after[after.size - 1 - tail]
    ) tail++

    val a = before.subList(head, before.size - tail)
    val b = after.subList(head, after.size - tail)
    return before.take(head).map { DiffRow(DiffKind.SAME, it) } +
        middle(a, b) +
        before.takeLast(tail).map { DiffRow(DiffKind.SAME, it) }
}

private fun middle(a: List<String>, b: List<String>): List<DiffRow> {
    // 표가 너무 커지면 통째로 바뀐 것으로 본다.
    if (a.size.toLong() * b.size > 4_000_000) {
        return a.map { DiffRow(DiffKind.REMOVED, it) } + b.map { DiffRow(DiffKind.ADDED, it) }
    }
    val common = Array(a.size + 1) { IntArray(b.size + 1) }
    for (i in a.indices.reversed()) for (j in b.indices.reversed()) {
        common[i][j] = if (a[i] == b[j]) common[i + 1][j + 1] + 1 else maxOf(common[i + 1][j], common[i][j + 1])
    }
    val rows = ArrayList<DiffRow>()
    var i = 0
    var j = 0
    while (i < a.size || j < b.size) {
        if (i < a.size && j < b.size && a[i] == b[j]) {
            rows += DiffRow(DiffKind.SAME, a[i])
            i++
            j++
        } else if (i < a.size && (j >= b.size || common[i + 1][j] >= common[i][j + 1])) {
            rows += DiffRow(DiffKind.REMOVED, a[i++])
        } else {
            rows += DiffRow(DiffKind.ADDED, b[j++])
        }
    }
    return rows
}

/** 바뀐 곳의 앞뒤 한 줄만 남기고 접는다. 바뀐 것이 없으면 빈 목록 */
fun List<DiffRow>.folded(): List<DiffLine> {
    val lines = ArrayList<DiffLine>()
    var i = 0
    while (i < size) {
        val row = this[i]
        if (row.kind != DiffKind.SAME) {
            lines += DiffLine(row.kind, row.text)
            i++
            continue
        }
        var end = i
        while (end < size && this[end].kind == DiffKind.SAME) end++
        if (i == 0 && end == size) return emptyList()
        val head = if (i == 0) 0 else 1
        val tail = if (end == size) 0 else 1
        val run = subList(i, end)
        if (run.size <= head + tail) {
            run.mapTo(lines) { DiffLine(DiffKind.SAME, it.text) }
        } else {
            run.take(head).mapTo(lines) { DiffLine(DiffKind.SAME, it.text) }
            lines += DiffLine(DiffKind.SAME, "", skipped = run.size - head - tail)
            run.takeLast(tail).mapTo(lines) { DiffLine(DiffKind.SAME, it.text) }
        }
        i = end
    }
    return lines
}
