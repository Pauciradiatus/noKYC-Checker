package de.nokyc.checker.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs

enum class Market(val label: String) {
    BISQ1("Bisq 1"), BISQ_EASY("Bisq Easy"), ROBOSATS("RoboSats"), HODLHODL("Hodl Hodl"), MOSTRO("Mostro");

    val isBisq get() = this == BISQ1 || this == BISQ_EASY
}

/** Ein Verkaufsangebot: Jemand verkauft Bitcoin gegen Euro. */
class Offer(
    val market: Market,
    val id: String,
    val minEur: Double,
    val maxEur: Double,
    /** Aufschlag in Prozent zum Marktpreis; null, wenn kein Vergleichskurs vorliegt. */
    val premium: Double?,
    val priceEur: Double?,
    val methods: List<String>,
    val link: String?,
    val info: String = "",
) {
    val key get() = market.name + ":" + id

    fun amountText(): String =
        if (abs(maxEur - minEur) < 0.5) Fmt.eur(maxEur) else Fmt.eur(minEur) + " – " + Fmt.eur(maxEur)

    fun premiumText(): String = premium?.let { Fmt.percent(it) } ?: "unbekannt"

    fun toJson(): JSONObject = JSONObject().put("m", market.name).put("i", id).put("a", minEur).put("b", maxEur)
        .put("p", premium ?: JSONObject.NULL).put("e", priceEur ?: JSONObject.NULL).put("z", JSONArray(methods))
        .put("l", link ?: JSONObject.NULL).put("n", info)

    companion object {
        fun fromJson(o: JSONObject): Offer = Offer(Market.valueOf(o.getString("m")), o.getString("i"), o.getDouble("a"),
            o.getDouble("b"), if (o.isNull("p")) null else o.getDouble("p"), if (o.isNull("e")) null else o.getDouble("e"),
            o.getJSONArray("z").strings(), if (o.isNull("l")) null else o.getString("l"), o.optString("n"))
    }
}

fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }

object Fmt {
    fun eur(v: Double): String =
        if (abs(v - Math.rint(v)) < 0.005) String.format(Locale.GERMANY, "%,.0f €", v) else String.format(Locale.GERMANY, "%,.2f €", v)

    fun percent(v: Double): String = String.format(Locale.GERMANY, "%+.2f %%", if (abs(v) < 0.005) 0.0 else v)
}

/** Einheitliche Namen für die Zahlungsmethoden, die jeder Marktplatz anders schreibt. */
object Methods {
    private class Rule(val name: String, val regex: Regex)

    // Reihenfolge zählt: Erkanntes wird aus dem Text entfernt, bevor die nächste Regel greift.
    private val rules = listOf(
        "SEPA Instant" to "(instant|sofort|echtzeit)[ -]*sepa|sepa[ -]*(\\(eu\\) *)?(instant|inst\\b|echtzeit)|echtzeit[ -]*überweisung",
        "SEPA" to "\\bsepa( *\\((eu|eea)[^)]*\\))?",
        "Revolut" to "\\brevolut\\b",
        "Wise" to "\\b(transfer)?wise( usd)?\\b",
        "PayPal" to "\\bpay ?pal( friends *(&|and) *family)?\\b",
        "N26 / MoneyBeam" to "\\b(n26|money ?beam)( push)?\\b",
        "Bargeld per Post" to "\\b(cash by mail|bargeld per post|bargeld per brief)\\b",
        "Bargeldeinzahlung" to "\\b(cash deposit|bargeldeinzahlung)\\b",
        "Bargeld persönlich" to "\\b(cash f2f|f2f|face[ -]to[ -]face|cash in person|in person|bargeld|efectivo|cash)\\b",
        "Paysera" to "\\bpaysera\\b",
        "Skrill" to "\\bskrill\\b",
        "Neteller" to "\\bneteller\\b",
        "Bizum" to "\\bbizum\\b",
        "Satispay" to "\\bsatispay\\b",
        "MB Way" to "\\bmb ?way\\b",
        "Tikkie" to "\\btikkie\\b",
        "Bancontact / Payconiq" to "\\b(bancontact|payconiq)\\b",
        "Wero" to "\\bwero\\b",
        "Amazon-Gutschein" to "\\bamazon( [a-z]{2,3})?( ?gift ?card| egift ?card| gutschein)?\\b",
        "Paysafecard" to "\\bpaysafe ?card\\b",
        "Western Union" to "\\bwestern ?union\\b",
        "MoneyGram" to "\\bmoney ?gram\\b",
        "Strike" to "\\bstrike\\b",
        "SWIFT" to "\\bswift\\b",
        "Banküberweisung" to "\\b(national bank|same bank|specific banks|(any )?national bank( transfer)?|bank transfer|(sepa )?überweisung|transferencia( bancaria)?|bank wire)\\b",
    ).map { Rule(it.first, Regex(it.second, RegexOption.IGNORE_CASE)) }

    val all: List<String> = rules.map { it.name }

    /** Gibt bekannte Namen zurück; Unbekanntes bleibt als Originaltext erhalten. */
    fun normalize(raw: List<String>): List<String> {
        val out = LinkedHashSet<String>()
        for (r in raw) {
            var t = r.replace('_', ' ')
            for (rule in rules) if (rule.regex.containsMatchIn(t)) {
                out.add(rule.name)
                t = rule.regex.replace(t, "|")
            }
            for (rest in t.split('|', ',')) {
                val x = rest.trim(' ', '-', '/', '+', '&', ';', '.')
                if (x.length > 1) out.add(x)
            }
        }
        return out.toList()
    }
}

class OfferFilter(
    val minEur: Double? = null,
    val maxEur: Double? = null,
    val minPremium: Double? = null,
    val maxPremium: Double? = null,
    /** Gewählte Methoden aus [Methods.all]; leer = alle. */
    val methods: Set<String> = emptySet(),
    /** Freitext-Suchbegriffe für weitere Methoden. */
    val extraMethods: List<String> = emptyList(),
) {
    /** Der Betrag passt, wenn sich Angebotsspanne und gesuchte Spanne überschneiden. */
    fun matches(o: Offer): Boolean {
        if (minEur != null && o.maxEur < minEur - 0.005) return false
        if (maxEur != null && o.minEur > maxEur + 0.005) return false
        if (minPremium != null || maxPremium != null) {
            val p = o.premium ?: return false
            if (minPremium != null && p < minPremium - 0.005) return false
            if (maxPremium != null && p > maxPremium + 0.005) return false
        }
        if (methods.isEmpty() && extraMethods.isEmpty()) return true
        return o.methods.any { m -> m in methods || extraMethods.any { m.contains(it, ignoreCase = true) } }
    }

    fun problem(): String? = when {
        minEur != null && maxEur != null && minEur > maxEur -> "Beim Betrag ist Minimum größer als Maximum."
        minPremium != null && maxPremium != null && minPremium > maxPremium -> "Beim Prämium ist Minimum größer als Maximum."
        else -> null
    }
}
