package com.supervisor515.mywiki.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okio.Buffer
import okio.ByteString.Companion.toByteString
import java.net.InetAddress

/** 이 앱이 쓰는 만큼만 흉내 낸 구글 드라이브 */
class FakeDrive : AutoCloseable {
    class Item(val id: String, var meta: JsonObject, var bytes: ByteArray, var trashed: Boolean = false) {
        /** 올렸을 때의 검사합. 나중에 [bytes]를 바꾸면 보관하다가 망가진 것이 된다. */
        val sum = bytes.toByteString().sha256().hex()
        val name get() = meta.getValue("name").jsonPrimitive.content
        val tags get() = meta.getValue("appProperties").jsonObject.mapValues { it.value.jsonPrimitive.content }
        val parent get() = (meta["parents"] as? JsonArray)?.first()?.jsonPrimitive?.content
    }

    private val server = MockWebServer()
    val url get() = server.url("/").toString().removeSuffix("/")

    val items = LinkedHashMap<String, Item>()
    fun live(kind: String) = items.values.filter { it.tags["mywiki"] == kind && !it.trashed && items[it.parent]?.trashed != true }

    /** 지금 받아 주는 토큰 */
    var token = "token-1"

    /** 먼저 물어보고, null이 아니면 그대로 답한다. */
    var before: (RecordedRequest) -> MockResponse? = { null }

    /** 저장하면서 내용을 망가뜨린다. */
    var damage: (ByteArray) -> ByteArray = { it }
    var pageSize = 1000

    private val sessions = HashMap<String, JsonObject>()
    private var last = 0

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = before(request) ?: route(request)
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    override fun close() = server.close()

    @Synchronized
    private fun route(request: RecordedRequest): MockResponse {
        if (request.headers["Authorization"] != "Bearer $token") return error(401, "authError")
        val url = request.url
        val id = url.pathSegments.last()
        val body = request.body
        return when {
            url.encodedPath == "/drive/v3/about" -> json("""{"user":{"emailAddress":"tester@example.com"}}""")
            url.encodedPath == "/drive/v3/files" && request.method == "GET" -> list(url.queryParameter("q")!!, url.queryParameter("pageToken")?.toInt() ?: 0)
            url.encodedPath == "/drive/v3/files" -> json(add(Json.parseToJsonElement(body!!.utf8()).jsonObject, ByteArray(0)).describe())
            url.encodedPath == "/upload/drive/v3/files" && request.method == "POST" -> {
                val session = "s${++last}"
                sessions[session] = Json.parseToJsonElement(body!!.utf8()).jsonObject
                MockResponse.Builder().addHeader("Location", "${this.url}/upload/drive/v3/files?upload_id=$session").build()
            }
            url.encodedPath == "/upload/drive/v3/files" -> {
                val meta = sessions.remove(url.queryParameter("upload_id")) ?: return error(404, "notFound")
                json(add(meta, damage(body!!.toByteArray())).describe())
            }
            items[id] == null -> error(404, "notFound")
            request.method == "DELETE" -> {
                items.remove(id)
                MockResponse.Builder().code(204).build()
            }
            request.method == "PATCH" -> {
                val change = Json.parseToJsonElement(body!!.utf8()).jsonObject
                val item = items.getValue(id)
                change["trashed"]?.let { item.trashed = it.jsonPrimitive.content == "true" }
                change["name"]?.let { item.meta = JsonObject(item.meta + ("name" to it)) }
                json("""{"id":"$id"}""")
            }
            else -> MockResponse.Builder().body(Buffer().write(items.getValue(id).bytes)).build()
        }
    }

    private fun add(meta: JsonObject, bytes: ByteArray) = Item("f${++last}", meta, bytes).also { items[it.id] = it }

    private fun list(query: String, from: Int): MockResponse {
        val kind = Regex("value='([^']*)'").find(query)!!.groupValues[1]
        val found = live(kind)
        val more = if (found.size > from + pageSize) ""","nextPageToken":"${from + pageSize}"""" else ""
        return json("""{"files":[${found.drop(from).take(pageSize).joinToString { it.describe() }}]$more}""")
    }

    private fun Item.describe() = buildJsonObject {
        put("id", id)
        put("name", name)
        put("size", bytes.size.toString())
        put("sha256Checksum", sum)
        put("appProperties", JsonObject(tags.mapValues { JsonPrimitive(it.value) }))
    }.toString()

    companion object {
        fun json(text: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(text).build()
        fun error(status: Int, reason: String) =
            MockResponse.Builder().code(status).body("""{"error":{"code":$status,"errors":[{"reason":"$reason"}]}}""").build()

        /** 응답을 보내다가 끊는다. */
        fun cut(bytes: ByteArray) = MockResponse.Builder().body(Buffer().write(bytes)).onResponseBody(SocketEffect.ShutdownConnection).build()
    }
}
