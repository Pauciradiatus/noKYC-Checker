package de.nokyc.checker.market

import de.nokyc.checker.core.Fmt
import de.nokyc.checker.core.Market
import de.nokyc.checker.core.Methods
import de.nokyc.checker.core.Offer
import de.nokyc.checker.net.Http
import de.nokyc.checker.nostr.Event
import de.nokyc.checker.nostr.RelayClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Ergebnis einer Abfrage; [note] nennt Teilausfälle. */
class Fetched(val offers: List<Offer>, val note: String? = null)

internal fun premiumOf(price: Double, market: Double?): Double? = market?.let { (price / it - 1) * 100 }

/** Fragt mehrere Quellen gleichzeitig ab. Fehler gibt es nur, wenn keine einzige antwortet. */
internal fun <T> fetchAll(sources: List<T>, name: (T) -> String, load: (T) -> List<Offer>): Fetched {
    val pool = Executors.newFixedThreadPool(minOf(6, maxOf(1, sources.size)))
    try {
        val jobs = sources.map { s -> s to pool.submit(Callable { load(s) }) }
        val offers = LinkedHashMap<String, Offer>()
        val errors = ArrayList<String>()
        for ((s, job) in jobs) try {
            for (o in job.get()) offers[o.key] = o
        } catch (e: Exception) {
            errors.add(name(s) + ": " + ((e.cause ?: e).message ?: "Fehler"))
        }
        if (errors.size == sources.size) throw IOException(errors.joinToString("; "))
        return Fetched(offers.values.toList(), if (errors.isEmpty()) null else "Nicht erreichbar – " + errors.joinToString("; "))
    } finally {
        pool.shutdownNow()
    }
}

/** RoboSats: direkte Abfrage der Orderbücher aller Koordinatoren über deren Onion-Adresse. */
class RoboSats(private val http: Http) {
    class Coordinator(val name: String, val alias: String, val onion: String)

    fun fetch(): Fetched = fetchAll(coordinators, { it.name }) { c ->
        val r = http.get("http://${c.onion}/api/book/?currency=2&type=1")
        when {
            r.status == 404 && r.body.contains("not_found") -> emptyList()
            r.status != 200 -> throw IOException("HTTP ${r.status}")
            else -> parse(r.body, c)
        }
    }

    companion object {
        // Quelle: frontend/static/federation.json im RoboSats-Repository
        val coordinators = listOf(
            Coordinator("Temple of Sats", "temple", "ngdk7ocdzmz5kzsysa3om6du7ycj2evxp2f2olfkyq37htx3gllwp2yd.onion"),
            Coordinator("TheBigLake", "lake", "4t4jxmivv6uqej6xzx2jx3fxh75gtt65v3szjoqmc4ugdlhipzdat6yd.onion"),
            Coordinator("LibreBazaar", "bazaar", "librebazovfmmkyi2jekraxsuso3mh622avuuzqpejixdl5dhuhb4tid.onion"),
            Coordinator("FreePort", "freeport", "2enoseg66hme76khjjn2qvrhipnzwgwa44mewgrdphrxbhzcxd2vdiqd.onion"),
            Coordinator("Ammanaya", "ammanaya", "ammannjgzybw4qm2odmci7xgolh5grzijidacjxose5tthm375dcopad.onion"),
        )
        private const val WEB = "http://robosatsy56bwqn56qyadmcxkx767hnabg4mihxlmgyt6if5gnuxvzad.onion"

        fun parse(body: String, c: Coordinator): List<Offer> {
            val a = JSONArray(body)
            return (0 until a.length()).mapNotNull { i ->
                val o = a.getJSONObject(i)
                if (o.optInt("type") != 1 || o.optInt("currency") != 2) return@mapNotNull null
                val range = o.optBoolean("has_range")
                val min = o.optString(if (range) "min_amount" else "amount").toDoubleOrNull() ?: return@mapNotNull null
                val max = o.optString(if (range) "max_amount" else "amount").toDoubleOrNull() ?: return@mapNotNull null
                // „bond_size“ ist die Kaution in Prozent und hat nichts mit „premium“ zu tun; sie wird nur angezeigt.
                val bond = o.optString("bond_size").toDoubleOrNull()?.let { ", Bond (Kaution) " + Fmt.percent(it).removePrefix("+") } ?: ""
                Offer(Market.ROBOSATS, c.alias + "/" + o.getLong("id"), min, max, o.optString("premium").toDoubleOrNull(),
                    o.optString("price").toDoubleOrNull(), Methods.normalize(listOf(o.optString("payment_method"))),
                    "$WEB/order/${c.alias}/${o.getLong("id")}", "Koordinator ${c.name}" + bond)
            }
        }
    }
}

/** Hodl Hodl: öffentliche REST-Schnittstelle, seitenweise. */
class HodlHodl(private val http: Http) {
    fun fetch(marketPrice: Double?): Fetched {
        val all = LinkedHashMap<String, Offer>()
        var offset = 0
        var note: String? = null
        while (true) {
            val r = http.get("https://hodlhodl.com/api/v1/offers?filters%5Bside%5D=sell&filters%5Bcurrency_code%5D=EUR" +
                "&pagination%5Blimit%5D=$PAGE&pagination%5Boffset%5D=$offset")
            if (r.status == 403 || r.status == 429 || r.status == 503) {
                throw IOException("Hodl Hodl blockt diese Verbindung (HTTP ${r.status}). Unter „Einstellungen“ lässt sich Hodl Hodl ohne Tor abfragen.")
            }
            if (r.status != 200) throw IOException("HTTP ${r.status}")
            val root = JSONObject(r.body)
            val a = root.optJSONArray("offers") ?: throw IOException("Unerwartete Antwort")
            for (o in parse(a, marketPrice)) all[o.key] = o
            offset += a.length()
            if (a.length() < PAGE) break
            if (offset >= 1000) { note = "Nur die ersten $offset Angebote geprüft"; break }
        }
        return Fetched(all.values.toList(), note)
    }

    companion object {
        private const val PAGE = 100

        fun parse(a: JSONArray, marketPrice: Double?): List<Offer> = (0 until a.length()).mapNotNull { i ->
            val o = a.getJSONObject(i)
            if (o.optString("side") != "sell" || o.optString("currency_code") != "EUR" || o.optString("asset_code", "BTC") != "BTC") return@mapNotNull null
            val price = o.optString("price").toDoubleOrNull() ?: return@mapNotNull null
            val min = o.optString("min_amount").toDoubleOrNull() ?: return@mapNotNull null
            val max = o.optString("max_amount").toDoubleOrNull() ?: return@mapNotNull null
            val pm = o.optJSONArray("payment_method_instructions") ?: JSONArray()
            val t = o.optJSONObject("trader")
            val info = if (t == null) "" else "Anbieter ${t.optString("login")}, ${t.optInt("trades_count")} Trades" +
                (t.optString("rating").toDoubleOrNull()?.let { ", Bewertung ${Math.round(it * 100)} %" } ?: "")
            Offer(Market.HODLHODL, o.getString("id"), min, max, premiumOf(price, marketPrice), price,
                Methods.normalize((0 until pm.length()).map { pm.getJSONObject(it).optString("payment_method_name") }),
                "https://hodlhodl.com/offers/" + o.getString("id"), info)
        }
    }
}

/** Mostro: Angebote sind signierte Nostr-Ereignisse (NIP-69, kind 38383). */
class Mostro(private val relays: List<String>, private val client: RelayClient) {
    fun fetch(marketPrice: Double?): Fetched {
        // Je Adresse (Schlüssel + d-Tag) zählt nur das neueste Ereignis, auch über Relays hinweg.
        val newest = java.util.concurrent.ConcurrentHashMap<String, Event>()
        val r = fetchAll(relays, { it.substringAfter("://") }) { url ->
            val now = System.currentTimeMillis() / 1000
            val events = client.query(url, JSONObject().put("kinds", JSONArray().put(38383)).put("#y", JSONArray().put("mostro"))
                .put("#f", JSONArray().put("EUR")).put("since", now - 14 * 24 * 3600).put("limit", 500))
            for (e in events) if (e.kind == 38383) newest.merge(e.pubkey + ":" + (e.tag("d")?.firstOrNull() ?: e.id), e) { a, b ->
                if (b.createdAt > a.createdAt) b else a
            }
            emptyList()
        }
        return Fetched(newest.values.mapNotNull { e -> parse(e, marketPrice)?.takeIf { e.isValid() } }, r.note)
    }

    companion object {
        fun parse(e: Event, marketPrice: Double?, now: Long = System.currentTimeMillis() / 1000): Offer? {
            fun v(n: String) = e.tag(n)?.firstOrNull()
            if (v("y")?.lowercase() != "mostro" || v("k") != "sell" || v("f") != "EUR" || v("s") != "pending") return null
            if (v("network")?.let { !it.contains("mainnet") } == true) return null
            if (listOf("expires_at", "expiration").any { t -> v(t)?.toLongOrNull()?.let { it < now } == true }) return null
            val id = v("d") ?: return null
            val fa = e.tag("fa")?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.isNotEmpty() } ?: return null
            val sats = v("amt")?.toLongOrNull() ?: 0
            var premium = v("premium")?.toDoubleOrNull()
            var price = if (marketPrice != null && premium != null) marketPrice * (1 + premium / 100) else null
            if (sats > 0) { // feste Satoshi-Menge: Aufschlag ergibt sich aus dem Kurs
                price = fa.last() / (sats / 1e8)
                premium = premiumOf(price, marketPrice)
            }
            val node = e.tag("y")?.getOrNull(1)
            return Offer(Market.MOSTRO, id, fa.first(), fa.last(), premium, price,
                Methods.normalize(e.tag("pm") ?: emptyList()), v("source"), if (node.isNullOrBlank()) "" else "Mostro-Knoten $node")
        }
    }
}
