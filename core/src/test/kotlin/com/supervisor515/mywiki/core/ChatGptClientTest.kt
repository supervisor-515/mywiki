package com.supervisor515.mywiki.core

import com.supervisor515.mywiki.core.ai.AiException
import com.supervisor515.mywiki.core.ai.AiFailure
import com.supervisor515.mywiki.core.ai.ChatGptClient
import com.supervisor515.mywiki.core.ai.Model
import com.supervisor515.mywiki.core.ai.Usage
import com.supervisor515.mywiki.core.ai.WebLink
import com.supervisor515.mywiki.core.auth.ChatGptAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import mockwebserver3.MockResponse
import mockwebserver3.SocketEffect
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class ChatGptClientTest {
    private val server = FakeOpenAi()
    private val http = OkHttpClient()
    private val auth = ChatGptAuth(http, MemoryAuthStore(), "Autopedia", server.endpoints)
    private val client = ChatGptClient(http, auth, server.apiUrl)

    @Before fun signIn() = runBlocking {
        val attempt = auth.begin("http://127.0.0.1:1/auth/callback")
        val location = http.newBuilder().followRedirects(false).build()
            .send(Request.Builder().url(attempt.url).build()) { it.header("Location")!! }
        auth.finish(attempt, location.toHttpUrl())
        Unit
    }

    @After fun close() = server.close()

    private fun askExpecting(failure: AiFailure, response: MockResponse): AiException {
        server.responses = { response }
        try {
            runBlocking { client.ask("fast", "i", "q") }
        } catch (e: AiException) {
            assertEquals(failure, e.failure)
            return e
        }
        fail("$failure 예외가 나야 한다")
        error("unreachable")
    }

    @Test fun `보여 줄 모델만 서버 순서대로 가져온다`() = runBlocking {
        assertEquals(listOf(Model("fast", "FAST"), Model("smart", "SMART")), client.models())
    }

    @Test fun `답변을 이어 받고 사용량을 읽는다`() = runBlocking {
        server.responses = { FakeOpenAi.stream(FakeOpenAi.completed("김치찌개는 맛있다")) }
        val seen = mutableListOf<String>()
        val answer = client.ask("fast", "규칙", "메모") { seen += it }
        assertEquals("김치찌개는 맛있다", answer.text)
        assertEquals(listOf("김치찌개", "김치찌개는 맛있다"), seen)
        assertEquals(Usage(input = 120, cachedInput = 20, output = 80, reasoning = 30), answer.usage)
    }

    @Test fun `웹 검색을 시키면 어느 주소에서 온 말인지 함께 받는다`() = runBlocking {
        fun delta(item: String, text: String) = """{"type":"response.output_text.delta","item_id":"$item","content_index":0,"delta":"$text"}"""
        fun link(item: String, end: Int, url: String) = """{"type":"response.output_text.annotation.added","item_id":"$item","content_index":0,"annotation":{"type":"url_citation","start_index":0,"end_index":$end,"url":"$url","title":"제목"}}"""
        server.responses = {
            FakeOpenAi.stream(
                """{"type":"response.web_search_call.completed"}""", delta("a", "찾아볼게요."), delta("b", "무게는 270g이다."),
                link("b", 10, "https://a.com/x"), """{"type":"response.output_text.annotation.added","annotation":{"type":"file_citation"}}""", FakeOpenAi.completed(""),
            )
        }
        val answer = client.ask("fast", "규칙", "질문", search = true)
        assertEquals("찾아볼게요.무게는 270g이다.", answer.text)
        assertEquals(listOf(WebLink(16, "제목", "https://a.com/x")), answer.links)
        assertTrue("\"tools\":[{\"type\":\"web_search\"}]" in server.responseBodies.single())
        client.ask("fast", "규칙", "질문")
        assertFalse("시키지 않으면 웹을 찾지 않는다", "web_search" in server.responseBodies.last())
    }

    @Test fun `답의 형식을 정하고 받아 주지 않으면 형식 없이 다시 보낸다`() = runBlocking {
        val schema = parseObject("""{"type":"object"}""")!!
        client.ask("fast", "규칙", "메모", schema)
        val format = parseObject(server.responseBodies.single())!!.getValue("text").toString()
        assertTrue(format, "\"json_schema\"" in format && "\"strict\":true" in format)
        var calls = 0
        server.responses = {
            if (calls++ == 0) FakeOpenAi.apiError(400, "subscription_sharing_unsupported_capability") else FakeOpenAi.stream(FakeOpenAi.completed("{}"))
        }
        assertEquals("{}", client.ask("fast", "규칙", "메모", schema).text)
        assertFalse("text" in parseObject(server.responseBodies.last())!!.keys)
        assertEquals(2, calls)
    }

    @Test fun `요금제 연결에서 허용하는 값만 보낸다`() = runBlocking {
        client.ask("fast", "규칙", "메모")
        val body = parseObject(server.responseBodies.single())!!
        assertEquals(setOf("model", "instructions", "input", "store", "stream"), body.keys)
        assertEquals("false", body.str("store"))
        assertEquals("true", body.str("stream"))
        assertTrue(body["input"] is JsonArray)
    }

    @Test fun `토큰을 거절당하면 한 번 갱신하고 다시 보낸다`() = runBlocking {
        server.expireAccessToken()
        assertEquals("안녕하세요", client.ask("fast", "i", "q").text)
        assertEquals(1, server.forms.count { it.second["grant_type"] == "refresh_token" })
    }

    @Test fun `끝 신호 없이 끊긴 답변은 성공으로 보지 않는다`() {
        askExpecting(AiFailure.INCOMPLETE, FakeOpenAi.stream(FakeOpenAi.delta("반쯤")))
        askExpecting(
            AiFailure.INCOMPLETE,
            FakeOpenAi.stream("""{"type":"response.incomplete","response":{"incomplete_details":{"reason":"content_filter"}}}"""),
        )
        askExpecting(
            AiFailure.TEMPORARY,
            FakeOpenAi.stream(FakeOpenAi.completed("길".repeat(50_000))).newBuilder()
                .onResponseBody(SocketEffect.CloseSocket()).build(),
        )
    }

    @Test fun `오류를 종류별로 나눈다`() {
        val limit = "subscription_sharing_usage_limit_exceeded"
        assertEquals("req_1", askExpecting(AiFailure.USAGE_LIMIT, FakeOpenAi.apiError(429, limit)).requestId)
        askExpecting(
            AiFailure.USAGE_LIMIT,
            FakeOpenAi.stream("""{"type":"response.failed","response":{"error":{"code":"$limit"}}}"""),
        )
        askExpecting(AiFailure.TEMPORARY, FakeOpenAi.apiError(503, "subscription_sharing_usage_unavailable"))
        askExpecting(AiFailure.NOT_ALLOWED, FakeOpenAi.apiError(403, "subscription_sharing_user_not_eligible"))
        askExpecting(AiFailure.BAD_REQUEST, FakeOpenAi.apiError(400, "subscription_sharing_unsupported_capability"))
        askExpecting(AiFailure.NOT_ALLOWED, MockResponse.Builder().code(403).body("""{"detail":"region"}""").build())
        askExpecting(AiFailure.TEMPORARY, MockResponse.Builder().code(502).body("<html>").build())
    }

    @Test fun `취소하면 기다리지 않고 바로 끝난다`() = runBlocking {
        server.responses = {
            FakeOpenAi.stream(FakeOpenAi.completed("x")).newBuilder().headersDelay(30, TimeUnit.SECONDS).build()
        }
        val job = launch(Dispatchers.Default) { client.ask("fast", "i", "q") }
        while (server.responseBodies.isEmpty()) delay(10)
        withTimeout(3_000) { job.cancelAndJoin() }
    }
}
