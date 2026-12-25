package com.supervisor515.mywiki.github

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.supervisor515.mywiki.MyWikiApp
import com.supervisor515.mywiki.core.github.GitHubProblem
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 매일 밤 10시쯤 앱을 깨워 새 커밋을 가져온다. 일은 [Commits]가 하고, 정리는 이어서 정리 작업이 맡는다. */
class CommitWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val commits = withContext(Dispatchers.Main) { (applicationContext as MyWikiApp).container.commits }
        withContext(Dispatchers.Main) { commits.runIfDue() }.join()
        if (commits.state.value.problem?.kind == GitHubProblem.Kind.TEMPORARY && runAttemptCount < 8) return Result.retry()
        // 늦게 깨어난 날이 있어도 다음 날은 다시 10시에 한다.
        if (commits.state.value.on) schedule(applicationContext, true)
        return Result.success()
    }

    companion object {
        private const val NAME = "commits"

        fun schedule(context: Context, on: Boolean) {
            val manager = WorkManager.getInstance(context)
            if (!on) {
                manager.cancelUniqueWork(NAME)
                return
            }
            val request = PeriodicWorkRequestBuilder<CommitWorker>(24, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setNextScheduleTimeOverride(nextTime(ZonedDateTime.now()).toInstant().toEpochMilli()).build()
            manager.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}
