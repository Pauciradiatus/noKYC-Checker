package de.nokyc.checker.core

import java.io.File
import java.util.TreeMap

class HistoryPoint(val time: Long, val value: Double)

/**
 * Verlauf des Premiums je Marktplatz (Median aller EUR-Verkaufsangebote einer Prüfung).
 * Neue Werte werden angehängt; beim Laden verdichtet: Stundenmittel, nach 60 Tagen Tagesmittel.
 */
class History(private val file: File?, now: Long = System.currentTimeMillis()) {
    private val data = HashMap<Market, ArrayList<HistoryPoint>>()

    init {
        var lines = 0
        if (file != null && file.exists()) file.forEachLine { l ->
            lines++
            runCatching {
                val p = l.split(' ')
                val v = p[2].toDouble()
                if (!v.isNaN() && !v.isInfinite()) data.getOrPut(Market.valueOf(p[1])) { ArrayList() }.add(HistoryPoint(p[0].toLong(), v))
            }
        }
        for ((m, l) in data.entries.toList()) data[m] = compact(l, now)
        val kept = data.values.sumOf { it.size }
        file?.takeIf { kept < lines }?.let { f -> runCatching {
            val tmp = File(f.path + ".tmp")
            tmp.bufferedWriter().use { w -> for ((m, l) in data) for (p in l) w.write("${p.time} ${m.name} ${p.value}\n") }
            tmp.renameTo(f)
        } }
    }

    private fun compact(l: List<HistoryPoint>, now: Long): ArrayList<HistoryPoint> {
        val groups = TreeMap<Long, ArrayList<HistoryPoint>>()
        for (p in l) {
            val age = now - p.time
            if (age > KEEP_DAYS * DAY) continue
            val step = if (age > 60 * DAY) DAY else HOUR
            groups.getOrPut(p.time / step * step) { ArrayList() }.add(p)
        }
        return ArrayList(groups.values.map { g -> HistoryPoint(g.map { it.time }.average().toLong(), g.map { it.value }.average()) })
    }

    @Synchronized fun add(m: Market, offers: List<Offer>, now: Long = System.currentTimeMillis()) {
        val v = median(offers.mapNotNull { it.premium }) ?: return
        data.getOrPut(m) { ArrayList() }.add(HistoryPoint(now, v))
        file?.let { f -> runCatching { f.appendText("$now ${m.name} $v\n") } }
    }

    @Synchronized fun first(): Long? {
        var t: Long? = null
        for (l in data.values) for (p in l) if (t == null || p.time < t) t = p.time
        return t
    }

    @Synchronized fun range(m: Market, from: Long, to: Long): List<HistoryPoint> = (data[m] ?: emptyList<HistoryPoint>()).filter { it.time in from until to }

    companion object {
        const val HOUR = 3_600_000L
        const val DAY = 24 * HOUR
        private const val KEEP_DAYS = 5 * 366L

        fun median(v: List<Double>): Double? {
            if (v.isEmpty()) return null
            val s = v.sorted()
            return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
        }
    }
}
