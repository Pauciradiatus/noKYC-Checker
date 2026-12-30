package de.nokyc.checker.crypto

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

object ChaCha20 {
    fun xor(key: ByteArray, nonce: ByteArray, data: ByteArray): ByteArray {
        val st = IntArray(16)
        st[0] = 0x61707865; st[1] = 0x3320646e; st[2] = 0x79622d32; st[3] = 0x6b206574
        fun int(b: ByteArray, o: Int) = (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8) or
            ((b[o + 2].toInt() and 0xff) shl 16) or ((b[o + 3].toInt() and 0xff) shl 24)
        for (i in 0 until 8) st[4 + i] = int(key, i * 4)
        for (i in 0 until 3) st[13 + i] = int(nonce, i * 4)
        val out = ByteArray(data.size)
        val w = IntArray(16)
        fun qr(a: Int, b: Int, c: Int, d: Int) {
            w[a] += w[b]; w[d] = Integer.rotateLeft(w[d] xor w[a], 16)
            w[c] += w[d]; w[b] = Integer.rotateLeft(w[b] xor w[c], 12)
            w[a] += w[b]; w[d] = Integer.rotateLeft(w[d] xor w[a], 8)
            w[c] += w[d]; w[b] = Integer.rotateLeft(w[b] xor w[c], 7)
        }
        var off = 0
        while (off < data.size) {
            System.arraycopy(st, 0, w, 0, 16)
            for (i in 0 until 10) {
                qr(0, 4, 8, 12); qr(1, 5, 9, 13); qr(2, 6, 10, 14); qr(3, 7, 11, 15)
                qr(0, 5, 10, 15); qr(1, 6, 11, 12); qr(2, 7, 8, 13); qr(3, 4, 9, 14)
            }
            for (i in 0 until minOf(64, data.size - off)) {
                val ks = (w[i / 4] + st[i / 4]) ushr (8 * (i % 4))
                out[off + i] = (data[off + i].toInt() xor ks).toByte()
            }
            st[12]++
            off += 64
        }
        return out
    }
}

object Nip44 {
    fun conversationKey(secret: ByteArray, pub: ByteArray): ByteArray =
        Hashes.hmacSha256("nip44-v2".toByteArray(), Secp256k1.sharedX(secret, pub))

    private fun paddedLen(len: Int): Int {
        if (len <= 32) return 32
        val nextPower = 1 shl (32 - Integer.numberOfLeadingZeros(len - 1))
        val chunk = if (nextPower <= 256) 32 else nextPower / 8
        return chunk * ((len - 1) / chunk + 1)
    }

    fun encrypt(text: String, convKey: ByteArray, nonce: ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }): String {
        val raw = text.toByteArray()
        require(raw.size in 1..65535) { "Nachricht zu lang" }
        val padded = ByteArray(2 + paddedLen(raw.size))
        padded[0] = (raw.size ushr 8).toByte()
        padded[1] = raw.size.toByte()
        System.arraycopy(raw, 0, padded, 2, raw.size)
        val keys = Hashes.hkdfExpand(convKey, nonce, 76)
        val ct = ChaCha20.xor(keys.copyOfRange(0, 32), keys.copyOfRange(32, 44), padded)
        val mac = Hashes.hmacSha256(keys.copyOfRange(44, 76), nonce, ct)
        return Base64.getEncoder().encodeToString(byteArrayOf(2) + nonce + ct + mac)
    }
}

object Nip04 {
    fun encrypt(text: String, secret: ByteArray, pub: ByteArray): String {
        val iv = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(Secp256k1.sharedX(secret, pub), "AES"), IvParameterSpec(iv))
        val e = Base64.getEncoder()
        return e.encodeToString(c.doFinal(text.toByteArray())) + "?iv=" + e.encodeToString(iv)
    }
}
