package com.supervisor515.mywiki

import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontFamily
import com.supervisor515.mywiki.ui.DarkColors
import com.supervisor515.mywiki.ui.LightColors
import com.supervisor515.mywiki.ui.WikiColors
import com.supervisor515.mywiki.ui.WikiType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** 디자인 문서와 앱의 값이 어긋나면 알려 준다. */
class DesignTokensTest {
    private val tokens = Json.parseToJsonElement(File("../docs/design/tokens.json").readText()).jsonObject

    private fun WikiColors.byName() = mapOf(
        "bg" to bg, "fill" to fill, "box" to box, "sheet" to sheet, "ink" to ink, "ink-2" to ink2, "ink-3" to ink3,
        "line" to line, "accent" to accent, "on-accent" to onAccent, "link-missing" to linkMissing, "added" to added,
        "mark" to mark, "button" to button, "grip" to grip,
    ).mapValues { (_, color) -> "#%06x".format(color.toArgb() and 0xFFFFFF) }

    @Test fun `색이 디자인 토큰과 같다`() {
        val list = tokens["color"]!!.jsonObject["tokens"]!!.jsonArray.map { it.jsonObject }
        fun expected(theme: String) = list.associate { it.text("name") to it["value"]!!.jsonObject.text(theme) }
        assertEquals(expected("light"), LightColors.byName())
        assertEquals(expected("dark"), DarkColors.byName())
    }

    @Test fun `글자 크기와 굵기가 디자인 토큰과 같다`() {
        val app = with(WikiType(FontFamily.Default)) {
            mapOf(
                "doc-title" to docTitle, "screen-title" to screenTitle, "section" to section, "bar-title" to barTitle,
                "subsection" to subsection, "body" to body, "body-compact" to bodyCompact, "item" to item,
                "support" to support, "meta" to meta, "tab" to tab,
            )
        }.mapValues { (_, s) -> Triple(s.fontSize.value, s.lineHeight.value, s.fontWeight!!.weight) }
        val design = tokens["type"]!!.jsonObject["groups"]!!.jsonArray
            .flatMap { it.jsonObject["styles"]!!.jsonArray }.map { it.jsonObject }
            .associate {
                it.text("name") to Triple(
                    it.text("fontSize").removeSuffix("px").toFloat(),
                    it.text("lineHeight").toFloat(),
                    it.text("fontWeight").toInt(),
                )
            }
        assertEquals(design, app)
    }

    private fun JsonObject.text(key: String) = this[key]!!.jsonPrimitive.content
}
