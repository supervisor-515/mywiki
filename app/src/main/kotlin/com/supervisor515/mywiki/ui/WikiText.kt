package com.supervisor515.mywiki.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.supervisor515.mywiki.core.wiki.BREAK
import com.supervisor515.mywiki.core.wiki.Document
import com.supervisor515.mywiki.core.wiki.parseInline
import com.supervisor515.mywiki.core.wiki.plain
import com.supervisor515.mywiki.core.wiki.sentences

private const val TITLE = "title"
private const val MEMO = "memo"
private const val WEB = "web"

/**
 * 링크, 각주, 굵은 글씨가 있는 글 한 줄. 문서 링크를 길게 누르면 미리 본다.
 * @param doc 각주 번호를 매길 문서. null이면 각주를 그리지 않는다.
 * @param marked 바탕을 칠할 문장
 */
@Composable
fun WikiText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = type.body,
    color: Color = colors.ink,
    doc: Document? = null,
    marked: Set<String> = emptySet(),
) {
    val ui by rememberUpdatedState(ui)
    val c = colors
    val wiki = ui.wiki
    val uris = rememberUpdatedState(LocalUriHandler.current)
    val annotated = remember(text, doc, marked, c, wiki, style) {
        buildAnnotatedString {
            for (sentence in sentences(BREAK.replace(text, "\n"))) {
                val mark = marked.isNotEmpty() && plain(sentence).replace('\n', ' ').trim() in marked
                withStyle(if (mark) SpanStyle(background = c.mark) else SpanStyle()) {
                    parseInline(sentence).forEach { span ->
                        val ref = span.ref
                        val title = span.link
                        val url = span.url
                        val strike = if (span.strike) TextDecoration.LineThrough else TextDecoration.None
                        val small = SpanStyle(c.accent, type12(style), baselineShift = BaselineShift(0.35f))
                        val weight = if (span.bold) FontWeight.Bold else null
                        val slant = if (span.italic) FontStyle.Italic else null
                        when {
                            ref != null -> doc?.memoIds?.indexOf(ref)?.takeIf { it >= 0 }?.let { index ->
                                withLink(clickable(MEMO, ref.toString(), small) { ui.nav.open(Sheet.MemoSource(ref)) }) {
                                    append("[${index + 1}]")
                                }
                            }
                            span.note != null -> doc?.notes?.keys?.indexOf(span.note)?.takeIf { it >= 0 }?.let { index ->
                                withLink(clickable(MEMO, span.note.orEmpty(), small) { ui.nav.open(Sheet.WebSource(doc.notes.getValue(span.note!!))) }) {
                                    append("[${doc.memoIds.size + index + 1}]")
                                }
                            }
                            url != null -> withLink(clickable(WEB, url, SpanStyle(c.accent, fontWeight = weight, textDecoration = TextDecoration.Underline)) { uris.value.openUri(url) }) {
                                append(span.text)
                            }
                            title != null -> {
                                val known = wiki.find(title) != null
                                val look = SpanStyle(if (known) c.accent else c.linkMissing, fontWeight = weight, textDecoration = strike)
                                withLink(clickable(TITLE, title, look) { ui.openTitle(title) }) { append(span.text) }
                            }
                            span.strike -> withStyle(SpanStyle(c.ink3, textDecoration = strike)) { append(span.text) }
                            span.code -> withStyle(SpanStyle(fontWeight = weight, background = c.fill)) { append(span.text) }
                            else -> withStyle(SpanStyle(fontWeight = weight, fontStyle = slant)) { append(span.text) }
                        }
                    }
                }
            }
        }
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val haptics = LocalHapticFeedback.current
    Text(
        annotated,
        modifier.pointerInput(annotated) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val link = layout?.linkNear(annotated, down.position, 14.dp.toPx()) ?: return@awaitEachGesture
                try {
                    withTimeout(viewConfiguration.longPressTimeoutMillis) {
                        // 글자가 작은 각주는 조금 빗나가게 눌러도 열린다.
                        while (true) {
                            val change = awaitPointerEvent(PointerEventPass.Final).changes.first { it.id == down.id }
                            val moved = (change.position - down.position).getDistance() > viewConfiguration.touchSlop
                            // 처음 누르는 신호는 링크가 늘 가져가므로, 그다음부터 본다.
                            val taken = change.isConsumed && change.previousPressed
                            if (moved || taken) return@withTimeout
                            if (!change.pressed) {
                                change.consume()
                                link.linkInteractionListener?.onClick(link)
                                return@withTimeout
                            }
                        }
                    }
                } catch (_: PointerEventTimeoutCancellationException) {
                    if (!link.tag.startsWith(TITLE)) return@awaitEachGesture
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    ui.nav.open(Sheet.Peek(link.tag.removePrefix("$TITLE:")))
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                }
            }
        },
        style = style,
        color = color,
        onTextLayout = { layout = it },
    )
}

private fun type12(style: TextStyle) = style.fontSize * 0.72f

private fun clickable(kind: String, value: String, look: SpanStyle, onClick: () -> Unit) =
    LinkAnnotation.Clickable("$kind:$value", TextLinkStyles(look)) { onClick() }

/** 누른 자리의 링크. 바로 위에 없으면 [slop] 안에서 가장 가까운 각주를 고른다. */
private fun TextLayoutResult.linkNear(text: AnnotatedString, at: Offset, slop: Float): LinkAnnotation.Clickable? {
    var best: LinkAnnotation.Clickable? = null
    var distance = slop
    for (range in text.getLinkAnnotations(0, text.length)) {
        val link = range.item as? LinkAnnotation.Clickable ?: continue
        val reach = if (link.tag.startsWith(MEMO)) slop else 0f
        for (offset in range.start until range.end) {
            val box = getBoundingBox(offset)
            val dx = maxOf(box.left - at.x, at.x - box.right, 0f)
            val dy = maxOf(box.top - at.y, at.y - box.bottom, 0f)
            val d = maxOf(dx, dy)
            if (d <= reach && (d < distance || d == 0f)) {
                best = link
                distance = d
            }
        }
    }
    return best
}
