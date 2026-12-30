package de.nokyc.checker.market

import de.nokyc.checker.core.Market
import de.nokyc.checker.core.Methods
import de.nokyc.checker.core.Offer
import de.nokyc.checker.crypto.Ed25519
import de.nokyc.checker.crypto.Hashes
import de.nokyc.checker.crypto.hex
import de.nokyc.checker.net.Connector
import de.nokyc.checker.net.Delimited
import de.nokyc.checker.net.ProtoMessage
import de.nokyc.checker.net.ProtoWriter
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.math.BigInteger
import java.net.Socket
import java.security.SecureRandom

/**
 * Bisq Easy (Bisq 2): Es gibt keine öffentliche Web-Schnittstelle. Die App meldet sich deshalb über Tor
 * bei einem Seed-Node an und gleicht den Datenbestand ab, wie es Bisq 2 beim Start tut.
 * Beim ersten Mal werden viele Daten geladen, danach nur noch Änderungen.
 */
class BisqEasy(private val connector: Connector, private val store: Bisq2Store, private val seeds: List<String> = SEEDS,
               private val progress: (String) -> Unit = {}) {

    fun fetch(marketPrice: Double?): Fetched {
        val errors = ArrayList<String>()
        for (seed in seeds.shuffled()) {
            try {
                val complete = sync(seed)
                return Fetched(offers(marketPrice), if (complete) null else "Erstabgleich läuft noch (${store.size} Einträge), wird beim nächsten Durchlauf fortgesetzt")
            } catch (e: Exception) {
                errors.add(seed.take(8) + "…: " + (e.message ?: e.javaClass.simpleName))
            } finally {
                store.save()
            }
        }
        throw IOException("Kein Bisq-2-Seed-Node erreichbar (" + errors.joinToString("; ") + ")")
    }

    fun offers(marketPrice: Double?): List<Offer> =
        store.offerMessages().mapNotNull { runCatching { parseOffer(ProtoMessage(it), marketPrice) }.getOrNull() }.associateBy { it.key }.values.toList()

    private fun sync(seed: String): Boolean {
        Session(connector, seed).use { s ->
            val end = System.currentTimeMillis() + 10 * 60_000
            for (round in 1..40) {
                if (System.currentTimeMillis() > end) return false
                progress("Bisq Easy: Abgleich, Runde $round (${store.size} Einträge)")
                val inv = s.inventory(store.filter(s.useV2), s.useV2)
                var added = 0
                var pastOffers = false
                for (e in inv.all(1)) runCatching {
                    val m = e.message()
                    if (store.apply(m)) added++
                    // Der Knoten schickt erst alle Angebote, dann Löschungen, dann Postfachdaten.
                    if (m.first(4) != null || m.first(5) != null || m.first(6) != null) pastOffers = true
                }
                store.save()
                if (inv.int(2) == 0L || pastOffers) return true
                if (added == 0) throw IOException("Abgleich kommt nicht voran")
            }
        }
        return false
    }

    /** Eine angemeldete Verbindung zu einem Bisq-2-Knoten. */
    private class Session(connector: Connector, private val seed: String) : AutoCloseable {
        private val socket: Socket = connector.connect(seed.substringBefore(':'), seed.substringAfter(':').toInt(), 90_000)
        private val inp: InputStream = socket.getInputStream().buffered()
        private var counter = 1
        private var load = 0.1
        private var factor = 1.0
        val useV2: Boolean

        init {
            try {
                socket.soTimeout = 120_000
                val res = handshake()
                val features = features(res.message(1) ?: throw IOException("Anmeldung ohne Antwort"))
                useV2 = 6 in features
                if (!useV2 && 1 !in features) throw IOException("Knoten bietet keinen passenden Abgleich an")
                res.message(2)?.let { load = it.double(1); factor = it.double(2) }
            } catch (e: Exception) {
                runCatching { socket.close() }
                throw e
            }
        }

        private fun features(cap: ProtoMessage): Set<Int> {
            val out = HashSet<Int>()
            for (f in cap.all(3)) if (f.wire == 0) out.add(f.num.toInt()) else f.bytes().forEach { out.add(it.toInt()) }
            return out
        }

        private fun handshake(): ProtoMessage {
            // Für jede Verbindung eine neue Wegwerf-Identität; das Protokoll verlangt eine signierte Onion-Adresse.
            val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val me = Ed25519.onionAddress(Ed25519.publicKey(key))
            val now = System.currentTimeMillis()
            val address = ProtoWriter().string(1, me).sint(2, 1000).build()
            val sig = Ed25519.sign("$me:1000|$seed@$now".toByteArray(), key)
            val networkLoad = ProtoWriter().double(1, 0.1).double(2, 1.0).build()
            fun request(forHash: Boolean): ByteArray {
                val cap = ProtoWriter().msg(1, address).string(2, "TOR")
                if (!forHash) cap.bytes(3, byteArrayOf(1, 5, 6)).sint(4, 1)
                cap.string(5, VERSION)
                val r = ProtoWriter().msg(1, cap.build()).msg(2, sig).msg(3, networkLoad).sint(4, now).build()
                return ProtoWriter().msg(1, r).build()
            }
            send(request(false), request(true), 0.05, 0)
            return ProtoMessage(Delimited.read(inp, 64 * 1024)).message(3)?.message(2) ?: throw IOException("Anmeldung abgelehnt")
        }

        fun inventory(entries: ByteArray, v2: Boolean): ProtoMessage {
            val nonce = SecureRandom().nextInt()
            val filter = ProtoWriter().int(1, if (v2) 3 else 1).msg(10, entries).build()
            fun request(forHash: Boolean): ByteArray {
                val r = ProtoWriter().msg(1, filter).sint(2, nonce.toLong())
                if (!forHash) r.sint(3, 1)
                return ProtoWriter().msg(10, r.build()).build()
            }
            send(request(false), request(true), 0.25, counter++)
            val end = System.currentTimeMillis() + 4 * 60_000
            while (System.currentTimeMillis() < end) {
                val m = ProtoMessage(Delimited.read(inp, 4 * 1024 * 1024)).message(3) ?: continue
                m.message(3)?.let { throw IOException("Knoten beendet die Verbindung: " + it.string(1)) }
                val r = m.message(11) ?: continue // andere Netzmeldungen ignorieren
                if (r.sint(2).toInt() == nonce) return r.message(1) ?: ProtoMessage(ByteArray(0))
            }
            throw IOException("Zeitüberschreitung beim Abgleich")
        }

        private fun send(message: ByteArray, forHash: ByteArray, cost: Double, counter: Int) {
            val difficulty = (65536.0 * cost * load.coerceIn(0.01, 1.0) * factor).coerceIn(128.0, 1048576.0)
            val challenge = Hashes.sha256(seed.toByteArray() + BigInteger.valueOf(counter.toLong()).toByteArray())
            val pow = proofOfWork(Bisq2Hash.hash20(forHash), challenge, difficulty)
            val token = ProtoWriter().int(1, 3).msg(12, ProtoWriter().msg(1, pow).sint(2, counter.toLong()).build()).build()
            val envelope = ProtoWriter().sint(1, 1).msg(2, token).msg(3, message).build()
            socket.getOutputStream().apply { write(Delimited.frame(envelope)); flush() }
        }

        /** Hashcash-Arbeitsnachweis, den Bisq 2 als Schutz vor Spam für jede Nachricht verlangt. */
        private fun proofOfWork(payload: ByteArray, challenge: ByteArray, difficulty: Double): ByteArray {
            val start = System.currentTimeMillis()
            val zeros = Math.getExponent(maxOf(Math.nextDown(difficulty), 0.5)) + 1
            val pre = payload + challenge + ByteArray(8)
            val md = java.security.MessageDigest.getInstance("SHA-256")
            var n = 0L
            while (true) {
                n++
                for (i in 0 until 8) pre[pre.size - 1 - i] = (n ushr (8 * i)).toByte()
                if (leadingZeros(md.digest(pre)) > zeros) break
            }
            return ProtoWriter().bytes(1, payload).sint(2, n).msg(3, challenge).double(4, difficulty)
                .bytes(5, pre.copyOfRange(pre.size - 8, pre.size)).sint(6, System.currentTimeMillis() - start).build()
        }

        private fun leadingZeros(h: ByteArray): Int {
            var n = 0
            for (b in h) {
                val v = b.toInt() and 0xff
                if (v == 0) { n += 8; continue }
                return n + Integer.numberOfLeadingZeros(v) - 24
            }
            return n
        }

        override fun close() { runCatching { socket.close() } }
    }

    companion object {
        const val VERSION = "2.1.16"

        // Quelle: apps/desktop/desktop-app/src/main/resources/desktop.conf im Bisq-2-Repository
        val SEEDS = listOf(
            "bamtaywhjw7nnrmgtybejra6qlcxcl63k2y7ji7ymwzo2l6crxguoyad.onion:1000",
            "plur5t7zhcf45bltdhtb4o43p726dqhibc6xo2lhjfxctjcoinlclaid.onion:1000",
            "ljtn3q7fkb7nqo6umkz36qip5fb46y43hajlkjl5zncctzii5wcsthyd.onion:1000",
        )

        /** Liest aus einer Offerbook-Nachricht (ChatMessage) ein Verkaufsangebot BTC/EUR. */
        fun parseOffer(chat: ProtoMessage, marketPrice: Double?): Offer? {
            val o = chat.message(23)?.message(1) ?: return null
            val market = o.message(4) ?: return null
            if (market.string(1) != "BTC" || market.string(2) != "EUR" || o.int(5) != 2L) return null // 2 = SELL
            val spec = o.message(7) ?: return null
            val fix = spec.message(1)
            val float = spec.message(2)
            val price: Double?
            val premium: Double?
            if (fix != null) {
                price = (fix.message(1) ?: return null).sint(1) / 1e4
                premium = premiumOf(price, marketPrice)
            } else {
                val pct = float?.double(1) ?: 0.0
                premium = pct * 100
                price = marketPrice?.let { it * (1 + pct) }
            }
            val amount = o.message(6) ?: return null
            val single = amount.message(1)
            val range = amount.message(2)
            val part = single ?: range ?: return null
            val lo = part.sint(1)
            val hi = if (single != null) lo else part.sint(2)
            val inEuro = part.first(11) != null
            val unit = if (inEuro) 1e-4 else (price ?: return null) * 1e-8
            val methods = o.all(10).map { it.message().message(1)?.string(1) ?: "" }.filter { it.isNotEmpty() }
            val id = o.string(1)
            val settle = o.all(9).mapNotNull { it.message().message(1)?.string(1)?.let(::settlement) }
            return Offer(Market.BISQ_EASY, id, lo * unit, hi * unit, premium, price, Methods.normalize(methods), null,
                "Angebots-ID ${id.take(8)}" + if (settle.isEmpty()) "" else ", Auszahlung " + settle.joinToString("/"))
        }

        private fun settlement(name: String) = when (name) {
            "MAIN_CHAIN" -> "on-chain"
            "LN" -> "Lightning"
            else -> name
        }
    }
}

/** Lokaler Bestand: Schlüssel aller bekannten Netzwerkeinträge und die Offerbook-Nachrichten. */
class Bisq2Store(private val file: File?) {
    private class Entry(val v1: ByteArray, val v2: ByteArray, val seq: Int, val signedV2: Boolean, val removal: Boolean,
                        val sequential: Boolean, val day: Int, val offer: ByteArray?)

    private val map = LinkedHashMap<String, Entry>()
    private val today = (System.currentTimeMillis() / 86_400_000L).toInt()
    val size get() = map.size

    init { runCatching { load() }.onFailure { map.clear() } }

    fun offerMessages(): List<ByteArray> {
        val oldest = System.currentTimeMillis() - 10L * 86_400_000L // Angebote gelten im Netz zehn Tage
        val removed = map.values.filter { it.removal }.map { it.v1.hex() to it.seq }.toMap()
        return map.values.filter { e ->
            e.offer != null && (removed[e.v1.hex()]?.let { it < e.seq } ?: true) && ProtoMessage(e.offer).sint(7) > oldest
        }.map { it.offer!! }
    }

    /** Übernimmt einen Eintrag; false, wenn er nichts Neues enthält. */
    fun apply(r: ProtoMessage): Boolean {
        r.message(1)?.let { add ->
            val sd = add.message(1) ?: return false
            val d = sd.message(1) ?: return false
            val h = Bisq2Hash.authenticated(d)
            val any = d.message(1)
            val chat = any?.takeIf { it.string(1).endsWith(".ChatMessage") }?.message(2)
            val offer = chat?.takeIf { it.message(23)?.first(1) != null }?.raw()
            return put(h, Bisq2Hash.keyV2(Bisq2Hash.TAG_AUTH, h, add.bytes(3)), sd.sint(2).toInt(), add.bytes(4).isNotEmpty(), false, true, offer)
        }
        r.message(2)?.let { rm ->
            return put(rm.bytes(2), Bisq2Hash.keyV2(Bisq2Hash.TAG_AUTH, rm.bytes(2), rm.bytes(3)), rm.sint(4).toInt(),
                rm.bytes(9).isNotEmpty(), true, true, null)
        }
        r.message(4)?.let { add ->
            val sd = add.message(1) ?: return false
            val h = Bisq2Hash.mailbox(sd.message(1) ?: return false)
            return put(h, Bisq2Hash.keyV2(Bisq2Hash.TAG_MAILBOX, h, sd.bytes(5)), sd.sint(2).toInt(), add.bytes(4).isNotEmpty(), false, true, null)
        }
        r.message(5)?.let { rm ->
            // Löschungen im Postfach tragen die höchste Folgenummer.
            return put(rm.bytes(2), Bisq2Hash.keyV2(Bisq2Hash.TAG_MAILBOX, rm.bytes(2), rm.bytes(3)), Int.MAX_VALUE,
                rm.bytes(8).isNotEmpty(), true, true, null)
        }
        r.message(6)?.let { a ->
            val h = Bisq2Hash.appendOnly(a.message(1) ?: return false)
            return put(h, Bisq2Hash.keyV2(Bisq2Hash.TAG_APPEND, h, ByteArray(0)), 0, true, false, false, null)
        }
        return false
    }

    private fun put(v1: ByteArray, v2: ByteArray, seq: Int, signedV2: Boolean, removal: Boolean, sequential: Boolean, offer: ByteArray?): Boolean {
        val k = v2.hex()
        val old = map[k]
        if (old != null && (old.seq > seq || (old.seq == seq && old.removal == removal && (old.signedV2 || !signedV2)))) return false
        map[k] = Entry(v1, v2, seq, signedV2, removal, sequential, today, offer)
        return true
    }

    /** HashSetFilter: sagt dem Knoten, welche Einträge er nicht mehr schicken muss. */
    fun filter(v2: Boolean): ByteArray {
        val w = ProtoWriter()
        // Bisq sortiert die Einträge vor der Prüfung des Arbeitsnachweises (Vergleich mit vorzeichenbehafteten Bytes).
        val order = Comparator<Entry> { a, b ->
            val x = if (v2) a.v2 else a.v1
            val y = if (v2) b.v2 else b.v1
            for (i in 0 until minOf(x.size, y.size)) if (x[i] != y[i]) return@Comparator x[i].compareTo(y[i])
            x.size - y.size
        }
        for (e in map.values.toList().takeLast(100_000).sortedWith(order)) {
            val seq = when {
                !e.sequential -> 0
                !v2 || e.signedV2 -> e.seq
                e.removal -> 0
                else -> -e.seq
            }
            w.msg(1, ProtoWriter().msg(1, if (v2) e.v2 else e.v1).sint(2, seq.toLong()).build())
        }
        return w.build()
    }

    private fun load() {
        val f = file?.takeIf { it.exists() } ?: return
        DataInputStream(f.inputStream().buffered()).use { i ->
            if (i.readInt() != MAGIC) return
            for (n in 0 until i.readInt()) {
                val v1 = ByteArray(20).also { i.readFully(it) }
                val v2 = ByteArray(20).also { i.readFully(it) }
                val seq = i.readInt()
                val flags = i.readByte().toInt()
                val day = i.readInt()
                val len = i.readInt()
                val offer = if (len < 0) null else ByteArray(len).also { i.readFully(it) }
                if (today - day <= 100) map[v2.hex()] = Entry(v1, v2, seq, flags and 1 != 0, flags and 2 != 0, flags and 4 != 0, day, offer)
            }
        }
    }

    fun save() {
        val f = file ?: return
        val tmp = File(f.path + ".tmp")
        DataOutputStream(tmp.outputStream().buffered()).use { o ->
            o.writeInt(MAGIC)
            o.writeInt(map.size)
            for (e in map.values) {
                o.write(e.v1); o.write(e.v2); o.writeInt(e.seq)
                o.writeByte((if (e.signedV2) 1 else 0) or (if (e.removal) 2 else 0) or (if (e.sequential) 4 else 0))
                o.writeInt(e.day)
                o.writeInt(e.offer?.size ?: -1)
                e.offer?.let { o.write(it) }
            }
        }
        if (!tmp.renameTo(f)) throw IOException("Datenbestand konnte nicht gespeichert werden")
    }

    private companion object { const val MAGIC = 0x4e4b5932 }
}
