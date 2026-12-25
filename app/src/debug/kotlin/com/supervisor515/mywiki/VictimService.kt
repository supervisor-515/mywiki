package com.supervisor515.mywiki

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.Process
import com.supervisor515.mywiki.core.wiki.place
import com.supervisor515.mywiki.core.wiki.saveMemo
import com.supervisor515.mywiki.data.Draft
import com.supervisor515.mywiki.data.WikiStore
import com.supervisor515.mywiki.data.openWikiDatabase
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.concurrent.thread

/** 죽을 때까지 글을 쓴다. "저장했다"고 알린 글만 [LOG]에 적는다. */
class VictimService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 시험이 여러 번 켜도 한 프로세스에서는 한 번만 쓴다.
        if (writing) return START_NOT_STICKY
        writing = true
        val log = File(filesDir, LOG)
        log.appendText("pid ${Process.myPid()}\n")
        thread {
            runBlocking {
                val store = WikiStore(openWikiDatabase(this@VictimService, DATABASE).dao())
                store.load()
                while (true) {
                    val text = "글 ${store.wiki.value!!.memos.size}"
                    store.saveDraft(Draft.NEW, Draft(text))
                    log.appendText("draft $text\n")
                    store.change(finishDraft = Draft.NEW) { now -> saveMemo(text, emptyList(), now) }
                    log.appendText("memo $text\n")
                    store.change { now -> place(memos.first(), "문서 ${memos.size % 5}", now) }
                    log.appendText("placed $text\n")
                }
            }
        }
        return START_NOT_STICKY
    }

    companion object {
        const val LOG = "victim.log"
        const val DATABASE = "victim.db"
        private var writing = false
    }
}
