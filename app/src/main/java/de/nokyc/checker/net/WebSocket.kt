package de.nokyc.checker.net

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Kleiner WebSocket-Client (RFC 6455) für Nostr-Relays. */
class WebSocket(connector: Connector, urlText: String, timeoutMs: Int = 45_000) : Closeable {
    private val rnd = SecureRandom()
    private val url = Url.parse(urlText)
    private val socket = connector.connect(url.host, url.port, timeoutMs).let {
        if (url.secure) Tls.wrap(it, url.host, url.port) else it
    }
    private val out = socket.getOutputStream()
    private val inp = socket.getInputStream().buffered()

    init {
        try {
            val key = Base64.getEncoder().encodeToString(ByteArray(16).also { rnd.nextBytes(it) })
            out.write(("GET ${url.path} HTTP/1.1\r\nHost: ${url.hostHeader}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n\r\n").toByteArray())
            out.flush()
            val status = inp.readAsciiLine()
            val headers = Http.readHeaders(inp)
            if (status.split(" ").getOrNull(1) != "101") throw IOException("Relay ${url.host}: $status")
            val expect = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
            if (headers["sec-websocket-accept"] != expect) throw IOException("Relay ${url.host}: falsche Antwort")
        } catch (e: Exception) {
            runCatching { socket.close() }
            throw e
        }
    }

    fun setTimeout(ms: Int) { socket.soTimeout = maxOf(1, ms) }

    fun send(text: String) = frame(1, text.toByteArray())

    private fun frame(op: Int, data: ByteArray) {
        val o = ByteArrayOutputStream()
        o.write(0x80 or op)
        when {
            data.size < 126 -> o.write(0x80 or data.size)
            data.size < 65536 -> { o.write(0x80 or 126); o.write(data.size ushr 8); o.write(data.size) }
            else -> { o.write(0x80 or 127); for (i in 7 downTo 0) o.write((data.size.toLong() ushr (8 * i)).toInt()) }
        }
        val mask = ByteArray(4).also { rnd.nextBytes(it) }
        o.write(mask)
        o.write(ByteArray(data.size) { (data[it].toInt() xor mask[it % 4].toInt()).toByte() })
        out.write(o.toByteArray())
        out.flush()
    }

    /** Nächste Textnachricht oder null, wenn die Gegenseite schließt. */
    fun receive(): String? {
        val msg = ByteArrayOutputStream()
        while (true) {
            val h = inp.readExactly(2)
            val op = h[0].toInt() and 15
            val fin = h[0].toInt() and 0x80 != 0
            var len = (h[1].toInt() and 0x7f).toLong()
            if (h[1].toInt() and 0x80 != 0) throw IOException("Maskierte Server-Nachricht")
            if (len == 126L) len = inp.readExactly(2).fold(0L) { a, b -> (a shl 8) or (b.toLong() and 0xff) }
            else if (len == 127L) len = inp.readExactly(8).fold(0L) { a, b -> (a shl 8) or (b.toLong() and 0xff) }
            if (len < 0 || len + msg.size() > 4_000_000) throw IOException("Nachricht zu groß")
            val data = inp.readExactly(len.toInt())
            when (op) {
                0, 1, 2 -> {
                    msg.write(data)
                    if (fin) return String(msg.toByteArray(), Charsets.UTF_8)
                }
                8 -> return null
                9 -> frame(10, data)
            }
        }
    }

    override fun close() {
        runCatching { frame(8, byteArrayOf(3, 0xE8.toByte())) }
        runCatching { socket.close() }
    }
}
