package org.animatinee.aniwave

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class AniwavesCryptoTest {

    private val key = hexToBytes("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f")
    private val iv = hexToBytes("000102030405060708090a0b0c0d0e0f")
    private val plaintext = """{"sources":{"file":"https://cdn.example/master.m3u8","label":"Español"}}"""

    // Fixed AES-256-CBC/PKCS7 fixture generated independently with .NET AES.
    private val ciphertext =
        "IJPcuAyj8NtJ2la2VHaCn2sCjIwEfGEcb9AHH4KCcISdvZZAaSTrKzoxoFLFU/qB" +
            "wwADgsiYK7fX7gXsStrnJ+3i13vMJ8WvXqdSKna+Uak="

    @Test
    fun decryptsFixedFixtureAndRoundTrips() {
        assertEquals(32, key.size)
        assertEquals(16, iv.size)
        val decrypted = decryptSources(ciphertext, key, iv)
        assertEquals(plaintext, decrypted)

        val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val encrypted = c.doFinal(decrypted.toByteArray(Charsets.UTF_8))
        assertEquals(ciphertext, Base64.getEncoder().encodeToString(encrypted))
    }

    @Test
    fun acceptsWhitespaceInBase64() {
        val wrapped = " \t" + ciphertext.chunked(32).joinToString("\r\n") + "\n"
        assertEquals(plaintext, decryptSources(wrapped, key, iv))
    }
}
