package com.supervisor515.mywiki.core.wiki

import kotlinx.serialization.Serializable

/** 정보상자 한 줄 */
@Serializable
data class InfoRow(val name: String, val value: String)

/** 문서 한 판의 내용. 본문은 [Markup]의 문법을 따른다. */
@Serializable
data class Content(
    val categories: List<String> = emptyList(),
    val info: List<InfoRow> = emptyList(),
    val body: String = "",
) {
    /** 역사에 보여 주는 글자 수 */
    val size: Int
        get() = body.lineSequence().sumOf { plain(it.removeHeading()).length } +
            info.sumOf { it.name.length + plain(it.value).length }
}

/** 내가 쓴 그대로의 글. 저장한 뒤에는 [text]를 바꾸지 않는다. */
@Serializable
data class Memo(
    val id: Long,
    val at: Long,
    val text: String,
    val photos: List<String> = emptyList(),
    /** 아직 문서에 넣지 않았다. */
    val waiting: Boolean = false,
)

@Serializable
data class Category(val name: String, val parent: String? = null, val description: String = "")

enum class Editor { ME, AI, REVERT }

/** 문서의 판. [n]은 1부터 빠짐없이 이어진다. */
@Serializable
data class Revision(
    val docId: Long,
    val n: Int,
    val at: Long,
    val by: Editor,
    val summary: String,
    val delta: Int,
    val content: Content,
    val gone: Boolean = false,
)

@Serializable
data class Document(
    val id: Long,
    val title: String,
    val content: Content,
    val rev: Int,
    val updatedAt: Long,
    val parentId: Long? = null,
    val locked: Boolean = false,
    val gone: Boolean = false,
) {
    val sections: List<Section> by lazy(LazyThreadSafetyMode.PUBLICATION) { parseSections(content.body) }

    /** 본문과 정보상자에서 가리키는 제목들 */
    val links: Set<String> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        LINK.findAll(content.allText()).mapTo(LinkedHashSet()) { it.groupValues[1] }
    }

    /** 이 문서에 들어간 메모. 글 속의 표시로 찾고, 화면에는 보이지 않는다. */
    val memoIds: List<Long> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        REF.findAll(content.allText()).map { it.groupValues[1].toLong() }.distinct().toList()
    }

    /** 이름을 붙여 적어 둔 각주. 짧은 설명이나 웹 출처다. */
    val notes: Map<String, String> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val lines = content.body.split('\n')
        lines.zip(lines.kinds()).filter { it.second == LineKind.NOTE }.mapNotNull { noteIn(it.first) }.toMap()
    }

    /** 글에서 가리킨 각주의 이름과 내용. 처음 나온 차례가 곧 번호다. */
    val footnotes: List<Pair<String, String>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val lines = content.body.split('\n')
        val shown = content.info.map { it.value } + lines.zip(lines.kinds()).filter { it.second != LineKind.NOTE && it.second != LineKind.CODE }.map { it.first }
        shown.flatMap { line -> NOTE.findAll(line).map { it.groupValues[1] } }.distinct().mapNotNull { name -> notes[name]?.let { name to it } }
    }

    internal val searchText: String by lazy(LazyThreadSafetyMode.PUBLICATION) { bodyText().lowercase() }

    /** 문법 기호를 뺀 본문을 한 줄로 이은 것 */
    fun bodyText(): String {
        val lines = content.body.split('\n')
        return lines.zip(lines.kinds()).filterNot { it.second in SILENT }
            .joinToString(" ") { (line, kind) -> if (kind == LineKind.CODE) line else plainLine(line) }
    }

    /** 표, 안내문, 목록이 아닌 첫 글. 문서를 짧게 소개할 때 쓴다. */
    val intro: List<String> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val lines = content.body.split('\n')
        lines.zip(lines.kinds()).filter { it.second == LineKind.PROSE }.map { it.first }.take(3)
    }
}

private val SILENT = setOf(LineKind.BLANK, LineKind.DIVIDER, LineKind.FENCE, LineKind.PHOTO, LineKind.NOTE)

private fun Content.allText() = info.joinToString("\n") { it.value } + "\n" + body

/** 어느 한 순간의 위키 전체. 바꿀 때는 [Change]를 만들어 [plus]로 새 위키를 얻는다. */
class Wiki(
    documents: Collection<Document> = emptyList(),
    memos: Collection<Memo> = emptyList(),
    val redirects: Map<String, Long> = emptyMap(),
    categories: Collection<Category> = emptyList(),
) {
    /** 지운 문서도 들어 있다. */
    val byId: Map<Long, Document> = documents.associateBy { it.id }
    val documents: List<Document> = byId.values.filterNot { it.gone }.sortedWith(compareBy(KOREAN) { it.title })
    val memoById: Map<Long, Memo> = memos.associateBy { it.id }

    /** 새로 쓴 것부터 */
    val memos: List<Memo> = memoById.values.sortedWith(compareByDescending<Memo> { it.at }.thenByDescending { it.id })
    val waiting: List<Memo> = this.memos.filter { it.waiting }
    val categories: Map<String, Category> = categories.associateByTo(LinkedHashMap()) { it.name }

    private val byTitle: Map<String, Document> = byId.values.associateBy { it.title }

    private val backlinks: Map<Long, List<Document>>

    /** 언급했지만 아직 없는 제목과 언급한 문서 수. 많이 언급한 것부터 */
    val missing: List<Pair<String, Int>>
    private val memoUses: Map<Long, List<Document>>
    private val inCategory: Map<String, List<Document>>
    val uncategorized: List<Document> = this.documents.filter { it.content.categories.isEmpty() }

    init {
        val back = HashMap<Long, MutableList<Document>>()
        val absent = HashMap<String, Int>()
        val uses = HashMap<Long, MutableList<Document>>()
        val members = HashMap<String, MutableList<Document>>()
        for (doc in this.documents) {
            val targets = HashSet<Long>()
            for (title in doc.links) {
                val target = find(title)
                if (target == null) absent.merge(title, 1, Int::plus) else targets += target.id
            }
            targets.filter { it != doc.id }.forEach { back.getOrPut(it, ::ArrayList) += doc }
            doc.memoIds.forEach { uses.getOrPut(it, ::ArrayList) += doc }
            doc.content.categories.forEach { members.getOrPut(it, ::ArrayList) += doc }
        }
        backlinks = back
        missing = absent.toList().sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy(KOREAN) { it.first })
        memoUses = uses
        inCategory = members
    }

    /** 제목이나 넘겨주기로 지금 있는 문서를 찾는다. */
    fun find(title: String): Document? =
        byTitle[title]?.takeUnless { it.gone } ?: redirects[title]?.let(byId::get)?.takeUnless { it.gone }

    /** 지운 문서까지 찾는다. */
    fun findAny(title: String): Document? = find(title) ?: byTitle[title]

    fun linksTo(doc: Document): List<Document> = backlinks[doc.id].orEmpty()

    fun mentioning(title: String): List<Document> = documents.filter { title in it.links }

    fun usesOf(memo: Memo): List<Document> = memoUses[memo.id].orEmpty()

    fun aliasesOf(doc: Document): List<String> = redirects.filterValues { it == doc.id }.keys.sortedWith(KOREAN)

    fun children(category: String?): List<Category> = categories.values.filter { it.parent == category }

    /** 위키 안의 모든 내부 링크 수 (서로 다른 문서 사이의 연결) */
    val totalLinks: Int = backlinks.values.sumOf { it.size }

    fun documentsIn(category: String): List<Document> = inCategory[category].orEmpty()

    /** 하위 분류까지 합친 문서 목록. 여러 분류에 든 문서는 한 번만 담는다. */
    fun documentsInTree(category: String): List<Document> {
        val seen = LinkedHashSet<String>()
        fun visit(name: String) {
            if (seen.add(name)) children(name).forEach { visit(it.name) }
        }
        visit(category)
        val byId = LinkedHashMap<Long, Document>()
        seen.forEach { name -> documentsIn(name).forEach { byId[it.id] = it } }
        return byId.values.sortedWith(compareBy(KOREAN) { it.title })
    }

    /** 하위 분류까지 합친 문서 수. 여러 분류에 든 문서는 한 번만 센다. */
    fun countIn(category: String): Int {
        val seen = LinkedHashSet<String>()
        fun visit(name: String) {
            if (seen.add(name)) children(name).forEach { visit(it.name) }
        }
        visit(category)
        return seen.flatMapTo(HashSet()) { name -> documentsIn(name).map { it.id } }.size
    }

    /** 다른 문서에서 많이 가리키거나 꾸준히 자란 중심 문서 */
    fun hubs(limit: Int = 5): List<Document> = documents
        .sortedWith(
            compareByDescending<Document> { linksTo(it).size }
                .thenByDescending { it.rev }
                .thenByDescending { it.content.body.length }
                .thenBy(KOREAN) { it.title },
        )
        .take(limit)

    operator fun plus(change: Change): Wiki = Wiki(
        documents = (byId + change.documents.associateBy { it.id }).values,
        memos = (memoById + change.memos.associateBy { it.id }).values,
        redirects = redirects.toMutableMap().apply {
            change.redirects.forEach { (title, id) -> if (id == null) remove(title) else put(title, id) }
        },
        categories = (categories + change.categories.associateBy { it.name }).values,
    )
}
