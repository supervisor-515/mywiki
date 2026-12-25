package com.supervisor515.mywiki.backup

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.supervisor515.mywiki.MyWikiApp
import com.supervisor515.mywiki.core.backup.DriveProblem
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 하루에 한 번 앱을 깨워 백업한다. 일은 [Backups]가 한다. */
class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val backups = (applicationContext as MyWikiApp).container.backups
        withContext(Dispatchers.Main) { backups.runIfDue() }.join()
        val later = backups.state.value.problem?.kind == DriveProblem.Kind.TEMPORARY && runAttemptCount < 5
        return if (later) Result.retry() else Result.success()
    }

    companion object {
        private const val NAME = "backup"

        fun schedule(context: Context, on: Boolean) {
            val manager = WorkManager.getInstance(context)
            if (!on) {
                manager.cancelUniqueWork(NAME)
                return
            }
            val request = PeriodicWorkRequestBuilder<BackupWorker>(24, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            manager.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
