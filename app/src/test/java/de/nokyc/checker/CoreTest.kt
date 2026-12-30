package de.nokyc.checker

import de.nokyc.checker.core.History
import de.nokyc.checker.core.Market
import de.nokyc.checker.core.Methods
import de.nokyc.checker.core.Offer
import de.nokyc.checker.core.OfferFilter
import de.nokyc.checker.crypto.Bech32
import de.nokyc.checker.crypto.Ed25519
import de.nokyc.checker.crypto.Hashes
import de.nokyc.checker.crypto.Nip44
import de.nokyc.checker.crypto.Secp256k1
import de.nokyc.checker.crypto.hex
import de.nokyc.checker.crypto.unhex
import de.nokyc.checker.market.HodlHodl
import de.nokyc.checker.market.Mostro
import de.nokyc.checker.market.RoboSats
import de.nokyc.checker.nostr.Event
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreTest {
    private fun key(n: Int) = ByteArray(32).also { it[31] = n.toByte() }

    @Test fun hashes() {
        assertEquals("8eb208f7e05d987a9b044a8e98c6b087f15a0bfc", Hashes.ripemd160("abc".toByteArray()).hex())
        assertEquals("3a985da74fe225b2045c172d6bd390bd855f086e3e9d525b46bfe24511431532", Hashes.sha3_256("abc".toByteArray()).hex())
    }

    @Test fun ed25519Rfc8032() {
        val seed = "9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60".unhex()
        assertEquals("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a", Ed25519.publicKey(seed).hex())
        assertTrue(Ed25519.sign(ByteArray(0), seed).hex().startsWith("e5564300c360ac729086e2cc806e828a"))
    }

    @Test fun bip340Vector0() {
        val sig = Secp256k1.sign(ByteArray(32), key(3), ByteArray(32))
        assertEquals("e907831f80848d1069a5371b402410364bdf1c5f8307b0084c55f1ce2dca821525f66a4a85ea8b71e482a74f382d2ce5ebeee8fdb2172f477df4900d310536c0", sig.hex())
        assertTrue(Secp256k1.verify(ByteArray(32), Secp256k1.publicKey(key(3)), sig))
        sig[63] = (sig[63] + 1).toByte()
        assertFalse(Secp256k1.verify(ByteArray(32), Secp256k1.publicKey(key(3)), sig))
    }

    @Test fun nip44() {
        val ck = Nip44.conversationKey(key(1), Secp256k1.publicKey(key(2)))
        assertEquals("c41c775356fd92eadc63ff5a0dc1da211b268cbea22316767095b2871ea1412d", ck.hex())
        assertEquals(ck.hex(), Nip44.conversationKey(key(2), Secp256k1.publicKey(key(1))).hex())
        assertTrue(Nip44.encrypt("a", ck, key(1)).endsWith("Bee0G5VSK0/9YypIObAtDKfYEAjD35uVkHyB0F4DwrcNaCXlCWZKaArsGrY6M9wnuTMxWfp1RTN9Xga8no+kF5Vsb"))
    }

    @Test fun npub() {
        val pub = Secp256k1.publicKey(key(5))
        assertEquals(pub.hex(), Bech32.parsePublicKey(Bech32.encode("npub", pub)).hex())
        assertEquals(pub.hex(), Bech32.parsePublicKey(pub.hex()).hex())
        assertTrue(runCatching { Bech32.parsePublicKey(Bech32.encode("nsec", key(5))) }.isFailure)
    }

    @Test fun paymentMethods() {
        assertEquals(listOf("SEPA Instant", "SEPA", "Revolut"), Methods.normalize(listOf("Instant SEPA SEPA Revolut")))
        assertEquals(listOf("SEPA Instant"), Methods.normalize(listOf("SEPA_INSTANT")))
        assertEquals(listOf("Bargeld per Post", "Bargeld persönlich"), Methods.normalize(listOf("CASH_BY_MAIL", "F2F")))
        assertEquals(listOf("SEPA Instant", "PayPal"), Methods.normalize(listOf("SEPA (EU) Instant", "PayPal")))
        assertEquals(listOf("Wise", "Twint"), Methods.normalize(listOf("TRANSFERWISE", "Twint")))
    }

    @Test fun numbers() {
        assertEquals(1000.0, Settings.parseNumber("1.000")!!, 0.0)
        assertEquals(1000.5, Settings.parseNumber("1.000,50")!!, 0.0)
        assertEquals(2.5, Settings.parseNumber("2.5")!!, 0.0)
        assertEquals(-2.5, Settings.parseNumber("-2,5")!!, 0.0)
        assertNull(Settings.parseNumber(""))
        assertNull(Settings.parseNumber("-"))
    }

    @Test fun filter() {
        val o = Offer(Market.MOSTRO, "x", 100.0, 400.0, 2.0, 51000.0, listOf("SEPA"), null)
        assertTrue(OfferFilter().matches(o))
        assertTrue(OfferFilter(300.0, 800.0, null, 2.0, setOf("SEPA")).matches(o))
        assertFalse(OfferFilter(minEur = 401.0).matches(o))
        assertFalse(OfferFilter(maxEur = 99.0).matches(o))
        assertFalse(OfferFilter(maxPremium = 1.9).matches(o))
        assertFalse(OfferFilter(minPremium = 2.1).matches(o))
        assertFalse(OfferFilter(methods = setOf("Revolut")).matches(o))
        assertTrue(OfferFilter(extraMethods = listOf("sep")).matches(o))
        val unknown = Offer(Market.MOSTRO, "y", 100.0, 100.0, null, null, emptyList(), null)
        assertFalse(OfferFilter(maxPremium = 5.0).matches(unknown))
    }

    @Test fun roboSats() {
        val c = RoboSats.coordinators[0]
        val l = RoboSats.parse("""[{"id":11,"type":1,"currency":2,"amount":null,"has_range":true,"min_amount":"50.00","max_amount":"300.00","payment_method":"Instant SEPA Wise","is_explicit":false,"premium":"3.50","satoshis":null,"escrow_duration":10800,"bond_size":"8.00","price":51750.0},
            {"id":12,"type":0,"currency":2,"amount":"200","has_range":false,"payment_method":"SEPA","premium":"1"}]""", c)
        assertEquals(1, l.size)
        assertEquals(50.0, l[0].minEur, 0.0)
        assertEquals(3.5, l[0].premium!!, 0.0) // nicht mit der Kaution (8 %) verwechselt
        assertTrue(l[0].info, l[0].info.endsWith("Bond (Kaution) 8,00 %"))
        assertEquals(listOf("SEPA Instant", "Wise"), l[0].methods)
    }

    @Test fun hodlHodl() {
        val l = HodlHodl.parse(JSONArray("""[{"id":"A","side":"sell","asset_code":"BTC","currency_code":"EUR","price":"53000.00","min_amount":"100.00","max_amount":"2000.00","payment_method_instructions":[{"payment_method_name":"SEPA (EU)"}]}]"""), 50000.0)
        assertEquals(6.0, l[0].premium!!, 0.001)
        assertEquals(listOf("SEPA"), l[0].methods)
    }

    @Test fun mostro() {
        fun event(vararg extra: Pair<String, String>): Event {
            val t = linkedMapOf("d" to "id1", "k" to "sell", "f" to "EUR", "s" to "pending", "amt" to "0", "premium" to "2", "network" to "mainnet", "y" to "mostro")
            t.putAll(extra)
            return Event.create(key(7), 38383, "", t.map { listOf(it.key, it.value) } + listOf(listOf("fa", "100", "400"), listOf("pm", "SEPA")), 1000)
        }
        assertTrue(event().isValid())
        val o = Mostro.parse(event(), 50000.0, 1000)!!
        assertEquals(100.0, o.minEur, 0.0)
        assertEquals(2.0, o.premium!!, 0.0)
        assertEquals(4.0, Mostro.parse(event("amt" to "769230"), 50000.0, 1000)!!.premium!!, 0.01)
        for (bad in listOf("k" to "buy", "f" to "USD", "s" to "in-progress", "network" to "testnet", "expiration" to "999", "y" to "lnp2pbot")) {
            assertNull(bad.toString(), Mostro.parse(event(bad), 50000.0, 1000))
        }
    }

    @Test fun historyKeepsAndCompacts() {
        val f = java.io.File.createTempFile("premium", ".log").also { it.delete() }
        val now = 1_800_000_000_000L / History.DAY * History.DAY
        fun offers(vararg p: Double?) = p.map { Offer(Market.MOSTRO, "x", 1.0, 1.0, it, null, emptyList(), null) }
        val h = History(f, now)
        h.add(Market.MOSTRO, offers(1.0, 9.0, 3.0, null), now - 1000)
        h.add(Market.MOSTRO, offers(5.0), now - 2000)
        h.add(Market.MOSTRO, offers(null), now - 3000)
        for (i in 1..4) h.add(Market.BISQ1, offers(i.toDouble()), now - 100 * History.DAY + i * History.HOUR)
        assertEquals(3.0, h.range(Market.MOSTRO, now - 1500, now)[0].value, 0.0)
        f.appendText("kaputt\n")
        val again = History(f, now)
        assertEquals(4.0, again.range(Market.MOSTRO, 0, now).single().value, 0.0)
        assertEquals(2.5, again.range(Market.BISQ1, 0, now).single().value, 0.0)
        assertEquals(2, f.readLines().size)
    }
}
