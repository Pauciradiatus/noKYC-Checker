package de.nokyc.checker

import android.content.Context
import android.os.Handler
import android.os.Looper
import de.nokyc.checker.core.History
import de.nokyc.checker.core.Market
import de.nokyc.checker.core.Offer
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

class MarketState(val lastTry: Long = 0, val lastOk: Long = 0, val total: Int = 0, val error: String? = null, val note: String? = null)

/** Gemeinsamer Zustand von Dienst und Oberfläche; Angebote und Status überstehen einen Neustart. */
object Repo {
    private lateinit var app: Context
    lateinit var settings: Settings
        private set
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val offers = HashMap<Market, List<Offer>>()
    private val states = HashMap<Market, MarketState>()
    private val seen = HashMap<String, Long>()
    private val logLines = ArrayDeque<String>()

    /** Verlauf für die Statistik. */
    val history by lazy { History(File(app.filesDir, "premium.log")) }

    @Volatile var activity: String? = null
        private set
    @Volatile var price: Double? = null
        private set
    @Volatile var priceTime = 0L
        private set

    /** Neue Treffer, die bei geöffneter App als Fenster erscheinen. */
    @Volatile var popup: List<Offer>? = null

    @Synchronized
    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        settings = Settings(app)
        runCatching { load() }.onFailure { log("Gespeicherter Stand war nicht lesbar") }
    }

    fun dir(): File = app.filesDir

    fun listen(l: () -> Unit) { listeners.add(l) }
    fun unlisten(l: () -> Unit) { listeners.remove(l) }
    fun changed() { main.post { for (l in listeners) l() } }

    fun setActivity(s: String?) {
        activity = s
        changed()
    }

    @Synchronized fun log(s: String) {
        logLines.addFirst(SimpleDateFormat("dd.MM. HH:mm:ss", Locale.GERMANY).format(Date()) + "  " + s)
        while (logLines.size > 80) logLines.removeLast()
    }

    @Synchronized fun logText(): String = logLines.joinToString("\n")

    fun setPrice(v: Double) {
        price = v
        priceTime = System.currentTimeMillis()
    }

    /** Kurs, sofern höchstens zwei Stunden alt. */
    fun recentPrice(): Double? = price?.takeIf { System.currentTimeMillis() - priceTime < 2 * 3600_000L }

    @Synchronized fun state(m: Market): MarketState = states[m] ?: MarketState()

    @Synchronized fun success(m: Market, list: List<Offer>, note: String?) {
        val now = System.currentTimeMillis()
        offers[m] = list
        states[m] = MarketState(now, now, list.size, null, note)
        history.add(m, list, now)
        save()
    }

    @Synchronized fun failure(m: Market, message: String) {
        val s = state(m)
        states[m] = MarketState(System.currentTimeMillis(), s.lastOk, s.total, message, null)
        save()
    }

    private val cheapestFirst = Comparator<Offer> { a, b ->
        val c = (a.premium ?: Double.MAX_VALUE).compareTo(b.premium ?: Double.MAX_VALUE)
        if (c != 0) c else a.key.compareTo(b.key)
    }

    /** Passende Angebote; ein Marktplatz ohne Erfolg seit sechs Stunden zählt nicht mehr. */
    @Synchronized fun matches(): List<Offer> {
        val f = settings.filter()
        if (f.problem() != null) return emptyList()
        val oldest = System.currentTimeMillis() - 6 * 3600_000L
        return Market.values().filter { settings.marketEnabled(it) && state(it).lastOk > oldest }
            .flatMap { offers[it] ?: emptyList() }.filter { f.matches(it) }
            .sortedWith(cheapestFirst)
    }

    /** Treffer dieses Marktplatzes, die noch nicht gemeldet wurden; merkt sie sich zugleich. */
    @Synchronized fun takeNew(m: Market): List<Offer> {
        val now = System.currentTimeMillis()
        val fresh = matches().filter { it.market == m && !seen.containsKey(it.key) }
        for (o in fresh) seen[o.key] = now
        seen.entries.removeAll { now - it.value > 60L * 86_400_000L }
        save()
        return fresh
    }

    @Synchronized fun forgetSeen() {
        seen.clear()
        save()
    }

    private fun save() {
        val o = JSONObject()
        o.put("offers", JSONArray().also { a -> for (l in offers.values) for (x in l) a.put(x.toJson()) })
        o.put("states", JSONObject().also { s ->
            for ((m, v) in states) s.put(m.name, JSONObject().put("t", v.lastTry).put("o", v.lastOk).put("n", v.total)
                .put("e", v.error ?: "").put("h", v.note ?: ""))
        })
        o.put("seen", JSONObject().also { s -> for ((k, v) in seen) s.put(k, v) })
        o.put("price", price ?: 0.0).put("priceTime", priceTime)
        runCatching {
            val f = File(app.filesDir, "state.json")
            val tmp = File(app.filesDir, "state.tmp")
            tmp.writeText(o.toString())
            tmp.renameTo(f)
        }.onFailure { log("Speichern fehlgeschlagen: " + it.message) }
    }

    private fun load() {
        val f = File(app.filesDir, "state.json")
        if (!f.exists()) return
        val o = JSONObject(f.readText())
        val a = o.getJSONArray("offers")
        for ((m, l) in (0 until a.length()).map { Offer.fromJson(a.getJSONObject(it)) }.groupBy { it.market }) offers[m] = l
        val s = o.getJSONObject("states")
        for (m in Market.values()) s.optJSONObject(m.name)?.let { v ->
            states[m] = MarketState(v.getLong("t"), v.getLong("o"), v.getInt("n"), v.getString("e").ifEmpty { null }, v.getString("h").ifEmpty { null })
        }
        val k = o.getJSONObject("seen")
        for (x in k.keys()) seen[x] = k.getLong(x)
        price = o.optDouble("price", 0.0).takeIf { it > 0 }
        priceTime = o.optLong("priceTime")
    }
}
