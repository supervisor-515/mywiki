package com.supervisor515.mywiki.data

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.supervisor515.mywiki.core.tidy.TidyMode
import com.supervisor515.mywiki.core.tidy.TidyProgress
import com.supervisor515.mywiki.core.tidy.TidyReport
import com.supervisor515.mywiki.core.tidy.TidyTask
import com.supervisor515.mywiki.core.wiki.Archive
import com.supervisor515.mywiki.core.wiki.Category
import com.supervisor515.mywiki.core.wiki.SavedResult
import com.supervisor515.mywiki.core.wiki.Change
import com.supervisor515.mywiki.core.wiki.Content
import com.supervisor515.mywiki.core.wiki.Document
import com.supervisor515.mywiki.core.wiki.Editor
import com.supervisor515.mywiki.core.wiki.Memo
import com.supervisor515.mywiki.core.wiki.Revision
import java.io.File
import java.util.concurrent.Executor
import kotlinx.serialization.json.Json

/** 지금 내용은 [rev]번 판에 있다. */
@Entity(tableName = "document")
data class DocumentRow(
    @PrimaryKey val id: Long,
    val title: String,
    val rev: Int,
    val parentId: Long?,
    val locked: Boolean,
)

@Entity(tableName = "revision", primaryKeys = ["docId", "n"], indices = [androidx.room.Index("at")])
data class RevisionRow(
    val docId: Long,
    val n: Int,
    val at: Long,
    val editor: String,
    val summary: String,
    val delta: Int,
    val gone: Boolean,
    /** [Content]를 JSON으로 적은 것 */
    val content: String,
)

@Entity(tableName = "memo")
data class MemoRow(@PrimaryKey val id: Long, val at: Long, val text: String, val photos: String, val waiting: Boolean)

@Entity(tableName = "redirect")
data class RedirectRow(@PrimaryKey val title: String, val docId: Long)

@Entity(tableName = "category")
data class CategoryRow(@PrimaryKey val name: String, val parent: String?, val description: String)

/** 쓰던 글. [id]의 뜻은 [Draft]에 있다. */
@Entity(tableName = "draft")
data class DraftRow(
    @PrimaryKey val id: Long,
    val text: String,
    val photos: String,
    val title: String?,
    val rev: Int?,
    val section: Int?,
    /** 정리 방식. 비어 있으면 설정을 따른다. */
    val mode: String? = null,
)

/** 메모를 AI로 정리하는 일. 뜻은 [TidyJob]에 있다. */
@Entity(tableName = "tidy")
data class TidyRow(
    @PrimaryKey val memoId: Long,
    val state: String,
    val mode: String,
    val target: String?,
    val wrong: String?,
    val tries: Int,
    val problem: String?,
    /** [TidyProgress]를 JSON으로 적은 것 */
    val progress: String,
    /** [TidyReport]를 JSON으로 적은 것 */
    val report: String?,
    /** 웹에서 찾아보는 일 */
    @ColumnInfo(defaultValue = "0") val research: Boolean = false,
)

/** 사용자가 배치를 고쳐 준 기록. 다음 정리 때 AI에게 알려 준다. */
@Entity(tableName = "rule")
data class RuleRow(@PrimaryKey(autoGenerate = true) val id: Long, val text: String)

/** 내용을 뺀 판. 목록에는 이것으로 충분하다. */
data class RevisionHead(
    val docId: Long,
    val n: Int,
    val at: Long,
    val editor: Editor,
    val summary: String,
    val delta: Int,
    val gone: Boolean,
    /** 바로 앞 판이 없거나 지운 판이면 새 문서다. */
    val fresh: Boolean,
)

private const val HEAD = """SELECT docId, n, at, editor, summary, delta, gone,
    COALESCE((SELECT p.gone FROM revision p WHERE p.docId = r.docId AND p.n = r.n - 1), 1) AS fresh FROM revision r"""

@Dao
abstract class WikiDao {
    @Query("SELECT * FROM document") abstract suspend fun documents(): List<DocumentRow>

    @Query("SELECT r.* FROM revision r JOIN document d ON d.id = r.docId AND d.rev = r.n")
    abstract suspend fun currentRevisions(): List<RevisionRow>

    @Query("SELECT * FROM memo") abstract suspend fun memos(): List<MemoRow>
    @Query("SELECT * FROM redirect") abstract suspend fun redirects(): List<RedirectRow>
    @Query("SELECT * FROM category ORDER BY rowid") abstract suspend fun categories(): List<CategoryRow>
    @Query("SELECT * FROM draft") abstract suspend fun drafts(): List<DraftRow>
    @Query("SELECT * FROM tidy") abstract suspend fun jobs(): List<TidyRow>
    @Query("SELECT text FROM rule ORDER BY id DESC LIMIT :limit") abstract suspend fun rules(limit: Int): List<String>

    @Query("SELECT * FROM revision WHERE docId = :docId AND n = :n") abstract suspend fun revision(docId: Long, n: Int): RevisionRow?
    @Query("SELECT * FROM revision WHERE docId = :docId ORDER BY n") abstract suspend fun revisions(docId: Long): List<RevisionRow>
    @Query("$HEAD WHERE docId = :docId ORDER BY n DESC") abstract suspend fun history(docId: Long): List<RevisionHead>

    @Query("$HEAD WHERE editor IN (:editors) ORDER BY at DESC, n DESC LIMIT :limit")
    abstract suspend fun recent(editors: List<Editor>, limit: Int): List<RevisionHead>

    /** 판은 고치지 않는다. 같은 번호가 이미 있으면 실패해야 한다. */
    @Insert protected abstract suspend fun addRevisions(rows: List<RevisionRow>)
    @Upsert protected abstract suspend fun putDocuments(rows: List<DocumentRow>)
    @Upsert protected abstract suspend fun putMemos(rows: List<MemoRow>)
    @Upsert protected abstract suspend fun putRedirects(rows: List<RedirectRow>)
    @Upsert protected abstract suspend fun putCategories(rows: List<CategoryRow>)
    @Query("DELETE FROM redirect WHERE title IN (:titles)") protected abstract suspend fun dropRedirects(titles: List<String>)
    @Upsert abstract suspend fun putDraft(row: DraftRow)
    @Query("DELETE FROM draft WHERE id = :id") abstract suspend fun dropDraft(id: Long)

    @Upsert abstract suspend fun putJobs(rows: List<TidyRow>)
    @Query("DELETE FROM tidy WHERE memoId = :memoId") protected abstract suspend fun dropJob(memoId: Long)
    @Query("DELETE FROM tidy WHERE memoId IN (:memoIds)") abstract suspend fun dropJobs(memoIds: List<Long>)
    @Insert protected abstract suspend fun addRule(row: RuleRow)
    @Query("SELECT text FROM rule ORDER BY id") abstract suspend fun allRules(): List<String>

    @Query("DELETE FROM document") protected abstract suspend fun clearDocuments()
    @Query("DELETE FROM revision") protected abstract suspend fun clearRevisions()
    @Query("DELETE FROM memo") protected abstract suspend fun clearMemos()
    @Query("DELETE FROM redirect") protected abstract suspend fun clearRedirects()
    @Query("DELETE FROM category") protected abstract suspend fun clearCategories()
    @Query("DELETE FROM draft") protected abstract suspend fun clearDrafts()
    @Query("DELETE FROM tidy") protected abstract suspend fun clearJobs()
    @Query("DELETE FROM rule") protected abstract suspend fun clearRules()

    /** 모두 지우고 [archive]로 바꾼다. 중간에 실패하면 아무것도 바뀌지 않는다. */
    @Transaction
    open suspend fun replace(archive: Archive) {
        clearDocuments()
        clearRevisions()
        clearMemos()
        clearRedirects()
        clearCategories()
        clearDrafts()
        clearJobs()
        clearRules()
        archive.revisions.chunked(200).forEach { addRevisions(it.map(Revision::toRow)) }
        putDocuments(archive.documents.map(Document::toRow))
        putMemos(archive.memos.map(Memo::toRow))
        putRedirects(archive.redirects.map { RedirectRow(it.key, it.value) })
        putCategories(archive.categories.map { CategoryRow(it.name, it.parent, it.description) })
        archive.drafts.forEach { putDraft(DraftRow(it.id, it.text, it.photos.toLines(), it.title, it.rev, it.section, it.mode?.name)) }
        putJobs(archive.results.map { it.toJob().toRow() })
        archive.rules.forEach { addRule(RuleRow(0, it)) }
    }

    @Transaction
    open suspend fun apply(change: Change, finishDraft: Long?, records: Records) {
        addRevisions(change.revisions.map(Revision::toRow))
        putDocuments(change.documents.map(Document::toRow))
        putMemos(change.memos.map(Memo::toRow))
        val (dropped, put) = change.redirects.entries.partition { it.value == null }
        dropRedirects(dropped.map { it.key })
        putRedirects(put.map { RedirectRow(it.key, it.value!!) })
        putCategories(change.categories.map { CategoryRow(it.name, it.parent, it.description) })
        if (finishDraft != null) dropDraft(finishDraft)
        records.dropJob?.let { dropJob(it) }
        putJobs(records.jobs.map(TidyJob::toRow))
        records.rule?.let { addRule(RuleRow(0, it)) }
    }
}

@Database(
    version = 3,
    entities = [
        DocumentRow::class, RevisionRow::class, MemoRow::class, RedirectRow::class, CategoryRow::class, DraftRow::class,
        TidyRow::class, RuleRow::class,
    ],
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3)],
)
abstract class WikiDatabase : RoomDatabase() {
    abstract fun dao(): WikiDao
}

private val json = Json { ignoreUnknownKeys = true }

/** 사진 파일 이름에는 줄바꿈이 없다. */
internal fun List<String>.toLines() = joinToString("\n")
internal fun String.toNames() = lines().filter { it.isNotEmpty() }

private fun Document.toRow() = DocumentRow(id, title, rev, parentId, locked)
private fun Memo.toRow() = MemoRow(id, at, text, photos.toLines(), waiting)
private fun Revision.toRow() =
    RevisionRow(docId, n, at, by.name, summary, delta, gone, json.encodeToString(Content.serializer(), content))

internal fun DraftRow.toDraft() =
    Draft(text, photos.toNames(), title, rev, section, mode?.let { name -> TidyMode.entries.find { it.name == name } })

internal fun TidyJob.toRow() = TidyRow(
    task.memoId, state.name, task.mode.name, task.target, task.wrong ?: task.section ?: task.removed, tries, problem,
    json.encodeToString(TidyProgress.serializer(), progress), report?.let { json.encodeToString(TidyReport.serializer(), it) },
    task.research,
)

internal fun TidyJob.toSaved() = SavedResult(task, state == TidyJob.State.FAILED, report, tries, problem)
internal fun SavedResult.toJob() =
    TidyJob(task, if (failed) TidyJob.State.FAILED else TidyJob.State.DONE, report = report, tries = tries, problem = problem)

internal fun TidyRow.toJob() = TidyJob(
    // 메모 없이 문서를 다시 짜는 일은 문서 번호의 음수로 적혀 있다.
    TidyMode.valueOf(mode).let { mode ->
        // 틀린 문장이 없는 일에서는 같은 칸에 고칠 단락이나 지운 글을 적는다.
        val request = mode == TidyMode.REQUEST
        val edit = mode == TidyMode.EDIT
        TidyTask(memoId, mode, target, wrong.takeUnless { request || edit }, research, docId = if (memoId < 0) -memoId else null, section = wrong.takeIf { request }, removed = wrong.takeIf { edit })
    }, TidyJob.State.valueOf(state),
    json.decodeFromString(TidyProgress.serializer(), progress), report?.let { json.decodeFromString(TidyReport.serializer(), it) },
    tries, problem,
)

internal fun MemoRow.toMemo() = Memo(id, at, text, photos.toNames(), waiting)
internal fun CategoryRow.toCategory() = Category(name, parent, description)
internal fun RevisionRow.toRevision() =
    Revision(docId, n, at, Editor.valueOf(editor), summary, delta, json.decodeFromString(Content.serializer(), content), gone)

internal fun DocumentRow.toDocument(current: Revision) =
    Document(id, title, current.content, rev, current.at, parentId, locked, current.gone)

/**
 * 데이터베이스 파일이 깨지면 안드로이드는 그 파일을 지우고 새로 시작한다.
 * 지우기 전에 옆에 남겨, 내용을 되살릴 기회를 잃지 않게 한다.
 */
private class KeepCorruptFile(private val context: Context) : SupportSQLiteOpenHelper.Factory {
    private val framework = FrameworkSQLiteOpenHelperFactory()

    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
        val room = configuration.callback
        val callback = object : SupportSQLiteOpenHelper.Callback(room.version) {
            override fun onConfigure(db: SupportSQLiteDatabase) = room.onConfigure(db)
            override fun onCreate(db: SupportSQLiteDatabase) = room.onCreate(db)
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
                room.onUpgrade(db, oldVersion, newVersion)
            override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
                room.onDowngrade(db, oldVersion, newVersion)
            override fun onOpen(db: SupportSQLiteDatabase) = room.onOpen(db)
            override fun onCorruption(db: SupportSQLiteDatabase) {
                configuration.name?.let { name ->
                    val stamp = System.currentTimeMillis()
                    for (suffix in listOf("", "-wal")) {
                        val file = context.getDatabasePath(name + suffix)
                        if (file.exists()) file.copyTo(File(file.path + ".broken-$stamp"), overwrite = true)
                    }
                }
                room.onCorruption(db)
            }
        }
        return framework.create(
            SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
                .name(configuration.name).callback(callback).build(),
        )
    }
}

/** @param executor 읽고 쓰는 일을 맡을 스레드. 시험에서 모두 끝났는지 알려고 넘긴다. */
fun openWikiDatabase(context: Context, name: String = "wiki.db", executor: Executor? = null): WikiDatabase =
    Room.databaseBuilder(context, WikiDatabase::class.java, name)
        .openHelperFactory(KeepCorruptFile(context))
        .addCallback(object : RoomDatabase.Callback() {
            // 저장했다고 알린 글은 바로 전원이 꺼져도 남아야 한다.
            override fun onOpen(db: SupportSQLiteDatabase) = db.execSQL("PRAGMA synchronous = FULL")
        })
        .apply { executor?.let(::setQueryExecutor) }
        .build()
