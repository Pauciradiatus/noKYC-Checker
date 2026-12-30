package de.nokyc.checker.net

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/** Minimaler Protobuf-Schreiber; Felder müssen aufsteigend geschrieben werden. */
class ProtoWriter {
    private val o = ByteArrayOutputStream()

    fun varint(v: Long): ProtoWriter {
        var x = v
        while (x and 0x7fL.inv() != 0L) {
            o.write(((x and 0x7f) or 0x80).toInt())
            x = x ushr 7
        }
        o.write(x.toInt())
        return this
    }

    /** int32/int64/enum/bool; Standardwerte lässt proto3 weg. */
    fun int(field: Int, v: Long): ProtoWriter = if (v == 0L) this else varint((field shl 3).toLong()).varint(v)

    fun sint(field: Int, v: Long): ProtoWriter = int(field, (v shl 1) xor (v shr 63))

    fun double(field: Int, v: Double): ProtoWriter {
        val b = java.lang.Double.doubleToRawLongBits(v)
        if (b == 0L) return this
        varint((field shl 3 or 1).toLong())
        for (i in 0 until 8) o.write((b ushr (8 * i)).toInt())
        return this
    }

    /** Unterobjekt oder optionales Feld: wird auch leer geschrieben. */
    fun msg(field: Int, v: ByteArray): ProtoWriter {
        varint((field shl 3 or 2).toLong()).varint(v.size.toLong())
        o.write(v)
        return this
    }

    fun bytes(field: Int, v: ByteArray): ProtoWriter = if (v.isEmpty()) this else msg(field, v)

    fun string(field: Int, v: String): ProtoWriter = bytes(field, v.toByteArray())

    fun raw(v: ByteArray): ProtoWriter { o.write(v); return this }

    fun build(): ByteArray = o.toByteArray()
}

/** Ein Feld einer Protobuf-Nachricht; start..end umfasst auch das Tag. */
class ProtoField(val number: Int, val wire: Int, val num: Long, private val src: ByteArray, val from: Int, val to: Int,
                 val start: Int, val end: Int) {
    fun bytes(): ByteArray = src.copyOfRange(from, to)
    fun string(): String = String(src, from, to - from, Charsets.UTF_8)
    fun sint(): Long = (num ushr 1) xor -(num and 1)
    fun double(): Double = java.lang.Double.longBitsToDouble(num)
    fun message(): ProtoMessage = ProtoMessage(src, from, to)
}

class ProtoMessage(private val src: ByteArray, private val from: Int = 0, private val to: Int = src.size) {
    val fields: List<ProtoField> by lazy { parse() }

    fun raw(): ByteArray = src.copyOfRange(from, to)
    fun first(n: Int): ProtoField? = fields.firstOrNull { it.number == n }
    fun all(n: Int): List<ProtoField> = fields.filter { it.number == n }
    fun message(n: Int): ProtoMessage? = first(n)?.takeIf { it.wire == 2 }?.message()
    fun string(n: Int): String = first(n)?.takeIf { it.wire == 2 }?.string() ?: ""
    fun bytes(n: Int): ByteArray = first(n)?.takeIf { it.wire == 2 }?.bytes() ?: ByteArray(0)
    fun int(n: Int): Long = first(n)?.num ?: 0
    fun sint(n: Int): Long = first(n)?.sint() ?: 0
    fun double(n: Int): Double = first(n)?.double() ?: 0.0

    private fun parse(): List<ProtoField> {
        val out = ArrayList<ProtoField>()
        var p = from
        fun varint(): Long {
            var r = 0L
            var s = 0
            while (true) {
                if (p >= to || s > 63) throw IOException("Ungültige Protobuf-Daten")
                val b = src[p++].toInt()
                r = r or ((b.toLong() and 0x7f) shl s)
                if (b and 0x80 == 0) return r
                s += 7
            }
        }
        fun fixed(n: Int): Long {
            if (to - p < n) throw IOException("Ungültige Protobuf-Daten")
            var r = 0L
            for (i in 0 until n) r = r or ((src[p + i].toLong() and 0xff) shl (8 * i))
            p += n
            return r
        }
        while (p < to) {
            val start = p
            val tag = varint()
            val n = (tag ushr 3).toInt()
            when (val w = (tag and 7).toInt()) {
                0 -> { val v = varint(); out.add(ProtoField(n, w, v, src, 0, 0, start, p)) }
                1 -> { val v = fixed(8); out.add(ProtoField(n, w, v, src, 0, 0, start, p)) }
                5 -> { val v = fixed(4); out.add(ProtoField(n, w, v, src, 0, 0, start, p)) }
                2 -> {
                    val l = varint()
                    if (l < 0 || l > to - p) throw IOException("Ungültige Protobuf-Daten")
                    val a = p
                    p += l.toInt()
                    out.add(ProtoField(n, w, 0, src, a, p, start, p))
                }
                else -> throw IOException("Ungültige Protobuf-Daten")
            }
        }
        return out
    }
}

object Delimited {
    fun frame(msg: ByteArray): ByteArray = ProtoWriter().varint(msg.size.toLong()).raw(msg).build()

    fun read(inp: InputStream, max: Int): ByteArray {
        var size = 0L
        var shift = 0
        while (true) {
            val b = inp.read()
            if (b < 0) throw EOFException("Gegenstelle hat die Verbindung geschlossen")
            size = size or ((b.toLong() and 0x7f) shl shift)
            if (b and 0x80 == 0) break
            shift += 7
            if (shift > 28) throw IOException("Ungültige Nachrichtenlänge")
        }
        if (size > max) throw IOException("Nachricht zu groß: $size")
        return inp.readExactly(size.toInt())
    }
}
