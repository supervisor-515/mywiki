package com.supervisor515.mywiki.core.auth

import kotlinx.serialization.Serializable

const val PLAN_SCOPE = "chatgpt.tokens.use.direct"

/** ChatGPT에 등록된 계정 하나. 로그아웃하면 토큰만 지우고 [clientId]는 남겨 다음 로그인에 다시 쓴다. */
@Serializable
data class Account(
    val clientId: String,
    val subject: String,
    val email: String? = null,
    val scopes: List<String> = emptyList(),
    val tokens: Tokens? = null,
) {
    val signedIn: Boolean get() = tokens != null

    /** 로그인만 되고 요금제 사용은 거절한 상태일 수 있으므로 따로 확인한다. */
    val planEnabled: Boolean get() = signedIn && PLAN_SCOPE in scopes

    override fun toString() = "Account(signedIn=$signedIn, planEnabled=$planEnabled)"
}

@Serializable
data class Tokens(
    val access: String,
    val refresh: String?,
    val id: String?,
    val expiresAtMillis: Long,
) {
    // 토큰이 로그에 찍히지 않게 한다.
    override fun toString() = "Tokens(***)"
}

/**
 * @property hostId 이 설치본의 고정 식별자. 처음 로그인하기 전에 한 번만 만든다.
 * @property pendingClientId 등록은 됐지만 토큰을 받지 못한 ID. 다시 시도할 때 중복 등록을 막는다.
 */
@Serializable
data class AuthState(
    val hostId: String,
    val account: Account? = null,
    val pendingClientId: String? = null,
) {
    override fun toString() = "AuthState(account=$account)"
}

interface AuthStore {
    suspend fun load(): AuthState?

    /** 중간에 꺼져도 이전 값이나 새 값 중 하나는 온전히 남아야 한다. */
    suspend fun save(state: AuthState)
}

enum class AuthFailure {
    /** 사용자가 허용하지 않음 */
    DENIED,

    /** 다시 로그인할 때 다른 계정을 고름 */
    DIFFERENT_ACCOUNT,

    /** 로그인이 만료되거나 해제되어 다시 로그인해야 함 */
    SIGN_IN_AGAIN,

    /** 일시적인 문제. 저장된 로그인은 그대로 둔다. */
    NETWORK,

    /** 응답이 규격과 다르거나 검증에 실패함 */
    INVALID_RESPONSE,
}

/** @property code 화면에 그대로 보여도 되는 짧은 진단용 문자열. 토큰이나 주소를 넣지 않는다. */
class AuthException(
    val failure: AuthFailure,
    val code: String,
    cause: Throwable? = null,
) : Exception("$failure ($code)", cause)
