package com.supervisor515.mywiki.core.ai

import com.supervisor515.mywiki.core.auth.ChatGptAuth
import com.supervisor515.mywiki.core.obj
import com.supervisor515.mywiki.core.parseObject
import com.supervisor515.mywiki.core.send
import com.supervisor515.mywiki.core.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException

data class Model(val slug: String, val name: String)

data class Usage(val input: Int, val cachedInput: Int, val output: Int, val reasoning: Int) {
    val total: Int get() = input + output
}

/** @property links 웹 검색으로 답했을 때, 글의 어디가 어느 주소에서 왔는지 */
data class Answer(val text: String, val usage: Usage?, val links: List<WebLink> = emptyList())

/** @property end 출처를 붙일 자리 */
data class WebLink(val end: Int, val title: String, val url: String)

enum class AiFailure {
    /** 사용 한도. 언제 풀리는지는 알 수 없으므로 추측해서 보여 주지 않는다. */
    USAGE_LIMIT,

    /** 이 계정이나 지역에서는 쓸 수 없음. 다시 시도해도 같다. */
    NOT_ALLOWED,

    /** 로그인 확인에 실패함 */
    UNAUTHORIZED,

    /** 잠시 뒤 다시 시도하면 될 수 있음 */
    TEMPORARY,

    /** 요청이 잘못됨. 앱을 고쳐야 한다. */
    BAD_REQUEST,

    /** 답변이 끝까지 오지 않음 */
    INCOMPLETE,
}

class AiException(
    val failure: AiFailure,
    val code: String,
    val requestId: String? = null,
    cause: Throwable? = null,
) : Exception("$failure ($code)", cause)

/** 사용자의 ChatGPT 요금제로 Responses API를 부른다. */
class ChatGptClient(
    private val http: OkHttpClient,
    private val auth: ChatGptAuth,
    private val baseUrl: String = "https://api.openai.com/v1",
) {
    suspend fun models(): List<Model> = authorized("models", { get() }) { response ->
        val body = response.body.string()
        val models = parseObject(body)?.get("models") as? JsonArray
            ?: throw AiException(AiFailure.TEMPORARY, "models_format", response.requestId())
        models.filterIsInstance<JsonObject>()
            .filter { it.str("visibility") == "list" }
            .mapNotNull { m -> m.str("slug")?.let { Model(it, m.str("display_name") ?: it) } }
    }

    /**
     * @param schema 있으면 답을 이 JSON 형식에 맞추게 한다. 모델이 이 기능을 받지 않으면 형식 없이 다시 보낸다.
     * @param search 웹 검색을 쓰게 한다.
     * @param onText 지금까지 받은 전체 글. 통신 스레드에서 불린다.
     * @return `response.completed`까지 받은 온전한 답변. 중간에 끊기면 예외를 던진다.
     */
    suspend fun ask(
        model: String,
        instructions: String,
        input: String,
        schema: JsonObject? = null,
        search: Boolean = false,
        onText: (String) -> Unit = {},
    ): Answer {
        suspend fun send(schema: JsonObject?): Answer {
            val body = request(model, instructions, input, schema, search).toString().toRequestBody("application/json".toMediaType())
            return authorized("responses", { post(body) }) { readStream(it, onText) }
        }
        return try {
            send(schema)
        } catch (e: AiException) {
            if (schema == null || e.failure != AiFailure.BAD_REQUEST) throw e
            send(null)
        }
    }

    private fun request(model: String, instructions: String, input: String, schema: JsonObject?, search: Boolean) = buildJsonObject {
        put("model", model)
        put("instructions", if (schema == null) instructions else "$instructions\n\n답은 정해진 JSON 형식으로만 쓴다.\n$schema")
        putJsonArray("input") {
            addJsonObject {
                put("role", "user")
                put("content", input)
            }
        }
        if (schema != null) putJsonObject("text") {
            putJsonObject("format") {
                put("type", "json_schema")
                put("name", "answer")
                put("strict", true)
                put("schema", schema)
            }
        }
        if (search) putJsonArray("tools") { addJsonObject { put("type", "web_search") } }
        put("store", false)
        put("stream", true)
    }

    private fun readStream(response: Response, onText: (String) -> Unit): Answer {
        val text = StringBuilder()
        val source = response.body.source()
        val data = StringBuilder()
        val links = ArrayList<WebLink>()
        // 출처의 자리는 글 조각마다 따로 센다.
        val starts = HashMap<String, Int>()
        fun JsonObject.part() = str("item_id") + "/" + str("content_index")
        while (true) {
            val line = source.readUtf8Line()
            if (line != null && line.startsWith("data:")) {
                if (data.isNotEmpty()) data.append('\n')
                data.append(line.removePrefix("data:").removePrefix(" "))
            }
            if (line.isNullOrEmpty() && data.isNotEmpty()) {
                val event = parseObject(data.toString())
                data.clear()
                when (event?.str("type")) {
                    "response.output_text.annotation.added" -> event.obj("annotation")?.takeIf { it.str("type") == "url_citation" }?.let { a ->
                        val end = (starts[event.part()] ?: 0) + (a.str("end_index")?.toIntOrNull() ?: 0)
                        a.str("url")?.let { links += WebLink(end, a.str("title").orEmpty(), it) }
                    }
                    "response.output_text.delta" -> {
                        starts.putIfAbsent(event.part(), text.length)
                        text.append(event.str("delta").orEmpty())
                        onText(text.toString())
                    }
                    "response.completed" -> return Answer(text.toString(), event.usage(), links)
                    "response.incomplete" -> throw AiException(
                        AiFailure.INCOMPLETE,
                        event.obj("response")?.obj("incomplete_details")?.str("reason") ?: "incomplete",
                        response.requestId(),
                    )
                    "response.failed" ->
                        throw failure(response, event.obj("response")?.obj("error"), status = null)
                    "error" -> throw failure(response, event.obj("error") ?: event, status = null)
                }
            }
            if (line == null) throw AiException(AiFailure.INCOMPLETE, "stream_ended", response.requestId())
        }
    }

    private suspend fun <T> authorized(
        path: String,
        method: Request.Builder.() -> Request.Builder,
        read: (Response) -> T,
    ): T {
        val token = auth.accessToken()
        return try {
            call(path, token, method, read)
        } catch (e: AiException) {
            if (e.failure != AiFailure.UNAUTHORIZED) throw e
            // 시계가 틀렸거나 토큰이 일찍 만료됐을 수 있으니 한 번만 갱신해 다시 보낸다.
            call(path, auth.accessToken(rejected = token), method, read)
        }
    }

    private suspend fun <T> call(
        path: String,
        token: String,
        method: Request.Builder.() -> Request.Builder,
        read: (Response) -> T,
    ): T {
        val request = Request.Builder()
            .url("$baseUrl/$path")
            .header("Authorization", "Bearer $token")
            .method()
            .build()
        return try {
            http.send(request) { response ->
                if (response.code != 200) {
                    val body = parseObject(response.body.string())
                    throw failure(response, body?.obj("error"), response.code)
                }
                read(response)
            }
        } catch (e: IOException) {
            throw AiException(AiFailure.TEMPORARY, e.javaClass.simpleName, cause = e)
        }
    }

    private fun failure(response: Response, error: JsonObject?, status: Int?): AiException {
        val code = error?.str("code")
        val kind = when (code) {
            "subscription_sharing_usage_limit_exceeded" -> AiFailure.USAGE_LIMIT
            "subscription_sharing_usage_unavailable",
            "subscription_sharing_user_unavailable" -> AiFailure.TEMPORARY
            "subscription_sharing_user_not_eligible",
            "subscription_sharing_route_not_supported",
            "chatpass_v2_scope_not_authorized",
            "chatpass_v2_invalid_authorization_context" -> AiFailure.NOT_ALLOWED
            "subscription_sharing_unsupported_capability" -> AiFailure.BAD_REQUEST
            "subscription_sharing_invalid_user" -> AiFailure.UNAUTHORIZED
            else -> when (status) {
                401 -> AiFailure.UNAUTHORIZED
                403 -> AiFailure.NOT_ALLOWED
                400, 404, 413, 422 -> AiFailure.BAD_REQUEST
                else -> AiFailure.TEMPORARY
            }
        }
        val label = listOfNotNull(code ?: status?.let { "http_$it" } ?: "unknown", error?.str("param"))
        return AiException(kind, label.joinToString(" "), response.requestId())
    }

    private fun Response.requestId(): String? = header("x-request-id")

    private fun JsonObject.usage(): Usage? = obj("response")?.obj("usage")?.let {
        fun JsonObject?.int(key: String) = this?.str(key)?.toIntOrNull() ?: 0
        Usage(
            input = it.int("input_tokens"),
            cachedInput = it.obj("input_tokens_details").int("cached_tokens"),
            output = it.int("output_tokens"),
            reasoning = it.obj("output_tokens_details").int("reasoning_tokens"),
        )
    }
}
