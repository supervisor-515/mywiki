package com.supervisor515.mywiki

import android.content.Context
import androidx.compose.foundation.layout.size
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class Theme { AUTO, LIGHT, DARK }

/** @property size 글자 크기(%) */
data class Look(val theme: Theme = Theme.AUTO, val size: Int = 100)

/** 비밀이 아닌 간단한 설정 */
class Prefs(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val lookState = MutableStateFlow(
        Look(Theme.entries.find { it.name == prefs.getString("theme", null) } ?: Theme.AUTO, prefs.getInt("text_size", 100)),
    )
    val look: StateFlow<Look> = lookState

    fun setLook(look: Look) {
        prefs.edit { putString("theme", look.theme.name).putInt("text_size", look.size) }
        lookState.value = look
    }

    /** null이면 알아서 고른다. */
    var model: String?
        get() = prefs.getString("model", null)
        set(value) = prefs.edit { putString("model", value) }

    /** 요금제 사용 안내는 처음 로그인했을 때 한 번만 보여 준다. */
    var planNoticeSeen: Boolean
        get() = prefs.getBoolean("plan_notice_seen", false)
        set(value) = prefs.edit { putBoolean("plan_notice_seen", value) }
}
