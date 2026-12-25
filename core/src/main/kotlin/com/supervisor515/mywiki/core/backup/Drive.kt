package com.supervisor515.mywiki.core.backup

import com.supervisor515.mywiki.core.obj
import com.supervisor515.mywiki.core.parseObject
import com.supervisor515.mywiki.core.send
import com.supervisor515.mywiki.core.str
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** @property code 진단에 쓰는 문자열. 개인 정보는 담지 않는다. */
class DriveProblem(val kind: Kind, val code: String) : IOException(code) {
    enum class Kind {
        /** 구글 계정의 허락을 다시 받아야 한다. */
        SIGN_IN,

        /** Google Cloud 설정이 이 앱과 맞지 않는다. */
        NOT_SET_UP,

        /** 드라이브의 저장 공간이 없다. */
        FULL,

        /** 인터넷이나 구글 쪽 문제. 나중에 다시 하면 된다. */
        TEMPORARY,

        /** 올리거나 받은 파일이 원래와 다르다. */
        DAMAGED,
        OTHER,
    }
}

/** @property tags 이 앱이 파일에 붙여 둔 이름표 */
data class DriveFile(val id: String, val name: String, val size: Long, val sha256: String?, val tags: Map<String, String>)

/**
 * 구글 드라이브. 이 앱이 만든 파일만 보고 만들 수 있다(drive.file).
 * @param token 접근 토큰. 거절당한 토큰을 넘기면 새것을 준다. 허락이 없으면 [DriveProblem]을 던진다.
 */
class Drive(
    private val http: OkHttpClient,
    private val base: String = "https://www.googleapis.com",
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val token: suspend (rejected: String?) -> String,
) {
    suspend fun email(): String? =
        call(url("drive/v3/about", "fields" to "user(emailAddress)")) { it.text().obj("user")?.str("emailAddress") }

    /** [kind]로 표시해 둔 파일. 휴지통에 있는 것은 뺀다. */
    suspend fun list(kind: String): List<DriveFile> {
        val files = ArrayList<DriveFile>()
        var page: String? = null
        do {
            val query = listOfNotNull(
                "q" to "trashed = false and appProperties has { key='$KIND' and value='$kind' }",
                "fields" to "nextPageToken,files($FIELDS)", "pageSize" to "1000", page?.let { "pageToken" to it },
            )
            val body = call(url("drive/v3/files", *query.toTypedArray())) { it.text() }
            (body["files"] as? JsonArray)?.mapNotNullTo(files) { (it as? JsonObject)?.toFile() }
            page = body.str("nextPageToken")
        } while (page != null)
        return files
    }

    /** 폴더를 찾고, 없으면 만든다. */
    suspend fun folder(name: String, kind: String, parent: String? = null, was: String? = null): String {
        list(kind).firstOrNull()?.let { found ->
            // 앱 이름이 바뀌기 전에 만든 폴더. 사용자가 직접 지은 이름은 건드리지 않는다.
            if (found.name == was) call(
                url("drive/v3/files/${found.id}", "fields" to "id"),
                { patch(buildJsonObject { put("name", name) }.toString().toRequestBody(JSON)) },
            ) { }
            return found.id
        }
        return call(
            url("drive/v3/files", "fields" to FIELDS),
            { post(metadata(name, kind, parent, emptyMap(), "application/vnd.google-apps.folder").toString().toRequestBody(JSON)) },
        ) { it.text().toFile().id }
    }

    /** 파일을 올리고, 드라이브에 저장된 것이 원래와 같은지 확인한다. 다르면 휴지통에 넣는다. */
    suspend fun upload(file: File, name: String, type: String, kind: String, parent: String, tags: Map<String, String> = emptyMap()): DriveFile {
        val sum = sha256(file)
        val session = call(
            url("upload/drive/v3/files", "uploadType" to "resumable", "fields" to FIELDS),
            {
                header("X-Upload-Content-Type", type)
                post(metadata(name, kind, parent, tags, type).toString().toRequestBody(JSON))
            },
        ) { it.header("Location") } ?: throw DriveProblem(DriveProblem.Kind.OTHER, "no_session")
        // 받은 주소가 구글이 아니면 토큰을 보내지 않는다.
        val target = session.toHttpUrl()
        if (target.host != base.toHttpUrl().host) throw DriveProblem(DriveProblem.Kind.OTHER, "session_host")
        val done = call(target, { put(file.asRequestBody(type.toMediaType())) }) { it.text().toFile() }
        if (done.sha256 != sum || done.size != file.length()) {
            trash(done.id)
            throw DriveProblem(DriveProblem.Kind.DAMAGED, "upload_checksum")
        }
        return done
    }

    /** 파일을 받아 [to]에 쓴다. 받다가 끊기거나 내용이 다르면 [to]를 남기지 않는다. */
    suspend fun download(file: DriveFile, to: File) {
        val partial = File(to.path + ".part")
        try {
            call(url("drive/v3/files/${file.id}", "alt" to "media")) { response ->
                partial.outputStream().use { out ->
                    response.body.byteStream().copyTo(out)
                    out.fd.sync()
                }
            }
            if (file.sha256 != null && sha256(partial) != file.sha256) throw DriveProblem(DriveProblem.Kind.DAMAGED, "download_checksum")
            if (!partial.renameTo(to)) throw IOException("rename")
        } finally {
            partial.delete()
        }
    }

    /** 지우지 않고 휴지통에 넣는다. 구글이 30일 뒤에 지운다. */
    suspend fun trash(id: String) =
        call(url("drive/v3/files/$id", "fields" to "id"), { patch("""{"trashed":true}""".toRequestBody(JSON)) }) { }

    /** 휴지통도 거치지 않고 지운다. 새 백업이 자리를 대신한 것에만 쓴다. */
    suspend fun delete(id: String) = call(url("drive/v3/files/$id"), { delete() }) { }

    private fun metadata(name: String, kind: String, parent: String?, tags: Map<String, String>, type: String) = buildJsonObject {
        put("name", name)
        put("mimeType", type)
        if (parent != null) putJsonArray("parents") { add(JsonPrimitive(parent)) }
        put("appProperties", JsonObject((tags + (KIND to kind)).mapValues { JsonPrimitive(it.value) }))
    }

    private fun url(path: String, vararg query: Pair<String, String>): HttpUrl =
        "$base/$path".toHttpUrl().newBuilder().apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build()

    /** 토큰이 낡았으면 새것으로 한 번 더 한다. */
    private suspend fun <T> call(url: HttpUrl, build: Request.Builder.() -> Unit = {}, read: (Response) -> T): T {
        var rejected: String? = null
        while (true) {
            val current = token(rejected)
            val request = Request.Builder().url(url).header("Authorization", "Bearer $current").apply(build).build()
            try {
                return http.send(request, io) { response ->
                    if (!response.isSuccessful) throw problem(response)
                    read(response)
                }
            } catch (e: DriveProblem) {
                if (e.kind != DriveProblem.Kind.SIGN_IN || rejected != null) throw e
                rejected = current
            } catch (e: IOException) {
                throw DriveProblem(DriveProblem.Kind.TEMPORARY, "network_${e.javaClass.simpleName}")
            }
        }
    }

    private fun Response.text(): JsonObject = parseObject(body.string()) ?: throw DriveProblem(DriveProblem.Kind.TEMPORARY, "not_json")

    companion object {
        const val SCOPE = "https://www.googleapis.com/auth/drive.file"
        internal const val KIND = "mywiki"
        private const val FIELDS = "id,name,size,sha256Checksum,appProperties"
        private val JSON = "application/json; charset=utf-8".toMediaType()

        private fun JsonObject.toFile() = DriveFile(
            str("id").orEmpty(), str("name").orEmpty(), str("size")?.toLongOrNull() ?: 0, str("sha256Checksum"),
            obj("appProperties")?.mapNotNull { (key, value) -> (value as? JsonPrimitive)?.let { key to it.content } }?.toMap().orEmpty(),
        )

        private fun problem(response: Response): DriveProblem {
            val error = parseObject(response.body.string())?.obj("error")
            val reason = ((error?.get("errors") as? JsonArray)?.firstOrNull() as? JsonObject)?.str("reason") ?: error?.str("status")
            val kind = when {
                response.code == 401 -> DriveProblem.Kind.SIGN_IN
                reason == "storageQuotaExceeded" -> DriveProblem.Kind.FULL
                reason == "accessNotConfigured" || reason == "SERVICE_DISABLED" -> DriveProblem.Kind.NOT_SET_UP
                reason == "insufficientPermissions" || reason == "ACCESS_TOKEN_SCOPE_INSUFFICIENT" -> DriveProblem.Kind.SIGN_IN
                response.code == 429 || response.code == 408 || response.code >= 500 || reason in RATE -> DriveProblem.Kind.TEMPORARY
                else -> DriveProblem.Kind.OTHER
            }
            return DriveProblem(kind, "http_${response.code}_${reason?.filter { it.isLetterOrDigit() || it == '_' }?.take(40)}")
        }

        private val RATE = setOf("rateLimitExceeded", "userRateLimitExceeded", "sharingRateLimitExceeded")
    }
}

fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
