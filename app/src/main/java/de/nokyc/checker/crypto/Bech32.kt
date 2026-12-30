package de.nokyc.checker.crypto

object Bech32 {
    private const val ABC = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"

    private fun polymod(v: List<Int>): Int {
        val gen = intArrayOf(0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3)
        var chk = 1
        for (x in v) {
            val top = chk ushr 25
            chk = ((chk and 0x1ffffff) shl 5) xor x
            for (i in 0 until 5) if ((top ushr i) and 1 == 1) chk = chk xor gen[i]
        }
        return chk
    }

    private fun expand(hrp: String): List<Int> = hrp.map { it.code shr 5 } + listOf(0) + hrp.map { it.code and 31 }

    private fun convert(data: List<Int>, from: Int, to: Int, pad: Boolean): List<Int>? {
        var acc = 0
        var bits = 0
        val out = ArrayList<Int>()
        val max = (1 shl to) - 1
        for (v in data) {
            acc = ((acc shl from) or v) and 0xffff
            bits += from
            while (bits >= to) {
                bits -= to
                out.add((acc ushr bits) and max)
            }
        }
        if (pad) {
            if (bits > 0) out.add((acc shl (to - bits)) and max)
        } else if (bits >= from || ((acc shl (to - bits)) and max) != 0) return null
        return out
    }

    fun encode(hrp: String, data: ByteArray): String {
        val d = convert(data.map { it.toInt() and 0xff }, 8, 5, true)!!
        val pm = polymod(expand(hrp) + d + List(6) { 0 }) xor 1
        val sum = List(6) { (pm ushr (5 * (5 - it))) and 31 }
        return hrp + "1" + (d + sum).map { ABC[it] }.joinToString("")
    }

    fun decode(text: String): Pair<String, ByteArray> {
        val s = text.trim().lowercase()
        val pos = s.lastIndexOf('1')
        require(pos > 0 && s.length - pos > 6) { "Kein gültiger Bech32-Text" }
        val hrp = s.substring(0, pos)
        val d = s.substring(pos + 1).map { ABC.indexOf(it) }
        require(d.none { it < 0 } && polymod(expand(hrp) + d) == 1) { "Bech32-Prüfsumme falsch" }
        val bytes = requireNotNull(convert(d.dropLast(6), 5, 8, false)) { "Ungültige Bech32-Daten" }
        return Pair(hrp, ByteArray(bytes.size) { bytes[it].toByte() })
    }

    /** Akzeptiert npub, nprofile oder 64 Hex-Zeichen. */
    fun parsePublicKey(text: String): ByteArray {
        val t = text.trim().removePrefix("nostr:")
        val key = if (t.length == 64 && !t.contains("1npub")) {
            runCatching { t.lowercase().unhex() }.getOrNull()
        } else null
        val pub = key ?: decode(t).let { (hrp, b) ->
            when (hrp) {
                "npub" -> b
                "nprofile" -> {
                    var i = 0
                    var found: ByteArray? = null
                    while (i + 2 <= b.size) {
                        val len = b[i + 1].toInt() and 0xff
                        if (i + 2 + len > b.size) break
                        if (b[i].toInt() == 0) found = b.copyOfRange(i + 2, i + 2 + len)
                        i += 2 + len
                    }
                    requireNotNull(found) { "nprofile ohne Schlüssel" }
                }
                else -> throw IllegalArgumentException("Bitte einen npub eintragen (nicht $hrp)")
            }
        }
        require(Secp256k1.isValidPublicKey(pub)) { "Ungültiger öffentlicher Schlüssel" }
        return pub
    }
}
