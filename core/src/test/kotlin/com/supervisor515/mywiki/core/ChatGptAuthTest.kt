package com.supervisor515.mywiki.core

import com.supervisor515.mywiki.core.auth.Account
import com.supervisor515.mywiki.core.auth.AuthException
import com.supervisor515.mywiki.core.auth.AuthFailure
import com.supervisor515.mywiki.core.auth.ChatGptAuth
import com.supervisor515.mywiki.core.auth.LoopbackServer
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.Socket
import java.security.KeyPairGenerator

class ChatGptAuthTest {
    private val server = FakeOpenAi()
    private val http = OkHttpClient()
    private val store = MemoryAuthStore()
    private var clock = System.currentTimeMillis()
    private val auth = newAuth()

    private fun newAuth() = ChatGptAuth(http, store, "Autopedia", server.endpoints, now = { clock })

    @After fun close() = server.close()

    /** 진짜 루프백 서버를 열고 브라우저 대신 OkHttp로 주소를 따라간다. */
    private suspend fun signIn(
        with: ChatGptAuth = auth,
        register: Boolean = false,
        askConsent: Boolean = false,
    ): Account = coroutineScope {
        LoopbackServer("done").use { loopback ->
            val attempt = with.begin(loopback.redirectUri, register, askConsent)
            val browser = async { http.send(Request.Builder().url(attempt.url).build()) { it.body.string() } }
            val callback = withTimeout(10_000) { loopback.await(attempt::matches) }
            assertEquals("done", browser.await())
            with.finish(attempt, callback)
        }
    }

    private fun expectFailure(failure: AuthFailure, code: String? = null, block: suspend () -> Unit) {
        try {
            runBlocking { block() }
            fail("$failure 예외가 나야 한다")
        } catch (e: AuthException) {
            assertEquals(failure, e.failure)
            if (code != null) assertEquals(code, e.code)
        }
    }

    @Test fun `처음 로그인하면 새로 등록하고 발급된 ID를 저장한다`() = runBlocking {
        val account = signIn()

        val sent = server.authorizations.single()
        assertEquals("dynamic_agent_client", sent["client_id"])
        assertEquals("Autopedia", sent["agent_name_hint"])
        assertEquals("S256", sent["code_challenge_method"])
        assertEquals("https://api.openai.com/v1", sent["resource"])
        assertTrue(sent["redirect_uri"]!!.matches(Regex("http://127\\.0\\.0\\.1:\\d+/auth/callback")))
        assertTrue(sent["ext_agent_host_id"]!!.matches(Regex("urn:uuid:[0-9a-f-]{36}")))
        assertEquals("oaiapp_1", account.clientId)
        assertEquals("tester@example.com", account.email)
        assertTrue(account.planEnabled)
        assertEquals(account, store.saved!!.account)
        assertEquals(sent["ext_agent_host_id"], store.saved!!.hostId)
        assertNull(store.saved!!.pendingClientId)
    }

    @Test fun `로그아웃한 뒤 다시 로그인하면 같은 ID를 쓰고 이름은 보내지 않는다`() = runBlocking {
        signIn()
        assertTrue(auth.signOut())
        assertEquals("refresh-1", server.forms.last { it.first == "/revoke" }.second["token"])
        assertFalse(store.saved!!.account!!.signedIn)

        signIn()
        val (first, second) = server.authorizations
        assertEquals("oaiapp_1", second["client_id"])
        assertFalse("agent_name_hint" in second)
        assertFalse("id_token_hint" in second)
        assertEquals("tester@example.com", second["login_hint"])
        assertEquals(first["ext_agent_host_id"], second["ext_agent_host_id"])
        assertNotEquals(first["state"], second["state"])
        assertNotEquals(first["nonce"], second["nonce"])
        assertNotEquals(first["code_challenge"], second["code_challenge"])
    }

    @Test fun `서버 로그아웃에 실패해도 폰의 토큰은 지우고 사실대로 알린다`() = runBlocking {
        signIn()
        server.revokeStatus = 400
        assertFalse(auth.signOut())
        assertNull(store.saved!!.account!!.tokens)
    }

    @Test fun `앱을 다시 켜도 로그인이 유지된다`() = runBlocking {
        signIn()
        assertEquals("access-1", newAuth().accessToken())
        assertEquals(1, server.forms.size)
    }

    @Test fun `만료가 가까우면 갱신하고 바뀐 갱신 토큰을 저장한다`() = runBlocking {
        signIn()
        clock += 56 * 60_000L
        assertEquals("access-2", auth.accessToken())
        assertEquals("refresh-2", store.saved!!.account!!.tokens!!.refresh)
        val sent = server.forms.last().second
        assertEquals("oaiapp_1", sent["client_id"])
        assertFalse("scope" in sent)

        clock += 56 * 60_000L
        assertEquals("access-3", newAuth().accessToken())
    }

    @Test fun `여러 곳에서 동시에 불러도 갱신은 한 번만 한다`() = runBlocking {
        signIn()
        clock += 2 * 3600_000L
        val tokens = List(20) { async { auth.accessToken() } }.awaitAll()
        assertEquals(setOf("access-2"), tokens.toSet())
        assertEquals(1, server.forms.count { it.second["grant_type"] == "refresh_token" })
    }

    @Test fun `일시적인 오류로는 로그인을 지우지 않는다`() {
        runBlocking { signIn() }
        clock += 2 * 3600_000L
        server.refreshError = FakeOpenAi.error(503, "server_error")
        expectFailure(AuthFailure.NETWORK) { auth.accessToken() }
        assertEquals("refresh-1", store.saved!!.account!!.tokens!!.refresh)

        server.refreshError = null
        assertEquals("access-2", runBlocking { auth.accessToken() })
    }

    @Test fun `연결이 해제되면 토큰만 지우고 다시 로그인하게 한다`() {
        runBlocking { signIn() }
        clock += 2 * 3600_000L
        server.refreshError = FakeOpenAi.error(400, "invalid_grant")
        expectFailure(AuthFailure.SIGN_IN_AGAIN, "invalid_grant") { auth.accessToken() }
        assertNull(store.saved!!.account!!.tokens)
        assertEquals("oaiapp_1", store.saved!!.account!!.clientId)
    }

    @Test fun `요금제 사용을 허용하지 않으면 로그인만 된 상태로 둔다`() = runBlocking {
        server.grantedScope = "openid profile email"
        val account = signIn()
        assertTrue(account.signedIn)
        assertFalse(account.planEnabled)

        server.grantedScope = null
        assertTrue(signIn(askConsent = true).planEnabled)
        assertEquals("consent", server.authorizations.last()["prompt"])
    }

    @Test fun `다른 계정으로 돌아오면 기존 계정을 덮어쓰지 않는다`() {
        val before = runBlocking { signIn() }
        server.subject = "user-2"
        expectFailure(AuthFailure.DIFFERENT_ACCOUNT) { signIn() }
        assertEquals(before, store.saved!!.account)

        server.issuedClientId = "oaiapp_2"
        assertEquals("oaiapp_2", runBlocking { signIn(register = true) }.clientId)
    }

    @Test fun `ID 토큰 검증에 하나라도 걸리면 저장하지 않는다`() {
        val attacks = mapOf(
            "id_token_iss" to mapOf("iss" to "https://evil.example"),
            "id_token_aud" to mapOf("aud" to "oaiapp_other"),
            "id_token_nonce" to mapOf("nonce" to "other"),
            "id_token_exp" to mapOf("exp" to 1L),
            "id_token_sub" to mapOf("sub" to ""),
        )
        attacks.forEach { (code, claims) ->
            server.idTokenClaims = claims.toMutableMap()
            expectFailure(AuthFailure.INVALID_RESPONSE, code) { signIn() }
            assertNull(store.saved!!.account)
        }
        server.idTokenClaims = mutableMapOf()
        server.signWith = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private
        expectFailure(AuthFailure.INVALID_RESPONSE, "id_token_signature") { signIn() }
        assertNull(store.saved!!.account)
    }

    @Test fun `등록 뒤에 실패하면 다음에는 발급된 ID를 다시 쓴다`() = runBlocking {
        server.idTokenClaims = mutableMapOf("nonce" to "other")
        expectFailureSuspend { signIn() }
        server.idTokenClaims = mutableMapOf()
        signIn()
        assertEquals("oaiapp_1", server.authorizations.last()["client_id"])
    }

    private suspend fun expectFailureSuspend(block: suspend () -> Unit) {
        try {
            block()
        } catch (_: AuthException) {
            return
        }
        fail("예외가 나야 한다")
    }

    @Test fun `거절하거나 state가 다르면 코드를 교환하지 않는다`() {
        val redirect = "http://127.0.0.1:1/auth/callback"
        val attempt = runBlocking { auth.begin(redirect) }
        val state = attempt.url.queryParameter("state")
        expectFailure(AuthFailure.DENIED) {
            auth.finish(attempt, "$redirect?error=access_denied&state=$state".toHttpUrl())
        }
        expectFailure(AuthFailure.INVALID_RESPONSE, "state") {
            auth.finish(attempt, "$redirect?code=c&state=wrong&client_id=x".toHttpUrl())
        }
        expectFailure(AuthFailure.INVALID_RESPONSE, "iss") {
            auth.finish(attempt, "$redirect?code=c&state=$state&client_id=x&iss=https://evil.example".toHttpUrl())
        }
        expectFailure(AuthFailure.INVALID_RESPONSE, "no_client_id") {
            auth.finish(attempt, "$redirect?code=c&state=$state".toHttpUrl())
        }
        assertTrue(server.forms.isEmpty())
    }

    @Test fun `콜백 서버는 빈 연결과 엉뚱한 요청을 무시하고 기다린다`() = runBlocking {
        LoopbackServer("done").use { loopback ->
            val attempt = auth.begin(loopback.redirectUri)
            val callback = async { withTimeout(10_000) { loopback.await(attempt::matches) } }
            val url = loopback.redirectUri.toHttpUrl()
            Socket("127.0.0.1", url.port).use {
                val status = listOf("/favicon.ico", "/auth/callback", "/auth/callback?code=x&state=bad").map { path ->
                    http.send(Request.Builder().url("http://127.0.0.1:${url.port}$path").build()) { it.code }
                }
                assertEquals(listOf(404, 404, 404), status)
                assertFalse(callback.isCompleted)
                http.send(Request.Builder().url(attempt.url).build()) { assertEquals(200, it.code) }
                assertEquals("code-1", callback.await().queryParameter("code"))
            }
        }
    }

    @Test fun `토큰은 문자열로 바꿔도 드러나지 않는다`() = runBlocking {
        signIn()
        val text = "${store.saved} ${store.saved!!.account} ${store.saved!!.account!!.tokens}"
        assertFalse(text.contains("access-1") || text.contains("refresh-1") || text.contains("tester@"))
    }
}
