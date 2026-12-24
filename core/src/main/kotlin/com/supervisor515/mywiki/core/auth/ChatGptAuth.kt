package com.supervisor515.mywiki.core.auth

import com.supervisor515.mywiki.core.obj
import com.supervisor515.mywiki.core.parseObject
import com.supervisor515.mywiki.core.send
import com.supervisor515.mywiki.core.str
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

/** 시험할 때 가짜 서버로 바꿀 수 있도록 주소를 한곳에 모은다. */
data class AuthEndpoints(
    val issuer: String = "https://auth.openai.com",
    val authorize: String = "https://auth.openai.com/api/accounts/authorize",
    val token: String = "https://auth.openai.com/api/accounts/oauth/token",
    val discovery: String = "https://auth.openai.com/.well-known/openid-configuration",
    val resource: String = "https://api.openai.com/v1",
)

/** 로그인 시도 한 번에만 쓰는 값. 끝나면 버린다. */
class SignInAttempt internal constructor(
    val url: HttpUrl,
    internal val clientId: String?,
    internal val expectedSubject: String?,
    internal val state: String,
    internal val nonce: String,
    internal val verifier: String,
    internal val redirectUri: String,
) {
    fun matches(callback: HttpUrl): Boolean =
        sameSecret(callback.queryParameter("state").orEmpty(), state)
}

/** Sign in with ChatGPT. https://developers.openai.com/siwc/token-sharing-open-source */
class ChatGptAuth(
    private val http: OkHttpClient,
    private val store: AuthStore,
    private val appName: String,
    private val endpoints: AuthEndpoints = AuthEndpoints(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private val random = SecureRandom()
    private val current = MutableStateFlow<AuthState?>(null)

    /** null이면 아직 [load]하지 않은 상태 */
    val state: StateFlow<AuthState?> = current.asStateFlow()

    suspend fun load(): AuthState = mutex.withLock { loadLocked() }

    private suspend fun loadLocked(): AuthState =
        current.value ?: (store.load() ?: AuthState(hostId = "urn:uuid:${UUID.randomUUID()}"))
            .also { current.value = it }

    private suspend fun save(state: AuthState) {
        store.save(state)
        current.value = state
    }

    /**
     * @param register true면 저장된 계정을 쓰지 않고 새로 등록한다.
     * @param askConsent 요금제 사용을 거절했던 사용자가 다시 켤 때 true
     */
    suspend fun begin(
        redirectUri: String,
        register: Boolean = false,
        askConsent: Boolean = false,
    ): SignInAttempt = mutex.withLock {
        val saved = loadLocked()
        store.save(saved) // 처음이라면 hostId를 로그인 전에 저장해 둔다.
        val account = saved.account.takeUnless { register }
        val clientId = account?.clientId ?: saved.pendingClientId.takeUnless { register }
        val stateValue = randomToken()
        val nonce = randomToken()
        val verifier = randomToken()

        val url = endpoints.authorize.toHttpUrl().newBuilder().apply {
            addQueryParameter("client_id", clientId ?: REGISTRATION_CLIENT_ID)
            if (clientId == null) addQueryParameter("agent_name_hint", appName)
            addQueryParameter("ext_agent_host_id", saved.hostId)
            account?.tokens?.id?.let { addQueryParameter("id_token_hint", it) }
            account?.email?.let { addQueryParameter("login_hint", it) }
            addQueryParameter("response_type", "code")
            addQueryParameter("redirect_uri", redirectUri)
            addQueryParameter("scope", SCOPES)
            addQueryParameter("resource", endpoints.resource)
            addQueryParameter("state", stateValue)
            addQueryParameter("nonce", nonce)
            addQueryParameter("code_challenge_method", "S256")
            addQueryParameter("code_challenge", challenge(verifier))
            if (askConsent) addQueryParameter("prompt", "consent")
        }.build()
        SignInAttempt(url, clientId, account?.subject, stateValue, nonce, verifier, redirectUri)
    }

    /** 돌아온 주소를 검증하고 토큰을 받아 저장한다. 모두 통과하기 전에는 기존 계정을 건드리지 않는다. */
    suspend fun finish(attempt: SignInAttempt, callback: HttpUrl): Account = mutex.withLock {
        if (!attempt.matches(callback)) invalid("state")
        // 서버가 응답에 발급자를 붙여 주면 함께 확인한다(RFC 9207).
        callback.queryParameter("iss")?.let { if (it != endpoints.issuer) invalid("iss") }
        callback.queryParameter("error")?.let {
            val failure = if (it == "access_denied") AuthFailure.DENIED else AuthFailure.INVALID_RESPONSE
            throw AuthException(failure, it.take(MAX_CODE))
        }
        val code = callback.queryParameter("code") ?: invalid("no_code")
        val returnedId = callback.queryParameter("client_id")
        val clientId = when {
            attempt.clientId == null -> returnedId?.takeIf { it.isNotBlank() && it != REGISTRATION_CLIENT_ID }
                ?: invalid("no_client_id")
            returnedId != null && returnedId != attempt.clientId -> invalid("client_id")
            else -> attempt.clientId
        }
        val saved = loadLocked()
        if (attempt.clientId == null) save(saved.copy(pendingClientId = clientId))

        val response = postToken(
            "grant_type" to "authorization_code",
            "client_id" to clientId,
            "code" to code,
            "code_verifier" to attempt.verifier,
            "redirect_uri" to attempt.redirectUri,
            "resource" to endpoints.resource,
        ) { _, error -> AuthException(AuthFailure.INVALID_RESPONSE, "exchange_$error") }

        val idToken = response.str("id_token") ?: invalid("no_id_token")
        val identity = verifyIdToken(
            idToken, fetchJwks(), endpoints.issuer, clientId, attempt.nonce, now() / 1000,
        )
        if (attempt.expectedSubject != null && attempt.expectedSubject != identity.subject) {
            throw AuthException(AuthFailure.DIFFERENT_ACCOUNT, "sub")
        }
        val account = Account(
            clientId = clientId,
            subject = identity.subject,
            email = identity.email,
            scopes = response.scopes().orEmpty(),
            tokens = response.tokens(previous = null),
        )
        save(saved.copy(account = account, pendingClientId = null))
        account
    }

    /**
     * 지금 쓸 수 있는 접근 토큰. 만료가 가까우면 먼저 갱신한다.
     *
     * @param rejected 서버가 방금 거절한 토큰. 그사이 이미 갱신됐다면 다시 갱신하지 않는다.
     */
    suspend fun accessToken(rejected: String? = null): String = mutex.withLock {
        val account = loadLocked().account
        val tokens = account?.tokens ?: throw AuthException(AuthFailure.SIGN_IN_AGAIN, "signed_out")
        val fresh = tokens.expiresAtMillis - now() > REFRESH_MARGIN_MILLIS
        if (fresh && tokens.access != rejected) tokens.access else refreshLocked(account, tokens)
    }

    /** 만료 전이라도 갱신한다. 연결 시험에 쓴다. */
    suspend fun refreshNow() {
        val token = load().account?.tokens?.access
        accessToken(rejected = token)
    }

    // 갱신 토큰은 한 번 쓰면 바뀐다. 요청을 보낸 뒤에는 새 토큰을 저장할 때까지 취소되지 않게 한다.
    private suspend fun refreshLocked(account: Account, tokens: Tokens): String = withContext(NonCancellable) {
        val refresh = tokens.refresh ?: signedOut(account, "no_refresh_token")
        val response = try {
            postToken(
                "grant_type" to "refresh_token",
                "client_id" to account.clientId,
                "refresh_token" to refresh,
                "resource" to endpoints.resource,
            ) { status, error ->
                when {
                    error in DEAD_REFRESH_CODES -> AuthException(AuthFailure.SIGN_IN_AGAIN, error)
                    status == 429 || status >= 500 -> AuthException(AuthFailure.NETWORK, "refresh_$status")
                    else -> AuthException(AuthFailure.INVALID_RESPONSE, "refresh_$error")
                }
            }
        } catch (e: AuthException) {
            if (e.failure == AuthFailure.SIGN_IN_AGAIN) signedOut(account, e.code)
            throw e
        }
        val renewed = response.tokens(previous = tokens)
        val saved = loadLocked()
        save(saved.copy(account = account.copy(tokens = renewed, scopes = response.scopes() ?: account.scopes)))
        renewed.access
    }

    private suspend fun signedOut(account: Account, code: String): Nothing {
        save(loadLocked().copy(account = account.copy(tokens = null)))
        throw AuthException(AuthFailure.SIGN_IN_AGAIN, code)
    }

    /**
     * @return 서버에서도 로그인이 해제됐으면 true. false면 이 폰에서만 지워진 것이므로
     * ChatGPT 설정에서 연결을 끊으라고 알려야 한다.
     */
    suspend fun signOut(): Boolean = mutex.withLock {
        val saved = loadLocked()
        val account = saved.account ?: return@withLock true
        withContext(NonCancellable) {
            val revoked = account.tokens?.refresh?.let { revoke(it, account.clientId) } ?: true
            save(saved.copy(account = account.copy(tokens = null)))
            revoked
        }
    }

    private suspend fun revoke(token: String, clientId: String): Boolean {
        repeat(REVOKE_ATTEMPTS) { attempt ->
            if (attempt > 0) delay(1000L * attempt)
            try {
                val endpoint = getJson(endpoints.discovery).str("revocation_endpoint") ?: return false
                val body = FormBody.Builder()
                    .add("token", token)
                    .add("token_type_hint", "refresh_token")
                    .add("client_id", clientId)
                    .build()
                val status = http.send(Request.Builder().url(endpoint).post(body).build()) { it.code }
                if (status < 500) return status == 200
            } catch (_: AuthException) {
                // 다시 시도한다.
            } catch (_: IOException) {
                // 다시 시도한다.
            }
        }
        return false
    }

    private suspend fun fetchJwks(): JsonObject =
        getJson(getJson(endpoints.discovery).str("jwks_uri") ?: invalid("no_jwks_uri"))

    private suspend fun getJson(url: String): JsonObject {
        val (status, body) = network { http.send(Request.Builder().url(url).build()) { it.code to it.body.string() } }
        if (status != 200) throw AuthException(AuthFailure.NETWORK, "http_$status")
        return parseObject(body) ?: invalid("json")
    }

    private suspend fun postToken(
        vararg fields: Pair<String, String>,
        onError: (status: Int, code: String) -> AuthException,
    ): JsonObject {
        val form = FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()
        val request = Request.Builder().url(endpoints.token).post(form).build()
        val (status, body) = network { http.send(request) { it.code to it.body.string() } }
        val parsed = parseObject(body)
        if (status != 200) {
            // {"error":"invalid_grant"}와 {"error":{"code":"..."}} 두 형식을 모두 읽는다.
            val code = parsed?.str("error") ?: parsed?.obj("error")?.str("code") ?: parsed?.str("code")
            throw onError(status, (code ?: "http_$status").take(MAX_CODE))
        }
        return parsed ?: invalid("json")
    }

    private suspend fun <T> network(block: suspend () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw AuthException(AuthFailure.NETWORK, e.javaClass.simpleName, e)
    }

    private fun JsonObject.scopes(): List<String>? = str("scope")?.split(' ')?.filter { it.isNotBlank() }

    private fun JsonObject.tokens(previous: Tokens?): Tokens = Tokens(
        access = str("access_token") ?: invalid("no_access_token"),
        refresh = str("refresh_token") ?: previous?.refresh,
        id = str("id_token") ?: previous?.id,
        expiresAtMillis = now() + (str("expires_in")?.toLongOrNull() ?: DEFAULT_LIFETIME_SECONDS) * 1000,
    )

    private fun randomToken() = base64Url(ByteArray(32).also(random::nextBytes))

    private fun challenge(verifier: String) =
        base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))

    private fun invalid(code: String): Nothing = throw AuthException(AuthFailure.INVALID_RESPONSE, code)

    private companion object {
        const val REGISTRATION_CLIENT_ID = "dynamic_agent_client"
        const val SCOPES = "openid profile email offline_access resource.invoke $PLAN_SCOPE"
        const val REFRESH_MARGIN_MILLIS = 5 * 60_000L
        const val DEFAULT_LIFETIME_SECONDS = 3600L
        const val REVOKE_ATTEMPTS = 3
        const val MAX_CODE = 60
        val DEAD_REFRESH_CODES = setOf(
            "invalid_grant", "invalid_refresh_token", "token_expired", "refresh_token_expired",
            "refresh_token_invalidated", "refresh_token_reused",
        )
    }
}
