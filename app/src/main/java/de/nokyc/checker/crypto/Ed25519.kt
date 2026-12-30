package de.nokyc.checker.crypto

import java.math.BigInteger

/** Ed25519 zum Signieren mit einer selbst erzeugten Onion-Identität (Handshake des Bisq-2-Netzes). */
object Ed25519 {
    private val P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val L = BigInteger.ONE.shiftLeft(252).add(BigInteger("27742317777372353535851937790883648493"))
    private val D = BigInteger.valueOf(-121665).multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P)
    private val D2 = D.shiftLeft(1).mod(P)
    private val BY = BigInteger.valueOf(4).multiply(BigInteger.valueOf(5).modInverse(P)).mod(P)
    private val BX = recoverX(BY)
    private val B = Pt(BX, BY, BigInteger.ONE, BX.multiply(BY).mod(P))

    private class Pt(val x: BigInteger, val y: BigInteger, val z: BigInteger, val t: BigInteger)

    private fun recoverX(y: BigInteger): BigInteger {
        val y2 = y.multiply(y).mod(P)
        val xx = y2.subtract(BigInteger.ONE).multiply(D.multiply(y2).add(BigInteger.ONE).modInverse(P)).mod(P)
        var x = xx.modPow(P.add(BigInteger.valueOf(3)).shiftRight(3), P)
        if (x.multiply(x).subtract(xx).mod(P).signum() != 0) {
            val i = BigInteger.valueOf(2).modPow(P.subtract(BigInteger.ONE).shiftRight(2), P)
            x = x.multiply(i).mod(P)
        }
        return if (x.testBit(0)) P.subtract(x) else x
    }

    private fun add(p: Pt, q: Pt): Pt {
        val a = p.y.subtract(p.x).multiply(q.y.subtract(q.x)).mod(P)
        val b = p.y.add(p.x).multiply(q.y.add(q.x)).mod(P)
        val c = p.t.multiply(D2).multiply(q.t).mod(P)
        val d = p.z.multiply(q.z).shiftLeft(1).mod(P)
        val e = b.subtract(a)
        val f = d.subtract(c)
        val g = d.add(c)
        val h = b.add(a)
        return Pt(e.multiply(f).mod(P), g.multiply(h).mod(P), f.multiply(g).mod(P), e.multiply(h).mod(P))
    }

    private fun mul(k: BigInteger): Pt {
        var r = Pt(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)
        for (i in k.bitLength() - 1 downTo 0) {
            r = add(r, r)
            if (k.testBit(i)) r = add(r, B)
        }
        return r
    }

    private fun le(b: ByteArray): BigInteger = BigInteger(1, b.reversedArray())

    private fun toLe32(v: BigInteger): ByteArray = Secp256k1.to32(v).reversedArray()

    private fun encode(p: Pt): ByteArray {
        val zi = p.z.modInverse(P)
        val out = toLe32(p.y.multiply(zi).mod(P))
        if (p.x.multiply(zi).mod(P).testBit(0)) out[31] = (out[31].toInt() or 0x80).toByte()
        return out
    }

    private fun expand(seed: ByteArray): Pair<BigInteger, ByteArray> {
        val h = Hashes.sha512(seed)
        val a = h.copyOfRange(0, 32)
        a[0] = (a[0].toInt() and 248).toByte()
        a[31] = ((a[31].toInt() and 127) or 64).toByte()
        return Pair(le(a), h.copyOfRange(32, 64))
    }

    fun publicKey(seed: ByteArray): ByteArray = encode(mul(expand(seed).first))

    fun sign(msg: ByteArray, seed: ByteArray): ByteArray {
        val (a, prefix) = expand(seed)
        val pub = encode(mul(a))
        val r = le(Hashes.sha512(prefix, msg)).mod(L)
        val rEnc = encode(mul(r))
        val k = le(Hashes.sha512(rEnc, pub, msg)).mod(L)
        return rEnc + toLe32(r.add(k.multiply(a)).mod(L))
    }

    /** v3-Onion-Adresse zu einem öffentlichen Schlüssel. */
    fun onionAddress(pub: ByteArray): String {
        val version = byteArrayOf(3)
        val sum = Hashes.sha3_256(".onion checksum".toByteArray() + pub + version)
        return base32(pub + sum.copyOfRange(0, 2) + version) + ".onion"
    }

    private fun base32(data: ByteArray): String {
        val abc = "abcdefghijklmnopqrstuvwxyz234567"
        val sb = StringBuilder()
        var buf = 0
        var bits = 0
        for (b in data) {
            buf = (buf shl 8) or (b.toInt() and 0xff)
            bits += 8
            while (bits >= 5) {
                bits -= 5
                sb.append(abc[(buf ushr bits) and 31])
            }
            buf = buf and ((1 shl bits) - 1)
        }
        if (bits > 0) sb.append(abc[(buf shl (5 - bits)) and 31])
        return sb.toString()
    }
}
