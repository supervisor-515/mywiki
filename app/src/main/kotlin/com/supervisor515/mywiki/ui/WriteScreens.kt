package com.supervisor515.mywiki.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.maxLengthReject
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.supervisor515.mywiki.R
import com.supervisor515.mywiki.core.wiki.Editor
import com.supervisor515.mywiki.core.wiki.MAX_DRAFT
import com.supervisor515.mywiki.core.wiki.cleanTitle
import com.supervisor515.mywiki.core.wiki.editable
import com.supervisor515.mywiki.core.wiki.suggest
import com.supervisor515.mywiki.data.Draft

@Composable
fun WriteScreen() {
    val ui = ui
    val model = ui.model
    val drafts by model.drafts.collectAsStateWithLifecycle()
    val saved by model.savedDrafts.collectAsStateWithLifecycle()
    val draft = (drafts ?: return)[Draft.NEW] ?: Draft()
    val resolver = LocalContext.current.contentResolver
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { uris ->
        if (uris.isNotEmpty()) model.addPhotos(uris, resolver)
    }
    Editor(
        text = draft.text,
        onChange = { model.setDraft(Draft.NEW, (model.drafts.value?.get(Draft.NEW) ?: Draft()).copy(text = it)) },
        placeholder = "무엇이든 적어 보세요",
        header = {
            TopBar(icon = R.drawable.ic_close, iconLabel = "닫기", onIcon = ui.nav::back) {
                if (!draft.isBlank && saved[Draft.NEW] == draft) Text("저장됨", style = type.meta, color = colors.ink3)
                TextAction("완료", enabled = !draft.isBlank) {
                    model.submitNew { memo, title ->
                        if (title == null) ui.nav.replace(Route.Saved(memo.id))
                        else model.wiki.value?.find(cleanTitle(title))?.let { ui.nav.replace(Route.Doc(it.id)) }
                    }
                }
            }
            draft.title?.let {
                Text(it, Modifier.screenPadding().semantics { heading() }, style = type.docTitle, color = colors.ink)
            }
        },
        below = {
            if (draft.photos.isNotEmpty()) Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Space.x5, vertical = Space.x2),
                horizontalArrangement = Arrangement.spacedBy(Space.x2),
            ) {
                draft.photos.forEach { name ->
                    Box(Modifier.size(96.dp).clip(Corner)) {
                        Photo(name)
                        IconAction(R.drawable.ic_close, "사진 빼기", Modifier.align(Alignment.TopEnd).background(colors.bg, Corner)) {
                            model.setDraft(Draft.NEW, draft.copy(photos = draft.photos - name))
                        }
                    }
                }
            }
        },
        onPhoto = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
    )
}

@Composable
fun EditScreen(route: Route.Edit) {
    val ui = ui
    val model = ui.model
    val id = Draft.editOf(route.docId)
    val drafts by model.drafts.collectAsStateWithLifecycle()
    val doc = ui.wiki.byId[route.docId] ?: return
    val draft = (drafts ?: return)[id]
    if (draft == null) {
        // 저장했거나 버린 뒤에 되돌아온 화면이다.
        LaunchedEffect(Unit) { ui.nav.back() }
        return
    }
    val stale = draft.rev != doc.rev
    val changed = stale || draft.text != doc.editable(draft.section)
    var asking by rememberSaveable { mutableStateOf(false) }
    fun leave() {
        if (changed) asking = true else model.setDraft(id, null)
    }
    BackHandler(onBack = ::leave)
    val name = draft.section?.let { doc.sections.getOrNull(it) }?.takeIf { !stale && it.level > 0 }?.let { "${it.number} ${it.title}" }
    Editor(
        text = draft.text,
        onChange = { model.setDraft(id, draft.copy(text = it)) },
        placeholder = "내용을 비우면 이 단락에는 제목만 남아요",
        header = {
            TopBar(name ?: doc.title, R.drawable.ic_close, "닫기", ::leave) {
                TextAction("저장", enabled = changed) { model.saveEdit(doc.id) {} }
            }
        },
        below = {
            Text(
                "[[문서]]는 링크, ~~글~~은 취소선, [^1]은 각주예요." + if (draft.section == null) " ##로 시작하는 줄은 단락 제목이에요." else "",
                Modifier.screenPadding().padding(vertical = Space.x2), style = type.meta, color = colors.ink3,
            )
        },
    )
    if (asking) WikiDialog("고친 내용을 버릴까요?", { asking = false }) {
        if (stale) Text(
            "고치는 사이에 문서가 바뀌어서 그대로 저장할 수 없어요. 필요한 글은 먼저 복사해 두세요.",
            style = type.bodyCompact, color = colors.ink2,
        )
        DialogButtons {
            WikiButton("버리기", Modifier.weight(1f)) { model.setDraft(id, null) }
            WikiButton("계속 고치기", Modifier.weight(1f), primary = true) { asking = false }
        }
    }
}

/** 글 쓰는 칸과 그 아래 도구. [[를 치면 문서 이름을 추천한다. */
@Composable
private fun Editor(
    text: String,
    onChange: (String) -> Unit,
    placeholder: String,
    header: @Composable () -> Unit,
    below: @Composable () -> Unit,
    onPhoto: (() -> Unit)? = null,
) {
    val ui = ui
    val field = rememberDraftField(text, onChange)
    fun insert(added: String, from: Int = field.selection.min) = field.edit {
        replace(from, selection.max, added)
        placeCursorBeforeCharAt(from + added.length)
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    Column(Modifier.fillMaxSize()) {
        header()
        BasicTextField(
            field,
            Modifier.weight(1f).fillMaxWidth().focusRequester(focus).semantics { contentDescription = "글" },
            inputTransformation = InputTransformation.maxLengthReject(MAX_DRAFT),
            textStyle = type.pen.copy(color = colors.ink), cursorBrush = SolidColor(colors.accent),
            decorator = { inner ->
                Box(Modifier.padding(horizontal = Space.x5, vertical = Space.x2)) {
                    if (field.text.isEmpty()) Text(placeholder, style = type.pen, color = colors.ink3)
                    inner()
                }
            },
        )
        below()
        val before = field.text.substring(0, field.selection.min)
        val open = before.lastIndexOf("[[")
        if (open >= 0 && before.indexOf(']', open) < 0 && before.indexOf('\n', open) < 0) {
            val query = before.substring(open + 2)
            val names = remember(query, ui.wiki) { ui.wiki.suggest(query, 8).map { it.title } }
            if (names.isNotEmpty()) Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Space.x4, vertical = Space.x2),
                horizontalArrangement = Arrangement.spacedBy(Space.x2),
            ) { names.forEach { Chip(it) { insert("[[$it]]", open) } } }
        }
        Line()
        Row(Modifier.padding(horizontal = Space.x1, vertical = 2.dp)) {
            if (onPhoto != null) IconAction(R.drawable.ic_photo, "사진 넣기", onClick = onPhoto)
            IconAction(R.drawable.ic_link, "문서 링크 넣기") { insert("[[") }
            IconAction(R.drawable.ic_list, "목록 넣기") {
                insert(if (before.isEmpty() || before.endsWith('\n')) "- " else "\n- ")
            }
        }
    }
}

/** 완료를 누른 뒤 */
@Composable
fun SavedScreen(memoId: Long) {
    val ui = ui
    val memo = ui.wiki.memoById[memoId] ?: return
    val home = { ui.nav.root(Tab.HOME) }
    BackHandler(onBack = home)
    Column(Modifier.fillMaxSize()) {
        TopBar(icon = R.drawable.ic_close, iconLabel = "닫기", onIcon = home)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).screenPadding()) {
            Text("메모를 저장했어요", Modifier.semantics { heading() }, style = type.screenTitle, color = colors.ink)
            Text(
                if (memo.waiting) "AI 정리는 다음 버전에 들어가요. 그때 한꺼번에 정리하거나, 지금 직접 넣을 수 있어요."
                else "문서에 넣었어요.",
                Modifier.padding(top = Space.x2, bottom = Space.x5), style = type.row, color = colors.ink2,
            )
            MemoBox(memo)
        }
        Foot {
            if (memo.waiting) WikiButton("문서에 넣기", Modifier.weight(1f)) { ui.nav.open(Sheet.Place(memo.id)) }
            WikiButton("확인", Modifier.weight(1f), primary = true, onClick = home)
        }
    }
}
