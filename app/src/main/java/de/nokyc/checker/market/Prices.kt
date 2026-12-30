package de.nokyc.checker.market

import de.nokyc.checker.net.Http
import org.json.JSONObject
import java.io.IOException

/** Vergleichskurs BTC/EUR. Mehrere Quellen, damit ein Ausfall die Prüfung nicht stoppt. */
class Prices(private val http: Http) {
    private class Source(val name: String, val url: String, val read: (JSONObject) -> Double)

    private val sources = listOf(
        Source("mempool.space", "https://mempool.space/api/v1/prices") { it.getDouble("EUR") },
        Source("Kraken", "https://api.kraken.com/0/public/Ticker?pair=XBTEUR") {
            val r = it.getJSONObject("result")
            r.getJSONObject(r.keys().next()).getJSONArray("c").getString(0).toDouble()
        },
        Source("Coinbase", "https://api.coinbase.com/v2/prices/BTC-EUR/spot") { it.getJSONObject("data").getString("amount").toDouble() },
    ) + RoboSats.coordinators.take(2).map { c ->
        Source("RoboSats " + c.name, "http://${c.onion}/api/limits/") { it.getJSONObject("2").getDouble("price") }
    }

    fun btcEur(): Double {
        val errors = ArrayList<String>()
        for (s in sources) {
            try {
                val r = http.get(s.url)
                if (r.status != 200) throw IOException("HTTP ${r.status}")
                val v = s.read(JSONObject(r.body))
                if (v > 100 && v < 1e9) return v
                errors.add(s.name + ": unplausibel")
            } catch (e: Exception) {
                errors.add(s.name + ": " + (e.message ?: e.javaClass.simpleName))
            }
        }
        throw IOException("Kein BTC-Kurs erreichbar (" + errors.joinToString("; ") + ")")
    }
}
