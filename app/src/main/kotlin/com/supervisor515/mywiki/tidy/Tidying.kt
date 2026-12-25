package com.supervisor515.mywiki.tidy

import android.database.SQLException
import com.supervisor515.mywiki.Problem
import com.supervisor515.mywiki.ProblemKind
import com.supervisor515.mywiki.core.ai.Answer
import com.supervisor515.mywiki.core.github.Looker
import com.supervisor515.mywiki.core.tidy.Prompt
import com.supervisor515.mywiki.core.tidy.Tidied
import com.supervisor515.mywiki.core.tidy.Tidier
import com.supervisor515.mywiki.core.tidy.TidyFailed
import com.supervisor515.mywiki.core.tidy.TidyMode
import com.supervisor515.mywiki.core.tidy.TidyOptions
import com.supervisor515.mywiki.core.tidy.TidyStep
import com.supervisor515.mywiki.core.tidy.TidyTask
import com.supervisor515.mywiki.core.tidy.untangle
import com.supervisor515.mywiki.core.wiki.Change
import com.supervisor515.mywiki.core.wiki.Fix
import com.supervisor515.mywiki.core.wiki.Trace
import com.supervisor515.mywiki.core.wiki.traces
import com.supervisor515.mywiki.data.TidyJob
import com.supervisor515.mywiki.data.WikiStore
import java.time.ZoneId
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** AI에게 묻는 길. 실제로는 ChatGPT이고 시험에서는 가짜다. */
interface Assistant {
    /** 로그인하고 요금제 사용을 허용했다. 아직 확인하는 중이면 true */
    val connected: Boolean

    /** 쓸 모델의 이름표. 물을 수 없으면 [AssistantProblem]을 던진다. */
    suspend fun model(): String

    /** 실패하면 [AssistantProblem]을 던진다. */
    suspend fun ask(model: String, prompt: Prompt): Answer
}

class AssistantProblem(val problem: Problem) : Exception(problem.code)

/** 정리가 멈춰 있는 까닭 */
enum class Hold { OFFLINE, SIGNED_OUT, NOT_ALLOWED, USAGE_LIMIT, TEMPORARY }

/**
 * @property memoId 지금 정리하는 메모
 * @property hold 기다리는 메모가 있는데 멈춰 있는 까닭
 */
data class TidyStatus(val memoId: Long? = null, val step: TidyStep = TidyStep.FIND, val hold: Hold? = null)

/** 답이 이상할 때 같은 메모를 몇 번까지 다시 해 볼지 */
private const val MAX_TRIES = 3

/**
 * 기다리는 메모를 하나씩 정리한다. 앱에서 이것 하나만 돌고, 결과는 저장소가 한 번에 반영한다.
 * @param options 정리를 시작할 때마다 다시 읽는다.
 * @param online 인터넷이 되는지
 * @param schedule 앱이 꺼져 있어도 이 시간 뒤에 [run]을 다시 불러 달라고 맡긴다. null이면 맡긴 것을 거둔다.
 * @param looker 커밋 기록을 정리할 때 코드를 보는 길
 */
class Tidying(
    private val store: WikiStore,
    private val assistant: Assistant,
    private val scope: CoroutineScope,
    private val options: () -> TidyOptions = { TidyOptions() },
    private val online: () -> Boolean = { true },
    private val schedule: (Duration?) -> Unit = {},
    private val looker: () -> Looker? = { null },
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    private val statusState = MutableStateFlow(TidyStatus())
    val status: StateFlow<TidyStatus> = statusState

    private val finishedFlow = MutableSharedFlow<Long>(extraBufferCapacity = 16)

    /** 방금 정리를 마친 메모 */
    val finished: SharedFlow<Long> = finishedFlow.asSharedFlow()

    val connected get() = assistant.connected

    private var running: Job? = null
    private var again = false
    private var failures = 0

    /** 메모를 정리할 차례에 세웠을 때 부른다. */
    fun start() {
        // 정리하는 사이에 앱이 꺼져도 이어서 하도록 먼저 맡겨 둔다.
        schedule(Duration.ZERO)
        run()
    }

    /**
     * 기다리는 메모를 정리한다. 이미 하고 있으면 그 일을 돌려준다. 주 스레드에서만 부른다.
     * 부른 쪽이 취소돼도 계속한다.
     */
    fun run(): Job {
        running?.takeIf { it.isActive }?.let {
            again = true
            return it
        }
        return scope.launch {
            do {
                again = false
                drain()
            } while (again)
        }.also { running = it }
    }

    /** 새 메모가 먼저다. 문서를 다시 짜는 일은 하위 문서부터 해서, 묶는 문서가 정리된 것을 보게 한다. */
    private fun next(): TidyJob? {
        val queued = store.jobs.value.values.filter { it.state == TidyJob.State.QUEUED }
        queued.filter { it.task.docId == null }.minByOrNull { it.task.memoId }?.let { return it }
        val parents = store.wiki.value!!.documents.mapNotNullTo(HashSet()) { it.parentId }
        return queued.minWithOrNull(compareBy({ it.task.docId in parents }, { it.task.docId }))
    }

    private suspend fun drain() {
        store.load()
        var hold: Hold? = null
        while (hold == null) {
            val job = next() ?: break
            hold = try {
                tidy(job)
                failures = 0
                null
            } catch (e: AssistantProblem) {
                handle(job, e.problem)
            } catch (e: TidyFailed) {
                retryLater(job, e.message.orEmpty())
            } catch (e: CancellationException) {
                throw e
            } catch (_: SQLException) {
                Hold.TEMPORARY
            } catch (e: Exception) {
                // 앱의 잘못으로 한 메모가 막혀도 다음 메모는 정리한다.
                fail(job, e.javaClass.simpleName)
            }
        }
        statusState.value = TidyStatus(hold = hold)
        schedule(
            when (hold) {
                null, Hold.SIGNED_OUT, Hold.NOT_ALLOWED -> null
                Hold.USAGE_LIMIT -> 1.hours
                Hold.OFFLINE -> Duration.ZERO
                Hold.TEMPORARY -> (1 shl failures.coerceAtMost(6)).minutes.also { failures++ }
            },
        )
    }

    private suspend fun handle(job: TidyJob, problem: Problem): Hold? = when (problem.kind) {
        ProblemKind.SIGN_IN_AGAIN -> Hold.SIGNED_OUT
        ProblemKind.NOT_ALLOWED -> Hold.NOT_ALLOWED
        ProblemKind.USAGE_LIMIT -> Hold.USAGE_LIMIT
        ProblemKind.TEMPORARY -> if (online()) Hold.TEMPORARY else Hold.OFFLINE
        ProblemKind.INCOMPLETE -> retryLater(job, problem.code)
        ProblemKind.BUG -> fail(job, problem.code)
    }

    private suspend fun retryLater(job: TidyJob, code: String): Hold? {
        val tries = (store.jobs.value[job.task.memoId]?.tries ?: 0) + 1
        if (tries >= MAX_TRIES) return fail(job, code)
        store.updateJob(job.task.memoId) { it.copy(tries = tries, problem = code) }
        return null
    }

    private suspend fun fail(job: TidyJob, code: String): Hold? {
        store.updateJob(job.task.memoId) { it.copy(state = TidyJob.State.FAILED, problem = code) }
        finishedFlow.tryEmit(job.task.memoId)
        return null
    }

    private suspend fun tidy(job: TidyJob) {
        val id = job.task.memoId
        val wiki = store.wiki.value!!
        if (if (job.task.docId != null) job.task.docId !in wiki.byId else id !in wiki.memoById) {
            fail(job, "no_memo")
            return
        }
        val model = assistant.model()
        statusState.value = TidyStatus(id, job.progress.step)
        val done: Tidied = withContext(Dispatchers.Default) {
            Tidier(zone, looker()) { assistant.ask(model, it) }.run(wiki, job.task, options().copy(rules = store.rules()), clock(), job.progress) { progress ->
                store.updateJob(id) { it.copy(progress = progress) }
                statusState.value = TidyStatus(id, progress.step)
            }
        }
        // 반영하지 못했으면 그 사이 위키가 바뀐 것이다. 작업이 남아 있으므로 바뀐 위키로 다시 한다.
        if (store.finish(id, Tidied(done.change, done.report.copy(model = model))) != null) finishedFlow.tryEmit(id)
        else retryLater(job, "changed_meanwhile")
    }

    /** 단락 하나를 바로 줄인다. */
    suspend fun shorten(docId: Long, section: Int): Change? {
        val model = assistant.model()
        val wiki = store.wiki.value!!
        val change = withContext(Dispatchers.Default) {
            Tidier(zone) { assistant.ask(model, it) }.shorten(wiki, docId, section, clock())
        }
        return store.applyLater(change)
    }

    /** 지울 문서를 말하는 문장마다 어떻게 할지 추천받는다. 아무것도 바꾸지 않는다. */
    suspend fun untangle(title: String): Map<Trace, Fix?> {
        val model = assistant.model()
        val wiki = store.wiki.value!!
        return withContext(Dispatchers.Default) { untangle(wiki, wiki.traces(title)) { assistant.ask(model, it) } }
    }

    /** 새 메모를 정리할 일. AI 없이 바로 넣을 수 있으면 null */
    fun jobFor(memoId: Long, mode: TidyMode, title: String?): TidyJob? =
        if (title != null && (mode == TidyMode.RAW || !connected)) null else TidyJob(TidyTask(memoId, mode, title))
}
