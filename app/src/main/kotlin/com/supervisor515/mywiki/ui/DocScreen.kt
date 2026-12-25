package com.supervisor515.mywiki.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.supervisor515.mywiki.R
import com.supervisor515.mywiki.core.wiki.DiffKind
import com.supervisor515.mywiki.core.wiki.Document
import com.supervisor515.mywiki.core.wiki.Section
import com.supervisor515.mywiki.core.wiki.diff
import com.supervisor515.mywiki.core.wiki.folded
import com.supervisor515.mywiki.core.wiki.photoIn
import com.supervisor515.mywiki.core.wiki.plain
import com.supervisor515.mywiki.core.wiki.units

/** 문서를 한 줄씩 나눈 것. 아주 긴 문서도 보이는 만큼만 그린다. */
private sealed interface DocItem {
    data object Head : DocItem
    data object Contents : DocItem
    data class Heading(val index: Int) : DocItem
    data class Line(val text: String) : DocItem
    data object Foot : DocItem
}

@Composable
fun DocScreen(route: Route.Doc) {
    val ui = ui
    val live = ui.wiki.byId[route.id] ?: return
    if (route.rev == null) {
        if (live.gone) return NoDocScreen(live.title)
        val marked by produceState(emptySet<String>(), route.changedAt, live.rev) {
            value = if (route.changedAt == live.rev) {
                val before = ui.model.store.revision(live.id, live.rev - 1)?.takeUnless { it.gone }
                diff(before?.content?.units().orEmpty(), live.content.units())
                    .filter { it.kind == DiffKind.ADDED }.mapTo(HashSet()) { it.text }
            } else {
                emptySet()
            }
        }
        Reader(live, marked, old = false)
    } else {
        val old by produceState<Document?>(null, route) {
            value = ui.model.store.revision(route.id, route.rev)?.let {
                live.copy(content = it.content, rev = it.n, updatedAt = it.at)
            }
        }
        old?.let { Reader(it, emptySet(), old = true) }
    }
}

@Composable
private fun Reader(doc: Document, marked: Set<String>, old: Boolean) {
    val ui = ui
    val nav = ui.nav
    var folded by rememberSaveable(saver = FoldSaver) { mutableStateOf(emptySet<String>()) }
    val items = remember(doc, folded) { doc.items(folded) }
    val list = rememberLazyListState()

    LaunchedEffect(nav.jumpTo) {
        val target = nav.jumpTo ?: return@LaunchedEffect
        // 접혀 있으면 펼친 뒤에야 자리를 알 수 있다.
        folded = emptySet()
        list.animateScrollToItem(doc.items(emptySet()).indexOf(DocItem.Heading(target)).coerceAtLeast(0))
        nav.jumpTo = null
    }

    Column(Modifier.fillMaxSize()) {
        TopBar(onIcon = nav::back) {
            if (!old) {
                IconAction(R.drawable.ic_search, "검색") { nav.open(Route.Search) }
                IconAction(R.drawable.ic_history, "역사") { nav.open(Route.History(doc.id)) }
                IconAction(R.drawable.ic_more, "더보기") { nav.open(Sheet.More(doc.id)) }
            }
        }
        if (old) Row(
            Modifier.fillMaxWidth().background(colors.fill).padding(start = Space.x5, end = Space.x2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("r${doc.rev}, ${ui.dates.day(doc.updatedAt)} 판이에요", Modifier.weight(1f), style = type.support, color = colors.ink)
            TextAction("이 판으로 되돌리기", style = type.support) { ui.model.revert(doc.id, doc.rev, nav::back) }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), list, PaddingValues(top = Space.x1, bottom = 28.dp)) {
            items(items) { item ->
                when (item) {
                    DocItem.Head -> DocHead(doc, marked, old)
                    DocItem.Contents -> ContentsBox(doc)
                    is DocItem.Heading -> SectionHeading(
                        doc.sections[item.index], doc.foldKey(item.index) in folded,
                        onFold = { doc.foldKey(item.index).let { folded = if (it in folded) folded - it else folded + it } },
                        onEdit = if (old) null else ({
                            ui.model.startEditing(doc.id, item.index)
                            nav.open(Route.Edit(doc.id))
                        }),
                    )
                    is DocItem.Line -> BodyLine(item.text, doc, marked)
                    DocItem.Foot -> DocFoot(doc, old)
                }
            }
        }
        if (!old) {
            Line()
            Row(
                Modifier.padding(start = 6.dp, end = Space.x3, top = Space.x2, bottom = Space.x2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconAction(R.drawable.ic_toc, "목차") { nav.open(Sheet.Contents(doc.id)) }
                Pill("이 문서에 보탤 내용 쓰기", Modifier.weight(1f)) { nav.open(Sheet.Append(doc.id)) }
            }
        }
    }
}

private val FoldSaver = Saver<MutableState<Set<String>>, ArrayList<String>>(
    save = { ArrayList(it.value) }, restore = { mutableStateOf(it.toSet()) },
)

private fun Document.foldKey(section: Int) = sections[section].let { it.number + it.title }

private fun Document.items(folded: Set<String>): List<DocItem> = buildList {
    add(DocItem.Head)
    if (sections.count { it.level > 0 } > 2) add(DocItem.Contents)
    var hidden = false
    sections.forEachIndexed { i, section ->
        val shut = section.level > 0 && foldKey(i) in folded
        if (section.level != 3) hidden = shut else if (hidden) return@forEachIndexed
        if (section.level > 0) add(DocItem.Heading(i))
        if (!shut) section.lines.filter { it.isNotBlank() }.forEach { add(DocItem.Line(it)) }
    }
    add(DocItem.Foot)
}

@Composable
private fun DocHead(doc: Document, marked: Set<String>, old: Boolean) {
    val ui = ui
    val wiki = ui.wiki
    Column(Modifier.screenPadding()) {
        Text(doc.title, Modifier.semantics { heading() }, style = type.docTitle, color = colors.ink)
        Text(
            "최근 바뀜 ${ui.dates.ago(doc.updatedAt)} · r${doc.rev}" + if (doc.locked) " · AI 수정 금지" else "",
            style = type.meta, color = colors.ink3,
        )
        FlowRow(Modifier.padding(top = Space.x1), itemVerticalAlignment = Alignment.CenterVertically) {
            Text("분류:", style = type.support, color = colors.ink3)
            doc.content.categories.forEachIndexed { i, name ->
                if (i > 0) Text("|", style = type.support, color = colors.ink3)
                TextAction(name, style = type.support) { ui.nav.open(Route.CategoryPage(name)) }
            }
            if (doc.content.categories.isEmpty()) {
                if (old) Text(" 없음", style = type.support, color = colors.ink3)
                else TextAction("분류 고르기", style = type.support) { ui.nav.open(Sheet.Categories(doc.id)) }
            }
        }
        val notices = listOfNotNull(
            doc.parentId?.let(wiki.byId::get)?.takeUnless { it.gone }?.let { "상위 문서: [[${it.title}]]" },
            wiki.aliasesOf(doc).takeIf { it.isNotEmpty() }?.let { names -> names.joinToString(", ") { "‘$it’" } + " 문서는 이 문서로 넘어옵니다." },
        )
        if (notices.isNotEmpty()) {
            Line(Modifier.padding(top = Space.x1))
            Column(Modifier.padding(vertical = 9.dp)) { notices.forEach { WikiText(it, style = type.support, color = colors.ink2) } }
            Line()
        }
        if (doc.content.info.isNotEmpty()) InfoBox(doc, marked)
    }
}

@Composable
private fun InfoBox(doc: Document, marked: Set<String>) {
    Column(Modifier.padding(top = Space.x4).fillMaxWidth().clip(Corner).background(colors.box).border(1.dp, colors.line, Corner)) {
        Text(
            doc.title, Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            style = type.chip.copy(fontWeight = FontWeight.Bold), color = colors.ink, textAlign = TextAlign.Center,
        )
        doc.content.info.forEach { (name, value) ->
            Line()
            Row(Modifier.padding(horizontal = 14.dp, vertical = Space.x2)) {
                Text(name, Modifier.width(93.dp), style = type.chip, color = colors.ink2)
                val changed = "$name: ${plain(value)}" in marked
                WikiText(
                    value, style = type.chip, refs = doc.memoIds,
                    modifier = if (changed) Modifier.background(colors.mark) else Modifier,
                )
            }
        }
    }
}

@Composable
private fun ContentsBox(doc: Document) {
    val nav = ui.nav
    Column(
        Modifier.screenPadding().padding(top = Space.x4).fillMaxWidth().border(1.dp, colors.line, Corner).padding(vertical = 10.dp),
    ) {
        Text("목차", Modifier.padding(horizontal = 14.dp), style = type.chip.copy(fontWeight = FontWeight.Bold), color = colors.ink)
        doc.sections.forEachIndexed { i, section ->
            if (section.level > 0) SectionLink(section, Modifier.padding(horizontal = 14.dp), 36.dp) { nav.jumpTo = i }
        }
    }
}

@Composable
fun SectionLink(section: Section, modifier: Modifier, height: Dp, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = height)
            .then(modifier).padding(start = if (section.level == 3) 18.dp else 0.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(section.number, style = type.chip, color = colors.accent)
        Text(section.title, style = type.chip, color = colors.ink)
    }
}

@Composable
private fun SectionHeading(section: Section, folded: Boolean, onFold: () -> Unit, onEdit: (() -> Unit)?) {
    val large = section.level < 3
    Column(Modifier.screenPadding().padding(top = if (large) 22.dp else 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(colors.accent)) { append(section.number) }
                    append(" ${section.title}")
                },
                Modifier.weight(1f)
                    .clickable(onClickLabel = if (folded) "펼치기" else "접기", onClick = onFold)
                    .semantics { heading(); stateDescription = if (folded) "접힘" else "펼쳐짐" }
                    .heightIn(min = Space.touch).wrapContentHeight().padding(vertical = Space.x2),
                style = if (large) type.section else type.subsection, color = if (folded) colors.ink3 else colors.ink,
            )
            if (onEdit != null) TextAction(
                "편집", Modifier.semantics { contentDescription = "${section.title} 편집" },
                color = colors.ink2, style = type.support, onClick = onEdit,
            )
        }
        if (large) Line()
    }
}

@Composable
private fun BodyLine(text: String, doc: Document, marked: Set<String>) {
    val photo = photoIn(text)
    when {
        photo != null -> Photo(photo, Modifier.screenPadding().padding(vertical = Space.x2))
        text.startsWith("- ") -> Row(Modifier.screenPadding().padding(vertical = 2.dp)) {
            Text("•", Modifier.width(18.dp).clearAndSetSemantics {}, style = type.body, color = colors.ink3)
            // 비교할 때의 문장에는 목록 기호가 붙어 있다.
            val own = remember(marked) { marked.mapTo(HashSet()) { it.removePrefix("- ") } }
            WikiText(text.removePrefix("- "), refs = doc.memoIds, marked = own)
        }
        else -> WikiText(text, Modifier.screenPadding().padding(vertical = Space.x1), refs = doc.memoIds, marked = marked)
    }
}

@Composable
private fun DocFoot(doc: Document, old: Boolean) {
    val ui = ui
    val wiki = ui.wiki
    Column {
        if (doc.memoIds.isNotEmpty()) Column(Modifier.screenPadding().padding(top = 26.dp)) {
            Line()
            Text("각주", Modifier.padding(top = Space.x3).semantics { heading() }, style = type.support.copy(fontWeight = FontWeight.Bold), color = colors.ink)
            doc.memoIds.forEachIndexed { i, id ->
                val memo = wiki.memoById[id] ?: return@forEachIndexed
                Row(
                    Modifier.fillMaxWidth().clickable(role = Role.Button) { ui.nav.open(Sheet.MemoSource(id)) }.heightIn(min = 36.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("[${i + 1}]", style = type.meta, color = colors.accent)
                    Text("내 메모, ${ui.dates.day(memo.at)}", style = type.support, color = colors.ink2)
                }
            }
        }
        val groups = doc.content.categories.map { it to wiki.documentsIn(it) }.filter { it.second.size > 1 }
        if (groups.isNotEmpty()) Column(
            Modifier.screenPadding().padding(top = Space.x4).fillMaxWidth().clip(Corner).border(1.dp, colors.line, Corner),
        ) {
            Text(
                "함께 묶인 문서", Modifier.fillMaxWidth().background(colors.box).padding(horizontal = 14.dp, vertical = 10.dp),
                style = type.chip.copy(fontWeight = FontWeight.Bold), color = colors.ink, textAlign = TextAlign.Center,
            )
            groups.forEach { (name, members) ->
                Line()
                Row(Modifier.padding(horizontal = 14.dp, vertical = Space.x2)) {
                    Text(name, Modifier.width(93.dp), style = type.chip, color = colors.ink2)
                    val shown = members.take(15).joinToString(" · ") { if (it.id == doc.id) it.title else "[[${it.title}]]" }
                    WikiText(shown + if (members.size > 15) " 외 ${members.size - 15}개" else "", style = type.chip)
                }
            }
        }
        if (!old) ListRow("이 문서를 가리키는 문서 ${wiki.linksTo(doc).size}개", Modifier.padding(top = Space.x2)) {
            ui.nav.open(Sheet.Backlinks(doc.id))
        }
    }
}

@Composable
fun NoDocScreen(title: String) {
    val ui = ui
    val wiki = ui.wiki
    val mentions = remember(wiki, title) { wiki.mentioning(title) }
    Column(Modifier.fillMaxSize()) {
        TopBar(onIcon = ui.nav::back)
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            item {
                Text(title, Modifier.screenPadding().semantics { heading() }, style = type.docTitle, color = colors.linkMissing)
                Text("아직 없는 문서예요.", Modifier.screenPadding().padding(top = 10.dp), style = type.row, color = colors.ink)
                if (mentions.isNotEmpty()) PageHeading("이 제목을 언급한 문서")
            }
            items(mentions, key = { it.id }) { ListRow(it.title, kind = RowKind.LINK) { ui.open(it) } }
            wiki.findAny(title)?.let { old -> item { ListRow("지난 역사 보기") { ui.nav.open(Route.History(old.id)) } } }
        }
        Foot { WikiButton("이 제목으로 쓰기", Modifier.fillMaxWidth(), primary = true) { ui.write(title) } }
    }
}

/** 화면 아래의 주요 버튼 자리 */
@Composable
fun Foot(content: @Composable RowScope.() -> Unit) = Row(
    Modifier.fillMaxWidth().padding(start = Space.x5, end = Space.x5, top = 10.dp, bottom = 18.dp),
    horizontalArrangement = Arrangement.spacedBy(Space.x2), content = content,
)
