package de.nokyc.checker.core

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/** Zeichenfläche; in der App ein Canvas, im Test ein Bild. Maße in dp, y ist bei Text die Grundlinie. */
interface Painter {
    fun line(points: List<Pair<Float, Float>>, color: Int, width: Float)
    fun mark(x: Float, y: Float, market: Market, color: Int)
    fun box(l: Float, t: Float, r: Float, b: Float, fill: Int, stroke: Int)
    fun text(s: String, x: Float, y: Float, color: Int, align: Int, bold: Boolean = false)
    fun width(s: String, bold: Boolean = false): Float
}

/** Liniendiagramm des Premiums; eine Kurve je Marktplatz, eine gemeinsame Prozentachse. */
class PremiumChart(private val history: History, markets: List<Market>, private val from: Long, private val to: Long) {
    private class P(val bucket: Long, val time: Long, val value: Double)

    private val step: Long = ((to - from) / 100).let { s -> STEPS.firstOrNull { it >= s } ?: STEPS.last() }
    private val series: List<Pair<Market, List<P>>> = markets.map { m ->
        m to history.range(m, from, to).groupBy { (it.time - from) / step }.toSortedMap().map { (b, l) ->
            P(b, from + b * step + step / 2, l.map { it.value }.average())
        }
    }.filter { it.second.isNotEmpty() }
    val isEmpty get() = series.isEmpty()

    private val left = 44f
    private val right = 14f
    private val top = 10f
    private val bottom = 24f

    private fun x(t: Long, w: Float) = left + (w - left - right) * ((t - from).toDouble() / (to - from)).toFloat()

    /** Nächstliegende Stelle mit Daten zu einer berührten x-Position. */
    fun nearest(px: Float, w: Float): Long? = series.flatMap { it.second }.minByOrNull { abs(x(it.time, w) - px) }?.bucket

    fun draw(p: Painter, w: Float, h: Float, selected: Long?) {
        val values = series.flatMap { s -> s.second.map { it.value } }
        val rawLo = minOf(0.0, values.minOrNull() ?: 0.0)
        val rawHi = maxOf(0.0, values.maxOrNull() ?: 0.0).let { if (it - rawLo < 1) rawLo + 1 else it }
        val tick = TICKS.firstOrNull { (rawHi - rawLo) / it <= 5 } ?: ((rawHi - rawLo) / 5)
        val lo = floor(rawLo / tick) * tick
        val hi = ceil(rawHi / tick) * tick
        fun y(v: Double) = top + (h - top - bottom) * ((hi - v) / (hi - lo)).toFloat()

        for (i in 0..Math.round((hi - lo) / tick).toInt()) {
            val v = lo + i * tick
            val zero = abs(v) < 1e-9
            p.line(listOf(left to y(v), w - right to y(v)), if (zero) AXIS else GRID, 1f)
            p.text(tickText(v, tick), left - 6, y(v) + 4, DIM, 1)
        }
        val days = (to - from).toDouble() / History.DAY
        val format = SimpleDateFormat(if (days <= 2.1) "HH:mm" else if (days <= 200) "dd.MM." else "MMM yy", Locale.GERMANY)
        if (days <= 2.1 || days > 200) {
            for (i in 0 until 4) {
                val t = from + (to - from) * (2 * i + 1) / 8
                p.text(format.format(Date(t)), x(t, w), h - 6, DIM, 0)
            }
        } else { // gleichmäßig in ganzen Tagen, jeweils ab Mitternacht
            val c = Calendar.getInstance().apply {
                timeInMillis = to - 1
                for (f in listOf(Calendar.HOUR_OF_DAY, Calendar.MINUTE, Calendar.SECOND, Calendar.MILLISECOND)) set(f, 0)
            }
            while (c.timeInMillis >= from) {
                val tx = x(c.timeInMillis, w)
                if (tx < w - 16) p.text(format.format(c.time), tx, h - 6, DIM, 0)
                c.add(Calendar.DAY_OF_MONTH, -ceil(days / 4).toInt())
            }
        }

        // Lücken (App aus, Marktplatz nicht erreichbar) werden nicht überbrückt.
        val gap = maxOf(3 * step, 12 * History.HOUR)
        for ((m, l) in series) {
            val c = color(m)
            var part = ArrayList<P>()
            fun flush() {
                if (part.size == 1) p.line(listOf(x(part[0].time, w) - 1.5f to y(part[0].value), x(part[0].time, w) + 1.5f to y(part[0].value)), c, 3f)
                else if (part.size > 1) p.line(part.map { x(it.time, w) to y(it.value) }, c, 2f)
                part = ArrayList()
            }
            for (q in l) {
                if (part.isNotEmpty() && q.time - part.last().time > gap) flush()
                part.add(q)
            }
            flush()
        }
        for ((m, l) in series) p.mark(x(l.last().time, w), y(l.last().value), m, color(m))

        if (selected != null) tooltip(p, w, h, selected, ::y)
    }

    private fun tooltip(p: Painter, w: Float, h: Float, bucket: Long, y: (Double) -> Float) {
        val hits = series.mapNotNull { (m, l) -> l.firstOrNull { it.bucket == bucket }?.let { m to it } }
        if (hits.isEmpty()) return
        val t = hits[0].second.time
        val cx = x(t, w)
        p.line(listOf(cx to top, cx to h - bottom), AXIS, 1f)
        for ((m, q) in hits) p.mark(cx, y(q.value), m, color(m))
        val title = SimpleDateFormat(if (step < History.DAY) "EE dd.MM. HH:mm" else "dd.MM.yyyy", Locale.GERMANY).format(Date(t))
        val rows = hits.sortedByDescending { it.second.value }.map { Triple(it.first, Fmt.percent(it.second.value), it.first.label) }
        val vw = rows.maxOf { p.width(it.second, true) }
        val bw = maxOf(p.width(title), 22 + vw + 8 + rows.maxOf { p.width(it.third) }) + 20
        val bh = 26f + rows.size * 18
        val l = if (cx + 12 + bw <= w) cx + 12 else maxOf(0f, cx - 12 - bw)
        p.box(l, top, l + bw, top + bh, TIP, AXIS)
        p.text(title, l + 10, top + 17, DIM, -1)
        for ((i, r) in rows.withIndex()) {
            val by = top + 35 + i * 18
            p.mark(l + 16, by - 4, r.first, color(r.first))
            p.text(r.second, l + 32, by, TEXT, -1, true)
            p.text(r.third, l + 32 + vw + 8, by, DIM, -1)
        }
    }

    private fun tickText(v: Double, tick: Double): String {
        val r = if (abs(v) < 1e-9) 0.0 else v
        return String.format(Locale.GERMANY, if (tick < 1) "%.1f %%" else "%.0f %%", r)
    }

    companion object {
        private val STEPS = longArrayOf(1, 2, 3, 6, 12, 24, 72, 168, 720).map { it * History.HOUR }
        private val TICKS = listOf(0.5, 1.0, 2.0, 5.0, 10.0, 20.0, 50.0, 100.0)
        private const val GRID = 0xFF2F3540.toInt()
        private const val AXIS = 0xFF687181.toInt()
        private const val DIM = 0xFFA6AEBB.toInt()
        private const val TEXT = 0xFFF1F3F6.toInt()
        private const val TIP = 0xFF14161B.toInt()

        /** Feste Farbe je Marktplatz, auf Unterscheidbarkeit bei Farbfehlsichtigkeit geprüft. */
        fun color(m: Market): Int = when (m) {
            Market.BISQ1 -> 0xFF3987E5.toInt()
            Market.BISQ_EASY -> 0xFFD95926.toInt()
            Market.ROBOSATS -> 0xFF199E70.toInt()
            Market.HODLHODL -> 0xFFC98500.toInt()
            Market.MOSTRO -> 0xFFD55181.toInt()
        }

        /** Zusätzliche Form, damit die Zuordnung nicht allein an der Farbe hängt. */
        fun symbol(m: Market): String = when (m) {
            Market.BISQ1 -> "●"
            Market.BISQ_EASY -> "■"
            Market.ROBOSATS -> "▲"
            Market.HODLHODL -> "◆"
            Market.MOSTRO -> "▼"
        }

        /** Umriss der Form um den Nullpunkt; leer = Kreis. */
        fun outline(m: Market): List<Pair<Float, Float>> = when (m) {
            Market.BISQ1 -> emptyList()
            Market.BISQ_EASY -> listOf(-4f to -4f, 4f to -4f, 4f to 4f, -4f to 4f)
            Market.ROBOSATS -> listOf(0f to -5f, 5f to 4f, -5f to 4f)
            Market.HODLHODL -> listOf(0f to -5.5f, 5.5f to 0f, 0f to 5.5f, -5.5f to 0f)
            Market.MOSTRO -> listOf(0f to 5f, 5f to -4f, -5f to -4f)
        }
    }
}
