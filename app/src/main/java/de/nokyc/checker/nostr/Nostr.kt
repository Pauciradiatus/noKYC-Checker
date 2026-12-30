package de.nokyc.checker.nostr

import de.nokyc.checker.crypto.Hashes
import de.nokyc.checker.crypto.Nip04
import de.nokyc.checker.crypto.Nip44
import de.nokyc.checker.crypto.Secp256k1
import de.nokyc.checker.crypto.hex
import de.nokyc.checker.crypto.unhex
import de.nokyc.checker.net.Connector
import de.nokyc.checker.net.WebSocket
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.SecureRandom

class Event(val id: String, val pubkey: String, val createdAt: Long, val kind: Int, val tags: List<List<String>>,
            val content: String, val sig: String?) {

    fun tag(name: String): List<String>? = tags.firstOrNull { it.isNotEmpty() && it[0] == name }?.drop(1)

    fun toJson(): String {
        val sb = StringBuilder("{\"id\":").append(quote(id)).append(",\"pubkey\":").append(quote(pubkey))
            .append(",\"created_at\":").append(createdAt).append(",\"kind\":").append(kind)
            .append(",\"tags\":").append(tagsJson(tags)).append(",\"content\":").append(quote(content))
        if (sig != null) sb.append(",\"sig\":").append(quote(sig))
        return sb.append("}").toString()
    }

    fun isValid(): Boolean = runCatching {
        sig != null && computeId(pubkey, createdAt, kind, tags, content) == id &&
            Secp256k1.verify(id.unhex(), pubkey.unhex(), sig.unhex())
    }.getOrDefault(false)

    companion object {
        fun quote(s: String): String {
            val sb = StringBuilder("\"")
            for (c in s) when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c == '\b' -> sb.append("\\b")
                c == '\u000c' -> sb.append("\\f")
                c < ' ' -> sb.append(String.format("\\u%04x", c.code))
                else -> sb.append(c)
            }
            return sb.append('"').toString()
        }

        private fun tagsJson(tags: List<List<String>>): String =
            tags.joinToString(",", "[", "]") { t -> t.joinToString(",", "[", "]") { quote(it) } }

        fun computeId(pubkey: String, createdAt: Long, kind: Int, tags: List<List<String>>, content: String): String =
            Hashes.sha256("[0,${quote(pubkey)},$createdAt,$kind,${tagsJson(tags)},${quote(content)}]".toByteArray()).hex()

        fun create(secret: ByteArray, kind: Int, content: String, tags: List<List<String>>, createdAt: Long, signed: Boolean = true): Event {
            val pub = Secp256k1.publicKey(secret).hex()
            val id = computeId(pub, createdAt, kind, tags, content)
            return Event(id, pub, createdAt, kind, tags, content, if (signed) Secp256k1.sign(id.unhex(), secret).hex() else null)
        }

        fun parse(o: JSONObject): Event {
            val t = o.getJSONArray("tags")
            val tags = (0 until t.length()).map { i -> t.getJSONArray(i).let { a -> (0 until a.length()).map { a.get(it).toString() } } }
            return Event(o.getString("id"), o.getString("pubkey"), o.getLong("created_at"), o.getInt("kind"), tags,
                o.getString("content"), o.optString("sig"))
        }
    }
}

class RelayClient(private val connector: Connector) {
    /** Fragt gespeicherte Ereignisse ab und wartet auf EOSE. */
    fun query(url: String, filter: JSONObject, budgetMs: Long = 60_000): List<Event> {
        val out = ArrayList<Event>()
        val end = System.currentTimeMillis() + budgetMs
        WebSocket(connector, url).use { ws ->
            ws.send(JSONArray().put("REQ").put("q").put(filter).toString())
            while (System.currentTimeMillis() < end) {
                ws.setTimeout((end - System.currentTimeMillis()).toInt())
                val m = JSONArray(ws.receive() ?: break)
                when (m.optString(0)) {
                    "EVENT" -> runCatching { Event.parse(m.getJSONObject(2)) }.getOrNull()?.let { out.add(it) }
                    "EOSE" -> return out
                    "CLOSED" -> throw IOException("Relay: " + m.optString(2))
                }
                if (out.size > 5000) return out
            }
        }
        throw IOException("Relay hat nicht vollständig geantwortet")
    }

    /** Sendet ein Ereignis und wartet auf die Bestätigung des Relays. */
    fun publish(url: String, event: Event) {
        WebSocket(connector, url).use { ws ->
            ws.send("[\"EVENT\"," + event.toJson() + "]")
            val end = System.currentTimeMillis() + 30_000
            while (System.currentTimeMillis() < end) {
                ws.setTimeout((end - System.currentTimeMillis()).toInt())
                val m = JSONArray(ws.receive() ?: break)
                if (m.optString(0) == "OK" && m.optString(1) == event.id) {
                    if (m.optBoolean(2)) return
                    throw IOException("Relay lehnt ab: " + m.optString(3))
                }
            }
            throw IOException("Relay hat nicht bestätigt")
        }
    }
}

object DirectMessages {
    private val rnd = SecureRandom()

    private fun blurredTime(now: Long) = now - (rnd.nextDouble() * 2 * 24 * 3600).toLong()

    /** NIP-17: Nachricht (kind 14) → Siegel (13) → Geschenkverpackung (1059) mit Einmalschlüssel. */
    fun giftWrap(secret: ByteArray, recipient: ByteArray, text: String, now: Long = System.currentTimeMillis() / 1000): Event {
        val to = recipient.hex()
        val rumor = Event.create(secret, 14, text, listOf(listOf("p", to)), now, signed = false)
        val seal = Event.create(secret, 13, Nip44.encrypt(rumor.toJson(), Nip44.conversationKey(secret, recipient)), emptyList(), blurredTime(now))
        val once = Secp256k1.newPrivateKey()
        return Event.create(once, 1059, Nip44.encrypt(seal.toJson(), Nip44.conversationKey(once, recipient)),
            listOf(listOf("p", to)), blurredTime(now))
    }

    /** NIP-04 (veraltet), für ältere Apps. */
    fun legacy(secret: ByteArray, recipient: ByteArray, text: String, now: Long = System.currentTimeMillis() / 1000): Event =
        Event.create(secret, 4, Nip04.encrypt(text, secret, recipient), listOf(listOf("p", recipient.hex())), now)
}
