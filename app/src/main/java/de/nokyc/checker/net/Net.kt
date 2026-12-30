package de.nokyc.checker.net

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Baut TCP-Verbindungen auf: über den eingebauten Tor-Client oder direkt. */
interface Connector {
    fun connect(host: String, port: Int, timeoutMs: Int): Socket
}

object DirectConnector : Connector {
    override fun connect(host: String, port: Int, timeoutMs: Int): Socket {
        if (host.endsWith(".onion")) throw IOException("Onion-Adressen brauchen Tor")
        val s = Socket()
        try {
            s.connect(InetSocketAddress(host, port), timeoutMs)
            s.soTimeout = timeoutMs
            return s
        } catch (e: Exception) {
            runCatching { s.close() }
            throw e
        }
    }
}

/**
 * SOCKS5 mit Namensauflösung im Tor-Netz. Der Benutzername trennt die Verbindungen der einzelnen
 * Dienste in eigene Tor-Kanäle (IsolateSOCKSAuth ist in Tor voreingestellt).
 */
class TorConnector(private val socksPort: Int, private val isolation: String) : Connector {
    override fun connect(host: String, port: Int, timeoutMs: Int): Socket {
        val s = Socket()
        try {
            s.connect(InetSocketAddress("127.0.0.1", socksPort), 10_000)
            s.soTimeout = timeoutMs
            val out = s.getOutputStream()
            val inp = s.getInputStream()
            out.write(byteArrayOf(5, 1, 2))
            out.flush()
            val hello = inp.readExactly(2)
            if (hello[0].toInt() != 5 || hello[1].toInt() != 2) throw IOException("Tor-SOCKS lehnt die Anmeldung ab")
            val user = isolation.toByteArray().let { if (it.size > 200) it.copyOf(200) else it }
            out.write(byteArrayOf(1, user.size.toByte()) + user + byteArrayOf(1, 'x'.code.toByte()))
            out.flush()
            if (inp.readExactly(2)[1].toInt() != 0) throw IOException("Tor-SOCKS lehnt die Anmeldung ab")
            val h = host.toByteArray()
            require(h.size < 256)
            out.write(byteArrayOf(5, 1, 0, 3, h.size.toByte()) + h + byteArrayOf((port ushr 8).toByte(), port.toByte()))
            out.flush()
            val head = inp.readExactly(4)
            if (head[1].toInt() != 0) throw IOException("Tor: " + reason(head[1].toInt() and 0xff) + " (" + (if (host.length > 40) host.take(8) + "….onion" else host) + ")")
            when (head[3].toInt()) {
                1 -> inp.readExactly(6)
                4 -> inp.readExactly(18)
                3 -> inp.readExactly((inp.readExactly(1)[0].toInt() and 0xff) + 2)
                else -> throw IOException("Ungültige SOCKS-Antwort")
            }
            return s
        } catch (e: Exception) {
            runCatching { s.close() }
            throw e
        }
    }

    private fun reason(code: Int): String = when (code) {
        1 -> "allgemeiner Fehler"
        2 -> "Verbindung nicht erlaubt"
        3 -> "Netz nicht erreichbar"
        4 -> "Dienst nicht erreichbar"
        5 -> "Verbindung abgelehnt"
        6 -> "Zeitüberschreitung"
        else -> "Fehlercode $code"
    }
}

fun InputStream.readExactly(n: Int): ByteArray {
    val b = ByteArray(n)
    var p = 0
    while (p < n) {
        val r = read(b, p, n - p)
        if (r < 0) throw EOFException("Verbindung vorzeitig beendet")
        p += r
    }
    return b
}

fun InputStream.readAsciiLine(max: Int = 16_384): String {
    val sb = ByteArrayOutputStream()
    while (true) {
        val c = read()
        if (c < 0) {
            if (sb.size() == 0) throw EOFException("Verbindung vorzeitig beendet")
            break
        }
        if (c == '\n'.code) break
        if (c != '\r'.code) sb.write(c)
        if (sb.size() > max) throw IOException("Zeile zu lang")
    }
    return String(sb.toByteArray(), Charsets.UTF_8)
}

object Tls {
    fun wrap(raw: Socket, host: String, port: Int): SSLSocket {
        try {
            val s = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, host, port, true) as SSLSocket
            val p = s.sslParameters
            p.endpointIdentificationAlgorithm = "HTTPS" // Zertifikat muss zum Hostnamen passen
            s.sslParameters = p
            s.startHandshake()
            return s
        } catch (e: Exception) {
            runCatching { raw.close() }
            throw e
        }
    }
}

class Url private constructor(val scheme: String, val host: String, val port: Int, val path: String) {
    val secure get() = scheme == "https" || scheme == "wss"
    val hostHeader get() = if (port == (if (secure) 443 else 80)) host else "$host:$port"

    companion object {
        fun parse(text: String): Url {
            val m = Regex("^(https?|wss?)://([A-Za-z0-9.-]+)(?::([0-9]{1,5}))?(/.*|\\?.*)?$").matchEntire(text.trim())
                ?: throw IOException("Ungültige Adresse: $text")
            val scheme = m.groupValues[1]
            val port = m.groupValues[3].toIntOrNull() ?: if (scheme == "https" || scheme == "wss") 443 else 80
            val path = m.groupValues[4].let { if (it.isEmpty()) "/" else if (it.startsWith("?")) "/$it" else it }
            return Url(scheme, m.groupValues[2].lowercase(), port, path)
        }
    }
}

class HttpResponse(val status: Int, val body: String)

class Http(private val connector: Connector, private val timeoutMs: Int = 60_000) {
    fun get(url: String): HttpResponse = request("GET", url, null, null)

    fun postJson(url: String, json: String): HttpResponse = request("POST", url, json, "application/json; charset=utf-8")

    private fun request(method: String, urlText: String, body: String?, type: String?, depth: Int = 0): HttpResponse {
        val url = Url.parse(urlText)
        var s = connector.connect(url.host, url.port, timeoutMs)
        try {
            if (url.secure) s = Tls.wrap(s, url.host, url.port)
            val data = body?.toByteArray()
            val head = StringBuilder("$method ${url.path} HTTP/1.1\r\nHost: ${url.hostHeader}\r\n")
                .append("User-Agent: Mozilla/5.0 (X11; Linux x86_64; rv:128.0) Gecko/20100101 Firefox/128.0\r\n")
                .append("Accept: application/json\r\nAccept-Encoding: identity\r\nConnection: close\r\n")
            if (data != null) head.append("Content-Type: $type\r\nContent-Length: ${data.size}\r\n")
            head.append("\r\n")
            val out = s.getOutputStream()
            out.write(head.toString().toByteArray())
            if (data != null) out.write(data)
            out.flush()
            val inp = s.getInputStream().buffered()
            var status: Int
            var headers: Map<String, String>
            do {
                val line = inp.readAsciiLine()
                status = line.split(" ").getOrNull(1)?.toIntOrNull() ?: throw IOException("Keine HTTP-Antwort")
                headers = readHeaders(inp)
            } while (status == 100)
            val loc = headers["location"]
            if (status in listOf(301, 302, 307, 308) && loc != null && method == "GET" && depth < 3) {
                val next = if (loc.startsWith("/")) "${url.scheme}://${url.hostHeader}$loc" else loc
                if (url.secure && !next.startsWith("https://")) throw IOException("Unsichere Weiterleitung abgelehnt")
                return request(method, next, null, null, depth + 1)
            }
            return HttpResponse(status, String(readBody(inp, headers), Charsets.UTF_8))
        } finally {
            runCatching { s.close() }
        }
    }

    private fun readBody(inp: InputStream, headers: Map<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        fun room(n: Long) {
            if (n < 0 || out.size() + n > MAX_BODY) throw IOException("Antwort zu groß")
        }
        if (headers["transfer-encoding"]?.lowercase()?.contains("chunked") == true) {
            while (true) {
                val n = inp.readAsciiLine().substringBefore(';').trim().toLongOrNull(16) ?: throw IOException("Ungültiger Block")
                if (n == 0L) break
                room(n)
                out.write(inp.readExactly(n.toInt()))
                inp.readAsciiLine()
            }
            return out.toByteArray()
        }
        val len = headers["content-length"]?.toLongOrNull()
        if (len != null) {
            room(len)
            return inp.readExactly(len.toInt())
        }
        val buf = ByteArray(16_384)
        while (true) {
            val r = inp.read(buf)
            if (r < 0) break
            room(r.toLong())
            out.write(buf, 0, r)
        }
        return out.toByteArray()
    }

    companion object {
        private const val MAX_BODY = 12L * 1024 * 1024

        fun readHeaders(inp: InputStream): Map<String, String> {
            val h = HashMap<String, String>()
            while (true) {
                val l = inp.readAsciiLine()
                if (l.isEmpty()) break
                val i = l.indexOf(':')
                if (i > 0) h[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
                if (h.size > 200) throw IOException("Zu viele Kopfzeilen")
            }
            return h
        }
    }
}
