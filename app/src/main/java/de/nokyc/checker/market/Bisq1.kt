package de.nokyc.checker.market

import de.nokyc.checker.core.Market
import de.nokyc.checker.core.Methods
import de.nokyc.checker.core.Offer
import de.nokyc.checker.crypto.Hashes
import de.nokyc.checker.crypto.hex
import de.nokyc.checker.crypto.unhex
import de.nokyc.checker.net.Connector
import de.nokyc.checker.net.Delimited
import de.nokyc.checker.net.ProtoMessage
import de.nokyc.checker.net.ProtoWriter
import java.io.IOException
import java.security.SecureRandom

/**
 * Bisq 1: Die öffentliche Markt-Schnittstelle liefert keine Angebote mehr, deshalb fragt die App wie
 * ein startender Bisq-Client einen Seed-Node über Tor nach den Netzwerkdaten und liest die Angebote heraus.
 */
class Bisq1(private val connector: Connector, private val state: KeyStore, private val seeds: List<String> = SEEDS) {

    fun fetch(marketPrice: Double?): Fetched {
        val errors = ArrayList<String>()
        val found = LinkedHashMap<String, Offer>()
        var truncated = false
        for (seed in seeds.shuffled()) {
            try {
                // Antworten sind in der Größe begrenzt. Bereits bekannte Postfachdaten werden beim
                // nächsten Versuch ausgeschlossen, dann passen die restlichen Angebote hinein.
                for (round in 0 until 4) {
                    val before = state.size
                    val res = request(seed)
                    for (o in parse(res, marketPrice)) found[o.key] = o
                    truncated = res.int(6) != 0L
                    if (!truncated || state.size == before) break
                }
                state.save()
                return Fetched(found.values.toList(), if (truncated) "Antwort des Seed-Nodes war gekürzt, einzelne Angebote können fehlen" else null)
            } catch (e: Exception) {
                errors.add(seed.take(8) + "…: " + (e.message ?: e.javaClass.simpleName))
                if (found.isNotEmpty()) return Fetched(found.values.toList(), "Abfrage unvollständig: " + errors.last())
            }
            if (errors.size >= 3) break
        }
        throw IOException("Kein Bisq-1-Seed-Node erreichbar (" + errors.joinToString("; ") + ")")
    }

    private fun request(seed: String): ProtoMessage {
        val nonce = SecureRandom().nextInt(Int.MAX_VALUE - 1) + 1
        val req = ProtoWriter()
        for (k in state.keys()) req.msg(2, k)
        // Fähigkeit 9 (DAO_STATE) verlangt das Netz von jedem Client. Mehr wird nicht angemeldet,
        // damit der Knoten keine Handelsstatistiken schickt.
        req.bytes(3, byteArrayOf(9)).string(4, VERSION).int(21, nonce.toLong())
        val envelope = ProtoWriter().int(1, 10).msg(2, req.build()).build()
        connector.connect(seed.substringBefore(':'), seed.substringAfter(':').toInt(), 90_000).use { s ->
            s.soTimeout = 120_000
            s.getOutputStream().apply { write(Delimited.frame(envelope)); flush() }
            val inp = s.getInputStream().buffered()
            val end = System.currentTimeMillis() + 5 * 60_000
            while (System.currentTimeMillis() < end) {
                val m = ProtoMessage(Delimited.read(inp, 11 * 1024 * 1024))
                m.message(15)?.let { throw IOException("Knoten beendet die Verbindung: " + it.string(1)) }
                val r = m.message(3) ?: continue
                if (r.int(1).toInt() != nonce) continue
                remember(r)
                return r
            }
        }
        throw IOException("Zeitüberschreitung")
    }

    /** Merkt sich Schlüssel von Daten, die keine Angebote sind, damit sie nicht erneut übertragen werden. */
    private fun remember(r: ProtoMessage) {
        for (w in r.all(3)) runCatching {
            val entry = w.message().let { it.message(1) ?: it.message(2)?.message(1) } ?: return@runCatching
            val payload = entry.message(1) ?: return@runCatching
            if (payload.first(6) != null) state.add(Hashes.sha256(payload.raw()))
        }
        for (p in r.all(5)) runCatching {
            val h = p.message().message(1)?.bytes(1)
            if (h != null && h.isNotEmpty()) state.add(h)
        }
    }

    companion object {
        const val VERSION = "1.10.14"

        // Quelle: core/src/main/resources/btc_mainnet.seednodes im Bisq-Repository
        val SEEDS = listOf(
            "y6mvobc6tfp7l3rq2rae7hayvkmy35su33cun2mfdbzd4uw536pqtlyd.onion:8000",
            "xaebw6lpcckkyb2anyzyfynthebek2abqzyhchenfrdqlfktezgtrtqd.onion:8000",
            "33ol66i7crfrnypjlpd7kem3imo6zmjkvxdr6ipcdx3e2skbpcrfzuqd.onion:8000",
            "runbtcsd42pwlfna32ibcrrykrcmozgv6x73sxjrdohkm55v5f6nh6ad.onion:8000",
            "runbtcsdojm6hiyqotmhq7y5k4ws5bda6t3tv7y63c46rt7fx7lt7aid.onion:8000",
            "runbtcsdomqb4rnqg2zokjk4zjzs7pcswzrcgow4zji2qt4toyiabhyd.onion:8000",
        )

        fun parse(response: ProtoMessage, marketPrice: Double?): List<Offer> = response.all(3).mapNotNull { w ->
            runCatching { w.message().message(1)?.message(1)?.message(7)?.let { offer(it, marketPrice) } }.getOrNull()
        }

        private fun offer(p: ProtoMessage, marketPrice: Double?): Offer? {
            if (p.string(11) != "BTC" || p.string(12) != "EUR" || p.int(5) != 2L) return null // 2 = SELL
            if (p.string(36).isNotEmpty()) return null // privates Angebot
            val id = p.string(1)
            val relative = p.int(8) != 0L
            val price: Double?
            val premium: Double?
            if (relative) {
                premium = p.double(7) * 100
                price = marketPrice?.let { it * (1 + p.double(7)) }
            } else {
                price = p.int(6) / 1e4
                premium = premiumOf(price, marketPrice)
            }
            val p2 = price ?: return null // ohne Kurs lässt sich der Euro-Betrag nicht bestimmen
            val max = p.int(9) / 1e8 * p2
            val min = p.int(10) / 1e8 * p2
            val country = p.string(18)
            return Offer(Market.BISQ1, id, min, max, premium, p2, Methods.normalize(listOf(p.string(15))), null,
                "Angebots-ID ${id.substringBefore('-')}" + if (country.isEmpty()) "" else ", Land $country")
        }
    }
}

/** Liste bekannter Schlüssel mit Eintragsdatum; alte Einträge verfallen. */
class KeyStore(private val file: java.io.File?, private val maxAgeDays: Int = 16) {
    private val map = LinkedHashMap<String, Int>()
    private val today = (System.currentTimeMillis() / 86_400_000L).toInt()
    val size get() = map.size

    init {
        runCatching {
            file?.takeIf { it.exists() }?.forEachLine { l ->
                val (k, d) = l.split(' ')
                if (today - d.toInt() <= maxAgeDays) map[k] = d.toInt()
            }
        }
    }

    fun add(key: ByteArray) { if (map.size < 20_000) map.getOrPut(key.hex()) { today } }

    fun keys(): List<ByteArray> = map.keys.map { it.unhex() }

    fun save() {
        val f = file ?: return
        val tmp = java.io.File(f.path + ".tmp")
        tmp.bufferedWriter().use { w -> for ((k, d) in map) w.write("$k $d\n") }
        tmp.renameTo(f)
    }

}
