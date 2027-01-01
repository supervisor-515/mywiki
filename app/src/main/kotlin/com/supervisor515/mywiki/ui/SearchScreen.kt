package com.supervisor515.mywiki.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.supervisor515.mywiki.core.wiki.SearchResults
import com.supervisor515.mywiki.core.wiki.TextHit
import com.supervisor515.mywiki.core.wiki.cleanTitle
import com.supervisor515.mywiki.core.wiki.search
import com.supervisor515.mywiki.core.wiki.withRo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun SearchScreen() {
    val ui = ui
    val wiki = ui.wiki
    val field = rememberTextFieldState()
    val query = field.text.toString()
    // 글자를 치는 동안에도 앞의 결과를 그대로 두어 깜빡이지 않게 한다.
    val found by produceState("" to SearchResults(), wiki, query) {
        value = withContext(Dispatchers.Default) { query to wiki.search(query) }
    }
    val results = found.second
    val topCategories = remember(wiki) { wiki.children(null).filter { wiki.countIn(it.name) > 0 } }
    Column(Modifier.fillMaxSize()) {
        WikiField(
            field, "검색", "제목, 본문, 메모 찾기",
            Modifier.padding(horizontal = Space.x5, vertical = 10.dp), autoFocus = query.isEmpty(),
        )
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = Space.x6)) {
            if (query.isBlank()) {
                item { Quiet("초성만 넣어도 찾아요. 예를 들어 ㄱㅊㅉㄱ") }
                if (ui.pinnedDocs.isNotEmpty()) {
                    item { Cap("고정한 문서") }
                    items(ui.pinnedDocs.take(5), key = { "pin-${it.id}" }) { doc ->
                        ListRow(
                            doc.title,
                            sub = doc.firstWords(),
                            trailing = doc.content.categories.firstOrNull(),
                            kind = RowKind.LINK,
                        ) { ui.open(doc) }
                    }
                }
                if (ui.recentDocs.isNotEmpty()) {
                    item {
                        if (ui.pinnedDocs.isNotEmpty()) Band()
                        Cap("최근 본 문서")
                    }
                    items(ui.recentDocs.take(5), key = { "recent-${it.id}" }) { doc ->
                        ListRow(
                            doc.title,
                            sub = doc.firstWords(),
                            trailing = doc.content.categories.firstOrNull() ?: ui.dates.ago(doc.updatedAt),
                            kind = RowKind.LINK,
                        ) { ui.open(doc) }
                    }
                }
                if (topCategories.isNotEmpty()) {
                    item {
                        if (ui.pinnedDocs.isNotEmpty() || ui.recentDocs.isNotEmpty()) Band()
                        Cap("분류로 바로 찾기", action = "전체") { ui.nav.root(Tab.CATEGORY) }
                        FlowRow(
                            Modifier.screenPadding().padding(bottom = Space.x2),
                            horizontalArrangement = Arrangement.spacedBy(Space.x2),
                            verticalArrangement = Arrangement.spacedBy(Space.x2),
                        ) {
                            topCategories.forEach { category ->
                                Chip("${category.name} ${wiki.countIn(category.name)}") {
                                    ui.nav.open(Route.AllDocuments(category = category.name))
                                }
                            }
                        }
                    }
                }
                if (wiki.documents.isNotEmpty()) {
                    item {
                        Band()
                        ListRow(
                            "모든 문서 빠르게 찾기",
                            sub = "정렬·분류·초성으로 찾아봐요",
                            trailing = "${wiki.documents.size}개",
                        ) { ui.nav.open(Route.AllDocuments()) }
                        ListRow("임의 문서") { ui.open(wiki.documents.random()) }
                    }
                }
                return@LazyColumn
            }
            if (results.titles.isNotEmpty()) {
                item { Cap("문서") }
                items(results.titles) { hit ->
                    ListRow(
                        hit.title, kind = RowKind.LINK,
                        trailing = if (hit.viaRedirect) "${hit.doc.title.withRo()} 넘어감" else hit.doc.content.categories.firstOrNull(),
                    ) { ui.open(hit.doc) }
                }
            }
            if (results.bodies.isNotEmpty()) {
                item { Cap("본문") }
                items(results.bodies) { hit -> TextHitRow(hit.item.title, hit) { ui.open(hit.item) } }
            }
            if (results.memos.isNotEmpty()) {
                item { Cap("내 메모") }
                items(results.memos) { hit ->
                    TextHitRow(null, hit, ui.dates.ago(hit.item.at)) { ui.nav.open(Sheet.MemoSource(hit.item.id)) }
                }
            }
            if (found.first == query) {
                if (results.isEmpty) item { Quiet("찾는 내용이 없어요.") }
                val title = cleanTitle(query)
                if (title.isNotEmpty() && results.titles.none { it.title == title }) item {
                    ListRow("‘$title’ 문서 만들기", kind = RowKind.MISSING) { ui.write(title) }
                }
            }
        }
    }
}

@Composable
private fun TextHitRow(title: String?, hit: TextHit<*>, trailing: String? = null, onClick: () -> Unit) {
    val text = buildAnnotatedString {
        append(hit.snippet)
        val end = (hit.match.last + 1).coerceAtMost(hit.snippet.length)
        if (hit.match.first < end) addStyle(SpanStyle(colors.ink, background = colors.mark), hit.match.first, end)
    }
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = Space.touch)
            .padding(horizontal = Space.x5, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(Space.x3), verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            if (title != null) Text(title, style = type.link, color = colors.accent)
            Text(text, style = type.support, color = colors.ink2, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (trailing != null) Text(trailing, style = type.meta, color = colors.ink3)
    }
}
