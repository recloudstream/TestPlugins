package org.animatinee.aniwave

import okio.ByteString.Companion.decodeBase64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

fun decryptSources(enc: String, key: ByteArray, iv: ByteArray): String {
    val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
    c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
    val ciphertext = requireNotNull(enc.decodeBase64()) { "Invalid Base64 ciphertext" }
    return String(c.doFinal(ciphertext.toByteArray()), Charsets.UTF_8)
}

fun hexToBytes(h: String): ByteArray =
    h.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
