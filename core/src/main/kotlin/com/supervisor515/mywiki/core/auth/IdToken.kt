package com.supervisor515.mywiki.core.auth

import com.supervisor515.mywiki.core.parseObject
import com.supervisor515.mywiki.core.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.math.BigInteger
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Base64

internal class Identity(val subject: String, val email: String?)

/** OpenAI 문서대로 RS256만 받는다. 토큰 머리말이 고른 알고리즘은 믿지 않는다. */
internal fun verifyIdToken(
    token: String,
    jwks: JsonObject,
    issuer: String,
    clientId: String,
    nonce: String,
    nowSeconds: Long,
): Identity {
    fun reject(why: String): Nothing =
        throw AuthException(AuthFailure.INVALID_RESPONSE, "id_token_$why")

    val parts = token.split('.')
    if (parts.size != 3) reject("format")
    val header = decode(parts[0])?.let { parseObject(String(it)) } ?: reject("format")
    val claims = decode(parts[1])?.let { parseObject(String(it)) } ?: reject("format")
    val signature = decode(parts[2]) ?: reject("format")

    if (header.str("alg") != "RS256") reject("alg")
    val kid = header.str("kid") ?: reject("kid")
    val key = (jwks["keys"] as? JsonArray).orEmpty()
        .filterIsInstance<JsonObject>()
        .singleOrNull {
            it.str("kid") == kid && it.str("kty") == "RSA" &&
                (it.str("alg") ?: "RS256") == "RS256" && (it.str("use") ?: "sig") == "sig"
        } ?: reject("kid")

    val valid = try {
        val n = BigInteger(1, decode(key.str("n").orEmpty()) ?: reject("key"))
        val e = BigInteger(1, decode(key.str("e").orEmpty()) ?: reject("key"))
        Signature.getInstance("SHA256withRSA").run {
            initVerify(KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(n, e)))
            update("${parts[0]}.${parts[1]}".toByteArray())
            verify(signature)
        }
    } catch (_: GeneralSecurityException) {
        false
    }
    if (!valid) reject("signature")

    if (claims.str("iss") != issuer) reject("iss")
    val audience = when (val aud = claims["aud"]) {
        is JsonPrimitive -> listOf(aud.contentOrNull)
        is JsonArray -> aud.map { (it as? JsonPrimitive)?.contentOrNull }
        else -> emptyList()
    }
    if (clientId !in audience) reject("aud")
    val expires = claims.str("exp")?.toDoubleOrNull() ?: reject("exp")
    if (expires + CLOCK_SKEW_SECONDS < nowSeconds) reject("exp")
    if (!sameSecret(claims.str("nonce").orEmpty(), nonce)) reject("nonce")
    val subject = claims.str("sub")?.takeIf { it.isNotBlank() } ?: reject("sub")
    return Identity(subject, claims.str("email"))
}

/** 폰 시계가 조금 어긋난 정도는 받아들인다. */
private const val CLOCK_SKEW_SECONDS = 60

private fun decode(part: String): ByteArray? =
    runCatching { Base64.getUrlDecoder().decode(part) }.getOrNull()

internal fun sameSecret(a: String, b: String): Boolean =
    MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

internal fun base64Url(bytes: ByteArray): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
