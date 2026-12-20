package org.animatinee.aniwave

import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

private val ARRAY_RE = Regex("""=\s*\[([^\]]*)]""")

private fun String.hexToBytes(): ByteArray =
    chunked(2).map { it.toInt(16).toByte() }.toByteArray()

object AniwavesCrypto {

    /** Four literal arrays in the player js, in order: key fragments, key
     *  indexes, iv fragments, iv indexes. Key assembles to 32 bytes, iv to 16. */
    fun keyPair(js: String): Pair<ByteArray, ByteArray> {
        val arrays = ARRAY_RE.findAll(js)
            .map { m -> m.groupValues[1].split(",").map { it.trim().trim('"', '\'') } }
            .toList()
        require(arrays.size >= 4) { "key arrays not found in player js" }
        val key = assemble(arrays[0], arrays[1])
        val iv = assemble(arrays[2], arrays[3])
        require(key.length == 64) { "key is ${key.length} hex chars, expected 64" }
        require(iv.length == 32) { "iv is ${iv.length} hex chars, expected 32" }
        return key.hexToBytes() to iv.hexToBytes()
    }

    private fun assemble(frag: List<String>, idx: List<String>) =
        idx.joinToString("") { frag[it.toInt()] }

    fun decrypt(cipherText: ByteArray, key: ByteArray, iv: ByteArray): String {
        val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return String(c.doFinal(cipherText), Charsets.UTF_8)
    }
}
