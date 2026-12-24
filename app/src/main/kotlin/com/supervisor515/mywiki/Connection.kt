package com.supervisor515.mywiki

import com.supervisor515.mywiki.core.ai.AiException
import com.supervisor515.mywiki.core.ai.AiFailure
import com.supervisor515.mywiki.core.ai.Answer
import com.supervisor515.mywiki.core.ai.ChatGptClient
import com.supervisor515.mywiki.core.ai.Model
import com.supervisor515.mywiki.core.ai.TrialPrompt
import com.supervisor515.mywiki.core.auth.AuthException
import com.supervisor515.mywiki.core.auth.AuthFailure
import com.supervisor515.mywiki.core.auth.ChatGptAuth
import com.supervisor515.mywiki.signin.SignInController
import com.supervisor515.mywiki.signin.SignInStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ConnectionState(
    val account: AccountState = AccountState.Loading,
    val signIn: SignInStatus = SignInStatus.Idle,
    val models: List<Model> = emptyList(),
    /** null이면 알아서 고르기 */
    val chosenModel: String? = null,
    val modelsProblem: Problem? = null,
    val showPlanNotice: Boolean = false,
    /** 폰에서는 로그아웃했지만 ChatGPT 쪽 해제는 확인하지 못함 */
    val signOutUnconfirmed: Boolean = false,
) {
    val model: Model? get() = models.find { it.slug == chosenModel } ?: models.firstOrNull()
}

sealed interface AccountState {
    data object Loading : AccountState
    data class SignedOut(val knownEmail: String?, val registered: Boolean) : AccountState
    data class SignedIn(val email: String?, val planEnabled: Boolean) : AccountState
}

data class TrialState(
    val running: Boolean = false,
    val text: String = "",
    val answer: Answer? = null,
    val model: String = "",
    val seconds: Double = 0.0,
    val problem: Problem? = null,
    val refresh: Refresh? = null,
) {
    enum class Refresh { RUNNING, DONE }
}

enum class ProblemKind { SIGN_IN_AGAIN, USAGE_LIMIT, NOT_ALLOWED, TEMPORARY, INCOMPLETE, BUG }

/** @property code 문제를 찾을 때 쓰는 진단 문자열. 비밀은 들어가지 않는다. */
data class Problem(val kind: ProblemKind, val code: String)

/** ChatGPT 연결의 상태와 동작. 화면은 이 상태를 그대로 그리기만 한다. */
class Connection(
    private val auth: ChatGptAuth,
    private val client: ChatGptClient,
    private val signIn: SignInController,
    private val prefs: Prefs,
    private val scope: CoroutineScope,
) {
    private val local = MutableStateFlow(ConnectionState(chosenModel = prefs.model))
    private val trialState = MutableStateFlow(TrialState())
    private var modelsJob: Job? = null
    private var trialJob: Job? = null

    val trial: StateFlow<TrialState> = trialState

    private val account = auth.state.map { state ->
        val account = state?.account
        when {
            state == null -> AccountState.Loading
            account?.signedIn == true -> AccountState.SignedIn(account.email, account.planEnabled)
            else -> AccountState.SignedOut(account?.email, account != null || state.pendingClientId != null)
        }
    }.distinctUntilChanged()

    val state: StateFlow<ConnectionState> = combine(local, account, signIn.status) { local, account, status ->
        local.copy(account = account, signIn = status)
    }.stateIn(scope, SharingStarted.Eagerly, local.value)

    init {
        scope.launch {
            account.collect { account ->
                val ready = account is AccountState.SignedIn && account.planEnabled
                if (ready) {
                    local.update { it.copy(showPlanNotice = !prefs.planNoticeSeen, signOutUnconfirmed = false) }
                    loadModels()
                } else {
                    modelsJob?.cancel()
                    local.update { it.copy(models = emptyList(), modelsProblem = null, showPlanNotice = false) }
                }
            }
        }
    }

    fun signIn(register: Boolean = false, askConsent: Boolean = false) = signIn.start(register, askConsent)

    fun cancelSignIn() = signIn.cancel()

    fun signOut() {
        trialJob?.cancel()
        scope.launch {
            val confirmed = auth.signOut()
            trialState.value = TrialState()
            local.update { it.copy(signOutUnconfirmed = !confirmed) }
        }
    }

    fun dismissPlanNotice() {
        prefs.planNoticeSeen = true
        local.update { it.copy(showPlanNotice = false) }
    }

    fun chooseModel(slug: String?) {
        prefs.model = slug
        local.update { it.copy(chosenModel = slug) }
    }

    fun loadModels() {
        modelsJob?.cancel()
        modelsJob = scope.launch {
            local.update { it.copy(modelsProblem = null) }
            guard({ problem -> local.update { it.copy(modelsProblem = problem) } }) {
                val models = client.models()
                local.update { it.copy(models = models) }
            }
        }
    }

    fun runTrial(memo: String) {
        val model = state.value.model ?: return
        trialJob?.cancel()
        trialJob = scope.launch {
            val started = System.nanoTime()
            fun elapsed() = (System.nanoTime() - started) / 1e9
            trialState.value = TrialState(running = true, model = model.name)
            guard({ problem ->
                trialState.update { it.copy(running = false, problem = problem, seconds = elapsed()) }
            }) {
                val answer = client.ask(model.slug, TrialPrompt.INSTRUCTIONS, memo) { text ->
                    trialState.update { if (it.running) it.copy(text = text) else it }
                }
                trialState.value = TrialState(
                    text = answer.text, answer = answer, model = model.name, seconds = elapsed(),
                )
            }
        }
    }

    fun testRefresh() {
        if (trialState.value.refresh == TrialState.Refresh.RUNNING) return
        scope.launch {
            trialState.update { it.copy(refresh = TrialState.Refresh.RUNNING, problem = null) }
            guard({ problem -> trialState.update { it.copy(refresh = null, problem = problem) } }) {
                auth.refreshNow()
                trialState.update { it.copy(refresh = TrialState.Refresh.DONE) }
            }
        }
    }
}

private suspend fun guard(onProblem: (Problem) -> Unit, block: suspend () -> Unit) {
    try {
        block()
    } catch (e: AuthException) {
        val kind = when (e.failure) {
            AuthFailure.SIGN_IN_AGAIN -> ProblemKind.SIGN_IN_AGAIN
            AuthFailure.NETWORK -> ProblemKind.TEMPORARY
            else -> ProblemKind.BUG
        }
        onProblem(Problem(kind, e.code))
    } catch (e: AiException) {
        val kind = when (e.failure) {
            AiFailure.USAGE_LIMIT -> ProblemKind.USAGE_LIMIT
            AiFailure.NOT_ALLOWED -> ProblemKind.NOT_ALLOWED
            AiFailure.UNAUTHORIZED -> ProblemKind.SIGN_IN_AGAIN
            AiFailure.TEMPORARY -> ProblemKind.TEMPORARY
            AiFailure.INCOMPLETE -> ProblemKind.INCOMPLETE
            AiFailure.BAD_REQUEST -> ProblemKind.BUG
        }
        onProblem(Problem(kind, listOfNotNull(e.code, e.requestId).joinToString(" · ")))
    }
}
