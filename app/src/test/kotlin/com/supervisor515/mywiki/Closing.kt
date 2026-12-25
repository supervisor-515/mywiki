package com.supervisor515.mywiki

import android.os.Looper
import com.supervisor515.mywiki.data.WikiDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import org.junit.rules.ExternalResource
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 화면이 닫힌 뒤, 하던 읽기와 쓰기가 모두 끝나면 데이터베이스를 닫는다.
 * 먼저 닫으면 남은 일이 닫힌 데이터베이스를 건드리고, 그 오류가 다음 시험의 실패로 나온다.
 */
class Closing(private val scope: CoroutineScope, private val database: () -> WikiDatabase) : ExternalResource() {
    /** 데이터베이스를 열 때 넘긴다. */
    val executor = Executors.newFixedThreadPool(4)

    override fun after() {
        scope.cancel()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!scope.coroutineContext.job.isCompleted) {
            check(System.nanoTime() < deadline) { "하던 일이 끝나지 않는다" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
        executor.shutdown()
        check(executor.awaitTermination(10, TimeUnit.SECONDS)) { "읽거나 쓰던 일이 끝나지 않는다" }
        database().close()
    }
}
