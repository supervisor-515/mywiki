package com.supervisor515.mywiki

import android.content.Context
import androidx.core.content.edit

/** 비밀이 아닌 간단한 설정 */
class Prefs(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** null이면 알아서 고른다. */
    var model: String?
        get() = prefs.getString("model", null)
        set(value) = prefs.edit { putString("model", value) }

    /** 요금제 사용 안내는 처음 로그인했을 때 한 번만 보여 준다. */
    var planNoticeSeen: Boolean
        get() = prefs.getBoolean("plan_notice_seen", false)
        set(value) = prefs.edit { putBoolean("plan_notice_seen", value) }
}
