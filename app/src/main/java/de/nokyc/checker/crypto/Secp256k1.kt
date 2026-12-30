package de.nokyc.checker.crypto

import java.math.BigInteger
import java.security.SecureRandom

/** Schlanke secp256k1-Umsetzung für Nostr: BIP-340-Signaturen und ECDH. */
object Secp256k1 {
    private val P = BigInteger("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEFFFFFC2F", 16)
    private val N = BigInteger("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141", 16)
    private val GX = BigInteger("79BE667EF9DCBBAC55A06295CE870B07029BFCDB2DCE28D959F2815B16F81798", 16)
    private val GY = BigInteger("483ADA7726A3C4655DA4FBFC0E1108A8FD17B448A68554199C47D08FFB10D4B8", 16)
    private val ZERO = BigInteger.ZERO
    private val ONE = BigInteger.ONE
    private val TWO = BigInteger.valueOf(2)
    private val THREE = BigInteger.valueOf(3)
    private val SEVEN = BigInteger.valueOf(7)
    private val G = Jac(GX, GY, ONE)
    private val random = SecureRandom()

    private class Jac(val x: BigInteger, val y: BigInteger, val z: BigInteger)

    private val INF = Jac(ONE, ONE, ZERO)

    private fun dbl(p: Jac): Jac {
        if (p.z.signum() == 0 || p.y.signum() == 0) return INF
        val a = p.x.multiply(p.x).mod(P)
        val b = p.y.multiply(p.y).mod(P)
        val c = b.multiply(b).mod(P)
        val xb = p.x.add(b)
        val d = TWO.multiply(xb.multiply(xb).subtract(a).subtract(c)).mod(P)
        val e = THREE.multiply(a)
        val f = e.multiply(e).mod(P)
        val x3 = f.subtract(d.shiftLeft(1)).mod(P)
        val y3 = e.multiply(d.subtract(x3)).subtract(c.shiftLeft(3)).mod(P)
        val z3 = p.y.multiply(p.z).shiftLeft(1).mod(P)
        return Jac(x3, y3, z3)
    }

    private fun add(p: Jac, q: Jac): Jac {
        if (p.z.signum() == 0) return q
        if (q.z.signum() == 0) return p
        val z1z1 = p.z.multiply(p.z).mod(P)
        val z2z2 = q.z.multiply(q.z).mod(P)
        val u1 = p.x.multiply(z2z2).mod(P)
        val u2 = q.x.multiply(z1z1).mod(P)
        val s1 = p.y.multiply(q.z).multiply(z2z2).mod(P)
        val s2 = q.y.multiply(p.z).multiply(z1z1).mod(P)
        val h = u2.subtract(u1).mod(P)
        val r = s2.subtract(s1).mod(P)
        if (h.signum() == 0) return if (r.signum() == 0) dbl(p) else INF
        val hh = h.multiply(h).mod(P)
        val hhh = h.multiply(hh).mod(P)
        val v = u1.multiply(hh).mod(P)
        val x3 = r.multiply(r).subtract(hhh).subtract(v.shiftLeft(1)).mod(P)
        val y3 = r.multiply(v.subtract(x3)).subtract(s1.multiply(hhh)).mod(P)
        val z3 = h.multiply(p.z).multiply(q.z).mod(P)
        return Jac(x3, y3, z3)
    }

    private fun mul(p: Jac, k: BigInteger): Jac {
        var r = INF
        for (i in k.bitLength() - 1 downTo 0) {
            r = dbl(r)
            if (k.testBit(i)) r = add(r, p)
        }
        return r
    }

    private fun affine(p: Jac): Pair<BigInteger, BigInteger> {
        require(p.z.signum() != 0) { "Punkt im Unendlichen" }
        val zi = p.z.modInverse(P)
        val zi2 = zi.multiply(zi).mod(P)
        return Pair(p.x.multiply(zi2).mod(P), p.y.multiply(zi2).multiply(zi).mod(P))
    }

    private fun liftX(x: BigInteger): Pair<BigInteger, BigInteger>? {
        if (x >= P) return null
        val c = x.modPow(THREE, P).add(SEVEN).mod(P)
        val y = c.modPow(P.add(ONE).shiftRight(2), P)
        if (y.multiply(y).mod(P) != c) return null
        return Pair(x, if (y.testBit(0)) P.subtract(y) else y)
    }

    fun to32(v: BigInteger): ByteArray {
        val b = v.toByteArray()
        val out = ByteArray(32)
        val len = minOf(32, b.size)
        System.arraycopy(b, b.size - len, out, 32 - len, len)
        return out
    }

    private fun tagged(tag: String, vararg parts: ByteArray): ByteArray {
        val t = Hashes.sha256(tag.toByteArray())
        return Hashes.sha256(t, t, *parts)
    }

    private fun scalar(secret: ByteArray): BigInteger {
        val d = BigInteger(1, secret)
        require(secret.size == 32 && d.signum() > 0 && d < N) { "Ungültiger privater Schlüssel" }
        return d
    }

    fun newPrivateKey(): ByteArray {
        while (true) {
            val b = ByteArray(32)
            random.nextBytes(b)
            val v = BigInteger(1, b)
            if (v.signum() > 0 && v < N) return b
        }
    }

    fun publicKey(secret: ByteArray): ByteArray = to32(affine(mul(G, scalar(secret))).first)

    fun isValidPublicKey(pub: ByteArray): Boolean = pub.size == 32 && liftX(BigInteger(1, pub)) != null

    fun sign(msg: ByteArray, secret: ByteArray, aux: ByteArray = ByteArray(32).also { random.nextBytes(it) }): ByteArray {
        val d0 = scalar(secret)
        val (px, py) = affine(mul(G, d0))
        val d = if (py.testBit(0)) N.subtract(d0) else d0
        val auxHash = tagged("BIP0340/aux", aux)
        val db = to32(d)
        val t = ByteArray(32) { (db[it].toInt() xor auxHash[it].toInt()).toByte() }
        val k0 = BigInteger(1, tagged("BIP0340/nonce", t, to32(px), msg)).mod(N)
        check(k0.signum() != 0)
        val (rx, ry) = affine(mul(G, k0))
        val k = if (ry.testBit(0)) N.subtract(k0) else k0
        val e = BigInteger(1, tagged("BIP0340/challenge", to32(rx), to32(px), msg)).mod(N)
        return to32(rx) + to32(k.add(e.multiply(d)).mod(N))
    }

    fun verify(msg: ByteArray, pub: ByteArray, sig: ByteArray): Boolean {
        if (pub.size != 32 || sig.size != 64) return false
        val pt = liftX(BigInteger(1, pub)) ?: return false
        val r = BigInteger(1, sig.copyOfRange(0, 32))
        val s = BigInteger(1, sig.copyOfRange(32, 64))
        if (r >= P || s >= N) return false
        val e = BigInteger(1, tagged("BIP0340/challenge", sig.copyOfRange(0, 32), pub, msg)).mod(N)
        val res = add(mul(G, s), mul(Jac(pt.first, pt.second, ONE), N.subtract(e).mod(N)))
        if (res.z.signum() == 0) return false
        val (x, y) = affine(res)
        return !y.testBit(0) && x == r
    }

    /** x-Koordinate des gemeinsamen Punkts (wie NIP-04 und NIP-44 sie benutzen). */
    fun sharedX(secret: ByteArray, pub: ByteArray): ByteArray {
        val pt = requireNotNull(liftX(BigInteger(1, pub))) { "Ungültiger öffentlicher Schlüssel" }
        return to32(affine(mul(Jac(pt.first, pt.second, ONE), scalar(secret))).first)
    }
}
