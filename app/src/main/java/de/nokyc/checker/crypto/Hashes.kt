package de.nokyc.checker.crypto

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

fun ByteArray.hex(): String {
    val sb = StringBuilder(size * 2)
    for (b in this) {
        val v = b.toInt() and 0xff
        sb.append("0123456789abcdef"[v ushr 4]).append("0123456789abcdef"[v and 15])
    }
    return sb.toString()
}

fun String.unhex(): ByteArray {
    require(length % 2 == 0) { "Ungerade Hex-Länge" }
    return ByteArray(length / 2) {
        val hi = Character.digit(this[it * 2], 16)
        val lo = Character.digit(this[it * 2 + 1], 16)
        require(hi >= 0 && lo >= 0) { "Ungültige Hex-Zeichen" }
        ((hi shl 4) or lo).toByte()
    }
}

object Hashes {
    fun sha256(vararg parts: ByteArray): ByteArray {
        val d = MessageDigest.getInstance("SHA-256")
        for (p in parts) d.update(p)
        return d.digest()
    }

    fun sha512(vararg parts: ByteArray): ByteArray {
        val d = MessageDigest.getInstance("SHA-512")
        for (p in parts) d.update(p)
        return d.digest()
    }

    fun hmacSha256(key: ByteArray, vararg parts: ByteArray): ByteArray {
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(key, "HmacSHA256"))
        for (p in parts) m.update(p)
        return m.doFinal()
    }

    fun hkdfExpand(prk: ByteArray, info: ByteArray, length: Int): ByteArray {
        val out = ByteArray(length)
        var t = ByteArray(0)
        var pos = 0
        var i = 1
        while (pos < length) {
            t = hmacSha256(prk, t, info, byteArrayOf(i.toByte()))
            val n = minOf(t.size, length - pos)
            System.arraycopy(t, 0, out, pos, n)
            pos += n
            i++
        }
        return out
    }

    /** RIPEMD-160; fehlt in den Android-Standardprovidern. */
    fun ripemd160(input: ByteArray): ByteArray {
        val r1 = intArrayOf(
            0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 7, 4, 13, 1, 10, 6, 15, 3, 12, 0, 9, 5, 2, 14, 11, 8,
            3, 10, 14, 4, 9, 15, 8, 1, 2, 7, 0, 6, 13, 11, 5, 12, 1, 9, 11, 10, 0, 8, 12, 4, 13, 3, 7, 15, 14, 5, 6, 2,
            4, 0, 5, 9, 7, 12, 2, 10, 14, 1, 3, 8, 11, 6, 15, 13)
        val r2 = intArrayOf(
            5, 14, 7, 0, 9, 2, 11, 4, 13, 6, 15, 8, 1, 10, 3, 12, 6, 11, 3, 7, 0, 13, 5, 10, 14, 15, 8, 12, 4, 9, 1, 2,
            15, 5, 1, 3, 7, 14, 6, 9, 11, 8, 12, 2, 10, 0, 4, 13, 8, 6, 4, 1, 3, 11, 15, 0, 5, 12, 2, 13, 9, 7, 10, 14,
            12, 15, 10, 4, 1, 5, 8, 7, 6, 2, 13, 14, 0, 3, 9, 11)
        val s1 = intArrayOf(
            11, 14, 15, 12, 5, 8, 7, 9, 11, 13, 14, 15, 6, 7, 9, 8, 7, 6, 8, 13, 11, 9, 7, 15, 7, 12, 15, 9, 11, 7, 13, 12,
            11, 13, 6, 7, 14, 9, 13, 15, 14, 8, 13, 6, 5, 12, 7, 5, 11, 12, 14, 15, 14, 15, 9, 8, 9, 14, 5, 6, 8, 6, 5, 12,
            9, 15, 5, 11, 6, 8, 13, 12, 5, 12, 13, 14, 11, 8, 5, 6)
        val s2 = intArrayOf(
            8, 9, 9, 11, 13, 15, 15, 5, 7, 7, 8, 11, 14, 14, 12, 6, 9, 13, 15, 7, 12, 8, 9, 11, 7, 7, 12, 7, 6, 15, 13, 11,
            9, 7, 15, 11, 8, 6, 6, 14, 12, 13, 5, 14, 13, 13, 7, 5, 15, 5, 8, 11, 14, 14, 6, 14, 6, 9, 12, 9, 12, 5, 15, 8,
            8, 5, 12, 9, 12, 5, 14, 6, 8, 13, 6, 5, 15, 13, 11, 11)
        val k1 = intArrayOf(0, 0x5A827999, 0x6ED9EBA1, 0x8F1BBCDC.toInt(), 0xA953FD4E.toInt())
        val k2 = intArrayOf(0x50A28BE6, 0x5C4DD124, 0x6D703EF3, 0x7A6D76E9, 0)
        fun f(j: Int, x: Int, y: Int, z: Int): Int = when (j) {
            0 -> x xor y xor z
            1 -> (x and y) or (x.inv() and z)
            2 -> (x or y.inv()) xor z
            3 -> (x and z) or (y and z.inv())
            else -> x xor (y or z.inv())
        }
        val padLen = ((55 - input.size % 64) + 64) % 64 + 1
        val msg = ByteArray(input.size + padLen + 8)
        System.arraycopy(input, 0, msg, 0, input.size)
        msg[input.size] = 0x80.toByte()
        val bits = input.size.toLong() * 8
        for (i in 0 until 8) msg[msg.size - 8 + i] = (bits ushr (8 * i)).toByte()
        var h0 = 0x67452301
        var h1 = 0xEFCDAB89.toInt()
        var h2 = 0x98BADCFE.toInt()
        var h3 = 0x10325476
        var h4 = 0xC3D2E1F0.toInt()
        val x = IntArray(16)
        for (off in msg.indices step 64) {
            for (i in 0 until 16) {
                val p = off + i * 4
                x[i] = (msg[p].toInt() and 0xff) or ((msg[p + 1].toInt() and 0xff) shl 8) or
                    ((msg[p + 2].toInt() and 0xff) shl 16) or ((msg[p + 3].toInt() and 0xff) shl 24)
            }
            var a = h0; var b = h1; var c = h2; var d = h3; var e = h4
            var aa = h0; var bb = h1; var cc = h2; var dd = h3; var ee = h4
            for (j in 0 until 80) {
                val g = j / 16
                var t = Integer.rotateLeft(a + f(g, b, c, d) + x[r1[j]] + k1[g], s1[j]) + e
                a = e; e = d; d = Integer.rotateLeft(c, 10); c = b; b = t
                t = Integer.rotateLeft(aa + f(4 - g, bb, cc, dd) + x[r2[j]] + k2[g], s2[j]) + ee
                aa = ee; ee = dd; dd = Integer.rotateLeft(cc, 10); cc = bb; bb = t
            }
            val t = h1 + c + dd
            h1 = h2 + d + ee; h2 = h3 + e + aa; h3 = h4 + a + bb; h4 = h0 + b + cc; h0 = t
        }
        val out = ByteArray(20)
        val hs = intArrayOf(h0, h1, h2, h3, h4)
        for (i in 0 until 20) out[i] = (hs[i / 4] ushr (8 * (i % 4))).toByte()
        return out
    }

    /** SHA3-256 (nur für die Prüfsumme von Onion-Adressen). */
    fun sha3_256(input: ByteArray): ByteArray {
        val rate = 136
        val padded = ByteArray((input.size / rate + 1) * rate)
        System.arraycopy(input, 0, padded, 0, input.size)
        padded[input.size] = (padded[input.size].toInt() xor 0x06).toByte()
        padded[padded.size - 1] = (padded[padded.size - 1].toInt() xor 0x80).toByte()
        val s = LongArray(25)
        for (off in padded.indices step rate) {
            for (i in 0 until rate / 8) {
                var v = 0L
                for (j in 0 until 8) v = v or ((padded[off + i * 8 + j].toLong() and 0xff) shl (8 * j))
                s[i] = s[i] xor v
            }
            keccakF(s)
        }
        return ByteArray(32) { (s[it / 8] ushr (8 * (it % 8))).toByte() }
    }

    private fun keccakF(a: LongArray) {
        val rot = intArrayOf(1, 3, 6, 10, 15, 21, 28, 36, 45, 55, 2, 14, 27, 41, 56, 8, 25, 43, 62, 18, 39, 61, 20, 44)
        val pil = intArrayOf(10, 7, 11, 17, 18, 3, 5, 16, 8, 21, 24, 4, 15, 23, 19, 13, 12, 2, 20, 14, 22, 9, 6, 1)
        var lfsr = 1
        val c = LongArray(5)
        for (round in 0 until 24) {
            for (i in 0 until 5) c[i] = a[i] xor a[i + 5] xor a[i + 10] xor a[i + 15] xor a[i + 20]
            for (i in 0 until 5) {
                val t = c[(i + 4) % 5] xor java.lang.Long.rotateLeft(c[(i + 1) % 5], 1)
                for (j in 0 until 25 step 5) a[j + i] = a[j + i] xor t
            }
            var t = a[1]
            for (i in 0 until 24) {
                val j = pil[i]
                val b = a[j]
                a[j] = java.lang.Long.rotateLeft(t, rot[i])
                t = b
            }
            for (j in 0 until 25 step 5) {
                for (i in 0 until 5) c[i] = a[j + i]
                for (i in 0 until 5) a[j + i] = c[i] xor (c[(i + 1) % 5].inv() and c[(i + 2) % 5])
            }
            var rc = 0L
            for (j in 0 until 7) {
                if (lfsr and 1 != 0) rc = rc xor (1L shl ((1 shl j) - 1))
                lfsr = if (lfsr and 0x80 != 0) ((lfsr shl 1) xor 0x71) and 0xff else lfsr shl 1
            }
            a[0] = a[0] xor rc
        }
    }
}
