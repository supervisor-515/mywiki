package com.supervisor515.mywiki.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

internal val json = Json { ignoreUnknownKeys = true }

internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

/** 응답 본문이 JSON 객체가 아니면 null. 오류 응답은 형식을 보장하지 않는다. */
internal fun parseObject(text: String): JsonObject? =
    runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()

/** 요청을 보내고 [block]에서 응답을 끝까지 읽는다. 코루틴이 취소되면 연결도 끊는다. */
internal suspend fun <T> OkHttpClient.send(
    request: Request,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    block: (Response) -> T,
): T = coroutineScope {
    val call = newCall(request)
    // execute()는 취소를 모르므로, 취소되면 옆에서 연결을 끊어 준다.
    val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            call.cancel()
        }
    }
    try {
        withContext(dispatcher) { call.execute().use(block) }
    } catch (e: IOException) {
        currentCoroutineContext().ensureActive()
        throw e
    } finally {
        watcher.cancel()
    }
}
