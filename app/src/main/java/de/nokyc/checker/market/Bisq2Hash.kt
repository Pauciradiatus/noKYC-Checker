package de.nokyc.checker.market

import de.nokyc.checker.crypto.Hashes
import de.nokyc.checker.net.ProtoMessage
import de.nokyc.checker.net.ProtoWriter

/**
 * Berechnet die Speicherschlüssel des Bisq-2-Netzes. Bisq lässt dabei je Nachrichtentyp und Version
 * einzelne Felder weg (Annotation @ExcludeForHash); die Tabellen bilden das nach.
 */
object Bisq2Hash {
    private class Schema(
        val versionField: Int = 0,
        val always: Set<Int> = emptySet(),
        /** Version → zusätzlich entfernte Felder. */
        val byVersion: Map<Int, Set<Int>> = emptyMap(),
        val nested: Map<Int, String> = emptyMap(),
        val signedVersion: Boolean = true,
    )

    private fun v123(vararg f: Int) = mapOf(1 to f.toSet(), 2 to f.toSet(), 3 to f.toSet())

    private fun merge(a: Map<Int, Set<Int>>, b: Map<Int, Set<Int>>): Map<Int, Set<Int>> =
        (a.keys + b.keys).associateWith { (a[it] ?: emptySet()) + (b[it] ?: emptySet()) }

    private val schemas = mapOf(
        "AuthorizedAccountTimestamp" to Schema(3, setOf(3, 2), nested = mapOf(1 to "AccountTimestamp"), signedVersion = false),
        "AccountTimestamp" to Schema(always = setOf(2)),
        "ReleaseNotification" to Schema(9, setOf(9), merge(v123(8), mapOf(0 to setOf(10), 1 to setOf(10)))),
        "AuthorizedAlertData" to Schema(12, setOf(12), merge(v123(10), mapOf(0 to setOf(14), 1 to setOf(14))), mapOf(8 to "AuthorizedBondedRole")),
        "AuthorizedDifficultyAdjustmentData" to Schema(5, setOf(5), v123(4)),
        "AuthorizedMinRequiredReputationScoreData" to Schema(5, setOf(5), v123(4)),
        "AuthorizedBurningmanListByBlock" to Schema(1, setOf(1)),
        "AuthorizedBondedRole" to Schema(10, setOf(10), merge(v123(8, 9), mapOf(0 to setOf(11, 12, 13), 1 to setOf(11, 12, 13))),
            mapOf(8 to "AuthorizedOracleNode")),
        "AuthorizedOracleNode" to Schema(7, setOf(7), v123(6)),
        "AuthorizedMarketPriceData" to Schema(3, setOf(3), v123(2)),
        "AuthorizedProofOfBurnData" to Schema(5, setOf(5), merge(v123(4), mapOf(0 to setOf(6, 7)))),
        "AuthorizedBondedReputationData" to Schema(6, emptySet(), merge(v123(5), mapOf(0 to setOf(6, 7, 8), 1 to setOf(6, 9)))),
        "AuthorizedTimestampData" to Schema(4, setOf(4), v123(3)),
        "AuthorizedAccountAgeData" to Schema(4, emptySet(), merge(v123(3), mapOf(0 to setOf(4, 5), 1 to setOf(4, 5)))),
        "AuthorizedSignedWitnessData" to Schema(4, emptySet(), merge(v123(3), mapOf(0 to setOf(4, 5), 1 to setOf(4, 5)))),
        "BannedUserProfileData" to Schema(3, setOf(3), v123(2), mapOf(1 to "UserProfile")),
        "UserProfile" to Schema(7, setOf(7), merge(v123(6), mapOf(0 to setOf(8)))),
        "ChatMessage" to Schema(nested = mapOf(6 to "Citation", 23 to "BisqEasyOfferbookMessage")),
        "Citation" to Schema(always = setOf(3)),
        "BisqEasyOfferbookMessage" to Schema(nested = mapOf(1 to "Offer")),
        "MuSigOfferMessage" to Schema(nested = mapOf(1 to "Offer")),
        "Offer" to Schema(always = setOf(12, 13, 14)),
    )

    /** Nachricht ohne die Felder, die Bisq beim Hashen auslässt. */
    fun strip(m: ProtoMessage, type: String): ByteArray {
        val s = schemas[type] ?: return m.raw()
        val f = m.first(s.versionField)
        val version = if (f == null) 0 else if (s.signedVersion) f.sint().toInt() else f.num.toInt()
        val drop = s.always + (s.byVersion[version] ?: emptySet())
        val raw = m.raw()
        val base = m.fields.firstOrNull()?.start ?: 0
        val w = ProtoWriter()
        for (x in m.fields) {
            if (x.number in drop) continue
            val nested = s.nested[x.number]
            if (nested != null) w.msg(x.number, strip(x.message(), nested)) else w.raw(raw.copyOfRange(x.start - base, x.end - base))
        }
        return w.build()
    }

    private fun strippedAny(any: ProtoMessage): ByteArray {
        val url = any.string(1)
        val value = any.message(2) ?: ProtoMessage(ByteArray(0))
        return ProtoWriter().string(1, url).bytes(2, strip(value, url.substringAfterLast('.'))).build()
    }

    fun hash20(data: ByteArray): ByteArray = Hashes.ripemd160(Hashes.sha256(data))

    /** Hash von AuthenticatedData = Speicherschlüssel V1. */
    fun authenticated(d: ProtoMessage): ByteArray {
        val w = ProtoWriter().msg(1, strippedAny(d.message(1) ?: ProtoMessage(ByteArray(0))))
        d.message(10)?.let { w.msg(10, it.raw()) }
        d.message(11)?.let { a -> w.msg(11, ProtoWriter().bytes(2, a.bytes(2)).build()) } // ohne Signatur
        return hash20(w.build())
    }

    fun mailbox(d: ProtoMessage): ByteArray =
        hash20(ProtoWriter().msg(1, (d.message(1) ?: ProtoMessage(ByteArray(0))).raw()).build())

    fun appendOnly(any: ProtoMessage): ByteArray {
        val value = any.message(2) ?: ProtoMessage(ByteArray(0))
        return hash20(strip(value, any.string(1).substringAfterLast('.')))
    }

    fun keyV2(tag: String, dataHash: ByteArray, owner: ByteArray): ByteArray =
        Hashes.ripemd160(tag.toByteArray() + byteArrayOf(0) + dataHash + owner)

    const val TAG_AUTH = "bisq.AuthenticatedDataRequest.storageKeyV2"
    const val TAG_MAILBOX = "bisq.MailboxRequest.storageKeyV2"
    const val TAG_APPEND = "bisq.AddAppendOnlyDataRequest.storageKeyV2"
}
