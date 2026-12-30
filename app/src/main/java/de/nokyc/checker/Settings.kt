package de.nokyc.checker

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import de.nokyc.checker.core.Market
import de.nokyc.checker.core.OfferFilter
import de.nokyc.checker.crypto.Secp256k1
import de.nokyc.checker.crypto.hex
import de.nokyc.checker.crypto.unhex
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Einstellungen. Passwörter, Bot-Token und Nostr-Schlüssel liegen mit dem Android-Keystore verschlüsselt. */
class Settings(context: Context) {
    val prefs: SharedPreferences = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun text(key: String, default: String = ""): String = prefs.getString(key, default) ?: default
    fun flag(key: String, default: Boolean = false): Boolean = prefs.getBoolean(key, default)
    fun number(key: String, default: Int): Int = prefs.getInt(key, default)
    fun set(key: String, v: String) = prefs.edit().putString(key, v).apply()
    fun set(key: String, v: Boolean) = prefs.edit().putBoolean(key, v).apply()
    fun set(key: String, v: Int) = prefs.edit().putInt(key, v).apply()

    fun secret(key: String): String {
        val s = text(key)
        if (s.isEmpty()) return ""
        return runCatching {
            val b = Base64.decode(s, Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, masterKey(), GCMParameterSpec(128, b, 0, 12))
            String(c.doFinal(b, 12, b.size - 12), Charsets.UTF_8)
        }.getOrDefault("")
    }

    fun setSecret(key: String, v: String) {
        if (v.isEmpty()) return set(key, "")
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, masterKey())
        set(key, Base64.encodeToString(c.iv + c.doFinal(v.toByteArray()), Base64.NO_WRAP))
    }

    @Synchronized
    private fun masterKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        return g.generateKey()
    }

    /** Absender-Schlüssel der App für Nostr-DMs; wird beim ersten Zugriff erzeugt. */
    @Synchronized
    fun nostrSecret(): ByteArray {
        val s = secret(NOSTR_KEY)
        if (s.length == 64) return s.unhex()
        return Secp256k1.newPrivateKey().also { setSecret(NOSTR_KEY, it.hex()) }
    }

    fun filter(): OfferFilter = OfferFilter(
        parseNumber(text("f_min_eur")), parseNumber(text("f_max_eur")), parseNumber(text("f_min_prem")), parseNumber(text("f_max_prem")),
        (prefs.getStringSet("f_methods", emptySet()) ?: emptySet()).toSet(), splitList(text("f_extra")))

    fun marketEnabled(m: Market) = flag("market_" + m.name, true)

    val interval get() = number("interval", 15)
    val bisqInterval get() = number("interval_bisq", 60)
    val mostroRelays get() = splitList(text("mostro_relays", DEFAULT_MOSTRO_RELAYS))
    val nostrRelays get() = splitList(text("nostr_relays", DEFAULT_NOSTR_RELAYS))

    companion object {
        private const val ALIAS = "nokyc_settings"
        private const val NOSTR_KEY = "s_nostr_key"
        const val DEFAULT_MOSTRO_RELAYS = "wss://relay.mostro.network, wss://nos.lol, wss://relay.damus.io"
        const val DEFAULT_NOSTR_RELAYS = "wss://relay.damus.io, wss://nos.lol, wss://relay.primal.net"

        fun splitList(s: String): List<String> = s.split(',', '\n', ';').map { it.trim() }.filter { it.isNotEmpty() }

        /** Versteht „1.000“, „1.000,50“, „2.5“ und „2,5“. */
        fun parseNumber(text: String): Double? {
            val t = text.replace(" ", "").replace("€", "").replace("%", "")
            return when {
                t.contains(',') -> t.replace(".", "").replace(',', '.')
                Regex("^-?[1-9]\\d{0,2}(\\.\\d{3})+$").matches(t) -> t.replace(".", "")
                else -> t
            }.toDoubleOrNull()?.takeIf { !it.isNaN() && !it.isInfinite() }
        }
    }
}
