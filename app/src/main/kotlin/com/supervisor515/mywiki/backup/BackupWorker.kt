package com.supervisor515.mywiki.backup

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.supervisor515.mywiki.MyWikiApp
import com.supervisor515.mywiki.core.backup.DriveProblem
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 바뀐 것이 있을 때 인터넷이 이어지면, 그리고 하루에 한 번 앱을 깨워 백업한다. 일은 [Backups]가 한다. */
class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        // 앱의 부품은 주 스레드에서 만든다.
        val backups = withContext(Dispatchers.Main) { (applicationContext as MyWikiApp).container.backups }
        withContext(Dispatchers.Main) { backups.sync() }.join()
        val later = backups.state.value.problem?.kind == DriveProblem.Kind.TEMPORARY && runAttemptCount < 10
        return if (later) Result.retry() else Result.success()
    }

    companion object {
        private const val NAME = "backup"
        private const val SOON = "backup-soon"
        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        /** 앱이 켜져 있으면 [Backups]가 먼저 올리므로, 조금 늦게 깨어나 남은 것만 올린다. */
        fun soon(context: Context) {
            val request = OneTimeWorkRequestBuilder<BackupWorker>().setConstraints(online).setInitialDelay(15, TimeUnit.SECONDS).build()
            WorkManager.getInstance(context).enqueueUniqueWork(SOON, ExistingWorkPolicy.KEEP, request)
        }

        fun schedule(context: Context, on: Boolean) {
            val manager = WorkManager.getInstance(context)
            if (!on) {
                manager.cancelUniqueWork(NAME)
                manager.cancelUniqueWork(SOON)
                return
            }
            val request = PeriodicWorkRequestBuilder<BackupWorker>(24, TimeUnit.HOURS)
                .setConstraints(online).build()
            manager.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
