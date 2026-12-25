package com.supervisor515.mywiki

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.net.toUri
import com.supervisor515.mywiki.core.ai.ChatGptClient
import com.supervisor515.mywiki.core.auth.ChatGptAuth
import com.supervisor515.mywiki.data.Photos
import com.supervisor515.mywiki.data.WikiStore
import com.supervisor515.mywiki.data.openWikiDatabase
import com.supervisor515.mywiki.signin.SignInController
import com.supervisor515.mywiki.signin.SignInService
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

class MyWikiApp : Application() {
    val container by lazy { AppContainer(this) }
}

class AppContainer(app: Application) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val http = OkHttpClient.Builder()
        // 모델이 생각하는 동안에는 한참 아무것도 오지 않을 수 있다.
        .readTimeout(3, TimeUnit.MINUTES)
        .build()
    private val auth = ChatGptAuth(
        http = http,
        store = EncryptedAuthStore(File(app.noBackupFilesDir, "auth.bin")),
        appName = app.getString(R.string.app_name),
    )
    private val signIn = SignInController(
        auth = auth,
        scope = scope,
        openBrowser = app::openInBrowser,
        keepAlive = { SignInService.set(app, it) },
        returnToApp = {
            app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        },
        donePage = DONE_PAGE.replace("{app}", app.packageName),
    )
    val prefs = Prefs(app)
    val connection = Connection(auth, ChatGptClient(http, auth), signIn, prefs, scope)
    val model = WikiModel(WikiStore(openWikiDatabase(app).dao()), Photos(File(app.filesDir, "photos")), scope)

    init {
        scope.launch { auth.load() }
    }
}

private fun Application.openInBrowser(url: String): Boolean = try {
    val tab = CustomTabsIntent.Builder().setShowTitle(true).build()
    tab.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    tab.launchUrl(this, url.toUri())
    true
} catch (_: ActivityNotFoundException) {
    false
}

private const val DONE_PAGE = """<!doctype html><html lang="ko"><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>마이위키</title>
<style>:root{color-scheme:light dark}body{font:17px/1.6 system-ui,sans-serif;margin:0;padding:72px 20px}
h1{font-size:24px;margin:0 0 8px}p{margin:0 0 28px;opacity:.7}
a{display:block;padding:14px;border-radius:12px;background:#1b64da;color:#fff;text-align:center;
font-weight:600;text-decoration:none}</style>
<h1>로그인 결과를 받았어요</h1><p>앱에서 마무리하고 있어요.</p><a href="{app}://done">앱으로 돌아가기</a>"""
