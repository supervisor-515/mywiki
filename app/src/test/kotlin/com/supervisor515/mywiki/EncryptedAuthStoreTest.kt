package com.supervisor515.mywiki

import com.supervisor515.mywiki.core.auth.Account
import com.supervisor515.mywiki.core.auth.AuthState
import com.supervisor515.mywiki.core.auth.Tokens
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import javax.crypto.KeyGenerator

/** 폰의 보안 저장소를 쓰는 부분은 에뮬레이터 테스트(SignInOnDeviceTest)에서 확인한다. */
@RunWith(RobolectricTestRunner::class)
class EncryptedAuthStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private val file by lazy { File(folder.root, "auth.bin") }
    private fun newKey() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val key = newKey()
    private val state = AuthState(
        "urn:uuid:1", Account("oaiapp_1", "sub", "me@example.com", listOf("a"), Tokens("ACCESS", "REFRESH", "ID", 5)),
    )

    @Test fun `저장한 값을 그대로 읽고 파일에는 드러나지 않는다`() = runBlocking {
        val store = EncryptedAuthStore(file) { key }
        assertNull(store.load())
        store.save(state)
        assertEquals(state, EncryptedAuthStore(file) { key }.load())
        val raw = String(file.readBytes(), Charsets.ISO_8859_1)
        listOf("ACCESS", "REFRESH", "me@example.com", "oaiapp_1").forEach { assertFalse(raw.contains(it)) }
    }

    @Test fun `파일이 깨지거나 키가 사라지면 로그아웃 상태로 시작한다`() = runBlocking {
        EncryptedAuthStore(file) { key }.save(state)
        assertNull(EncryptedAuthStore(file, ::newKey).load())
        val bytes = file.readBytes()
        for (size in listOf(0, 5, 12, 20, bytes.size - 1)) {
            file.writeBytes(bytes.copyOf(size))
            assertNull("$size", EncryptedAuthStore(file) { key }.load())
        }
    }
}
