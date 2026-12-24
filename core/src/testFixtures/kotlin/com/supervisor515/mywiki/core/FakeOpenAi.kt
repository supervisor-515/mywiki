package com.supervisor515.mywiki.core

import com.supervisor515.mywiki.core.auth.AuthEndpoints
import com.supervisor515.mywiki.core.auth.AuthState
import com.supervisor515.mywiki.core.auth.AuthStore
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import java.net.InetAddress
import java.net.URLDecoder
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/** 공식 문서의 규칙대로 답하는 가짜 OpenAI. 규칙을 어긴 요청은 실제처럼 거절한다. */
class FakeOpenAi : AutoCloseable {
    private val server = MockWebServer()
    private val key = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val base get() = server.url("/").toString().removeSuffix("/")

    /** 받은 양식 요청. 어떤 값을 보냈는지 확인할 때 쓴다. */
    val forms = CopyOnWriteArrayList<Pair<String, Map<String, String>>>()
    val authorizations = CopyOnWriteArrayList<Map<String, String>>()
    val responseBodies = CopyOnWriteArrayList<String>()

    var issuedClientId = "oaiapp_1"
    var subject = "user-1"
    var grantedScope: String? = null
    var idTokenClaims: MutableMap<String, Any?> = mutableMapOf()
    var signWith = key.private
    var refreshError: MockResponse? = null
    var revokeStatus = 200
    var responses: () -> MockResponse = { stream(completed("안녕하세요")) }

    private var pending: Map<String, String> = emptyMap()
    private var generation = 0
    private val access get() = "access-$generation"
    private val refresh get() = "refresh-$generation"

    val endpoints: AuthEndpoints
        get() = AuthEndpoints(
            issuer = "https://auth.openai.com",
            authorize = "$base/api/accounts/authorize",
            token = "$base/api/accounts/oauth/token",
            discovery = "$base/.well-known/openid-configuration",
        )
    val apiUrl get() = "$base/v1"

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = route(request)
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    override fun close() = server.close()

    /** 지금 발급된 접근 토큰을 서버 쪽에서 무효로 만든다. */
    fun expireAccessToken() {
        accessRevoked = true
    }

    private var accessRevoked = false

    private fun route(request: RecordedRequest): MockResponse {
        val url = request.url
        return when (url.encodedPath) {
            "/api/accounts/authorize" -> authorize(url.queryParameterNames.associateWith { url.queryParameter(it)!! })
            "/api/accounts/oauth/token" -> token(form(request))
            "/revoke" -> {
                form(request)
                MockResponse(code = revokeStatus)
            }
            "/.well-known/openid-configuration" -> jsonResponse(
                buildJsonObject {
                    put("jwks_uri", "$base/jwks.json")
                    put("revocation_endpoint", "$base/revoke")
                },
            )
            "/jwks.json" -> jsonResponse(jwks())
            "/v1/models" -> authorized(request) {
                jsonResponse(
                    buildJsonObject {
                        putJsonArray("models") {
                            listOf("fast" to "list", "internal" to "hide", "smart" to "list").forEach { (slug, visibility) ->
                                addJsonObject {
                                    put("slug", slug)
                                    put("display_name", slug.uppercase())
                                    put("visibility", visibility)
                                }
                            }
                        }
                    },
                )
            }
            "/v1/responses" -> authorized(request) {
                responseBodies += request.body!!.utf8()
                responses()
            }
            else -> MockResponse(code = 404)
        }
    }

    private fun authorize(query: Map<String, String>): MockResponse {
        authorizations += query
        pending = query
        val issued = if (query["client_id"] == "dynamic_agent_client") "&client_id=$issuedClientId" else ""
        return MockResponse.Builder().code(302)
            .addHeader("Location", "${query["redirect_uri"]}?code=code-1&state=${query["state"]}$issued").build()
    }

    @Synchronized
    private fun token(form: Map<String, String>): MockResponse {
        when (form["grant_type"]) {
            "authorization_code" -> {
                val challenge = b64(MessageDigest.getInstance("SHA-256").digest(form["code_verifier"]!!.toByteArray()))
                if (form["code"] != "code-1" || challenge != pending["code_challenge"] ||
                    form["redirect_uri"] != pending["redirect_uri"] || form["client_id"] != issuedClientId
                ) return error(400, "invalid_grant")
            }
            "refresh_token" -> {
                refreshError?.let { return it }
                if (form["refresh_token"] != refresh) return error(400, "refresh_token_reused")
            }
            else -> return error(400, "unsupported_grant_type")
        }
        generation++
        accessRevoked = false
        return jsonResponse(
            buildJsonObject {
                put("access_token", access)
                put("refresh_token", refresh)
                put("id_token", idToken())
                put("token_type", "Bearer")
                put("expires_in", 3600)
                put("scope", grantedScope ?: pending["scope"])
            },
        )
    }

    private fun idToken(): String {
        val claims = mapOf<String, Any?>(
            "iss" to "https://auth.openai.com", "aud" to issuedClientId, "sub" to subject,
            "email" to "tester@example.com", "nonce" to pending["nonce"],
            "exp" to System.currentTimeMillis() / 1000 + 3600,
        ) + idTokenClaims
        val head = b64("""{"alg":"RS256","kid":"k1"}""".toByteArray())
        val body = b64(
            buildJsonObject {
                claims.forEach { (k, v) -> if (v is Long) put(k, v) else if (v != null) put(k, v.toString()) }
            }.toString().toByteArray(),
        )
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(signWith)
            update("$head.$body".toByteArray())
            sign()
        }
        return "$head.$body.${b64(signature)}"
    }

    private fun jwks() = buildJsonObject {
        val public = key.public as RSAPublicKey
        putJsonArray("keys") {
            addJsonObject {
                put("kid", "k1")
                put("kty", "RSA")
                put("alg", "RS256")
                put("use", "sig")
                put("n", b64(public.modulus.toByteArray()))
                put("e", b64(public.publicExponent.toByteArray()))
            }
        }
    }

    private fun authorized(request: RecordedRequest, block: () -> MockResponse): MockResponse =
        if (!accessRevoked && request.headers["Authorization"] == "Bearer $access") block()
        else MockResponse.Builder().code(401).body("""{"detail":"unauthorized"}""").build()

    private fun form(request: RecordedRequest): Map<String, String> =
        request.body!!.utf8().split('&').associate {
            val (k, v) = it.split('=', limit = 2)
            URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
        }.also { forms += request.url.encodedPath to it }

    companion object {
        fun error(status: Int, code: String): MockResponse =
            MockResponse.Builder().code(status).body("""{"error":"$code"}""").build()

        fun apiError(status: Int, code: String): MockResponse =
            MockResponse.Builder().code(status).addHeader("x-request-id", "req_1")
                .body("""{"error":{"code":"$code","message":"m"}}""").build()

        fun stream(vararg events: String): MockResponse =
            MockResponse.Builder().addHeader("Content-Type", "text/event-stream")
                .body(events.joinToString("") { "event: x\ndata: $it\n\n" }).build()

        /** 글자를 둘로 나눠 보내고 정상으로 끝나는 답변 */
        fun completed(text: String): String {
            val half = text.length / 2
            return delta(text.take(half)) + "\n\ndata: " + delta(text.drop(half)) + "\n\ndata: " +
                """{"type":"response.completed","response":{"usage":{"input_tokens":120,""" +
                """"input_tokens_details":{"cached_tokens":20},"output_tokens":80,""" +
                """"output_tokens_details":{"reasoning_tokens":30},"total_tokens":200}}}"""
        }

        fun delta(text: String): String = buildJsonObject {
            put("type", "response.output_text.delta")
            put("delta", text)
        }.toString()

        private fun jsonResponse(body: JsonObject) =
            MockResponse.Builder().addHeader("Content-Type", "application/json").body(body.toString()).build()

        private fun b64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}

class MemoryAuthStore(var saved: AuthState? = null) : AuthStore {
    override suspend fun load() = saved
    override suspend fun save(state: AuthState) {
        saved = state
    }
}
