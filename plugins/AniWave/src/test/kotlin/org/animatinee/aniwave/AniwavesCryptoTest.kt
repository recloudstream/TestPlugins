package org.animatinee.aniwave

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class AniwavesCryptoTest {

    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun roundTrip() {
        val key = hex("0123456789abcdef0123456789abcdef")
        val iv = hex("0123456789abcdef0123456789abcdef")
        val plain = """{"sources":{"file":"https://cdn.example/master.m3u8"}}"""
        val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val enc = c.doFinal(plain.toByteArray())
        assertEquals(plain, AniwavesCrypto.decrypt(enc, key, iv))
    }

    @Test
    fun assemblesFromArrays() {
        fun frags(n: Int) = (0 until n).map { "%02x".format(it) }
        fun idx(n: Int) = (0 until n).map { it.toString() }
        fun arr(xs: List<String>, quote: Boolean) =
            xs.joinToString(",", "[", "]") { if (quote) "\"$it\"" else it }
        val js = buildString {
            append("const r=").append(arr(frags(32), true)).append(";")
            append("const a=").append(arr(idx(32), false)).append(";")
            append("const s=").append(arr(frags(16), true)).append(";")
            append("const t=").append(arr(idx(16), false)).append(";")
        }
        val (k, v) = AniwavesCrypto.keyPair(js)
        assertEquals(32, k.size)
        assertEquals(16, v.size)
        assertEquals("00010203", k.take(4).joinToString("") { "%02x".format(it) })
    }

    @Test
    fun rejectsShortKey() {
        val js = """const r=["81"];const a=[0];const s=["aa"];const t=[0];"""
        assertThrows(IllegalArgumentException::class.java) { AniwavesCrypto.keyPair(js) }
    }
}
