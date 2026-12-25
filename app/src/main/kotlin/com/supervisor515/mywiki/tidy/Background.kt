package com.supervisor515.mywiki.tidy

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.supervisor515.mywiki.MainActivity
import com.supervisor515.mywiki.MyWikiApp
import com.supervisor515.mywiki.R
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 앱이 뒤에 있거나 꺼졌을 때 정리를 이어 가게 한다.
 * 일은 [Tidying]이 하고, 여기서는 끝날 때까지 앱을 깨워 둘 뿐이다. 그래서 언제 취소돼도 하던 일을 잃지 않는다.
 */
class TidyWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        withContext(Dispatchers.Main) { (applicationContext as MyWikiApp).container.tidying.run() }.join()
        return Result.success()
    }

    companion object {
        private const val NAME = "tidy"

        fun schedule(context: Context, delay: Duration?) {
            val manager = WorkManager.getInstance(context)
            if (delay == null) {
                manager.cancelUniqueWork(NAME)
                return
            }
            val request = OneTimeWorkRequestBuilder<TidyWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInitialDelay(delay.inWholeSeconds, TimeUnit.SECONDS)
                .build()
            manager.enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, request)
        }
    }
}

/** 인터넷이 되는지 보고, 다시 되면 알려 준다. */
class Online(context: Context, onBack: () -> Unit) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    val now get() = manager.activeNetwork != null

    init {
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = onBack()
        })
    }
}

/** 앱을 나가 있을 때 정리가 끝났다고 알린다. */
class TidyNotice(private val context: Context) {
    val allowed get() = NotificationManagerCompat.from(context).areNotificationsEnabled()

    @SuppressLint("MissingPermission")
    fun show(memoId: Long, title: String) {
        if (!allowed) return
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.tidy_channel), NotificationManager.IMPORTANCE_DEFAULT),
        )
        val intent = Intent(context, MainActivity::class.java).setAction(ACTION_RESULT).putExtra(EXTRA_MEMO, memoId)
        val open = PendingIntent.getActivity(
            context, memoId.toInt(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_check).setContentTitle(title)
            .setContentIntent(open).setAutoCancel(true).build()
        NotificationManagerCompat.from(context).notify("tidy", memoId.toInt(), notification)
    }

    companion object {
        const val ACTION_RESULT = "com.supervisor515.mywiki.RESULT"
        const val EXTRA_MEMO = "memo"

        /** 메모 대신 이 번호면 전체 정리의 결과다. */
        const val ORGANIZED = -1L
        private const val CHANNEL = "tidy"

        fun needsPermission(context: Context) = android.os.Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    }
}
