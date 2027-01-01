package com.supervisor515.mywiki.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.supervisor515.mywiki.R
import com.supervisor515.mywiki.core.tidy.TidyMode
import com.supervisor515.mywiki.core.wiki.Revision
import com.supervisor515.mywiki.core.wiki.Section
import com.supervisor515.mywiki.core.tidy.TidyTask
import com.supervisor515.mywiki.core.tidy.label
import com.supervisor515.mywiki.core.wiki.cleanTitle
import com.supervisor515.mywiki.core.wiki.delete
import com.supervisor515.mywiki.core.wiki.rename
import com.supervisor515.mywiki.core.wiki.setCategories
import com.supervisor515.mywiki.core.wiki.setLocked
import com.supervisor515.mywiki.core.wiki.suggest
import com.supervisor515.mywiki.core.wiki.traces
import com.supervisor515.mywiki.data.Draft
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SheetHost(defaultMode: TidyMode) {
    val ui = ui
    val nav = ui.nav
    val sheet = nav.sheet ?: return
    ModalBottomSheet(
        onDismissRequest = { nav.open(null) },
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        containerColor = colors.sheet,
        scrimColor = Color(0x730F1114),
        dragHandle = {
            Box(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 14.dp), contentAlignment = Alignment.Center) {
                Spacer(Modifier.size(36.dp, 4.dp).background(colors.grip, RoundedCornerShape(2.dp)))
            }
        },
    ) {
        KeepTextScale { Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = Space.x5)) {
            MessageBar(Modifier.padding(bottom = Space.x3))
            when (sheet) {
                is Sheet.MemoSource -> MemoSheet(sheet.memoId)
                is Sheet.Footnote -> FootnoteSheet(sheet.number, sheet.text)
                is Sheet.Research -> ResearchSheet(sheet.title)
                is Sheet.Peek -> PeekSheet(sheet.title)
                is Sheet.More -> MoreSheet(sheet.docId)
                is Sheet.Backlinks -> BacklinksSheet(sheet.docId)
                is Sheet.Contents -> ContentsSheet(sheet.docId)
                is Sheet.Ask -> AskSheet(sheet.docId, sheet.index)
                is Sheet.Append -> AppendSheet(sheet.docId)
                is Sheet.Categories -> CategoriesSheet(sheet.docId)
                is Sheet.Rename -> RenameSheet(sheet.docId)
                is Sheet.Retire -> RetireSheet(sheet.title)
                is Sheet.Redirect -> RedirectSheet(sheet.title)
                is Sheet.RevisionMenu -> RevisionSheet(sheet.docId, sheet.n)
                is Sheet.Place -> PlaceSheet(sheet.memoId)
                is Sheet.Section -> SectionSheet(sheet.docId, sheet.index)
                is Sheet.Fact -> FactSheet(sheet.docId, sheet.index)
                is Sheet.Conflict -> ConflictSheet(sheet.memoId, sheet.docIds)
                Sheet.Mode -> ModeSheet(defaultMode)
                Sheet.FontLicense -> LicenseSheet()
            }
        } }
    }
}

@Composable
fun SheetTitle(text: String) = Text(
    text, Modifier.screenPadding().padding(bottom = Space.x2).semantics { heading() }, style = type.barTitle, color = colors.ink,
)

@Composable
fun SheetButton(text: String, enabled: Boolean = true, onClick: () -> Unit) =
    WikiButton(text, Modifier.screenPadding().padding(top = Space.x4).fillMaxWidth(), primary = true, enabled = enabled, onClick = onClick)

@Composable
private fun MemoSheet(memoId: Long) {
    val memo = ui.wiki.memoById[memoId] ?: return
    SheetTitle("내 메모")
    Column(Modifier.screenPadding()) {
        Text(ui.dates.full(memo.at), Modifier.padding(bottom = Space.x2), style = type.meta, color = colors.ink3)
        MemoBox(memo)
        MemoUses(memo)
    }
}

@Composable
private fun FootnoteSheet(number: Int, note: String) {
    SheetTitle("각주 $number")
    WikiText(note, Modifier.screenPadding(), type.row)
    if ("](http" in note) Quiet("내가 시켰을 때 조사한 내용이에요. 그 뒤에 바뀌었을 수 있어요.")
}

@Composable
private fun ResearchSheet(title: String) {
    val ui = ui
    val field = rememberTextFieldState()
    SheetTitle("‘$title’ 조사해서 채우기")
    WikiField(
        field, "조사할 것", "적으면 그것만, 비우면 아쉬운 몇 가지만 찾아요",
        Modifier.screenPadding(), lines = TextFieldLineLimits.MultiLine(2, 5), autoFocus = true,
    )
    Quiet("웹에서 찾은 내용에는 출처와 확인한 날을 적어요. 지금 문서 내용을 OpenAI로 보내요.")
    SheetButton("조사하기") { ui.model.research(title, field.text.toString()) { ui.nav.open(Route.Saved(it)) } }
}

@Composable
private fun PeekSheet(title: String) {
    val ui = ui
    val doc = ui.wiki.find(title)
    SheetTitle(doc?.title ?: title)
    Text(
        doc?.let { it.firstWords() ?: "사진만 있는 문서예요." } ?: "아직 없는 문서예요.",
        Modifier.screenPadding(), style = type.row, color = colors.ink2,
    )
    if (doc != null) SheetButton("문서 열기") { ui.open(doc) }
    else SheetButton("이 제목으로 쓰기") { ui.write(title) }
}

@Composable
private fun MoreSheet(docId: Long) {
    val ui = ui
    val nav = ui.nav
    val doc = ui.wiki.byId[docId] ?: return
    val orders = ui.model.jobs.collectAsStateWithLifecycle().value.orders()
    SheetTitle(doc.title)
    ListRow("문서 고치기", sub = "단락을 더하거나 순서를 바꿔요") {
        ui.model.startEditing(docId, null)
        nav.open(Route.Edit(docId))
    }
    if (ui.model.tidying.connected && !doc.locked) ListRow("AI에게 고쳐 달라고 하기", sub = "말한 곳만 찾아서 고쳐요") { nav.open(Sheet.Ask(docId)) }
    if (ui.model.tidying.connected && !doc.locked) ListRow("조사해서 채우기", sub = "웹에서 찾아 출처와 함께 적어요") { nav.open(Sheet.Research(doc.title)) }
    if (ui.model.tidying.connected && !doc.locked) ListRow("새 형식으로 다시 정리", sub = "내용은 그대로 두고 짜임을 새로 해요") {
        ui.model.organize(listOf(docId))
        nav.open(Route.Organize)
    }
    ListRow("원본 메모 보기", sub = "메모 ${doc.memoIds.count { it !in orders }}개") { nav.open(Route.Memos(docId)) }
    ListRow("분류 고치기") { nav.open(Sheet.Categories(docId)) }
    ListRow("제목 바꾸기") { nav.open(Sheet.Rename(docId)) }
    ListRow("이 문서를 가리키는 문서") { nav.open(Sheet.Backlinks(docId)) }
    SwitchRow("대문에 고정", "대문 맨 위에서 바로 열어요", docId in ui.browsing.pinned) { ui.togglePin(docId) }
    SwitchRow("AI 수정 금지", "켜면 내가 쓴 것만 바뀌어요", doc.locked) { on -> ui.model.change(null) { setLocked(docId, on) } }
    ListRow("문서 지우기", sub = "역사는 남아서 되살릴 수 있어요") {
        if (ui.wiki.traces(doc.title).empty) ui.model.change("‘${doc.title}’ 문서를 지웠어요", nav::back) { now -> delete(docId, now) }
        else nav.open(Sheet.Retire(doc.title))
    }
}

@Composable
private fun BacklinksSheet(docId: Long) {
    val ui = ui
    val from = ui.wiki.byId[docId]?.let(ui.wiki::linksTo).orEmpty()
    SheetTitle("이 문서를 가리키는 문서")
    if (from.isEmpty()) Quiet("아직 없어요.")
    from.forEach { ListRow(it.title, kind = RowKind.LINK) { ui.open(it) } }
}

@Composable
private fun ContentsSheet(docId: Long) {
    val nav = ui.nav
    val doc = ui.wiki.byId[docId] ?: return
    SheetTitle("목차")
    doc.sections.forEachIndexed { i, section ->
        if (section.level > 0) SectionLink(section, Modifier.screenPadding(), Space.touch) {
            nav.jumpTo = i
            nav.open(null)
        }
    }
}

@Composable
private fun AppendSheet(docId: Long) {
    val ui = ui
    val model = ui.model
    val doc = ui.wiki.byId[docId] ?: return
    val drafts by model.drafts.collectAsStateWithLifecycle()
    val text = drafts?.get(docId)?.text.orEmpty()
    val field = rememberDraftField(text) { model.setDraft(docId, Draft(it)) }
    SheetTitle("‘${doc.title}’에 보태기")
    WikiField(
        field, "보탤 내용", "새로 알게 된 것을 한 줄만 적어도 돼요",
        Modifier.screenPadding(), lines = TextFieldLineLimits.MultiLine(4, 8), autoFocus = true,
    )
    if (model.tidying.connected && !doc.locked) TextAction("있는 글을 고치려면 AI에게 고쳐 달라고 하기", Modifier.padding(start = Space.x3), style = type.support) { ui.nav.open(Sheet.Ask(docId)) }
    SheetButton("완료", enabled = text.isNotBlank()) { model.append(docId) { ui.nav.open(null) } }
}

private val SCOPES = listOf(
    Triple(null, "말한 곳만", "목차를 보고 필요한 단락만 읽어요"),
    Triple(TidyTask.WHOLE, "문서 전체", "문서를 모두 읽어서 토큰을 많이 써요"),
)

@Composable
private fun AskSheet(docId: Long, index: Int?) {
    val ui = ui
    val doc = ui.wiki.byId[docId] ?: return
    val section = index?.let { doc.sections.getOrNull(it) ?: return }
    val field = rememberTextFieldState()
    var scope by rememberSaveable { mutableStateOf<String?>(null) }
    SheetTitle(if (section == null) "‘${doc.title}’ 고쳐 달라고 하기" else "‘${section.title.ifEmpty { "첫머리" }}’ 단락 고쳐 달라고 하기")
    WikiField(
        field, "어떻게 고칠까요?", if (section == null) "예: 사용기에서 가격 이야기는 빼 줘" else "예: 두 번째 문단은 지우고 더 짧게",
        Modifier.screenPadding().padding(bottom = Space.x2), lines = TextFieldLineLimits.MultiLine(2, 5), autoFocus = true,
    )
    if (section == null) Options(SCOPES, scope) { scope = it }
    Quiet("말하지 않은 곳은 고치지 않아요. 결과를 보고 되돌릴 수 있어요.")
    SheetButton("고치기", enabled = field.text.isNotBlank()) {
        ui.model.request(docId, section?.label() ?: scope, field.text.toString()) { ui.nav.open(Route.Saved(it)) }
    }
}

@Composable
private fun CategoriesSheet(docId: Long) {
    val ui = ui
    val wiki = ui.wiki
    val doc = wiki.byId[docId] ?: return
    var chosen by rememberSaveable { mutableStateOf(doc.content.categories) }
    var added by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val field = rememberTextFieldState()
    val tree = remember(wiki) { wiki.categoryTree() }
    fun toggle(category: String) {
        chosen = if (category in chosen) chosen - category else chosen + category
    }
    fun add() {
        val clean = cleanTitle(field.text.toString())
        if (clean.isEmpty()) return
        if (clean !in wiki.categories && clean !in added) added = added + clean
        if (clean !in chosen) chosen = chosen + clean
        field.clearText()
    }
    SheetTitle("‘${doc.title}’의 분류")
    (tree.map { it.first.name to it.second } + added.map { it to 0 }).forEach { (category, depth) ->
        val on = category in chosen
        Row(
            Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox) { toggle(category) }
                .heightIn(min = Space.touch).padding(start = Space.x5 + Space.x5 * depth, end = Space.x5),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(category, Modifier.weight(1f), style = type.row, color = colors.ink)
            val shape = RoundedCornerShape(7.dp)
            Box(
                Modifier.size(24.dp).then(if (on) Modifier.background(colors.accent, shape) else Modifier.border(2.dp, colors.ink3, shape)),
                contentAlignment = Alignment.Center,
            ) { if (on) WikiIcon(R.drawable.ic_check, colors.onAccent, Modifier.size(18.dp)) }
        }
    }
    Row(
        Modifier.screenPadding().padding(top = Space.x2),
        horizontalArrangement = Arrangement.spacedBy(Space.x2), verticalAlignment = Alignment.CenterVertically,
    ) {
        WikiField(field, "새 분류 이름", "새 분류 이름", Modifier.weight(1f), onDone = ::add)
        Chip("추가", onClick = ::add)
    }
    SheetButton("저장") {
        add()
        val categories = chosen
        ui.model.setCategories(docId, categories) { ui.nav.open(null) }
    }
}

@Composable
private fun RenameSheet(docId: Long) {
    val ui = ui
    val doc = ui.wiki.byId[docId] ?: return
    val field = rememberTextFieldState(doc.title)
    fun save() {
        val title = field.text.toString()
        ui.model.change("제목을 바꿨어요", { ui.nav.open(null) }) { now -> rename(docId, title, now) }
    }
    SheetTitle("제목 바꾸기")
    WikiField(field, "새 제목", "새 제목", Modifier.screenPadding(), autoFocus = true, onDone = ::save)
    Quiet("옛 제목으로 찾아도 이 문서로 넘어와요.")
    SheetButton("바꾸기", enabled = cleanTitle(field.text.toString()).isNotEmpty(), onClick = ::save)
}

@Composable
private fun RevisionSheet(docId: Long, n: Int) {
    val ui = ui
    val nav = ui.nav
    val doc = ui.wiki.byId[docId] ?: return
    val head by produceState<Revision?>(null, n) { value = ui.model.store.revision(docId, n) }
    val revision = head ?: return
    SheetTitle("r$n · ${ui.dates.day(revision.at)}")
    if (!revision.gone) ListRow("이 판 보기") { nav.open(Route.Doc(docId, rev = n)) }
    if (n < doc.rev) {
        ListRow("지금 판과 비교") { nav.open(Route.Diff(docId, n, doc.rev)) }
        if (!revision.gone) ListRow("이 판으로 되돌리기") { ui.model.revert(docId, n) { nav.open(null) } }
    }
}

/** 메모를 넣을 문서를 고른다. 메모에 제목이 나오는 문서를 먼저 보여 준다. */
@Composable
private fun PlaceSheet(memoId: Long) {
    val ui = ui
    val wiki = ui.wiki
    val memo = wiki.memoById[memoId] ?: return
    val field = rememberTextFieldState()
    val name = field.text.toString()
    val title = cleanTitle(name)
    val choices = remember(wiki, name) {
        if (title.isNotEmpty()) wiki.suggest(name, 8).map { it.doc.title }.distinct()
        else (wiki.documents.filter { it.title in memo.text }.sortedByDescending { it.title.length } +
            wiki.documents.sortedByDescending { it.updatedAt }).map { it.title }.distinct().take(6)
    }
    fun place(to: String) = ui.model.place(memoId, to) { docId ->
        if (ui.nav.top.route is Route.Saved) ui.nav.replace(Route.Doc(docId)) else ui.nav.open(null)
    }
    SheetTitle("어느 문서에 넣을까요?")
    WikiField(field, "문서 제목", "문서 찾기나 새 제목", Modifier.screenPadding())
    Spacer(Modifier.height(Space.x2))
    choices.forEach { ListRow(it, kind = RowKind.LINK) { place(it) } }
    if (title.isNotEmpty() && wiki.find(title) == null) ListRow("‘$title’ 문서 만들기", kind = RowKind.MISSING) { place(title) }
}

@Composable
private fun LicenseSheet() {
    val resources = LocalResources.current
    val text by produceState("") {
        value = withContext(Dispatchers.IO) { resources.assets.open("licenses/WantedSans-OFL.txt").reader().use { it.readText() } }
    }
    SheetTitle("Wanted Sans")
    Text(text, Modifier.screenPadding(), style = type.support, color = colors.ink2)
}
