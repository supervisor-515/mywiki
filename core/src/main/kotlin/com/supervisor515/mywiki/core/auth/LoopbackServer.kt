package com.supervisor515.mywiki.core.auth

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * 브라우저가 로그인 결과를 돌려줄 주소를 잠시 연다. 이 폰 안에서만 접속할 수 있다.
 *
 * 다른 앱이 엉뚱한 요청을 보내도 [isExpected]를 통과한 요청이 올 때까지 계속 기다린다.
 */
class LoopbackServer(private val donePage: String) : Closeable {
    private val socket = ServerSocket(0, 8, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val result = CompletableDeferred<HttpUrl>()

    val redirectUri = "http://127.0.0.1:${socket.localPort}$PATH"

    suspend fun await(isExpected: (HttpUrl) -> Boolean): HttpUrl {
        scope.launch {
            while (isActive) {
                val client = try {
                    socket.accept()
                } catch (e: IOException) {
                    result.completeExceptionally(e)
                    break
                }
                // 브라우저가 미리 열어 두는 빈 연결에 막히지 않도록 연결마다 따로 처리한다.
                launch { runCatching { client.use { handle(it, isExpected) } } }
            }
        }
        return result.await()
    }

    private fun handle(client: Socket, isExpected: (HttpUrl) -> Boolean) {
        client.soTimeout = READ_TIMEOUT_MILLIS
        val requestLine = readLine(client) ?: return
        val (method, target) = requestLine.split(' ').takeIf { it.size == 3 } ?: return
        val url = "http://127.0.0.1$target".toHttpUrlOrNull()
        val accepted = method == "GET" && url != null && url.encodedPath == PATH && isExpected(url)

        val body = (if (accepted) donePage else "Not found").toByteArray()
        val head = buildString {
            append(if (accepted) "HTTP/1.1 200 OK\r\n" else "HTTP/1.1 404 Not Found\r\n")
            append("Content-Type: text/html; charset=utf-8\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("Referrer-Policy: no-referrer\r\n")
            append("Connection: close\r\n\r\n")
        }
        try {
            client.getOutputStream().run {
                write(head.toByteArray())
                write(body)
                flush()
            }
        } finally {
            if (accepted) result.complete(url)
        }
    }

    private fun readLine(client: Socket): String? {
        val input = client.getInputStream().buffered()
        val line = StringBuilder()
        while (line.length < MAX_LINE) {
            when (val c = input.read()) {
                -1 -> return null
                '\n'.code -> {
                    // 남은 머리말을 읽지 않고 닫으면 브라우저가 연결 끊김으로 볼 수 있다.
                    drainHeaders(input)
                    return line.toString().trimEnd('\r')
                }
                else -> line.append(c.toChar())
            }
        }
        return null
    }

    private fun drainHeaders(input: java.io.InputStream) {
        var newlines = 1
        repeat(MAX_HEADERS) {
            when (input.read()) {
                -1 -> return
                '\n'.code -> if (++newlines == 2) return
                '\r'.code -> Unit
                else -> newlines = 0
            }
        }
    }

    override fun close() {
        socket.close()
        scope.cancel()
    }

    private companion object {
        const val PATH = "/auth/callback"
        const val READ_TIMEOUT_MILLIS = 10_000
        const val MAX_LINE = 16_384
        const val MAX_HEADERS = 65_536
    }
}
