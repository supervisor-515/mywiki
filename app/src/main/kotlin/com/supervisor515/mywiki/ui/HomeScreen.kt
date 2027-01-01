package com.supervisor515.mywiki.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.supervisor515.mywiki.R
import com.supervisor515.mywiki.core.wiki.Editor
import com.supervisor515.mywiki.core.wiki.WikiStats
import com.supervisor515.mywiki.core.wiki.frontPage
import com.supervisor515.mywiki.core.wiki.stats
import com.supervisor515.mywiki.data.Draft
import com.supervisor515.mywiki.data.RevisionHead
import com.supervisor515.mywiki.data.TidyJob
import java.time.ZoneId

@Composable
fun HomeScreen(connected: Boolean, hint: @Composable () -> Unit = {}) {
    val ui = ui
    val wiki = ui.wiki
    val drafts by ui.model.drafts.collectAsStateWithLifecycle()
    val draft = drafts?.get(Draft.NEW)?.takeUnless { it.isBlank }
    val jobs by ui.model.jobs.collectAsStateWithLifecycle()
    val orders = jobs.orders()
    val stats = remember(wiki, ui.dates.today) { wiki.stats(ui.dates.now) }
    val page = remember(wiki, ui.dates.today, orders) { wiki.frontPage(ui.dates.today, ZoneId.systemDefault(), orders) }
    val recent = rememberRecent(Editor.entries, 4)
    val topCategories = remember(wiki) { wiki.children(null).filter { wiki.countIn(it.name) > 0 } }
    var selectedCategory by rememberSaveable { mutableStateOf<String?>(null) }
    val activeCategory = selectedCategory?.takeIf { name -> topCategories.any { it.name == name } } ?: topCategories.firstOrNull()?.name
    val categoryDocs = remember(wiki, activeCategory) {
        activeCategory?.let { wiki.documentsInTree(it).sortedByDescending { d -> d.updatedAt } }.orEmpty()
    }
    val hubs = remember(wiki) { wiki.hubs(4) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
        item {
            Column(Modifier.padding(start = Space.x5, end = Space.x5, top = 10.dp, bottom = Space.x2)) {
                Text("내 위키", Modifier.semantics { heading() }, style = type.screenTitle, color = colors.ink)
                Text(
                    "문서 ${stats.documents}개 · 분류 ${stats.categories}개 · 메모 ${stats.memos}개",
                    style = type.meta, color = colors.ink2,
                )
            }
        }
        item { TidyBanner() }
        if (wiki.documents.isEmpty()) {
            item { EmptyWiki() }
        } else {
            item {
                Row(
                    Modifier.padding(horizontal = Space.x5, vertical = Space.x1).fillMaxWidth().heightIn(min = Space.touch)
                        .clip(Corner).background(colors.fill).clickable(role = Role.Button) { ui.nav.root(Tab.SEARCH) }
                        .padding(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    WikiIcon(R.drawable.ic_search, colors.ink3, Modifier.size(19.dp))
                    Text("문서 찾기", style = type.row, color = colors.ink3)
                }
            }
            item {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                        .padding(horizontal = Space.x5, vertical = Space.x2),
                    horizontalArrangement = Arrangement.spacedBy(Space.x2),
                ) {
                    Chip("모든 문서 ${stats.documents}") { ui.nav.open(Route.AllDocuments()) }
                    Chip("임의 문서") { ui.open(wiki.documents.random()) }
                    Chip("내 메모 ${stats.memos}") { ui.nav.open(Route.Memos()) }
                    if (wiki.uncategorized.isNotEmpty()) {
                        Chip("분류 대기 ${wiki.uncategorized.size}") { ui.nav.open(Route.Uncategorized) }
                    }
                }
            }
            item {
                WikiStatsStrip(
                    stats = stats,
                    missingCount = wiki.missing.size,
                    onRecent = { ui.nav.root(Tab.RECENT) },
                    onLinks = { ui.nav.open(Route.AllDocuments(sort = DocSort.LINKS)) },
                    onMissing = { ui.nav.open(Route.Missing) },
                )
            }
        }
        if (draft != null) item { ListRow("쓰던 글", sub = draft.preview(), trailing = "이어 쓰기") { ui.write() } }
        val left = wiki.waiting.count { jobs[it.id]?.state != TidyJob.State.QUEUED }
        if (left > 0) item {
            ListRow("자리를 기다리는 메모", sub = "아직 문서에 넣지 않은 메모예요", trailing = "${left}개") {
                ui.nav.open(Route.Memos(waitingOnly = true))
            }
        }
        if (wiki.documents.isNotEmpty() && wiki.uncategorized.isNotEmpty()) item {
            ListRow("분류 대기", sub = "분류를 정하지 않은 문서예요", trailing = "${wiki.uncategorized.size}개") {
                ui.nav.open(Route.Uncategorized)
            }
        }
        if (!connected) item {
            ListRow("ChatGPT 연결", sub = "연결하면 메모를 알맞은 문서에 넣고 다듬어요") { ui.nav.root(Tab.SETTINGS) }
        }
        item { hint() }

        if (ui.pinnedDocs.isNotEmpty()) item {
            Band()
            Cap("고정한 문서", note = "${ui.pinnedDocs.size}개")
            ui.pinnedDocs.forEach { doc ->
                ListRow(
                    doc.title,
                    sub = doc.firstWords(),
                    trailing = doc.content.categories.firstOrNull() ?: ui.dates.ago(doc.updatedAt),
                    kind = RowKind.LINK,
                ) { ui.open(doc) }
            }
        }

        if (ui.recentDocs.isNotEmpty()) item {
            Band()
            Cap("최근 본 문서", action = "모든 문서") { ui.nav.open(Route.AllDocuments()) }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                    .padding(start = Space.x5, end = Space.x5, bottom = Space.x1),
                horizontalArrangement = Arrangement.spacedBy(Space.x2),
            ) {
                ui.recentDocs.take(8).forEach { doc ->
                    Column(
                        Modifier.widthIn(min = 128.dp, max = 180.dp).heightIn(min = Space.touch)
                            .clip(Corner).background(colors.fill)
                            .clickable(role = Role.Button) { ui.open(doc) }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Text(doc.title, style = type.link, color = colors.accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            doc.content.categories.firstOrNull() ?: ui.dates.ago(doc.updatedAt),
                            style = type.meta, color = colors.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        if (topCategories.isNotEmpty() && activeCategory != null) item {
            Band()
            Cap("분류로 바로 찾기", action = "전체") { ui.nav.root(Tab.CATEGORY) }
            FlowRow(
                Modifier.screenPadding().padding(bottom = Space.x2).selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(Space.x2),
                verticalArrangement = Arrangement.spacedBy(Space.x2),
            ) {
                topCategories.forEach { category ->
                    Chip("${category.name} ${wiki.countIn(category.name)}", selected = category.name == activeCategory) {
                        selectedCategory = category.name
                    }
                }
            }
            categoryDocs.take(4).forEach { doc ->
                val subCategory = doc.content.categories.firstOrNull()?.takeIf { it != activeCategory }
                ListRow(
                    doc.title,
                    sub = doc.firstWords(),
                    trailing = subCategory ?: ui.dates.ago(doc.updatedAt),
                    kind = RowKind.LINK,
                ) { ui.open(doc) }
            }
            if (categoryDocs.size > 4) {
                ListRow("‘$activeCategory’ 문서 ${categoryDocs.size}개 모두 보기") {
                    ui.nav.open(Route.AllDocuments(category = activeCategory))
                }
            }
        }

        if (hubs.isNotEmpty()) item {
            Band()
            Cap("중심 문서", note = "연결이 많은 문서", action = "더 보기") {
                ui.nav.open(Route.AllDocuments(sort = DocSort.LINKS))
            }
            hubs.forEach { doc ->
                val links = wiki.linksTo(doc).size
                val trailing = buildList {
                    if (links > 0) add("연결 ${links}개")
                    add("r${doc.rev}")
                }.joinToString(" · ")
                ListRow(doc.title, sub = doc.firstWords(), trailing = trailing, kind = RowKind.LINK) { ui.open(doc) }
            }
        }

        if (recent.isNotEmpty()) item {
            Band()
            Cap("최근 바뀜", action = "전체") { ui.nav.root(Tab.RECENT) }
            recent.forEach { head -> Change(head) }
        }

        if (wiki.missing.isNotEmpty()) item {
            Band()
            Cap("만들어야 할 문서", note = "언급한 문서 수")
            wiki.missing.take(4).forEach { (title, count) ->
                ListRow(title, trailing = "$count", kind = RowKind.MISSING) { ui.openTitle(title) }
            }
            if (wiki.missing.size > 4) ListRow("모두 보기") { ui.nav.open(Route.Missing) }
        }

        page.featured?.let { doc ->
            item {
                Band()
                Cap("알찬 글", action = "임의 문서") { ui.open(wiki.documents.random()) }
                Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { ui.open(doc) }.screenPadding()) {
                    Text(doc.title, style = type.lead, color = colors.ink)
                    val meta = buildList {
                        doc.content.categories.firstOrNull()?.let(::add)
                        val links = wiki.linksTo(doc).size
                        if (links > 0) add("연결 ${links}개")
                        add("r${doc.rev}")
                    }.joinToString(" · ")
                    if (meta.isNotEmpty()) Text(meta, Modifier.padding(top = 2.dp, bottom = Space.x1), style = type.meta, color = colors.ink3)
                }
                doc.intro.forEach {
                    WikiText(it.removePrefix("- "), Modifier.screenPadding(), type.bodyCompact, colors.ink2)
                }
            }
        }
        if (page.facts.isNotEmpty()) item {
            Band()
            Cap("알고 계십니까")
            page.facts.forEach { (doc, fact) -> Bullet { WikiText("[[${doc.title}]]: $fact", style = type.bodyCompact) } }
        }
        if (page.onThisDay.isNotEmpty()) item {
            Band()
            Cap("오늘의 역사", note = "${ui.dates.today.monthValue}월 ${ui.dates.today.dayOfMonth}일")
            page.onThisDay.forEach { memo ->
                ListRow(memo.text.lineSequence().first(), trailing = "${ui.dates.year(memo.at)}년") {
                    ui.nav.open(Sheet.MemoSource(memo.id))
                }
            }
        }
    }
}

@Composable
private fun WikiStatsStrip(
    stats: WikiStats,
    missingCount: Int,
    onRecent: () -> Unit,
    onLinks: () -> Unit,
    onMissing: () -> Unit,
) {
    Row(
        Modifier.screenPadding().padding(top = Space.x1, bottom = Space.x1).fillMaxWidth()
            .clip(Corner).background(colors.fill),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatCell("최근 7일", "메모 ${stats.weekMemos} · 수정 ${stats.weekDocuments}", Modifier.weight(1.4f), onRecent)
        Spacer(Modifier.width(1.dp).height(30.dp).background(colors.line))
        StatCell("문서 연결", "${stats.links}개", Modifier.weight(0.8f), onLinks)
        Spacer(Modifier.width(1.dp).height(30.dp).background(colors.line))
        StatCell("만들 문서", "${missingCount}개", Modifier.weight(0.8f), onMissing)
    }
}

@Composable
private fun StatCell(label: String, value: String, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier.heightIn(min = Space.touch).clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Space.x2, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        BasicText(
            label,
            style = type.meta.copy(color = colors.ink3),
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = 6.sp, maxFontSize = type.meta.fontSize),
        )
        BasicText(
            value,
            style = type.chip.copy(fontWeight = FontWeight.SemiBold, color = colors.ink),
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = 6.sp, maxFontSize = type.chip.fontSize),
        )
    }
}

private fun Draft.preview() = text.replace('\n', ' ').trim().take(60).ifEmpty { "사진 ${photos.size}장" }

@Composable
private fun EmptyWiki() {
    val ui = ui
    Column(Modifier.screenPadding().padding(top = 28.dp, bottom = Space.x3)) {
        Text("오늘 먹은 것부터 적어 볼까요?", Modifier.semantics { heading() }, style = type.lead, color = colors.ink)
        Text(
            "두서없이 적어도 괜찮아요. 쓴 글은 그대로 보관해요.",
            Modifier.padding(top = 6.dp, bottom = Space.x4), style = type.support, color = colors.ink2,
        )
        Pill("무엇이든 적어 보세요", Modifier.fillMaxWidth()) { ui.write() }
    }
}

@Composable
fun Pill(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.heightIn(min = Space.touch).clip(RoundedCornerShape(26.dp)).background(colors.fill)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 18.dp, vertical = Space.x2),
        contentAlignment = Alignment.CenterStart,
    ) { Text(text, style = type.chip, color = colors.ink2) }
}

@Composable
fun Bullet(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Row(modifier.fillMaxWidth().screenPadding().padding(vertical = 3.dp)) {
        Text("•", Modifier.width(Space.x4).clearAndSetSemantics {}, style = type.bodyCompact, color = colors.ink3)
        content()
    }
}

/** 위키가 바뀔 때마다 다시 읽는다. */
@Composable
fun rememberRecent(editors: List<Editor>, limit: Int): List<RevisionHead> {
    val ui = ui
    val list by produceState(emptyList<RevisionHead>(), ui.wiki, editors, limit) { value = ui.model.store.recent(editors, limit) }
    return list
}

@Composable
fun Change(head: RevisionHead, openDiff: Boolean = false) {
    val ui = ui
    val doc = ui.wiki.byId[head.docId] ?: return
    val diff = { ui.nav.open(Route.Diff(head.docId, head.n - 1, head.n)) }
    if (openDiff) {
        ChangeRow(doc.title, head, onClick = diff)
    } else {
        ChangeRow(doc.title, head, onDiff = diff) { ui.open(doc) }
    }
}

@Composable
fun RecentScreen() {
    val ui = ui
    var filter by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var limit by rememberSaveable { mutableIntStateOf(50) }
    val editors = remember(filter) { Editor.entries.filter { filter == null || (it == Editor.AI) == filter } }
    val list = rememberRecent(editors, limit)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
        item {
            ScreenTitle("최근 바뀜")
            Row(Modifier.screenPadding().padding(top = Space.x1).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(Space.x2)) {
                listOf(null to "전체", true to "AI 정리", false to "내가 고침").forEach { (value, label) ->
                    Chip(label, filter == value) { filter = value }
                }
            }
        }
        if (list.isEmpty()) item { Quiet("아직 바뀐 문서가 없어요.") }
        list.forEachIndexed { i, head ->
            val day = ui.dates.heading(head.at)
            if (i == 0 || day != ui.dates.heading(list[i - 1].at)) item {
                Text(
                    day, Modifier.screenPadding().padding(top = 18.dp, bottom = 2.dp).semantics { heading() },
                    style = type.support.copy(fontWeight = FontWeight.SemiBold), color = colors.ink2,
                )
            }
            item(key = "${head.docId}/${head.n}") { Change(head) }
        }
        if (list.size == limit) item { ListRow("더 보기") { limit += 100 } }
    }
}

/** 목록이 비었을 때의 한마디 */
@Composable
fun Quiet(text: String) =
    Text(text, Modifier.screenPadding().padding(vertical = Space.x3), style = type.support, color = colors.ink2)
