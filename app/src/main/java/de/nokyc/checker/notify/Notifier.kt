package de.nokyc.checker.notify

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import de.nokyc.checker.MainActivity
import de.nokyc.checker.R
import de.nokyc.checker.Repo
import de.nokyc.checker.TorManager
import de.nokyc.checker.core.Alerts
import de.nokyc.checker.core.Offer
import de.nokyc.checker.net.DirectConnector
import de.nokyc.checker.net.Smtp
import de.nokyc.checker.net.SmtpConfig
import org.json.JSONArray
import org.json.JSONObject

enum class Channel(val key: String, val label: String) {
    EMAIL("email", "E-Mail"), TELEGRAM("telegram", "Telegram"), NOSTR("nostr", "Nostr")
}

object Notifier {
    const val CH_OFFERS = "offers"
    const val CH_SERVICE = "service"
    private const val OUTBOX = "outbox"
    private var nextId = 100

    fun createChannels(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_OFFERS, "Neue Angebote", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Pop-up mit Ton, sobald ein passendes Angebot gefunden wird"
            enableVibration(true)
            enableLights(true)
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
        })
        nm.createNotificationChannel(NotificationChannel(CH_SERVICE, "Überwachung", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Zeigt an, dass die Überwachung läuft"
            setShowBadge(false)
        })
    }

    fun openApp(c: Context): PendingIntent = PendingIntent.getActivity(c, 0,
        Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE)

    fun local(c: Context, offers: List<Offer>) {
        val lines = offers.take(6).joinToString("\n") { it.market.label + ": " + Alerts.line(it) }
        local(c, Alerts.title(offers), if (offers.size == 1) Alerts.line(offers[0]) else lines)
    }

    @Synchronized
    fun local(c: Context, title: String, text: String) {
        val n = Notification.Builder(c, CH_OFFERS).setSmallIcon(R.drawable.ic_stat).setContentTitle(title)
            .setContentText(text.lineSequence().first()).setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openApp(c)).setAutoCancel(true).setCategory(Notification.CATEGORY_EVENT)
            .setColor(0xFFF7931A.toInt()).build()
        c.getSystemService(NotificationManager::class.java).notify(nextId++, n)
    }

    fun enabled(ch: Channel) = Repo.settings.flag("n_" + ch.key)

    /** Verschickt sofort über einen Kanal und meldet Fehler als Ausnahme. */
    fun send(ch: Channel, title: String, text: String): String {
        val s = Repo.settings
        when (ch) {
            Channel.EMAIL -> {
                val from = s.text("mail_from").trim().ifEmpty { s.text("mail_user").trim() }
                val cfg = SmtpConfig(s.text("mail_host").trim(), s.text("mail_port", "465").trim().toIntOrNull() ?: 465,
                    s.text("mail_user").trim(), s.secret("s_mail_pass"), from, s.text("mail_to").trim().ifEmpty { from })
                require(cfg.host.isNotEmpty()) { "Mailserver fehlt" }
                Smtp(if (s.flag("mail_tor")) TorManager.connector("mail") else DirectConnector, cfg).send(title, text)
                return "E-Mail an ${cfg.to} gesendet"
            }
            Channel.TELEGRAM -> {
                Telegram(TorManager.connector("telegram"), s.secret("s_tg_token").trim()).send(s.text("tg_chat"), text)
                return "Telegram-Nachricht gesendet"
            }
            Channel.NOSTR -> {
                val n = NostrDm(TorManager.connector("nostr-dm"), s.nostrSecret(), s.nostrRelays).send(s.text("nostr_to"), text, s.flag("nostr_legacy"))
                return "Nostr-DM von $n Relay(s) angenommen"
            }
        }
    }

    /** Legt die Meldung für alle aktiven Kanäle in den Postausgang; [flush] verschickt sie. */
    @Synchronized
    fun enqueue(offers: List<Offer>) {
        val box = box()
        for (ch in Channel.values()) if (enabled(ch)) {
            box.put(JSONObject().put("c", ch.name).put("s", Alerts.title(offers)).put("t", Alerts.text(offers)).put("d", System.currentTimeMillis()))
        }
        Repo.settings.setSecret(OUTBOX, box.toString())
    }

    private fun box(): JSONArray = runCatching { JSONArray(Repo.settings.secret(OUTBOX)) }.getOrDefault(JSONArray())

    /** Was nicht zugestellt werden kann, bleibt bis zu 24 Stunden für den nächsten Durchlauf liegen. */
    @Synchronized
    fun flush() {
        val box = box()
        if (box.length() == 0) return
        val rest = JSONArray()
        val broken = HashSet<Channel>()
        for (i in 0 until box.length()) {
            val o = box.getJSONObject(i)
            val ch = Channel.valueOf(o.getString("c"))
            if (!enabled(ch)) continue
            if (ch in broken) { rest.put(o); continue }
            try {
                Repo.log(send(ch, o.getString("s"), o.getString("t")))
            } catch (e: Exception) {
                broken.add(ch)
                Repo.log("${ch.label} fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}")
                if (System.currentTimeMillis() - o.getLong("d") < 24 * 3600_000L) rest.put(o)
            }
        }
        Repo.settings.setSecret(OUTBOX, rest.toString())
    }
}
