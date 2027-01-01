package com.supervisor515.mywiki.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.supervisor515.mywiki.core.wiki.Category
import com.supervisor515.mywiki.core.wiki.Document
import com.supervisor515.mywiki.core.wiki.Memo
import com.supervisor515.mywiki.core.wiki.Wiki
import com.supervisor515.mywiki.core.wiki.byInitial
import com.supervisor515.mywiki.core.wiki.filterByTitle
import com.supervisor515.mywiki.core.wiki.plainLine
import com.supervisor515.mywiki.data.TidyJob
import kotlinx.coroutines.launch

@Composable
fun CategoriesTab() {
    val ui = ui
    val wiki = ui.wiki
    val tree = remember(wiki) { wiki.categoryTree() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
        item { ScreenTitle("분류") }
        if (tree.isEmpty()) item { Quiet("아직 분류가 없어요. 문서의 더보기에서 분류를 정할 수 있어요.") }
        items(tree, key = { it.first.name }) { (category, depth) ->
            ListRow(
                category.name, trailing = "문서 ${wiki.countIn(category.name)}개", kind = RowKind.LINK, indent = depth,
            ) { ui.nav.open(Route.CategoryPage(category.name)) }
        }
        item {
            Band()
            ListRow("분류 대기", trailing = "${wiki.uncategorized.size}개") { ui.nav.open(Route.Uncategorized) }
            ListRow("만들어야 할 문서", trailing = "${wiki.missing.size}개") { ui.nav.open(Route.Missing) }
            ListRow("내 메모", trailing = "${wiki.memos.size}개") { ui.nav.open(Route.Memos()) }
            ListRow("모든 문서", trailing = "${wiki.documents.size}개") { ui.nav.open(Route.AllDocuments()) }
            if (wiki.documents.isNotEmpty()) ListRow("임의 문서") { ui.open(wiki.documents.random()) }
        }
    }
}

/** 상위 분류 바로 아래에 하위 분류가 오도록 늘어놓는다. 서로를 상위로 둔 분류도 빠뜨리지 않는다. */
internal fun Wiki.categoryTree(): List<Pair<Category, Int>> {
    val rows = LinkedHashMap<String, Pair<Category, Int>>()
    fun visit(category: Category, depth: Int) {
        if (category.name in rows) return
        rows[category.name] = category to depth
        children(category.name).forEach { visit(it, depth + 1) }
    }
    children(null).forEach { visit(it, 0) }
    categories.values.forEach { visit(it, 0) }
    // 문서가 모두 떠난 분류는 보여 주지 않는다.
    return rows.values.filter { countIn(it.first.name) > 0 }
}

@Composable
fun CategoryScreen(name: String) {
    val ui = ui
    val wiki = ui.wiki
    val category = wiki.categories[name]
    val documents = wiki.documentsIn(name)
    val children = wiki.children(name).filter { wiki.countIn(it.name) > 0 }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Space.x6)) {
        item {
            category?.parent?.let { parent ->
                Row(Modifier.screenPadding(), verticalAlignment = Alignment.CenterVertically) {
                    Text("상위 분류:", style = type.support, color = colors.ink2)
                    TextAction(parent, style = type.support) { ui.nav.open(Route.CategoryPage(parent)) }
                }
            }
            if (!category?.description.isNullOrEmpty()) {
                Text(category.description, Modifier.screenPadding().padding(top = 6.dp), style = type.row, color = colors.ink)
            }
        }
        if (children.isNotEmpty()) item {
            PageHeading("하위 분류")
            children.forEach {
                ListRow(it.name, trailing = "문서 ${wiki.countIn(it.name)}개", kind = RowKind.LINK) { ui.nav.open(Route.CategoryPage(it.name)) }
            }
        }
        item {
            PageHeading("‘$name’ 분류의 문서 ${documents.size}개")
            if (documents.isEmpty()) Quiet(if (children.isEmpty()) "아직 문서가 없어요." else "이 분류에 바로 속한 문서는 없어요.")
        }
        index(documents, ui)
    }
}

@Composable
fun PageHeading(text: String) {
    Column(Modifier.screenPadding().padding(top = 24.dp, bottom = Space.x2)) {
        Text(text, Modifier.padding(bottom = 6.dp).semantics { heading() }, style = type.section, color = colors.ink)
        Line()
    }
}

/** 첫 글자의 초성을 왼쪽에 붙인 문서 목록 */
private fun LazyListScope.index(documents: List<Document>, ui: WikiUi, showMeta: Boolean = false) {
    documents.byInitial().forEach { (initial, group) ->
        itemsIndexed(group, key = { _, doc -> doc.id }) { i, doc ->
            Box {
                if (i == 0) Text(
                    initial.toString(), Modifier.padding(start = Space.x5, top = 13.dp),
                    style = type.item, color = colors.ink3,
                )
                ListRow(
                    doc.title,
                    Modifier.padding(start = 34.dp),
                    sub = if (showMeta) doc.firstWords() else null,
                    trailing = if (showMeta) doc.content.categories.firstOrNull() else null,
                    kind = RowKind.LINK,
                ) { ui.open(doc) }
            }
        }
    }
}

@Composable
fun AllDocumentsScreen(route: Route.AllDocuments = Route.AllDocuments()) {
    val ui = ui
    val wiki = ui.wiki
    val field = rememberTextFieldState()
    val query = field.text.toString()
    var sort by rememberSaveable { mutableStateOf(route.sort) }
    var selectedCategory by rememberSaveable { mutableStateOf(route.category) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    val categoryChips = remember(wiki, selectedCategory) {
        val top = wiki.children(null).filter { wiki.countIn(it.name) > 0 }.map { it.name }
        if (selectedCategory != null && selectedCategory !in top && wiki.countIn(selectedCategory!!) > 0) {
            listOf(selectedCategory!!) + top
        } else {
            top
        }
    }
    val activeCategory = selectedCategory?.takeIf { wiki.countIn(it) > 0 }
    val base = remember(wiki, activeCategory) {
        activeCategory?.let(wiki::documentsInTree) ?: wiki.documents
    }
    val filtered = remember(base, query, wiki) { base.filterByTitle(query, wiki) }
    val sorted = remember(filtered, sort, wiki) {
        when (sort) {
            DocSort.RECENT -> filtered.sortedWith(compareByDescending<Document> { it.updatedAt }.thenBy { it.title })
            DocSort.TITLE -> filtered
            DocSort.LINKS -> filtered.sortedWith(
                compareByDescending<Document> { wiki.linksTo(it).size }
                    .thenByDescending { it.rev }
                    .thenByDescending { it.updatedAt },
            )
            DocSort.SIZE -> filtered.sortedWith(compareByDescending<Document> { it.content.body.length }.thenByDescending { it.updatedAt })
        }
    }
    val groups = remember(sorted, sort) { if (sort == DocSort.TITLE) sorted.byInitial() else emptyList() }
    val groupOffsets = remember(groups) {
        var offset = 1 // 0번 항목은 문서 개수 줄
        groups.map { (initial, list) -> (initial to offset).also { offset += list.size } }
    }

    Column(Modifier.fillMaxSize()) {
        if (wiki.documents.isNotEmpty()) {
            WikiField(
                field, "문서 걸러 보기", "제목이나 초성으로 걸러 보기",
                Modifier.screenPadding().padding(top = Space.x1, bottom = Space.x2),
            )
            Box(Modifier.screenPadding().padding(bottom = Space.x2)) {
                Segments(
                    listOf(
                        DocSort.RECENT to "최근 수정",
                        DocSort.TITLE to "가나다",
                        DocSort.LINKS to "연결 많은 순",
                        DocSort.SIZE to "긴 문서",
                    ),
                    sort,
                ) { sort = it }
            }
            if (categoryChips.isNotEmpty()) {
                LazyRow(
                    Modifier.fillMaxWidth().padding(bottom = Space.x2).selectableGroup(),
                    contentPadding = PaddingValues(horizontal = Space.x5),
                    horizontalArrangement = Arrangement.spacedBy(Space.x2),
                ) {
                    item {
                        Chip("전체 ${wiki.documents.size}", selected = activeCategory == null) { selectedCategory = null }
                    }
                    items(categoryChips, key = { it }) { name ->
                        Chip("$name ${wiki.countIn(name)}", selected = activeCategory == name) { selectedCategory = name }
                    }
                }
            }
            if (sort == DocSort.TITLE && groupOffsets.size > 1) {
                LazyRow(
                    Modifier.fillMaxWidth().padding(bottom = Space.x1),
                    contentPadding = PaddingValues(horizontal = Space.x5),
                    horizontalArrangement = Arrangement.spacedBy(Space.x1),
                ) {
                    items(groupOffsets, key = { it.first }) { (initial, index) ->
                        Box(
                            Modifier.widthIn(min = 38.dp).heightIn(min = 36.dp)
                                .clip(RoundedCornerShape(10.dp)).background(colors.fill)
                                .clickable(role = Role.Button) { scope.launch { listState.animateScrollToItem(index) } }
                                .padding(horizontal = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) { Text(initial.toString(), style = type.support, color = colors.ink2) }
                    }
                }
            }
            Line()
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), listState, contentPadding = PaddingValues(bottom = Space.x6)) {
            if (wiki.documents.isEmpty()) {
                item { Quiet("아직 문서가 없어요.") }
                return@LazyColumn
            }
            item {
                Text(
                    "문서 ${sorted.size}개" + (activeCategory?.let { " · $it" }.orEmpty()),
                    Modifier.screenPadding().padding(top = Space.x3, bottom = Space.x1),
                    style = type.meta, color = colors.ink3,
                )
            }
            if (sorted.isEmpty()) {
                item { Quiet("조건에 맞는 문서가 없어요.") }
            } else if (sort == DocSort.TITLE) {
                index(sorted, ui, showMeta = true)
            } else {
                items(sorted, key = { it.id }) { doc ->
                    val trailing = when (sort) {
                        DocSort.RECENT -> listOfNotNull(doc.content.categories.firstOrNull(), ui.dates.ago(doc.updatedAt)).joinToString(" · ")
                        DocSort.LINKS -> "연결 ${wiki.linksTo(doc).size}개"
                        DocSort.SIZE -> "%,d자".format(doc.content.size)
                        DocSort.TITLE -> doc.content.categories.firstOrNull()
                    }
                    ListRow(doc.title, sub = doc.firstWords(), trailing = trailing, kind = RowKind.LINK) { ui.open(doc) }
                }
            }
        }
    }
}

@Composable
fun UncategorizedScreen() {
    val ui = ui
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Space.x6)) {
        if (ui.wiki.uncategorized.isEmpty()) item { Quiet("분류를 기다리는 문서가 없어요.") }
        items(ui.wiki.uncategorized, key = { it.id }) { doc ->
            Row(Modifier.padding(end = Space.x5), verticalAlignment = Alignment.CenterVertically) {
                ListRow(doc.title, Modifier.weight(1f), sub = doc.firstWords(), kind = RowKind.LINK) { ui.open(doc) }
                Chip("분류 고르기") { ui.nav.open(Sheet.Categories(doc.id)) }
            }
        }
    }
}

fun Document.firstWords(): String? =
    intro.firstOrNull()?.let { plainLine(it).take(60) }

@Composable
fun MissingScreen() {
    val ui = ui
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Space.x6)) {
        item { Quiet(if (ui.wiki.missing.isEmpty()) "빠진 문서가 없어요." else "다른 문서에서 언급했지만 아직 쓰지 않은 문서예요.") }
        items(ui.wiki.missing, key = { it.first }) { (title, count) ->
            ListRow(title, trailing = "${count}개 문서에서 언급", kind = RowKind.MISSING) { ui.openTitle(title) }
        }
    }
}

@Composable
fun MemosScreen(route: Route.Memos) {
    val ui = ui
    val wiki = ui.wiki
    val doc = route.docId?.let(wiki.byId::get)
    val jobs by ui.model.jobs.collectAsStateWithLifecycle()
    val orders = jobs.orders()
    val memos = remember(wiki, route, orders) {
        when {
            doc != null -> doc.memoIds.filter { it !in orders }.mapNotNull(wiki.memoById::get).sortedByDescending { it.at }
            route.waitingOnly -> wiki.waiting
            else -> wiki.memos
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Space.x6)) {
        item { Quiet((if (doc != null) "‘${doc.title}’ 문서에 쓰인 메모예요. " else "") + "쓴 그대로 보관하고, AI가 고치지 않아요.") }
        val idle = if (route.waitingOnly) memos.filter { jobs[it.id]?.state != TidyJob.State.QUEUED } else emptyList()
        if (idle.isNotEmpty() && ui.model.tidying.connected) item {
            WikiButton("모두 정리하기", Modifier.screenPadding().padding(bottom = Space.x4).fillMaxWidth()) { ui.model.tidy(idle.map { it.id }) }
        }
        if (memos.isEmpty()) item { Quiet(if (route.waitingOnly) "자리를 기다리는 메모가 없어요." else "아직 메모가 없어요.") }
        items(memos, key = { it.id }) { memo ->
            Column(Modifier.screenPadding().padding(bottom = 18.dp)) {
                Text(ui.dates.full(memo.at), Modifier.padding(bottom = 5.dp), style = type.meta, color = colors.ink3)
                MemoBox(memo)
                MemoUses(memo)
            }
        }
    }
}

/** 메모가 쓰인 문서. 아직 자리가 없으면 넣을 문서를 고르게 한다. */
@Composable
fun MemoUses(memo: Memo) {
    val ui = ui
    val uses = ui.wiki.usesOf(memo)
    val jobs by ui.model.jobs.collectAsStateWithLifecycle()
    when {
        memo.waiting && jobs[memo.id]?.state == TidyJob.State.QUEUED ->
            TextAction("정리를 기다리는 중", style = type.support) { ui.nav.open(Route.Saved(memo.id)) }
        memo.waiting -> Row {
            if (ui.model.tidying.connected) TextAction("정리하기", style = type.support) { ui.model.tidy(listOf(memo.id)) }
            TextAction("문서에 넣기", style = type.support) { ui.nav.open(Sheet.Place(memo.id)) }
        }
        uses.isEmpty() -> Text(
            "지금은 어느 문서에도 쓰이지 않아요", Modifier.padding(top = 5.dp), style = type.support, color = colors.ink2,
        )
        else -> WikiText(
            "쓰인 문서: " + uses.joinToString(", ") { "[[${it.title}]]" },
            Modifier.padding(top = 5.dp), type.support, colors.ink2,
        )
    }
}
