package com.supervisor515.mywiki

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.supervisor515.mywiki.core.FakeOpenAi
import com.supervisor515.mywiki.core.ai.ChatGptClient
import com.supervisor515.mywiki.core.auth.ChatGptAuth
import com.supervisor515.mywiki.core.tidy.Prompt
import com.supervisor515.mywiki.signin.SignInController
import com.supervisor515.mywiki.signin.SignInService
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 진짜 안드로이드의 보안 저장소, 포그라운드 서비스, 127.0.0.1 접속으로 로그인 전체를 확인한다. */
@RunWith(AndroidJUnit4::class)
class SignInOnDeviceTest {
    @Test fun signInSurvivesRestart() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext
        val activity = instrumentation.startActivitySync(
            Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        val file = File(app.noBackupFilesDir, "auth-test.bin").apply { delete() }
        val http = OkHttpClient()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        FakeOpenAi().use { server ->
            fun connect(): Connection {
                val auth = ChatGptAuth(http, EncryptedAuthStore(file), "Autopedia", server.endpoints)
                val browser = { url: String ->
                    scope.launch(Dispatchers.IO) { http.newCall(Request.Builder().url(url).build()).execute().close() }
                    true
                }
                val signIn = SignInController(auth, scope, browser, { SignInService.set(app, it) }, {}, "done")
                scope.launch { auth.load() }
                return Connection(auth, ChatGptClient(http, auth, server.apiUrl), signIn, Prefs(app), scope)
            }
            runBlocking {
                withTimeout(60_000) {
                    val first = connect()
                    first.state.first { it.account is AccountState.SignedOut }
                    first.signIn()
                    first.state.first { it.models.isNotEmpty() }
                    assertFalse(String(file.readBytes(), Charsets.ISO_8859_1).contains("refresh-1"))

                    val restarted = connect()
                    val state = restarted.state.first { it.models.isNotEmpty() }
                    assertTrue((state.account as AccountState.SignedIn).planEnabled)
                    val prompt = Prompt("write", "규칙", "메모", JsonObject(emptyMap()))
                    assertEquals("안녕하세요", restarted.ask(restarted.model(), prompt).text)
                }
            }
        }
        scope.cancel()
        file.delete()
        activity.finish()
    }
}
