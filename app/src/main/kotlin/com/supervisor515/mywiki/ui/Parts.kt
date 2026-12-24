package com.supervisor515.mywiki.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.supervisor515.mywiki.R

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
        Text(title, Modifier.semantics { heading() }, style = WikiType.barTitle, color = colors.ink)
    }
}

@Composable
fun ScreenTitle(text: String) {
    Text(
        text,
        Modifier.padding(start = Space.x5, end = Space.x5, top = Space.x4, bottom = Space.x2).semantics { heading() },
        style = WikiType.screenTitle, color = colors.ink,
    )
}

@Composable
fun SectionCap(text: String) {
    Text(
        text,
        Modifier.padding(start = Space.x5, end = Space.x5, top = Space.x5, bottom = Space.x1).semantics { heading() },
        style = WikiType.subsection, color = colors.ink,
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
            Text(title, style = WikiType.item, color = colors.ink)
            if (sub != null) Text(sub, style = WikiType.support, color = colors.ink2)
        }
        if (value != null) {
            Text(value, Modifier.widthIn(max = 150.dp), style = WikiType.support, color = colors.ink2, textAlign = TextAlign.End)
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
    ) { Text(text, style = WikiType.item, color = fore, textAlign = TextAlign.Center) }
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
        Text("Continue with ChatGPT", style = WikiType.item, color = fore)
    }
}
