package com.supervisor515.mywiki.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.maxLengthReject
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.supervisor515.mywiki.R
import com.supervisor515.mywiki.core.wiki.MAX_DRAFT
import com.supervisor515.mywiki.core.wiki.Memo
import com.supervisor515.mywiki.data.RevisionHead

val Corner = RoundedCornerShape(12.dp)

@Composable
fun WikiIcon(@DrawableRes id: Int, tint: Color, modifier: Modifier = Modifier) {
    Icon(painterResource(id), contentDescription = null, tint = tint, modifier = Modifier.size(24.dp).then(modifier))
}

@Composable
fun BackBar(title: String, onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = Space.x2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(Space.touch).clip(Corner)
                .clickable(role = Role.Button, onClick = onBack)
                .semantics { contentDescription = "뒤로" },
            contentAlignment = Alignment.Center,
        ) { WikiIcon(R.drawable.ic_back, colors.ink) }
        Text(title, Modifier.semantics { heading() }, style = type.barTitle, color = colors.ink)
    }
}

@Composable
fun ScreenTitle(text: String) {
    Text(
        text,
        Modifier.padding(start = Space.x5, end = Space.x5, top = Space.x4, bottom = Space.x2).semantics { heading() },
        style = type.screenTitle, color = colors.ink,
    )
}

@Composable
fun SectionCap(text: String) {
    Text(
        text,
        Modifier.padding(start = Space.x5, end = Space.x5, top = Space.x5, bottom = Space.x1).semantics { heading() },
        style = type.subsection, color = colors.ink,
    )
}

/** 구역을 나누는 띠 */
@Composable
fun Band() {
    Spacer(Modifier.padding(top = Space.x3).fillMaxWidth().height(Space.x2).background(colors.fill))
}

@Composable
fun SettingRow(title: String, sub: String? = null, value: String? = null, onClick: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .heightIn(min = Space.touch)
            .padding(horizontal = Space.x5, vertical = Space.x3),
        horizontalArrangement = Arrangement.spacedBy(Space.x4),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = type.item, color = colors.ink)
            if (sub != null) Text(sub, style = type.support, color = colors.ink2)
        }
        if (value != null) {
            Text(value, Modifier.widthIn(max = 150.dp), style = type.support, color = colors.ink2, textAlign = TextAlign.End)
        }
    }
}

@Composable
fun WikiButton(text: String, modifier: Modifier = Modifier, primary: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val back = if (primary && enabled) colors.accent else colors.button
    val fore = if (!enabled) colors.ink3 else if (primary) colors.onAccent else colors.ink
    Box(
        modifier.heightIn(min = Space.button).clip(Corner).background(back)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = Space.x4, vertical = Space.x3),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = type.item, color = fore, textAlign = TextAlign.Center) }
}

/** OpenAI가 정한 모양과 문구. 검은색(다크 모드는 흰색) 바탕에 로고와 영어 문구를 쓴다. */
@Composable
fun ChatGptButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val back = if (colors.dark) Color.White else Color.Black
    val fore = if (colors.dark) Color.Black else Color.White
    Row(
        modifier.fillMaxWidth().heightIn(min = Space.button).clip(Corner).background(back)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Space.x4, vertical = Space.x3),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WikiIcon(R.drawable.logo_chatgpt, fore, Modifier.size(20.dp))
        Spacer(Modifier.width(Space.x2))
        Text("Continue with ChatGPT", style = type.item, color = fore)
    }
}

enum class RowKind { PLAIN, LINK, MISSING }

/** 목록 한 줄 */
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    sub: String? = null,
    trailing: String? = null,
    kind: RowKind = RowKind.PLAIN,
    indent: Int = 0,
    onClick: () -> Unit,
) {
    Row(
        modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = Space.touch)
            .padding(start = Space.x5 + Space.x5 * indent, end = Space.x5, top = 6.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(Space.x3),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            val color = when (kind) {
                RowKind.PLAIN -> colors.ink
                RowKind.LINK -> colors.accent
                RowKind.MISSING -> colors.linkMissing
            }
            Text(title, style = if (kind == RowKind.LINK) type.link else type.row, color = color)
            if (sub != null) Text(sub, style = type.support, color = colors.ink2, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (trailing != null) Text(trailing, style = type.meta, color = colors.ink3)
    }
}

/** 구역 제목. 오른쪽에 설명이나 버튼 하나를 둘 수 있다. */
@Composable
fun Cap(text: String, note: String? = null, action: String? = null, onAction: () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = Space.touch).padding(start = Space.x5, end = Space.x3),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f).semantics { heading() }, style = type.subsection, color = colors.ink)
        if (note != null) Text(note, Modifier.padding(end = Space.x2), style = type.meta, color = colors.ink3)
        if (action != null) TextAction(action, color = colors.ink2, style = type.support, onClick = onAction)
    }
}

@Composable
fun TextAction(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = colors.accent,
    style: TextStyle = type.item,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier.heightIn(min = Space.touch).clip(Corner).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = Space.x2),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = style, color = if (enabled) color else colors.ink3) }
}

@Composable
fun IconAction(@DrawableRes icon: Int, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.size(Space.touch).clip(Corner).clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { WikiIcon(icon, colors.ink) }
}

/** 화면 위쪽 줄. 제목이 비어 있으면 버튼만 둔다. */
@Composable
fun TopBar(
    title: String = "",
    @DrawableRes icon: Int = R.drawable.ic_back,
    iconLabel: String = "뒤로",
    onIcon: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = Space.x1),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconAction(icon, iconLabel, onClick = onIcon)
        Text(
            title, Modifier.weight(1f).then(if (title.isEmpty()) Modifier else Modifier.semantics { heading() }),
            style = type.barTitle, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        actions()
    }
}

@Composable
fun Chip(text: String, selected: Boolean? = null, onClick: () -> Unit) {
    val on = selected == true
    Box(
        Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(22.dp)).background(if (on) colors.ink else colors.button)
            .then(
                if (selected == null) Modifier.clickable(role = Role.Button, onClick = onClick)
                else Modifier.selectable(selected, role = Role.RadioButton, onClick = onClick),
            )
            .padding(horizontal = 15.dp, vertical = Space.x2),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = type.chip, color = if (on) colors.bg else colors.ink, maxLines = 1) }
}

/** 여러 개 중 하나를 고르는 줄 */
@Composable
fun <T> Segments(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().background(colors.fill, Corner).padding(3.dp).selectableGroup()) {
        options.forEach { (value, label) ->
            val on = value == selected
            Box(
                Modifier.weight(1f).heightIn(min = 44.dp).clip(RoundedCornerShape(10.dp))
                    .background(if (on) colors.bg else Color.Transparent)
                    .selectable(on, role = Role.RadioButton) { onSelect(value) }.padding(horizontal = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    label, maxLines = 1, autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = type.chip.fontSize),
                    style = type.chip.copy(
                        color = if (on) colors.ink else colors.ink2,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                )
            }
        }
    }
}

@Composable
fun SwitchRow(title: String, sub: String?, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = Space.touch).padding(horizontal = Space.x5, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(Space.x3), verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = type.row, color = colors.ink)
            if (sub != null) Text(sub, style = type.support, color = colors.ink2)
        }
        Box(
            Modifier.size(46.dp, 28.dp).background(if (on) colors.accent else colors.ink3, RoundedCornerShape(14.dp)).padding(3.dp),
            contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
        ) { Spacer(Modifier.size(22.dp).background(colors.bg, RoundedCornerShape(11.dp))) }
    }
}

/** 글 입력칸. [secret]이면 쓴 글을 점으로 가리고 복사하지 못하게 한다. */
@Composable
fun WikiField(
    state: TextFieldState,
    label: String,
    placeholder: String,
    modifier: Modifier = Modifier,
    lines: TextFieldLineLimits = TextFieldLineLimits.SingleLine,
    autoFocus: Boolean = false,
    secret: Boolean = false,
    onDone: (() -> Unit)? = null,
) {
    val focus = remember { FocusRequester() }
    if (autoFocus) LaunchedEffect(Unit) { focus.requestFocus() }
    val decorator = TextFieldDecorator { field ->
        Box(
            Modifier.background(colors.fill, Corner).heightIn(min = Space.touch).padding(horizontal = 14.dp, vertical = Space.x3),
            contentAlignment = if (lines == TextFieldLineLimits.SingleLine) Alignment.CenterStart else Alignment.TopStart,
        ) {
            if (state.text.isEmpty()) Text(placeholder, style = type.row, color = colors.ink3)
            field()
        }
    }
    val field = modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = label }
    val style = type.row.copy(color = colors.ink)
    if (secret) BasicSecureTextField(
        state, field, inputTransformation = InputTransformation.maxLengthReject(MAX_DRAFT), textStyle = style,
        cursorBrush = SolidColor(colors.accent), textObfuscationMode = TextObfuscationMode.Hidden, decorator = decorator,
    ) else BasicTextField(
        state,
        field,
        inputTransformation = InputTransformation.maxLengthReject(MAX_DRAFT),
        textStyle = style,
        lineLimits = lines,
        cursorBrush = SolidColor(colors.accent),
        keyboardOptions = if (onDone != null) KeyboardOptions(imeAction = ImeAction.Done) else KeyboardOptions.Default,
        onKeyboardAction = onDone?.let { done -> KeyboardActionHandler { done() } },
        decorator = decorator,
    )
}

/** 저장해 둔 글과 입력칸을 잇는다. 입력칸 바깥에서 바뀐 글도 따라간다. */
@Composable
fun rememberDraftField(text: String, onChange: (String) -> Unit): TextFieldState {
    val state = remember { TextFieldState(text) }
    val latest by rememberUpdatedState(onChange)
    val sent = remember { mutableStateOf(text) }
    LaunchedEffect(text) {
        if (text != sent.value) {
            sent.value = text
            state.setTextAndPlaceCursorAtEnd(text)
        }
    }
    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }.collect { typed ->
            if (typed != sent.value) {
                sent.value = typed
                latest(typed)
            }
        }
    }
    return state
}

/** 메모 원문 */
@Composable
fun MemoBox(memo: Memo, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().background(colors.fill, Corner).padding(horizontal = Space.x4, vertical = 13.dp)) {
        // 통째로 올린 긴 글은 앞부분만 보여 준다.
        val long = memo.text.length > 1_500
        var whole by rememberSaveable(memo.id) { mutableStateOf(false) }
        if (memo.text.isNotBlank()) SelectionContainer {
            Text(if (long && !whole) memo.text.take(1_000).trimEnd() + "…" else memo.text, style = type.bodyCompact, color = colors.ink)
        }
        if (long) TextAction(if (whole) "접기" else "%,d자 모두 보기".format(memo.text.length), style = type.support) { whole = !whole }
        memo.photos.forEach { Photo(it, Modifier.padding(top = Space.x2)) }
    }
}

@Composable
fun Photo(name: String, modifier: Modifier = Modifier) {
    val photos = ui.model.photos
    val width = LocalWindowInfo.current.containerSize.width
    val image by produceState<ImageBitmap?>(null, name, width) { value = photos.load(name, width)?.asImageBitmap() }
    val shape = modifier.fillMaxWidth().clip(Corner)
    image?.let { Image(it, "사진", shape, contentScale = ContentScale.FillWidth) }
        ?: Box(shape.height(120.dp).background(colors.fill))
}

/** 바뀐 문서 한 줄: 제목, 판, 늘고 준 글자 수, 때, 요약. [onDiff]가 있으면 오른쪽에 비교 버튼을 둔다. */
@Composable
fun ChangeRow(title: String, head: RevisionHead, onDiff: (() -> Unit)? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(
            Modifier.weight(1f).clickable(role = Role.Button, onClick = onClick)
                .padding(start = Space.x5, end = if (onDiff != null) Space.x2 else Space.x5, top = 9.dp, bottom = 9.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(Modifier.weight(1f).alignByBaseline(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text(
                        title, Modifier.weight(1f, fill = false).alignByBaseline(),
                        style = type.item, color = colors.accent, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        if (head.gone) "지워짐" else if (head.fresh) "새 문서" else "r${head.n}",
                        Modifier.alignByBaseline(), style = type.meta, color = colors.ink3,
                    )
                    Delta(head.delta, Modifier.alignByBaseline())
                }
                Text(ui.dates.ago(head.at), Modifier.alignByBaseline(), style = type.meta, color = colors.ink3)
            }
            Text(head.summary, style = type.support, color = colors.ink2)
        }
        if (onDiff != null) TextAction(
            "비교",
            Modifier.padding(end = Space.x3).semantics { contentDescription = "$title 변경사항 비교" },
            color = colors.ink2,
            style = type.support,
            onClick = onDiff,
        )
    }
}

@Composable
fun Delta(value: Int, modifier: Modifier = Modifier) {
    val text = if (value > 0) "+$value" else if (value < 0) "−${-value}" else "±0"
    Text(
        text, modifier, style = type.meta.copy(fontWeight = FontWeight.SemiBold),
        color = if (value < 0) colors.linkMissing else colors.added,
    )
}

/** 얇은 구분선 */
@Composable
fun Line(modifier: Modifier = Modifier) = Spacer(modifier.fillMaxWidth().height(1.dp).background(colors.line))

fun Modifier.screenPadding() = padding(horizontal = Space.x5)
