package com.supervisor515.mywiki

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.net.toUri
import com.supervisor515.mywiki.backup.BackupWorker
import com.supervisor515.mywiki.backup.Backups
import com.supervisor515.mywiki.backup.GoogleAccess
import com.supervisor515.mywiki.core.ai.ChatGptClient
import com.supervisor515.mywiki.core.auth.ChatGptAuth
import com.supervisor515.mywiki.core.backup.Drive
import com.supervisor515.mywiki.core.github.GitHub
import com.supervisor515.mywiki.core.tidy.PROMPT_VERSION
import com.supervisor515.mywiki.core.tidy.TidyOptions
import com.supervisor515.mywiki.data.Photos
import com.supervisor515.mywiki.data.WikiStore
import com.supervisor515.mywiki.data.openWikiDatabase
import com.supervisor515.mywiki.github.CommitWorker
import com.supervisor515.mywiki.github.Commits
import com.supervisor515.mywiki.signin.SignInController
import com.supervisor515.mywiki.signin.SignInService
import com.supervisor515.mywiki.tidy.Hold
import com.supervisor515.mywiki.tidy.LabRunner
import com.supervisor515.mywiki.tidy.Online
import com.supervisor515.mywiki.tidy.TidyNotice
import com.supervisor515.mywiki.tidy.TidyWorker
import com.supervisor515.mywiki.tidy.Tidying
import com.supervisor515.mywiki.ui.news
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
    private val store = WikiStore(openWikiDatabase(app).dao())
    private val photos = Photos(File(app.filesDir, "photos"))
    private val online = Online(app) {
        scope.launch {
            resume(Hold.OFFLINE, Hold.TEMPORARY)
            backups.flush()
            commits.runIfDue()
        }
    }
    val notice = TidyNotice(app)
    val tidying: Tidying = Tidying(
        store, connection, scope,
        options = { prefs.tidy.value.let { TidyOptions(it.tone, it.near) } },
        online = { online.now },
        schedule = { TidyWorker.schedule(app, it) },
        looker = { commits },
    )
    val model = WikiModel(store, photos, tidying, scope, defaultMode = { prefs.tidy.value.mode }, tidyEdits = { prefs.tidy.value.edits })

    val google = GoogleAccess(app)
    val backups: Backups = Backups(
        app, store, photos, drive = { token -> Drive(http, token = token) }, google, scope,
        restored = { model.reload() }, schedule = { BackupWorker.schedule(app, it) }, soon = { BackupWorker.soon(app) },
    )

    val commits: Commits = Commits(
        app, store, tidying, EncryptedText(File(app.noBackupFilesDir, "github.bin")), { GitHub(http, it) }, scope,
        schedule = { CommitWorker.schedule(app, it) },
    )

    val lab by lazy { LabRunner(File(app.filesDir, "lab-$PROMPT_VERSION.json"), connection, scope) { prefs.tidy.value.tone } }

    /** 앱이 화면에 보이는 동안은 알림 대신 화면 아래의 한 줄로 알린다. */
    var visible = false

    init {
        scope.launch { auth.load() }
        // 폰이 뒤에서 도는 일을 막아 두었어도 앱을 켜면 남은 것을 올린다.
        backups.sync()
        commits.runIfDue()
        scope.launch {
            connection.state.map { connection.connected && it.account is AccountState.SignedIn }.distinctUntilChanged()
                .collect { ready -> if (ready) resume(Hold.SIGNED_OUT, Hold.NOT_ALLOWED) }
        }
        scope.launch {
            tidying.finished.collect { memoId ->
                val wiki = model.wiki.value ?: return@collect
                val job = model.jobs.value[memoId] ?: return@collect
                val news = job.news(wiki, model.jobs.value) ?: return@collect
                if (!visible && prefs.tidy.value.notify) notice.show(if (job.task.docId != null) TidyNotice.ORGANIZED else memoId, news)
            }
        }
    }

    private fun resume(vararg holds: Hold) {
        if (tidying.status.value.hold in holds) tidying.run()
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
<meta name="viewport" content="width=device-width,initial-scale=1"><title>Autopedia</title>
<style>:root{color-scheme:light dark}body{font:17px/1.6 system-ui,sans-serif;margin:0;padding:72px 20px}
h1{font-size:24px;margin:0 0 8px}p{margin:0 0 28px;opacity:.7}
a{display:block;padding:14px;border-radius:12px;background:#1b64da;color:#fff;text-align:center;
font-weight:600;text-decoration:none}</style>
<h1>로그인 결과를 받았어요</h1><p>앱에서 마무리하고 있어요.</p><a href="{app}://done">앱으로 돌아가기</a>"""
