package com.supervisor515.mywiki.github

import android.content.Context
import android.content.SharedPreferences
import android.database.SQLException
import androidx.core.content.edit
import com.supervisor515.mywiki.EncryptedText
import com.supervisor515.mywiki.core.github.GitHub
import com.supervisor515.mywiki.core.github.GitHubProblem
import com.supervisor515.mywiki.core.github.Looker
import com.supervisor515.mywiki.core.github.Repo
import com.supervisor515.mywiki.core.github.Seen
import com.supervisor515.mywiki.core.github.Want
import com.supervisor515.mywiki.core.github.collect
import com.supervisor515.mywiki.core.github.docOf
import com.supervisor515.mywiki.core.github.knows
import com.supervisor515.mywiki.core.github.lastRecorded
import com.supervisor515.mywiki.core.github.look
import com.supervisor515.mywiki.core.tidy.TidyMode
import com.supervisor515.mywiki.core.tidy.TidyTask
import com.supervisor515.mywiki.core.wiki.saveMemo
import com.supervisor515.mywiki.data.Records
import com.supervisor515.mywiki.data.TidyJob
import com.supervisor515.mywiki.data.WikiStore
import com.supervisor515.mywiki.tidy.Tidying
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * @property login 토큰의 주인. 연결하지 않았으면 null
 * @property on 언제부터 가져올지 정해서 켰다.
 * @property last 위키에 GitHub 작업이 마지막으로 적힌 날
 * @property repos 토큰으로 읽을 수 있는 리포. 아직 읽지 않았으면 null
 * @property off 가져오지 않을 리포
 * @property code 커밋 글만으로 모자라면 바뀐 코드도 AI에게 보여 준다.
 * @property reading 지금 읽고 있는 리포
 * @property found 마지막으로 가져온 커밋과 리포의 수
 */
data class CommitState(
    val login: String? = null,
    val on: Boolean = false,
    val expires: Long? = null,
    val last: LocalDate? = null,
    val repos: List<Repo>? = null,
    val off: Set<String> = emptySet(),
    val code: Boolean = true,
    val checkedAt: Long? = null,
    val busy: Boolean = false,
    val reading: String? = null,
    val found: Pair<Int, Int>? = null,
    val problem: GitHubProblem? = null,
)

/** 가져올 때 */
val COLLECT_AT: LocalTime = LocalTime.of(22, 0)

/** [now] 다음에 오는 밤 10시 */
fun nextTime(now: ZonedDateTime): ZonedDateTime = now.with(COLLECT_AT).let { if (it > now) it else it.plusDays(1) }

/**
 * 내 GitHub 리포의 새 커밋을 메모로 옮기고 정리할 차례에 세운다. 읽는 데는 AI를 쓰지 않는다.
 * 어디까지 읽었는지 적어 두므로, 폰이 꺼져 하루를 걸러도 다음에 밀린 것까지 가져온다.
 * @param schedule 매일 밤 [runIfDue]를 부르게 맡기거나(true) 거둔다(false).
 */
class Commits(
    context: Context,
    private val store: WikiStore,
    private val tidying: Tidying,
    private val secret: EncryptedText,
    private val github: (token: String) -> GitHub,
    private val scope: CoroutineScope,
    private val schedule: (Boolean) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) : Looker {
    private val prefs: SharedPreferences = context.getSharedPreferences("github", Context.MODE_PRIVATE)
    private val lock = Mutex()
    private val seenFormat = MapSerializer(String.serializer(), Seen.serializer())

    private val current = MutableStateFlow(
        CommitState(
            login = prefs.getString("login", null),
            on = prefs.getLong("start", 0) > 0,
            expires = prefs.getLong("expires", 0).takeIf { it > 0 },
            off = prefs.getStringSet("off", null).orEmpty().toSet(),
            code = prefs.getBoolean("code", true),
            checkedAt = prefs.getLong("checked_at", 0).takeIf { it > 0 },
            problem = prefs.getString("problem", null)?.let { kind ->
                GitHubProblem.Kind.entries.find { it.name == kind }?.let { GitHubProblem(it, prefs.getString("problem_code", null).orEmpty()) }
            },
        ),
    )
    val state: StateFlow<CommitState> = current

    init {
        if (current.value.on) schedule(true)
    }

    private fun today() = Instant.ofEpochMilli(clock()).atZone(zone()).toLocalDate()

    /** 토큰을 확인하고 저장한다. 아직 아무것도 가져오지 않는다. */
    fun connect(text: String) = work {
        val token = text.trim()
        // 토큰에 있을 수 없는 글자가 섞이면 보내지 않는다.
        if (!TOKEN.matches(token)) throw GitHubProblem(GitHubProblem.Kind.TOKEN, "format")
        val hub = github(token)
        val owner = hub.owner()
        val repos = hub.repos()
        store.load()
        val last = withContext(Dispatchers.Default) { store.wiki.value!!.lastRecorded(today()) }
        secret.save(token)
        val same = owner.login == current.value.login
        prefs.edit {
            // 코드를 보지 말라고 한 것은 계정이 바뀌어도 지킨다.
            if (!same) clear().putBoolean("code", current.value.code)
            putString("login", owner.login).putLong("expires", owner.expires ?: 0)
        }
        current.update { (if (same) it else CommitState(busy = true, code = it.code)).copy(login = owner.login, expires = owner.expires, repos = repos, last = last) }
        remember(null)
        if (current.value.on) collect()
    }

    /** [from]날의 커밋부터 가져오기 시작한다. */
    fun start(from: LocalDate) {
        prefs.edit { putLong("start", from.atStartOfDay(zone()).toInstant().toEpochMilli()) }
        current.update { it.copy(on = true) }
        schedule(true)
        collectNow()
    }

    fun setOff(repo: String, off: Boolean) {
        val next = current.value.off.let { if (off) it + repo else it - repo }
        prefs.edit { putStringSet("off", next) }
        current.update { it.copy(off = next) }
    }

    fun setCode(on: Boolean) {
        prefs.edit { putBoolean("code", on) }
        current.update { it.copy(code = on) }
    }

    override suspend fun allowed(repo: String) = current.value.let { it.login != null && it.code && repo !in it.off } && secret.load() != null

    override suspend fun look(repo: String, wants: List<Want>): String {
        // 정리하는 사이에 껐으면 더 보여 주지 않는다.
        val token = secret.load()
        return if (token == null || !allowed(repo)) "(더 볼 수 없음)" else github(token).look(repo, wants)
    }

    /** 토큰을 지운다. 이미 정리한 문서와 메모는 그대로 둔다. */
    fun disconnect() = scope.launch {
        lock.withLock {
            schedule(false)
            secret.delete()
            val code = current.value.code
            prefs.edit { clear().putBoolean("code", code) }
            current.value = CommitState(code = code)
        }
    }

    fun loadRepos() = work {
        val repos = github(token()).repos()
        store.load()
        current.update { it.copy(repos = repos) }
    }

    fun collectNow() = work { collect() }

    /** 지난 밤 10시에 가져오지 못했으면 지금 가져온다. */
    fun runIfDue(): Job = scope.launch { if (isDue()) work { if (isDue()) collect() }.join() }

    private fun isDue(): Boolean {
        val now = Instant.ofEpochMilli(clock()).atZone(zone())
        val last = nextTime(now).minusDays(1).toInstant().toEpochMilli()
        return current.value.on && (current.value.checkedAt ?: 0) < last
    }

    private suspend fun token() = secret.load() ?: throw GitHubProblem(GitHubProblem.Kind.TOKEN, "missing")

    private suspend fun collect() {
        val now = clock()
        val hub = github(token())
        val repos = hub.repos()
        current.update { it.copy(repos = repos) }
        val seen = prefs.getString("seen", null)?.let { runCatching { Json.decodeFromString(seenFormat, it) }.getOrNull() }.orEmpty().toMutableMap()
        store.load()
        val known = withContext(Dispatchers.Default) { store.wiki.value!!.knows() }
        var commits = 0
        var count = 0
        for (repo in repos) {
            val before = seen[repo.name]
            if (repo.name in current.value.off || before?.pushed == repo.pushed) continue
            current.update { it.copy(reading = repo.name) }
            val got = try {
                hub.collect(repo, before, prefs.getLong("start", now), zone(), known)
            } catch (e: GitHubProblem) {
                // 비어 있거나 볼 수 없는 리포 하나 때문에 나머지를 멈추지 않는다.
                if (e.kind == GitHubProblem.Kind.NOT_FOUND || e.kind == GitHubProblem.Kind.FORBIDDEN) continue
                throw e
            }
            val text = got.text
            if (text != null) {
                store.change(records = { change ->
                    val home = store.wiki.value!!.docOf(repo.name)?.title
                    Records(listOf(TidyJob(TidyTask(change.memos.single().id, TidyMode.AUTO, home))))
                }) { at -> saveMemo(text, emptyList(), at) }
                commits += got.commits
                count++
            }
            // 메모를 저장한 뒤에 적는다. 그 사이 앱이 꺼지면 다시 읽지만, 메모에 있는 커밋은 빠진다.
            seen[repo.name] = got.seen
            prefs.edit(commit = true) { putString("seen", Json.encodeToString(seenFormat, seen)) }
            // 다음 리포에서 끊겨도 이미 가져온 것은 정리되게 바로 시작한다.
            if (text != null) tidying.start()
        }
        prefs.edit { putLong("checked_at", now) }
        current.update { it.copy(checkedAt = now, found = commits to count) }
        remember(null)
    }

    private fun work(block: suspend () -> Unit): Job = scope.launch {
        lock.withLock {
            current.update { it.copy(busy = true) }
            try {
                block()
            } catch (e: GitHubProblem) {
                remember(e)
            } catch (_: IOException) {
                remember(GitHubProblem(GitHubProblem.Kind.TEMPORARY, "file"))
            } catch (_: SQLException) {
                remember(GitHubProblem(GitHubProblem.Kind.TEMPORARY, "database"))
            } finally {
                current.update { it.copy(busy = false, reading = null) }
            }
        }
    }

    private fun remember(problem: GitHubProblem?) {
        prefs.edit { putString("problem", problem?.kind?.name).putString("problem_code", problem?.code) }
        current.update { it.copy(problem = problem) }
    }

    private companion object {
        val TOKEN = Regex("""[A-Za-z0-9_]{20,255}""")
    }
}
