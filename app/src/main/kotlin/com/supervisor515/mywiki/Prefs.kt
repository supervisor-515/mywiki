package com.supervisor515.mywiki

import android.content.Context
import androidx.core.content.edit
import com.supervisor515.mywiki.core.tidy.TidyMode
import com.supervisor515.mywiki.core.tidy.Tone
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class Theme { AUTO, LIGHT, DARK }

/** @property size 글자 크기(%) */
data class Look(val theme: Theme = Theme.AUTO, val size: Int = 100)

/**
 * AI 정리 설정
 * @property near 메모가 들어갈 문서 말고 이웃 문서도 고친다.
 * @property edits 문서를 직접 고치면 고친 곳을 정리한다.
 * @property notify 앱을 나가 있을 때 정리가 끝나면 알린다.
 */
data class TidyPrefs(
    val mode: TidyMode = TidyMode.AUTO, val tone: Tone = Tone.MILD, val near: Boolean = true, val notify: Boolean = false,
    val edits: Boolean = true,
)

/**
 * 대문과 검색에서 쓰는 개인 탐색 상태
 * @property pinned 대문에 고정한 문서 번호 (먼저 고정한 순서대로 또는 최근 고정 순)
 * @property recent 최근 열어본 문서 번호 (가장 최근 것부터)
 */
data class Browsing(val pinned: List<Long> = emptyList(), val recent: List<Long> = emptyList())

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

    private val tidyState = MutableStateFlow(
        TidyPrefs(
            TidyMode.entries.find { it.name == prefs.getString("tidy_mode", null) } ?: TidyMode.AUTO,
            Tone.entries.find { it.name == prefs.getString("jokes", null) } ?: Tone.MILD,
            prefs.getBoolean("near", true), prefs.getBoolean("notify", false), prefs.getBoolean("edits", true),
        ),
    )
    val tidy: StateFlow<TidyPrefs> = tidyState

    fun setTidy(tidy: TidyPrefs) {
        prefs.edit {
            putString("tidy_mode", tidy.mode.name).putString("jokes", tidy.tone.name)
            putBoolean("near", tidy.near).putBoolean("notify", tidy.notify).putBoolean("edits", tidy.edits)
        }
        tidyState.value = tidy
    }

    private val browsingState = MutableStateFlow(
        Browsing(readIds("pinned_docs"), readIds("recent_docs")),
    )
    val browsing: StateFlow<Browsing> = browsingState

    fun togglePin(docId: Long) {
        val current = browsingState.value
        val next = if (docId in current.pinned) current.pinned - docId else listOf(docId) + current.pinned
        prefs.edit { putString("pinned_docs", next.joinToString(",")) }
        browsingState.value = current.copy(pinned = next)
    }

    fun recordView(docId: Long) {
        val current = browsingState.value
        if (current.recent.firstOrNull() == docId) return
        val next = (listOf(docId) + current.recent.filterNot { it == docId }).take(MAX_RECENT_DOCS)
        prefs.edit { putString("recent_docs", next.joinToString(",")) }
        browsingState.value = current.copy(recent = next)
    }

    private fun readIds(key: String): List<Long> =
        prefs.getString(key, null)?.split(',')?.mapNotNull { it.toLongOrNull() }.orEmpty()

    private val welcomedState = MutableStateFlow(prefs.getBoolean("welcomed", false))

    /** 첫 실행 안내를 마쳤다. */
    val welcomed: StateFlow<Boolean> = welcomedState

    fun setWelcomed() {
        prefs.edit { putBoolean("welcomed", true) }
        welcomedState.value = true
    }

    /** null이면 알아서 고른다. */
    var model: String?
        get() = prefs.getString("model", null)
        set(value) = prefs.edit { putString("model", value) }

    /** 요금제 사용 안내는 처음 로그인했을 때 한 번만 보여 준다. */
    var planNoticeSeen: Boolean
        get() = prefs.getBoolean("plan_notice_seen", false)
        set(value) = prefs.edit { putBoolean("plan_notice_seen", value) }

    companion object {
        private const val MAX_RECENT_DOCS = 20
    }
}
