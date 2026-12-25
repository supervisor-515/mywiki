package com.supervisor515.mywiki.backup

import android.accounts.Account
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.supervisor515.mywiki.core.backup.Drive
import com.supervisor515.mywiki.core.backup.DriveProblem
import kotlinx.coroutines.tasks.await

/** 드라이브를 쓸 허락 */
interface DriveAccess {
    /**
     * 화면 없이 토큰을 받는다. 사용자가 다시 허락해야 하면 [DriveProblem.Kind.SIGN_IN]을 던진다.
     * @param rejected 구글이 거절한 토큰. 버리고 새로 받는다.
     */
    suspend fun token(account: String?, rejected: String?): String
}

/**
 * 구글 플레이 서비스가 권한을 맡는다. 앱은 비밀번호를 보지 않고, 토큰도 저장하지 않는다.
 * 어느 앱인지는 패키지 이름과 서명으로 알아보므로 앱에 넣을 비밀 값이 없다.
 */
class GoogleAccess(private val context: Context) : DriveAccess {
    private val client get() = Identity.getAuthorizationClient(context)

    override suspend fun token(account: String?, rejected: String?): String = google {
        if (rejected != null) client.clearToken(ClearTokenRequest.builder().setToken(rejected).build()).await()
        val result = client.authorize(request().apply { if (account != null) setAccount(Account(account, "com.google")) }.build()).await()
        if (result.hasResolution()) throw DriveProblem(DriveProblem.Kind.SIGN_IN, "consent")
        result.granted()
    }

    /** 계정을 고르고 허락하는 창. 이미 허락했으면 null이고 토큰을 [onToken]으로 준다. */
    suspend fun ask(onToken: (String) -> Unit): PendingIntent? = google {
        val result = client.authorize(request().setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT).build()).await()
        if (result.hasResolution()) result.pendingIntent else null.also { onToken(result.granted()) }
    }

    /** 허락하는 창을 닫고 돌아왔을 때의 토큰. 사용자가 그만두었으면 null */
    suspend fun answer(intent: Intent?): String? = google {
        try {
            client.getAuthorizationResultFromIntent(intent).granted()
        } catch (e: ApiException) {
            if (e.statusCode == CommonStatusCodes.CANCELED) null else throw e
        }
    }

    private fun request() = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(Drive.SCOPE)))

    /** 로그인만 하고 드라이브 권한은 끌 수도 있다. */
    private fun AuthorizationResult.granted(): String =
        accessToken?.takeIf { Drive.SCOPE in grantedScopes } ?: throw DriveProblem(DriveProblem.Kind.SIGN_IN, "scope")

    private suspend fun <T> google(block: suspend () -> T): T = try {
        block()
    } catch (e: ApiException) {
        val kind = when (e.statusCode) {
            CommonStatusCodes.DEVELOPER_ERROR -> DriveProblem.Kind.NOT_SET_UP
            CommonStatusCodes.NETWORK_ERROR, CommonStatusCodes.TIMEOUT, CommonStatusCodes.INTERNAL_ERROR,
            CommonStatusCodes.INTERRUPTED,
            -> DriveProblem.Kind.TEMPORARY
            CommonStatusCodes.SIGN_IN_REQUIRED, CommonStatusCodes.INVALID_ACCOUNT, CommonStatusCodes.RESOLUTION_REQUIRED,
            -> DriveProblem.Kind.SIGN_IN
            else -> DriveProblem.Kind.OTHER
        }
        throw DriveProblem(kind, "google_${e.statusCode}")
    }
}
