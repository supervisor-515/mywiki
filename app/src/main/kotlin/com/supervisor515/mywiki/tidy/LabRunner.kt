package com.supervisor515.mywiki.tidy

import android.util.AtomicFile
import com.supervisor515.mywiki.Problem
import com.supervisor515.mywiki.ProblemKind
import com.supervisor515.mywiki.core.tidy.Lab
import com.supervisor515.mywiki.core.tidy.LabResult
import com.supervisor515.mywiki.core.tidy.Tidier
import com.supervisor515.mywiki.core.tidy.TidyFailed
import com.supervisor515.mywiki.core.tidy.Tone
import java.io.File
import java.io.IOException
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class SavedLab(val model: String, val results: List<LabResult>)

/** @property running 지금 정리해 보는 예시의 번호 */
data class LabState(
    val results: List<LabResult> = emptyList(), val running: Int? = null, val model: String = "", val problem: Problem? = null,
)

/** 예시 메모로 품질을 재 본다. 사용자의 위키는 읽지도 쓰지도 않는다. 결과는 [path]에 남겨 이어서 할 수 있다. */
class LabRunner(path: File, private val assistant: Assistant, private val scope: CoroutineScope, private val tone: () -> Tone) {
    private val file = AtomicFile(path)
    private val current = MutableStateFlow(LabState())
    val state: StateFlow<LabState> = current
    private var job: Job? = null

    init {
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                if (path.exists()) runCatching { Json.decodeFromString(SavedLab.serializer(), file.readFully().decodeToString()) }.getOrNull() else null
            }
            if (saved != null && current.value.results.isEmpty()) current.update { it.copy(results = saved.results, model = saved.model) }
        }
    }

    /** 아직 안 해 본 예시를 [count]개까지 해 본다. */
    fun run(count: Int) {
        if (job?.isActive == true) return
        job = scope.launch {
            try {
                current.update { it.copy(problem = null) }
                val model = assistant.model()
                current.update { it.copy(model = model) }
                val done = current.value.results.mapTo(HashSet()) { it.id }
                for (case in Lab.cases.filter { it.id !in done }.take(count)) {
                    current.update { it.copy(running = case.id) }
                    val result = try {
                        withContext(Dispatchers.Default) { Lab.run(case, Tidier(ZoneId.of("Asia/Seoul")) { assistant.ask(model, it) }, tone()) }
                    } catch (e: TidyFailed) {
                        LabResult(case.id, placed = false, asWritten = true, pages = emptyList(), problems = listOf(e.message.orEmpty()))
                    }
                    current.update { it.copy(results = it.results + result) }
                    save()
                }
            } catch (e: AssistantProblem) {
                current.update { it.copy(problem = e.problem) }
            } catch (e: IOException) {
                current.update { it.copy(problem = Problem(ProblemKind.BUG, "lab_file ${e.javaClass.simpleName}")) }
            } finally {
                current.update { it.copy(running = null) }
            }
        }
    }

    fun stop() {
        job?.cancel()
    }

    /** 처음부터 다시 잰다. */
    fun clear() {
        stop()
        current.value = LabState()
        file.delete()
    }

    fun mark(result: LabResult) {
        current.update { state -> state.copy(results = state.results.map { if (it.id == result.id) result else it }) }
        scope.launch { runCatching { save() } }
    }

    private suspend fun save() = withContext(Dispatchers.IO) {
        val state = current.value
        synchronized(file) {
            val out = file.startWrite()
            try {
                out.write(Json.encodeToString(SavedLab.serializer(), SavedLab(state.model, state.results)).encodeToByteArray())
                file.finishWrite(out)
            } catch (e: IOException) {
                file.failWrite(out)
                throw e
            }
        }
    }
}
