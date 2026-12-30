package de.nokyc.checker.core

import de.nokyc.checker.market.Bisq1
import de.nokyc.checker.market.Bisq2Store
import de.nokyc.checker.market.BisqEasy
import de.nokyc.checker.market.Fetched
import de.nokyc.checker.market.HodlHodl
import de.nokyc.checker.market.KeyStore
import de.nokyc.checker.market.Mostro
import de.nokyc.checker.market.Prices
import de.nokyc.checker.market.RoboSats
import de.nokyc.checker.net.Connector
import de.nokyc.checker.net.DirectConnector
import de.nokyc.checker.net.Http
import de.nokyc.checker.nostr.RelayClient
import java.io.File

/** Fragt einen Marktplatz ab. [tor] liefert je Dienst eine eigene, getrennte Tor-Verbindung. */
class Scanner(private val tor: (String) -> Connector, private val dir: File?, private val mostroRelays: List<String>,
              private val hodlHodlDirect: Boolean, private val progress: (String) -> Unit = {}) {

    fun price(): Double = Prices(Http(tor("price"), 40_000)).btcEur()

    fun fetch(market: Market, price: Double?): Fetched = when (market) {
        Market.ROBOSATS -> RoboSats(Http(tor("robosats"), 90_000)).fetch()
        Market.HODLHODL -> HodlHodl(Http(if (hodlHodlDirect) DirectConnector else tor("hodlhodl"))).fetch(price)
        Market.MOSTRO -> Mostro(mostroRelays, RelayClient(tor("mostro"))).fetch(price)
        Market.BISQ1 -> Bisq1(tor("bisq1"), KeyStore(dir?.let { File(it, "bisq1.keys") })).fetch(price)
        Market.BISQ_EASY -> BisqEasy(tor("bisqeasy"), Bisq2Store(dir?.let { File(it, "bisq2.store") }), progress = progress).fetch(price)
    }
}

object Alerts {
    private const val MAX_LISTED = 10

    fun title(offers: List<Offer>): String =
        if (offers.size == 1) "BTC-Angebot auf ${offers[0].market.label}" else "${offers.size} neue BTC-Angebote"

    fun line(o: Offer): String = "${o.amountText()} · ${o.premiumText()} · ${o.methods.joinToString(", ").ifEmpty { "Zahlungsmethode unbekannt" }}"

    fun text(offers: List<Offer>): String {
        val sb = StringBuilder(title(offers)).append("\n")
        for (o in offers.take(MAX_LISTED)) {
            sb.append("\n").append(o.market.label).append("\n").append(line(o)).append("\n")
            o.priceEur?.let { sb.append("Kurs: ").append(Fmt.eur(Math.rint(it))).append("\n") }
            if (o.info.isNotEmpty()) sb.append(o.info).append("\n")
            o.link?.let { sb.append(it).append("\n") }
        }
        if (offers.size > MAX_LISTED) sb.append("\n… und ").append(offers.size - MAX_LISTED).append(" weitere in der App")
        return sb.toString().trim()
    }
}
