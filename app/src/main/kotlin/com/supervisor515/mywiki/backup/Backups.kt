package com.supervisor515.mywiki.backup

import android.content.Context
import android.content.SharedPreferences
import android.database.SQLException
import androidx.core.content.edit
import com.supervisor515.mywiki.core.backup.Backup
import com.supervisor515.mywiki.core.backup.Drive
import com.supervisor515.mywiki.core.backup.DriveFile
import com.supervisor515.mywiki.core.backup.DriveProblem
import com.supervisor515.mywiki.core.backup.expired
import com.supervisor515.mywiki.core.backup.isDue
import com.supervisor515.mywiki.core.backup.sameDay
import com.supervisor515.mywiki.core.wiki.Archive
import com.supervisor515.mywiki.core.wiki.BadArchive
import com.supervisor515.mywiki.data.Photos
import com.supervisor515.mywiki.data.Saves
import com.supervisor515.mywiki.data.TidyJob
import com.supervisor515.mywiki.data.WikiStore
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * @property account 백업할 구글 계정. 연결하지 않았으면 null
 * @property checkedAt 마지막으로 백업을 마쳤거나, 바뀐 것이 없음을 확인한 때
 * @property waiting 아직 드라이브에 올리지 못한 것이 있다.
 * @property problem 마지막 백업이 실패한 까닭
 * @property list 드라이브에 있는 백업. 아직 읽지 않았으면 null
 * @property asked 백업을 한 번 권했으면 다시 권하지 않는다.
 */
data class BackupState(
    val account: String? = null,
    val checkedAt: Long? = null,
    val waiting: Boolean = false,
    val busy: Busy? = null,
    val problem: DriveProblem? = null,
    val list: List<Backup>? = null,
    val canReturn: Boolean = false,
    val asked: Boolean = false,
) {
    enum class Busy { CONNECTING, BACKING_UP, READING, RESTORING }
}

/**
 * 되살리기 전에 확인한 백업
 * @property file 내용을 모두 확인한 파일
 * @property at 백업한 때. 모르면 null
 * @property missing 드라이브에도 파일에도 없는 사진 수
 */
class Restorable(val file: File, val archive: Archive, val at: Long?, val missing: Int)

/** 화면에 알릴 결과 */
sealed interface BackupNews {
    data object BackedUp : BackupNews
    data object Unchanged : BackupNews
    data object Empty : BackupNews
    class Restored(val documents: Int) : BackupNews
    class Failed(val problem: Exception) : BackupNews
}

/**
 * 구글 드라이브 백업과 되살리기. 한 번에 하나씩만 한다. 위키가 바뀌면 몇 초 뒤에 저절로 올린다.
 * @param restored 위키를 바꾼 뒤 화면이 들고 있던 것을 새로 읽게 한다.
 * @param schedule 매일 백업을 맡기거나(true) 거둔다(false).
 * @param soon 인터넷이 이어지는 대로 [sync]를 부르게 맡긴다. 그 전에 앱이 꺼져도 올린다.
 */
class Backups(
    context: Context,
    private val store: WikiStore,
    private val photos: Photos,
    private val drive: (token: suspend (String?) -> String) -> Drive,
    private val access: DriveAccess,
    private val scope: CoroutineScope,
    private val restored: suspend () -> Unit = {},
    private val schedule: (Boolean) -> Unit = {},
    private val soon: () -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    private val prefs: SharedPreferences = context.getSharedPreferences("backup", Context.MODE_PRIVATE)
    private val work = File(context.cacheDir, "backup")
    private val before = File(context.filesDir, "before-restore.zip")
    private val lock = Mutex()

    private val install: String = prefs.getString("install", null)
        ?: UUID.randomUUID().toString().take(8).also { prefs.edit { putString("install", it) } }

    private val current = MutableStateFlow(
        BackupState(
            account = prefs.getString("account", null),
            checkedAt = prefs.getLong("checked_at", 0).takeIf { it > 0 },
            waiting = prefs.getBoolean("waiting", false),
            problem = prefs.getString("problem", null)?.let { kind ->
                DriveProblem.Kind.entries.find { it.name == kind }?.let { DriveProblem(it, prefs.getString("problem_code", null).orEmpty()) }
            },
            canReturn = before.exists(),
            asked = prefs.getBoolean("asked", false),
        ),
    )
    val state: StateFlow<BackupState> = current

    /** 되살릴지 묻고 있는 백업 */
    val pending = MutableStateFlow<Restorable?>(null)
    val news = MutableStateFlow<BackupNews?>(null)

    /** 여기까지는 드라이브에 있다. */
    private var covered = store.saves.value
    private var uploadedAt = 0L

    init {
        scope.launch {
            store.saves.collect {
                if (current.value.account == null || store.saves.value == covered) return@collect
                setWaiting(true)
                soon()
                // 쓰는 중인 글은 자주 저장되므로 모았다가 올린다. 그 사이 위키가 바뀌면 더 기다리지 않는다.
                if (store.saves.value.wiki == covered.wiki) withTimeoutOrNull(DRAFT_WAIT) { store.saves.first { it.wiki != covered.wiki } }
                delay(WAIT)
                delay((uploadedAt + gap() - clock()).coerceIn(0, gap()))
                if (store.saves.value != covered) sync().join()
            }
        }
    }

    /** 한꺼번에 많이 정리하는 동안에는 데이터를 아끼려고 띄엄띄엄 올린다. */
    private fun gap() = if (store.jobs.value.values.count { it.state == TidyJob.State.QUEUED } > 3) BULK_GAP else GAP

    private fun setWaiting(on: Boolean) {
        if (current.value.waiting == on) return
        prefs.edit { putBoolean("waiting", on) }
        current.update { it.copy(waiting = on) }
    }

    /** 앱을 벗어나거나 인터넷이 다시 이어졌을 때. 기다리던 것을 바로 올린다. */
    fun flush() {
        if (current.value.account != null && (current.value.waiting || store.saves.value != covered)) sync()
    }

    private fun drive(account: String?) = drive { rejected -> access.token(account, rejected) }

    fun setAsked() {
        prefs.edit { putBoolean("asked", true) }
        current.update { it.copy(asked = true) }
    }

    /** [token]을 허락받은 계정과 잇고, 드라이브에 있는 백업을 읽는다. */
    fun connect(token: String) = run(BackupState.Busy.CONNECTING) {
        val drive = drive { rejected -> if (rejected == null) token else throw DriveProblem(DriveProblem.Kind.SIGN_IN, "token") }
        val account = drive.email() ?: throw DriveProblem(DriveProblem.Kind.OTHER, "no_email")
        val list = drive.backups()
        val changed = account != current.value.account
        prefs.edit {
            putString("account", account)
            if (changed) remove("print").remove("checked_at")
        }
        current.update { it.copy(account = account, list = list, problem = null, checkedAt = if (changed) null else it.checkedAt) }
        remember(null)
        schedule(true)
        // 새 폰에서 되살리러 왔을 수 있으므로, 빈 위키는 백업하지 않는다.
        if (!isEmpty()) backUp()
    }

    fun connectFailed(e: DriveProblem) {
        news.value = BackupNews.Failed(e)
    }

    /** 폰에서만 끊는다. 드라이브의 백업은 그대로 있다. */
    fun disconnect() {
        schedule(false)
        prefs.edit { remove("account").remove("print").remove("checked_at").remove("problem").remove("problem_code").remove("waiting") }
        current.update { it.copy(account = null, checkedAt = null, waiting = false, problem = null, list = null) }
    }

    /** 바뀐 것이 있으면 올린다. 화면에는 알리지 않고, 실패하면 까닭만 적어 둔다. */
    fun sync(): Job = scope.launch { quietly() }

    private suspend fun quietly() = lock.withLock {
        if (current.value.account == null) return@withLock
        busy(BackupState.Busy.BACKING_UP) {
            try {
                if (!isEmpty()) backUp(ask = false)
            } catch (e: IOException) {
                remember(e.toProblem())
            } catch (_: SQLException) {
                remember(DriveProblem(DriveProblem.Kind.OTHER, "database"))
            }
        }
    }

    fun backUpNow() = run(BackupState.Busy.BACKING_UP) {
        news.value = if (isEmpty()) BackupNews.Empty else if (backUp()) BackupNews.BackedUp else BackupNews.Unchanged
    }

    fun loadList() = run(BackupState.Busy.READING) {
        val list = drive(current.value.account).backups()
        current.update { it.copy(list = list) }
        // 다시 이어졌다. 밀린 백업이 있으면 다음 차례에 한다.
        if (current.value.problem?.kind == DriveProblem.Kind.SIGN_IN) remember(null)
    }

    private suspend fun isEmpty(): Boolean {
        store.load()
        return store.wiki.value!!.run { byId.isEmpty() && memoById.isEmpty() }
    }

    private suspend fun Drive.backups() = list(Backup.KIND).mapNotNull(Backup::of).sortedByDescending { it.at }

    /**
     * @param ask 바뀐 것이 없어도 드라이브에 백업이 그대로 있는지 확인한다. 아니면 하루에 한 번만 확인한다.
     * @return 바뀐 것이 없어 올리지 않았으면 false
     */
    private suspend fun backUp(ask: Boolean = true): Boolean {
        val drive = drive(current.value.account)
        val now = clock()
        val saves = store.saves.value
        val archive = store.archive()
        val file = File(work, "backup.zip")
        try {
            val print = withContext(Dispatchers.IO) {
                work.mkdirs()
                write(file, archive) { null }.also {
                    // 되살릴 수 없는 파일을 백업이라고 올리지 않는다.
                    file.inputStream().use { Archive.read(it) }
                }
            }
            if (!ask && print == prefs.getString("print", null) && !isDue(current.value.checkedAt, now)) {
                cover(saves)
                return false
            }
            val list = drive.backups()
            val same = print == prefs.getString("print", null) && list.any { it.install == install }
            if (!same) {
                val home = drive.folder(FOLDER, "folder", was = OLD_FOLDER)
                // 사진을 먼저 올린다. 백업 파일이 있으면 그 안의 사진도 모두 드라이브에 있다.
                uploadPhotos(drive, archive, home)
                val tags = Backup.tags(now, archive.documents.count { !it.gone }, archive.memos.size, install)
                val name = "Autopedia ${NAME.format(Instant.ofEpochMilli(now).atZone(zone()))}.zip"
                val done = Backup.of(drive.upload(file, name, "application/zip", Backup.KIND, home, tags))!!
                val all = listOf(done) + list
                // 폰 시계가 거꾸로 갔어도 방금 올린 것은 지우지 않는다.
                val old = expired(all, install, zone()) - done
                old.forEach { if (it.sameDay(done, zone())) drive.delete(it.file.id) else drive.trash(it.file.id) }
                uploadedAt = now
                current.update { it.copy(list = (all - old.toSet()).sortedByDescending(Backup::at)) }
                prefs.edit { putString("print", print) }
            } else {
                current.update { it.copy(list = list) }
            }
            prefs.edit { putLong("checked_at", now) }
            current.update { it.copy(checkedAt = now) }
            remember(null)
            cover(saves)
            return !same
        } finally {
            withContext(Dispatchers.IO) { file.delete() }
        }
    }

    private fun cover(saves: Saves) {
        covered = saves
        setWaiting(store.saves.value != saves)
    }

    private suspend fun uploadPhotos(drive: Drive, archive: Archive, home: String) {
        val wanted = archive.photos.filter { photos.file(it).exists() }
        if (wanted.isEmpty()) return
        val there = drive.list(PHOTO).mapTo(HashSet()) { it.name }
        val missing = wanted - there
        if (missing.isEmpty()) return
        val folder = drive.folder("사진", "photos", home)
        for (name in missing) drive.upload(photos.file(name), name, "application/octet-stream", PHOTO, folder)
    }

    /** 다 쓴 뒤에만 [to]가 생긴다. */
    private fun write(to: File, archive: Archive, photo: (String) -> InputStream?): String {
        val partial = File(to.path + ".part")
        try {
            val print = FileOutputStream(partial).use { out ->
                archive.writeTo(out, zone(), photo).also { out.fd.sync() }
            }
            if (!partial.renameTo(to)) throw IOException("rename")
            return print
        } finally {
            partial.delete()
        }
    }

    /** 드라이브의 백업을 받아 확인한다. 사진도 미리 받아, 되살리는 도중에 인터넷이 필요하지 않게 한다. */
    fun prepare(backup: Backup) = run(BackupState.Busy.READING) {
        val drive = drive(current.value.account)
        val file = fresh()
        drive.download(backup.file, file)
        val archive = check(file)
        val wanted = archive.photos.filterNot { photos.file(it).exists() }
        var missing = 0
        if (wanted.isNotEmpty()) {
            val there = drive.list(PHOTO).associateBy(DriveFile::name)
            for (name in wanted) {
                val photo = there[name]
                if (photo == null) missing++ else drive.download(photo, photos.file(name).also { it.parentFile?.mkdirs() })
            }
        }
        pending.value = Restorable(file, archive, backup.at, missing)
    }

    /** 내보낸 파일을 확인한다. */
    fun prepare(open: () -> InputStream?) = run(BackupState.Busy.READING) {
        val file = fresh()
        withContext(Dispatchers.IO) {
            (open() ?: throw IOException("열지 못함")).use { input -> file.outputStream().use { input.copyTo(it) } }
        }
        val found = HashSet<String>()
        val archive = check(file) { name, _ -> found += name }
        pending.value = Restorable(file, archive, null, archive.photos.count { it !in found && !photos.file(it).exists() })
    }

    /** 마지막으로 되살리기 전의 위키 */
    fun prepareReturn() = run(BackupState.Busy.READING) {
        val file = fresh()
        withContext(Dispatchers.IO) { before.copyTo(file, overwrite = true) }
        val archive = check(file)
        pending.value = Restorable(file, archive, before.lastModified(), archive.photos.count { !photos.file(it).exists() })
    }

    private suspend fun fresh() = withContext(Dispatchers.IO) {
        work.mkdirs()
        File(work, "restore.zip").also { it.delete() }
    }

    private suspend fun check(file: File, photo: (String, InputStream) -> Unit = { _, _ -> }) =
        withContext(Dispatchers.IO) { file.inputStream().use { Archive.read(it, photo) } }

    fun dismiss() {
        pending.value = null
    }

    /** 확인한 백업으로 위키를 바꾼다. 지금 위키는 먼저 폰에 남긴다. */
    fun restore(onDone: () -> Unit) {
        val chosen = pending.value ?: return
        pending.value = null
        run(BackupState.Busy.RESTORING) {
            withContext(Dispatchers.IO) {
                chosen.file.inputStream().use { input ->
                    Archive.read(input) { name, photo -> if (!photos.file(name).exists()) photos.save(name, photo) }
                }
            }
            if (!isEmpty()) {
                val now = store.archive()
                withContext(Dispatchers.IO) { write(before, now) { null } }
                current.update { it.copy(canReturn = true) }
            }
            store.replace(chosen.archive)
            restored()
            prefs.edit { remove("print") }
            withContext(Dispatchers.IO) { chosen.file.delete() }
            onDone()
            news.value = BackupNews.Restored(chosen.archive.documents.count { !it.gone })
        }
    }

    fun export(open: () -> OutputStream?, onDone: (Archive) -> Unit) = run(null) {
        val archive = store.archive()
        withContext(Dispatchers.IO) {
            (open() ?: throw IOException("열지 못함")).use { out ->
                archive.writeTo(out, zone()) { name -> photos.file(name).takeIf { it.exists() }?.inputStream() }
            }
        }
        onDone(archive)
    }

    private fun run(busy: BackupState.Busy?, block: suspend () -> Unit): Job = scope.launch {
        lock.withLock {
            busy(busy) {
                try {
                    block()
                } catch (e: BadArchive) {
                    news.value = BackupNews.Failed(e)
                } catch (e: IOException) {
                    val problem = e.toProblem()
                    if (busy == BackupState.Busy.BACKING_UP || problem.kind == DriveProblem.Kind.SIGN_IN) remember(problem)
                    news.value = BackupNews.Failed(problem)
                } catch (e: SQLException) {
                    news.value = BackupNews.Failed(e)
                }
            }
        }
    }

    private suspend fun busy(what: BackupState.Busy?, block: suspend () -> Unit) {
        current.update { it.copy(busy = what) }
        try {
            block()
        } finally {
            current.update { it.copy(busy = null) }
        }
    }

    private fun IOException.toProblem() = this as? DriveProblem
        ?: DriveProblem(if (this is BadArchive) DriveProblem.Kind.DAMAGED else DriveProblem.Kind.OTHER, "file_${message?.take(40)}")

    private fun remember(problem: DriveProblem?) {
        if (current.value.account == null) return
        prefs.edit { putString("problem", problem?.kind?.name).putString("problem_code", problem?.code) }
        current.update { it.copy(problem = problem) }
    }

    companion object {
        /** 위키가 바뀌고 올리기까지. 이어지는 바뀜을 한 번에 올린다. */
        const val WAIT = 5_000L
        const val DRAFT_WAIT = 25_000L

        /** 올리고 다시 올리기까지 */
        const val GAP = 20_000L
        const val BULK_GAP = 5 * 60_000L
        const val FOLDER = "Autopedia 백업"
        private const val OLD_FOLDER = "마이위키 백업"
        private const val PHOTO = "photo"
        private val NAME = DateTimeFormatter.ofPattern("yyyy-MM-dd HHmm")
    }
}
