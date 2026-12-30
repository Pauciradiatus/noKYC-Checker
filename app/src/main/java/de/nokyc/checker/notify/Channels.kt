package de.nokyc.checker.notify

import de.nokyc.checker.crypto.Bech32
import de.nokyc.checker.crypto.hex
import de.nokyc.checker.net.Connector
import de.nokyc.checker.net.Http
import de.nokyc.checker.nostr.DirectMessages
import de.nokyc.checker.nostr.Event
import de.nokyc.checker.nostr.RelayClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Telegram-DM über einen eigenen Bot (Bot-Schnittstelle, keine Telegram-App nötig). */
class Telegram(connector: Connector, private val token: String) {
    private val http = Http(connector)

    init { require(Regex("^\\d{5,20}:[A-Za-z0-9_-]{20,80}$").matches(token)) { "Der Bot-Token hat nicht das erwartete Format" } }

    private fun call(method: String, body: JSONObject): JSONObject {
        val r = http.postJson("https://api.telegram.org/bot$token/$method", body.toString())
        val o = runCatching { JSONObject(r.body) }.getOrNull() ?: throw IOException("Telegram: HTTP ${r.status}")
        if (!o.optBoolean("ok")) throw IOException("Telegram: " + o.optString("description", "HTTP ${r.status}"))
        return o
    }

    fun send(chatId: String, text: String) {
        require(chatId.isNotBlank()) { "Chat-ID fehlt" }
        call("sendMessage", JSONObject().put("chat_id", chatId.trim()).put("text", text.take(4000)).put("disable_web_page_preview", true))
    }

    /** Sucht den letzten privaten Chat, der dem Bot geschrieben hat: (Chat-ID, Name). */
    fun findChat(): Pair<String, String>? {
        val a = call("getUpdates", JSONObject().put("timeout", 0)).getJSONArray("result")
        for (i in a.length() - 1 downTo 0) {
            val chat = a.getJSONObject(i).optJSONObject("message")?.optJSONObject("chat") ?: continue
            if (chat.optString("type") == "private") {
                return Pair(chat.getLong("id").toString(), chat.optString("username").ifEmpty { chat.optString("first_name") })
            }
        }
        return null
    }
}

/** Nostr-DM: verschlüsselt nach NIP-17, auf Wunsch zusätzlich nach dem alten NIP-04. */
class NostrDm(connector: Connector, private val secret: ByteArray, private val relays: List<String>) {
    private val client = RelayClient(connector)

    fun send(recipient: String, text: String, legacyToo: Boolean): Int {
        val to = Bech32.parsePublicKey(recipient)
        val inbox = inboxRelays(to)
        var count = publish(DirectMessages.giftWrap(secret, to, text), inbox.ifEmpty { relays })
        if (legacyToo) count += runCatching { publish(DirectMessages.legacy(secret, to, text), relays) }.getOrDefault(0)
        return count
    }

    /** DM-Relays des Empfängers (kind 10050), sofern veröffentlicht. */
    private fun inboxRelays(to: ByteArray): List<String> {
        var best: Event? = null
        for (r in relays.take(4)) {
            val f = JSONObject().put("kinds", JSONArray().put(10050)).put("authors", JSONArray().put(to.hex())).put("limit", 1)
            for (e in runCatching { client.query(r, f, 20_000) }.getOrDefault(emptyList())) {
                if (e.kind == 10050 && e.pubkey == to.hex() && e.createdAt > (best?.createdAt ?: 0) && e.isValid()) best = e
            }
            if (best != null) break
        }
        return best?.tags?.filter { it.size > 1 && it[0] == "relay" && Regex("^wss?://.+").matches(it[1]) }?.map { it[1] }?.take(5) ?: emptyList()
    }

    private fun publish(e: Event, to: List<String>): Int {
        val errors = ArrayList<String>()
        var ok = 0
        for (r in to) try {
            client.publish(r, e)
            ok++
        } catch (x: Exception) {
            errors.add(r.substringAfter("://") + ": " + (x.message ?: "Fehler"))
        }
        if (ok == 0) throw IOException("Kein Relay hat die Nachricht angenommen (" + errors.joinToString("; ") + ")")
        return ok
    }
}
