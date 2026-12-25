package com.supervisor515.mywiki

import androidx.test.core.app.ApplicationProvider
import com.supervisor515.mywiki.core.FakeOpenAi
import com.supervisor515.mywiki.core.MemoryAuthStore
import com.supervisor515.mywiki.core.ai.ChatGptClient
import com.supervisor515.mywiki.core.auth.ChatGptAuth
import com.supervisor515.mywiki.core.tidy.Prompt
import com.supervisor515.mywiki.signin.SignInController
import com.supervisor515.mywiki.signin.SignInStatus
import com.supervisor515.mywiki.tidy.AssistantProblem
import java.util.concurrent.CopyOnWriteArrayList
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 가짜 OpenAI와 가짜 브라우저로 로그인부터 답변, 로그아웃까지 이어 본다. */
@RunWith(RobolectricTestRunner::class)
class ConnectionTest {
    private val server = FakeOpenAi()
    private val http = OkHttpClient()
    private val store = MemoryAuthStore()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val events = CopyOnWriteArrayList<String>()
    private var browser: (String) -> Boolean = { url ->
        scope.launch(Dispatchers.IO) { http.newCall(Request.Builder().url(url).build()).execute().close() }
        true
    }

    private fun connect(timeoutMillis: Long = 10_000): Connection {
        val auth = ChatGptAuth(http, store, "Autopedia", server.endpoints)
        val signIn = SignInController(
            auth, scope, { browser(it) }, { events += "alive=$it" }, { events += "return" }, "done", timeoutMillis,
        )
        scope.launch { auth.load() }
        return Connection(auth, ChatGptClient(http, auth, server.apiUrl), signIn, Prefs(ApplicationProvider.getApplicationContext()), scope)
    }

    @After fun close() {
        scope.cancel()
        server.close()
    }

    private suspend fun Connection.until(what: (ConnectionState) -> Boolean) = withTimeout(10_000) { state.first(what) }

    private suspend fun Connection.failure(): SignInStatus.Failed =
        until { it.signIn is SignInStatus.Failed }.signIn as SignInStatus.Failed

    @Test fun `로그인하고 답변을 받고 다시 켜도 유지되고 로그아웃한다`() = runBlocking {
        val first = connect()
        first.until { it.account is AccountState.SignedOut }
        first.signIn()
        val ready = first.until { it.models.isNotEmpty() && it.signIn == SignInStatus.Idle }
        assertEquals(AccountState.SignedIn("tester@example.com", planEnabled = true), ready.account)
        assertEquals("fast", ready.model?.slug)
        assertTrue(ready.showPlanNotice)
        assertEquals(listOf("alive=true", "return", "alive=false"), events.toList())
        first.dismissPlanNotice()
        first.chooseModel("smart")

        val again = connect()
        val restored = again.until { it.models.isNotEmpty() }
        assertEquals("smart", restored.model?.slug)
        assertFalse(restored.showPlanNotice)
        assertEquals("smart", again.model())
        val answer = again.ask("smart", PROMPT)
        assertEquals("안녕하세요", answer.text)
        assertEquals(200, answer.usage?.total)

        again.signOut()
        again.until { it.account is AccountState.SignedOut && it.models.isEmpty() }
        assertNull(store.saved?.account?.tokens)
    }

    @Test fun `로그인을 못 마치면 이유를 알리고 뒤처리한다`() = runBlocking {
        browser = { false }
        val connection = connect(timeoutMillis = 300)
        connection.signIn()
        assertEquals(SignInStatus.Reason.NO_BROWSER, connection.failure().reason)

        browser = { true } // 열었지만 돌아오지 않음
        connection.signIn()
        connection.until { it.signIn == SignInStatus.Waiting }
        assertEquals(SignInStatus.Reason.TIMEOUT, connection.failure().reason)
        withTimeout(5_000) { while (events.last() != "alive=false") kotlinx.coroutines.delay(10) }
    }

    @Test fun `기다리다가 취소하면 처음 상태로 돌아간다`() = runBlocking {
        browser = { true }
        val connection = connect()
        connection.signIn()
        connection.until { it.signIn == SignInStatus.Waiting }
        connection.cancelSignIn()
        connection.until { it.signIn == SignInStatus.Idle }
        withTimeout(5_000) { while (events.last() != "alive=false") kotlinx.coroutines.delay(10) }
    }

    @Test fun `한도에 닿으면 종류를 구분해 알린다`() = runBlocking {
        server.responses = { FakeOpenAi.apiError(429, "subscription_sharing_usage_limit_exceeded") }
        val connection = connect()
        connection.signIn()
        connection.until { it.models.isNotEmpty() }
        assertThrows(AssistantProblem::class.java) { runBlocking { connection.ask(connection.model(), PROMPT) } }.let {
            assertEquals(ProblemKind.USAGE_LIMIT, it.problem.kind)
        }
    }

    @Test fun `로그인하지 않았으면 묻지 않는다`() = runBlocking {
        val connection = connect()
        val problem = assertThrows(AssistantProblem::class.java) { runBlocking { connection.model() } }.problem
        assertEquals(ProblemKind.SIGN_IN_AGAIN, problem.kind)
        connection.until { it.account is AccountState.SignedOut }
        assertFalse(connection.connected)
    }
}

private val PROMPT = Prompt("write", "규칙", "메모", JsonObject(emptyMap()))
