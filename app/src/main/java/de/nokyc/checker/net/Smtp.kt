package de.nokyc.checker.net

import java.io.IOException
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.UUID

class SmtpConfig(val host: String, val port: Int, val user: String, val password: String, val from: String, val to: String)

/** SMTP-Versand, immer verschlüsselt: Port 465 mit TLS, sonst STARTTLS. */
class Smtp(private val connector: Connector, private val cfg: SmtpConfig) {
    fun send(subject: String, text: String) {
        for (a in listOf(cfg.from, cfg.to)) {
            require(Regex("^[^\\s<>@,;]+@[^\\s<>@,;]+$").matches(a)) { "Ungültige E-Mail-Adresse: $a" }
        }
        var s: Socket = connector.connect(cfg.host, cfg.port, 60_000)
        try {
            if (cfg.port == 465) s = Tls.wrap(s, cfg.host, cfg.port)
            expect(s, 220)
            var caps = command(s, "EHLO localhost", 250)
            if (cfg.port != 465) {
                if (!caps.uppercase().contains("STARTTLS")) throw IOException("Mailserver bietet keine Verschlüsselung an")
                command(s, "STARTTLS", 220)
                s = Tls.wrap(s, cfg.host, cfg.port)
                caps = command(s, "EHLO localhost", 250)
            }
            if (cfg.user.isNotEmpty()) {
                val e = Base64.getEncoder()
                if (Regex("AUTH[^\n]*PLAIN", RegexOption.IGNORE_CASE).containsMatchIn(caps)) {
                    command(s, "AUTH PLAIN " + e.encodeToString("\u0000${cfg.user}\u0000${cfg.password}".toByteArray()), 235)
                } else {
                    command(s, "AUTH LOGIN", 334)
                    command(s, e.encodeToString(cfg.user.toByteArray()), 334)
                    command(s, e.encodeToString(cfg.password.toByteArray()), 235)
                }
            }
            command(s, "MAIL FROM:<${cfg.from}>", 250)
            command(s, "RCPT TO:<${cfg.to}>", 250)
            command(s, "DATA", 354)
            val date = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z", Locale.US).format(Date())
            val body = Base64.getMimeEncoder(76, "\r\n".toByteArray()).encodeToString(text.toByteArray())
            command(s, "From: noKYC Checker <${cfg.from}>\r\nTo: <${cfg.to}>\r\n" +
                "Subject: =?UTF-8?B?${Base64.getEncoder().encodeToString(subject.take(40).toByteArray())}?=\r\n" +
                "Date: $date\r\nMessage-ID: <${UUID.randomUUID()}@${cfg.from.substringAfter('@')}>\r\nMIME-Version: 1.0\r\n" +
                "Content-Type: text/plain; charset=UTF-8\r\nContent-Transfer-Encoding: base64\r\n\r\n$body\r\n.", 250)
            runCatching { command(s, "QUIT", 221) }
        } finally {
            runCatching { s.close() }
        }
    }

    private fun command(s: Socket, line: String, code: Int): String {
        s.getOutputStream().apply { write((line + "\r\n").toByteArray()); flush() }
        return expect(s, code)
    }

    private fun expect(s: Socket, code: Int): String {
        val sb = StringBuilder()
        val inp = s.getInputStream() // ungepuffert, damit nach STARTTLS nichts verloren geht
        while (true) {
            val l = inp.readAsciiLine()
            sb.append(l).append('\n')
            if (l.length < 4 || l[3] != '-') break
        }
        if (!sb.startsWith(code.toString())) throw IOException("Mailserver: " + sb.toString().trim().take(200))
        return sb.toString()
    }
}
