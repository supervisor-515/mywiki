package com.supervisor515.mywiki.signin

import com.supervisor515.mywiki.core.auth.AuthException
import com.supervisor515.mywiki.core.auth.AuthFailure
import com.supervisor515.mywiki.core.auth.ChatGptAuth
import com.supervisor515.mywiki.core.auth.LoopbackServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.io.IOException

sealed interface SignInStatus {
    data object Idle : SignInStatus

    /** 브라우저에서 돌아오기를 기다림 */
    data object Waiting : SignInStatus

    /** 돌아온 결과를 확인하고 저장하는 중 */
    data object Finishing : SignInStatus

    data class Failed(val reason: Reason, val code: String) : SignInStatus

    enum class Reason { DENIED, DIFFERENT_ACCOUNT, NETWORK, NO_BROWSER, TIMEOUT, OTHER }
}

/**
 * 로그인 한 번의 처음부터 끝까지. 화면이 돌아가거나 사라져도 이어지도록 앱 전체 범위에서 돈다.
 *
 * @param openBrowser 주소를 브라우저로 연다. 열 수 없으면 false
 * @param keepAlive 브라우저가 앞에 있는 동안 안드로이드가 이 앱을 멈추지 않게 한다.
 * @param returnToApp 로그인 결과를 받은 뒤 앱을 다시 앞으로 가져온다.
 */
class SignInController(
    private val auth: ChatGptAuth,
    private val scope: CoroutineScope,
    private val openBrowser: (String) -> Boolean,
    private val keepAlive: (Boolean) -> Unit,
    private val returnToApp: () -> Unit,
    private val donePage: String,
    private val timeoutMillis: Long = 10 * 60_000L,
) {
    private val current = MutableStateFlow<SignInStatus>(SignInStatus.Idle)
    val status: StateFlow<SignInStatus> = current.asStateFlow()
    private var job: Job? = null

    fun start(register: Boolean = false, askConsent: Boolean = false) {
        val previous = job
        job = scope.launch {
            previous?.cancel()
            previous?.join()
            current.value = SignInStatus.Waiting
            keepAlive(true)
            try {
                current.value = run(register, askConsent)
            } catch (e: CancellationException) {
                current.value = SignInStatus.Idle
                throw e
            } finally {
                keepAlive(false)
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }

    private suspend fun run(register: Boolean, askConsent: Boolean): SignInStatus = try {
        LoopbackServer(donePage).use { server ->
            val attempt = auth.begin(server.redirectUri, register, askConsent)
            if (!openBrowser(attempt.url.toString())) {
                return@use SignInStatus.Failed(SignInStatus.Reason.NO_BROWSER, "no_browser")
            }
            val callback = withTimeout(timeoutMillis) { server.await(attempt::matches) }
            current.value = SignInStatus.Finishing
            returnToApp()
            auth.finish(attempt, callback)
            SignInStatus.Idle
        }
    } catch (_: TimeoutCancellationException) {
        SignInStatus.Failed(SignInStatus.Reason.TIMEOUT, "timeout")
    } catch (e: AuthException) {
        val reason = when (e.failure) {
            AuthFailure.DENIED -> SignInStatus.Reason.DENIED
            AuthFailure.DIFFERENT_ACCOUNT -> SignInStatus.Reason.DIFFERENT_ACCOUNT
            AuthFailure.NETWORK -> SignInStatus.Reason.NETWORK
            else -> SignInStatus.Reason.OTHER
        }
        SignInStatus.Failed(reason, e.code)
    } catch (e: IOException) {
        SignInStatus.Failed(SignInStatus.Reason.OTHER, e.javaClass.simpleName)
    }
}
