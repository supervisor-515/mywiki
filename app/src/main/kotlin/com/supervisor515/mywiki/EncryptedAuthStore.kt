package com.supervisor515.mywiki

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.supervisor515.mywiki.core.auth.AuthState
import com.supervisor515.mywiki.core.auth.AuthStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileNotFoundException
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** 로그인 정보를 암호화해 저장한다. 키는 폰의 보안 저장소 안에만 있고 앱도 꺼내 볼 수 없다. */
class EncryptedAuthStore(
    file: File,
    private val key: () -> SecretKey = ::keystoreKey,
) : AuthStore {
    private val file = AtomicFile(file)
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun load(): AuthState? = withContext(Dispatchers.IO) {
        try {
            val bytes = file.readFully()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
            json.decodeFromString<AuthState>(String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES)))
        } catch (_: FileNotFoundException) {
            null
        } catch (_: GeneralSecurityException) {
            null // 키가 사라졌으면 풀 방법이 없다. 다시 로그인하면 새로 저장된다.
        } catch (_: IllegalArgumentException) {
            null // 파일이 잘렸거나 형식이 깨짐(SerializationException 포함)
        }
    }

    override suspend fun save(state: AuthState) = withContext(Dispatchers.IO) {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val encrypted = cipher.doFinal(json.encodeToString(state).toByteArray())
        val out = file.startWrite()
        try {
            out.write(cipher.iv)
            out.write(encrypted)
            file.finishWrite(out)
        } catch (e: java.io.IOException) {
            file.failWrite(out)
            throw e
        }
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
        const val IV_BYTES = 12
    }
}

private const val KEY_ALIAS = "auth"

private fun keystoreKey(): SecretKey {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
    val spec = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .build()
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
        init(spec)
        generateKey()
    }
}
