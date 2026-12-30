package de.nokyc.checker

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS
import android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
import android.provider.Settings.EXTRA_APP_PACKAGE
import android.provider.Settings.EXTRA_CHANNEL_ID
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import de.nokyc.checker.core.Alerts
import de.nokyc.checker.core.Fmt
import de.nokyc.checker.core.History
import de.nokyc.checker.core.Market
import de.nokyc.checker.core.Methods
import de.nokyc.checker.core.Offer
import de.nokyc.checker.core.PremiumChart
import de.nokyc.checker.crypto.Bech32
import de.nokyc.checker.crypto.Secp256k1
import de.nokyc.checker.notify.Channel
import de.nokyc.checker.notify.Notifier
import de.nokyc.checker.notify.Telegram
import de.nokyc.checker.ui.ChartView
import de.nokyc.checker.ui.Colors
import de.nokyc.checker.ui.FlowLayout
import de.nokyc.checker.ui.Ui
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var ui: Ui
    private lateinit var scroll: ScrollView
    private lateinit var content: LinearLayout
    private val tabs = ArrayList<TextView>()
    private var tab = 0
    private val s get() = Repo.settings
    /** Aktualisiert nur die veränderlichen Teile, damit Eingabefelder den Fokus behalten. */
    private var refresh: () -> Unit = {}
    private val onChange = { refresh(); showPopup() }
    private var popupOpen = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        Repo.init(this)
        ui = Ui(this)
        val root = ui.column().apply { setBackgroundColor(Colors.BG); fitsSystemWindows = true }
        root.addView(ui.text("noKYC Checker", 22, Colors.TEXT, true).apply { setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(4)) })
        content = ui.column().apply { setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(24)) }
        scroll = ScrollView(this).apply { addView(content); clipToPadding = false }
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        val bar = ui.row().apply { setBackgroundColor(Colors.CARD) }
        for ((i, name) in listOf("Angebote", "Filter", "Statistik", "Meldungen", "Einstellungen").withIndex()) {
            val t = ui.text(name, 13, Colors.DIM, true).apply {
                gravity = Gravity.CENTER
                minHeight = ui.dp(56)
                isClickable = true
                isFocusable = true
                maxLines = 1
                setPadding(ui.dp(3), 0, ui.dp(3), 0)
                setAutoSizeTextTypeUniformWithConfiguration(7, 13, 1, TypedValue.COMPLEX_UNIT_SP) // fünf Reiter passen auch auf schmale Geräte
                setOnClickListener { show(i) }
            }
            tabs.add(t)
            bar.addView(t, LinearLayout.LayoutParams(0, ui.dp(56), name.length + 4f)) // längere Namen bekommen mehr Platz
        }
        root.addView(bar)
        setContentView(root)
        show(state?.getInt("tab") ?: 0)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putInt("tab", tab)
    }

    override fun onStart() {
        super.onStart()
        Repo.listen(onChange)
        onChange()
        if (s.flag("monitoring")) runCatching { startForegroundService(Intent(this, ScanService::class.java)) }
    }

    override fun onStop() {
        Repo.unlisten(onChange)
        super.onStop()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) = refresh()

    private fun show(i: Int) {
        tab = i
        for ((k, t) in tabs.withIndex()) {
            t.setTextColor(if (k == i) Colors.ACCENT else Colors.DIM)
            t.isSelected = k == i
        }
        currentFocus?.clearFocus()
        content.removeAllViews()
        refresh = {}
        when (i) {
            0 -> offersTab()
            1 -> filterTab()
            2 -> statsTab()
            3 -> alertsTab()
            else -> settingsTab()
        }
        refresh()
        scroll.scrollTo(0, 0)
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    private fun time(t: Long): String = if (t == 0L) "noch nie" else SimpleDateFormat("dd.MM. HH:mm", Locale.GERMANY).format(Date(t))

    // ---------------------------------------------------------------- Angebote

    private fun offersTab() {
        val head = ui.card(content)
        head.addView(ui.switch("Überwachung", s.flag("monitoring"), "Prüft im Hintergrund weiter, auch bei geschlossener App.") { ScanService.setMonitoring(this, it) })
        val status = ui.hint("")
        head.addView(status, ui.params(10))
        val now = ui.button("Jetzt prüfen", true) { ScanService.checkNow(this) }
        head.addView(now, ui.params(12))
        val warn = ui.column()
        content.addView(warn, ui.params())
        val list = ui.column()
        content.addView(list, ui.params())
        var shown: String? = null
        refresh = {
            val price = Repo.price?.let { "BTC-Kurs ${Fmt.eur(Math.rint(it))} (${time(Repo.priceTime)})" }
            val next = ScanService.nextScan.takeIf { s.flag("monitoring") && it > System.currentTimeMillis() }?.let { "Nächste Prüfung ${time(it)}" }
            status.text = listOfNotNull(TorManager.statusText(), Repo.activity?.let { "$it …" } ?: next, price).joinToString("\n")
            now.isEnabled = Repo.activity == null
            now.alpha = if (now.isEnabled) 1f else 0.5f
            val problem = s.filter().problem()
            val offers = Repo.matches()
            val key = problem + s.flag("monitoring") + offers.joinToString { it.key + it.premiumText() } + (Repo.price == null)
            if (key != shown) {
                shown = key
                warn.removeAllViews()
                if (problem != null) warn.addView(ui.text("Filter prüfen: $problem", 14, Colors.BAD), ui.params(12))
                list.removeAllViews()
                list.addView(ui.text(if (offers.size == 1) "1 passendes Angebot" else "${offers.size} passende Angebote", 17, Colors.TEXT, true), ui.params(20))
                if (offers.isEmpty()) list.addView(ui.hint(if (Market.values().all { Repo.state(it).lastTry == 0L }) "Noch keine Prüfung gelaufen. Stelle unter „Filter“ ein, was du suchst, und tippe auf „Jetzt prüfen“."
                    else "Zurzeit passt kein Verkaufsangebot zu deinem Filter."), ui.params(6))
                for (o in offers.take(200)) list.addView(offerCard(o), ui.params(10))
                if (offers.size > 200) list.addView(ui.hint("Es werden die 200 günstigsten Angebote gezeigt."), ui.params(10))
            }
        }
    }

    private fun offerCard(o: Offer): View = ui.column(14).apply {
        background = ui.shape(Colors.CARD)
        isClickable = true
        isFocusable = true
        setOnClickListener { offerDialog(o) }
        val top = ui.row()
        top.addView(ui.text(o.amountText(), 17, Colors.TEXT, true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val p = o.premium
        top.addView(ui.text(o.premiumText(), 16, if (p == null) Colors.DIM else if (p <= 0) Colors.GOOD else Colors.TEXT, true))
        addView(top)
        addView(ui.text(o.methods.joinToString(", ").ifEmpty { "Zahlungsmethode unbekannt" }, 14), ui.params(4))
        addView(ui.hint(o.market.label + (o.priceEur?.let { " · Kurs " + Fmt.eur(Math.rint(it)) } ?: "")), ui.params(4))
    }

    private fun offerDialog(o: Offer) {
        val msg = Alerts.line(o) + (o.priceEur?.let { "\nKurs: " + Fmt.eur(Math.rint(it)) } ?: "") + "\n" + o.info + when (o.market) {
            Market.BISQ1 -> "\n\nÖffne Bisq 1 und suche im Orderbuch nach dieser Angebots-ID."
            Market.BISQ_EASY -> "\n\nÖffne Bisq 2 und suche das Angebot im Bisq-Easy-Orderbuch für BTC/EUR."
            Market.ROBOSATS -> "\n\nDer Link führt zu einer Onion-Seite und lässt sich nur im Tor Browser öffnen."
            Market.MOSTRO -> "\n\nDer Link öffnet die Mostro-App."
            else -> ""
        }
        val b = AlertDialog.Builder(this).setTitle(o.market.label).setMessage(msg).setNegativeButton("Schließen", null)
            .setNeutralButton("Kopieren") { _, _ -> copy(o.link ?: o.id) }
        val link = o.link
        if (link != null) b.setPositiveButton("Öffnen") { _, _ ->
            try {
                if (!Regex("^(https?|mostro):.*").matches(link)) throw ActivityNotFoundException()
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
            } catch (e: Exception) {
                copy(link)
                toast("Keine passende App gefunden. Der Link wurde kopiert.")
            }
        }
        b.show()
    }

    private fun copy(t: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("noKYC Checker", t))
        toast("Kopiert")
    }

    private fun showPopup() {
        val offers = Repo.popup ?: return
        if (popupOpen || isFinishing) return
        Repo.popup = null
        popupOpen = true
        AlertDialog.Builder(this).setTitle(Alerts.title(offers))
            .setMessage(offers.take(8).joinToString("\n\n") { it.market.label + "\n" + Alerts.line(it) } +
                if (offers.size > 8) "\n\n… und ${offers.size - 8} weitere" else "")
            .setPositiveButton("Anzeigen") { _, _ -> show(0) }.setNegativeButton("Schließen", null)
            .setOnDismissListener { popupOpen = false }.show()
    }

    // ---------------------------------------------------------------- Filter

    private fun filterTab() {
        val problem = ui.text("", 14, Colors.BAD)
        fun number(label: String, key: String, hint: String) = ui.field(label, s.text(key), Ui.Kind.NUMBER, hint) { s.set(key, it.trim()); refresh() }
        content.addView(ui.hint("Änderungen werden sofort gespeichert. Leere Felder bedeuten: keine Grenze."), ui.params(8))
        ui.card(content, "Betrag in Euro").apply {
            addView(ui.pair(number("Minimum", "f_min_eur", "z. B. 100"), number("Maximum", "f_max_eur", "z. B. 1000")), ui.params(10))
            addView(ui.hint("Ein Angebot passt, sobald sich seine Spanne mit deiner überschneidet."), ui.params(8))
        }
        ui.card(content, "Prämium in Prozent").apply {
            addView(ui.pair(number("Minimum", "f_min_prem", "z. B. -5"), number("Maximum", "f_max_prem", "z. B. 4")), ui.params(10))
            addView(ui.hint("Aufschlag zum Marktpreis. Negative Werte sind günstiger als der Markt."), ui.params(8))
        }
        content.addView(problem, ui.params(8))
        ui.card(content, "Zahlungsmethoden").apply {
            val info = ui.hint("")
            addView(info, ui.params(4))
            val flow = FlowLayout(this@MainActivity, ui.dp(8))
            val chosen = LinkedHashSet(s.prefs.getStringSet("f_methods", emptySet()) ?: emptySet())
            for (m in Methods.all) flow.addView(ui.chip(m, m in chosen) { on ->
                if (on) chosen.add(m) else chosen.remove(m)
                s.prefs.edit().putStringSet("f_methods", HashSet(chosen)).apply()
                refresh()
            })
            addView(flow, ui.params(12))
            addView(ui.field("Weitere, durch Komma getrennt", s.text("f_extra"), Ui.Kind.TEXT, "z. B. Twint, Paysera") { s.set("f_extra", it); refresh() }, ui.params(14))
            refresh = {
                problem.text = s.filter().problem() ?: ""
                problem.visibility = if (problem.text.isEmpty()) View.GONE else View.VISIBLE
                val f = s.filter()
                info.text = if (f.methods.isEmpty() && f.extraMethods.isEmpty()) "Nichts gewählt: Alle Zahlungsmethoden sind erlaubt."
                    else "Es genügt, wenn ein Angebot eine der gewählten Methoden annimmt."
            }
        }
        content.addView(ui.button("Bereits gemeldete Angebote erneut melden") {
            Repo.forgetSeen()
            toast("Bei der nächsten Prüfung werden alle passenden Angebote wieder gemeldet.")
        }, ui.params(16))
    }

    // ---------------------------------------------------------------- Statistik

    private fun statsTab() {
        val filter = ui.card(content, "Filter")
        val ranges = FlowLayout(this, ui.dp(8))
        filter.addView(ranges, ui.params(10))
        val custom = ui.column()
        filter.addView(custom, ui.params())
        val chips = FlowLayout(this, ui.dp(8))
        filter.addView(chips, ui.params(14))
        val card = ui.card(content, "Prämium-Verlauf")
        card.addView(ui.hint("Median aller Euro-Verkaufsangebote je Marktplatz, unabhängig von deinem Angebotsfilter. 0 % ist der Marktpreis."), ui.params(4))
        val view = ChartView(this)
        card.addView(view, ui.params(12))
        val info = ui.hint("")
        card.addView(info, ui.params(8))
        val table = ui.card(content, "Werte im Zeitraum")

        val names = linkedMapOf("week" to "Woche", "month" to "Monat", "year" to "Jahr", "custom" to "Individuell")
        fun dayStart(t: Long) = Calendar.getInstance().apply {
            timeInMillis = t
            for (f in listOf(Calendar.HOUR_OF_DAY, Calendar.MINUTE, Calendar.SECOND, Calendar.MILLISECOND)) set(f, 0)
        }.timeInMillis
        fun day(key: String, daysAgo: Int): Long = s.prefs.getLong(key, 0L).takeIf { it > 0 } ?: dayStart(System.currentTimeMillis() - daysAgo * History.DAY)
        fun bounds(): Pair<Long, Long> {
            val now = System.currentTimeMillis()
            return when (s.text("stat_range", "week")) {
                "month" -> now - 30 * History.DAY to now
                "year" -> now - 365 * History.DAY to now
                "custom" -> day("stat_from", 14) to Calendar.getInstance().apply { timeInMillis = day("stat_to", 0); add(Calendar.DAY_OF_MONTH, 1) }.timeInMillis
                else -> now - 7 * History.DAY to now
            }
        }
        fun hidden() = (s.prefs.getStringSet("stat_hidden", emptySet()) ?: emptySet()).toSet()
        val dates = SimpleDateFormat("dd.MM.yyyy", Locale.GERMANY)

        fun draw() {
            val (from, to) = bounds()
            val markets = Market.values().filter { it.name !in hidden() }
            val chart = PremiumChart(Repo.history, markets, from, to)
            view.chart = chart
            view.visibility = if (chart.isEmpty) View.GONE else View.VISIBLE
            val first = Repo.history.first()
            info.text = when {
                markets.isEmpty() -> "Wähle oben mindestens einen Marktplatz."
                first == null -> "Noch keine Daten. Der Verlauf entsteht ab jetzt mit jeder Prüfung; schalte dafür die Überwachung ein."
                chart.isEmpty -> "In diesem Zeitraum gibt es keine Daten. Aufgezeichnet wird seit ${dates.format(Date(first))}."
                else -> "Tippe ins Diagramm, um einzelne Werte zu sehen. Aufgezeichnet wird seit ${dates.format(Date(first))}."
            }
            while (table.childCount > 1) table.removeViewAt(1)
            table.visibility = if (chart.isEmpty) View.GONE else View.VISIBLE
            val summary = ArrayList<String>()
            for (m in markets) {
                val l = Repo.history.range(m, from, to)
                if (l.isEmpty()) continue
                val v = l.map { it.value }
                table.addView(ui.text("", 15, Colors.TEXT, true).apply { text = marked(m, m.label + "  " + Fmt.percent(v.last())) }, ui.params(12))
                table.addView(ui.hint("Durchschnitt ${Fmt.percent(v.average())} · niedrigster ${Fmt.percent(v.minOrNull()!!)} · höchster ${Fmt.percent(v.maxOrNull()!!)}"), ui.params(2))
                summary.add(m.label + " zuletzt " + Fmt.percent(v.last()))
            }
            view.contentDescription = "Diagramm Prämium-Verlauf. " + summary.joinToString(", ")
        }

        fun controls() {
            ranges.removeAllViews()
            val range = s.text("stat_range", "week")
            for ((k, n) in names) ranges.addView(ui.chip(n, k == range) { s.set("stat_range", k); controls() })
            custom.removeAllViews()
            if (range == "custom") {
                fun pick(key: String, value: Long) {
                    val c = Calendar.getInstance().apply { timeInMillis = value }
                    DatePickerDialog(this, { _, y, mo, d ->
                        val t = Calendar.getInstance().apply { clear(); set(y, mo, d) }.timeInMillis
                        val e = s.prefs.edit().putLong(key, t)
                        // Vertauschte Grenzen angleichen, damit der Zeitraum immer gültig bleibt.
                        if (key == "stat_from" && t > day("stat_to", 0)) e.putLong("stat_to", t)
                        if (key == "stat_to" && t < day("stat_from", 14)) e.putLong("stat_from", t)
                        e.apply()
                        controls()
                    }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).apply { datePicker.maxDate = System.currentTimeMillis() }.show()
                }
                val a = day("stat_from", 14)
                val b = day("stat_to", 0)
                custom.addView(ui.pair(ui.button("Von " + dates.format(Date(a))) { pick("stat_from", a) }, ui.button("Bis " + dates.format(Date(b))) { pick("stat_to", b) }), ui.params(12))
            }
            view.clearSelection()
            draw()
        }
        for (m in Market.values()) chips.addView(TextView(this).apply {
            textSize = 14f
            gravity = Gravity.CENTER
            minHeight = ui.dp(44)
            setPadding(ui.dp(12), ui.dp(8), ui.dp(14), ui.dp(8))
            isClickable = true
            isFocusable = true
            fun paint() {
                val on = m.name !in hidden()
                text = marked(m, m.label)
                setTextColor(if (on) Colors.TEXT else Colors.DIM)
                background = if (on) ui.shape(Colors.FIELD, 22, PremiumChart.color(m)) else ui.shape(Colors.CARD, 22, Colors.LINE)
                alpha = if (on) 1f else 0.6f
                contentDescription = m.label + if (on) ", ausgewählt" else ", nicht ausgewählt"
            }
            paint()
            setOnClickListener {
                val h = hidden()
                s.prefs.edit().putStringSet("stat_hidden", if (m.name in h) h - m.name else h + m.name).apply()
                paint()
                view.clearSelection()
                draw()
            }
        })
        controls()
        var last = Market.values().sumOf { Repo.state(it).lastOk }
        refresh = {
            val now = Market.values().sumOf { Repo.state(it).lastOk }
            if (now != last) { last = now; draw() }
        }
    }

    /** Text mit vorangestelltem Farbzeichen des Marktplatzes. */
    private fun marked(m: Market, t: String) = SpannableString(PremiumChart.symbol(m) + "  " + t).apply {
        setSpan(ForegroundColorSpan(PremiumChart.color(m)), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    // ---------------------------------------------------------------- Meldungen

    private fun alertsTab() {
        val local = ui.card(content, "Pop-up mit Ton")
        val blocked = ui.text("", 14, Colors.BAD)
        local.addView(ui.switch("Auf diesem Gerät melden", s.flag("n_local", true)) { s.set("n_local", it) }, ui.params(4))
        local.addView(blocked)
        local.addView(ui.pair(
            ui.button("Testen") { Notifier.local(this, "Testmeldung", "So sieht ein neues Angebot aus.") },
            ui.button("Ton ändern") {
                startActivity(Intent(ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(EXTRA_APP_PACKAGE, packageName).putExtra(EXTRA_CHANNEL_ID, Notifier.CH_OFFERS))
            }), ui.params(8))

        val mail = channelCard(Channel.EMAIL)
        fun field(parent: LinearLayout, label: String, key: String, kind: Ui.Kind = Ui.Kind.TEXT, hint: String = "", default: String = "") =
            parent.addView(ui.field(label, s.text(key, default), kind, hint) { s.set(key, it) }, ui.params(10))
        fun secret(parent: LinearLayout, label: String, key: String) =
            parent.addView(ui.field(label, s.secret(key), Ui.Kind.PASSWORD) { s.setSecret(key, it) }, ui.params(10))
        field(mail, "Mailserver (SMTP)", "mail_host", hint = "z. B. smtp.example.org")
        field(mail, "Port", "mail_port", Ui.Kind.NUMBER, default = "465")
        mail.addView(ui.hint("465 nutzt TLS, 587 nutzt STARTTLS. Unverschlüsselt wird nie gesendet."), ui.params(4))
        field(mail, "Benutzername", "mail_user", Ui.Kind.EMAIL)
        secret(mail, "Passwort (am besten ein App-Passwort)", "s_mail_pass")
        field(mail, "Absender (leer = Benutzername)", "mail_from", Ui.Kind.EMAIL)
        field(mail, "Empfänger (leer = Absender)", "mail_to", Ui.Kind.EMAIL)
        mail.addView(ui.switch("Über Tor senden", s.flag("mail_tor"), "Manche Anbieter sperren Anmeldungen über Tor.") { s.set("mail_tor", it) }, ui.params(6))
        testButton(mail, Channel.EMAIL)

        val tg = channelCard(Channel.TELEGRAM)
        tg.addView(ui.hint("Schreibe in Telegram @BotFather, lege mit /newbot einen Bot an und trage den Token hier ein. Schicke deinem Bot danach eine beliebige Nachricht und tippe auf „Chat-ID holen“."), ui.params(4))
        secret(tg, "Bot-Token", "s_tg_token")
        val chat = ui.column()
        fun chatField() { chat.removeAllViews(); field(chat, "Chat-ID", "tg_chat", hint = "wird automatisch gefunden") }
        chatField()
        tg.addView(chat, ui.params())
        tg.addView(ui.button("Chat-ID holen") {
            background("Suche Nachricht an deinen Bot …", {
                Telegram(TorManager.connector("telegram"), s.secret("s_tg_token").trim()).findChat() ?: throw Exception("Noch keine Nachricht gefunden. Schreibe deinem Bot zuerst etwas.")
            }) { (id, name) -> s.set("tg_chat", id); chatField(); toast("Chat mit $name gefunden") }
        }, ui.params(12))
        testButton(tg, Channel.TELEGRAM)

        val no = channelCard(Channel.NOSTR)
        field(no, "Dein npub (Empfänger)", "nostr_to", hint = "npub1…")
        field(no, "Relays, durch Komma getrennt", "nostr_relays", Ui.Kind.MULTILINE, default = Settings.DEFAULT_NOSTR_RELAYS)
        no.addView(ui.switch("Zusätzlich im alten Format (NIP-04)", s.flag("nostr_legacy"), "Nur nötig, wenn deine Nostr-App die Nachricht sonst nicht anzeigt.") { s.set("nostr_legacy", it) }, ui.params(6))
        val npub = runCatching { Bech32.encode("npub", Secp256k1.publicKey(s.nostrSecret())) }.getOrDefault("")
        no.addView(ui.hint("Absender ist eine eigene Identität dieser App:\n$npub"), ui.params(10))
        no.addView(ui.button("Absender kopieren") { copy(npub) }, ui.params(8))
        testButton(no, Channel.NOSTR)

        refresh = {
            val nm = getSystemService(NotificationManager::class.java)
            val off = !nm.areNotificationsEnabled() || nm.getNotificationChannel(Notifier.CH_OFFERS)?.importance == NotificationManager.IMPORTANCE_NONE
            blocked.text = "Benachrichtigungen sind in den Android-Einstellungen für diese App gesperrt."
            blocked.visibility = if (off) View.VISIBLE else View.GONE
        }
    }

    private fun channelCard(ch: Channel): LinearLayout {
        val names = mapOf(Channel.EMAIL to "E-Mail", Channel.TELEGRAM to "Telegram-DM", Channel.NOSTR to "Nostr-DM")
        return ui.card(content, names[ch]).apply {
            addView(ui.switch("Treffer per ${ch.label} senden", Notifier.enabled(ch)) { s.set("n_" + ch.key, it) }, ui.params(4))
        }
    }

    private fun testButton(parent: LinearLayout, ch: Channel) = parent.addView(ui.button("Testnachricht senden") {
        background("Testnachricht wird gesendet …", { Notifier.send(ch, "Test vom noKYC Checker", "Test vom noKYC Checker: Diese Benachrichtigung funktioniert.") }) { toast(it) }
    }, ui.params(12))

    /** Führt Netzwerkarbeit neben der Oberfläche aus; wartet bei Bedarf auf Tor. */
    private fun <T> background(start: String, work: () -> T, done: (T) -> Unit) {
        toast(start)
        val app = applicationContext
        Thread {
            val r = runCatching { TorManager.await(app, 120_000); work() }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                r.onSuccess(done).onFailure {
                    AlertDialog.Builder(this).setTitle("Das hat nicht geklappt").setMessage(it.message ?: it.javaClass.simpleName).setPositiveButton("OK", null).show()
                }
            }
        }.start()
    }

    // ---------------------------------------------------------------- Einstellungen

    private fun settingsTab() {
        content.addView(ui.text("Marktplätze", 17, Colors.TEXT, true), ui.params(16))
        val lines = HashMap<Market, TextView>()
        for (m in listOf(Market.BISQ1, Market.BISQ_EASY, Market.ROBOSATS, Market.HODLHODL, Market.MOSTRO)) {
            val c = ui.card(content)
            c.addView(ui.switch(m.label, s.marketEnabled(m)) { s.set("market_" + m.name, it); Repo.changed() })
            lines[m] = ui.hint("").also { c.addView(it, ui.params(2)) }
            when (m) {
                Market.HODLHODL -> c.addView(ui.switch("Ohne Tor abfragen", s.flag("hodl_direct"), "Nur einschalten, wenn Hodl Hodl Tor blockt. Hodl Hodl sieht dann deine IP-Adresse.") { s.set("hodl_direct", it) }, ui.params(6))
                Market.MOSTRO -> c.addView(ui.field("Nostr-Relays, durch Komma getrennt", s.text("mostro_relays", Settings.DEFAULT_MOSTRO_RELAYS), Ui.Kind.MULTILINE) { s.set("mostro_relays", it) }, ui.params(8))
                Market.BISQ_EASY -> c.addView(ui.hint("Der erste Abgleich lädt viele Daten über Tor und kann mehrere Minuten dauern."), ui.params(6))
                else -> {}
            }
        }
        ui.card(content, "Takt").apply {
            addView(ui.pair(choice("RoboSats, Hodl Hodl, Mostro", "interval", 15, listOf(10, 15, 30, 60)), choice("Bisq 1 und Bisq Easy", "interval_bisq", 60, listOf(30, 60, 120, 240))), ui.params(10))
            addView(ui.switch("Bisq nur im WLAN prüfen", s.flag("bisq_wifi", true), "Bisq überträgt je Prüfung mehrere Megabyte. „Jetzt prüfen“ fragt immer ab.") { s.set("bisq_wifi", it) }, ui.params(8))
        }
        val power = ui.column()
        content.addView(power, ui.params())
        ui.card(content, "Spenden").apply {
            addView(ui.hint("Gefällt dir die App? Über eine Spende in Bitcoin freut sich der Entwickler."), ui.params(6))
            addView(ui.text(DONATION, 15, Colors.TEXT, true).apply { setTextIsSelectable(true) }, ui.params(10))
            addView(ui.button("Adresse kopieren") { copy(DONATION) }, ui.params(12))
        }
        val log = ui.hint("").apply { setTextIsSelectable(true) }
        ui.card(content, "Protokoll").apply {
            addView(log, ui.params(8))
            addView(ui.button("Protokoll kopieren") { copy(TorManager.statusText() + "\n" + Repo.logText()) }, ui.params(12))
        }
        content.addView(ui.hint("Version " + packageManager.getPackageInfo(packageName, 0).versionName), ui.params(16))
        content.addView(ui.text("Steuern sind Raub", 12, 0xFF6F7887.toInt()).apply { gravity = Gravity.CENTER }, ui.params(28))
        var powerShown: Boolean? = null
        refresh = {
            for ((m, t) in lines) {
                val st = Repo.state(m)
                t.text = when {
                    st.lastTry == 0L -> "Noch nicht geprüft"
                    st.error != null -> "Fehler um ${time(st.lastTry)}: ${st.error}"
                    else -> "${st.total} EUR-Verkaufsangebote, geprüft ${time(st.lastOk)}" + (st.note?.let { "\n$it" } ?: "")
                }
                t.setTextColor(if (st.error != null) Colors.BAD else Colors.DIM)
            }
            log.text = (TorManager.statusText() + "\n" + Repo.logText()).lines().take(30).joinToString("\n")
            val limited = !getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
            if (limited != powerShown) {
                powerShown = limited
                power.removeAllViews()
                if (limited) ui.card(power, "Akku-Optimierung").apply {
                    addView(ui.hint("Android kann die Überwachung anhalten, um Strom zu sparen. Eine Ausnahme verhindert das."), ui.params(6))
                    addView(ui.button("Ausnahme erlauben") { requestBatteryException() }, ui.params(12))
                }
            }
        }
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryException() {
        runCatching { startActivity(Intent(ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
            .onFailure { toast("Diese Einstellung lässt sich auf dem Gerät nicht öffnen.") }
    }

    private fun choice(label: String, key: String, default: Int, options: List<Int>): View {
        fun name(v: Int) = if (v < 60) "$v Minuten" else if (v == 60) "1 Stunde" else "${v / 60} Stunden"
        val box = ui.column()
        box.addView(ui.hint(label).apply { minLines = 2 })
        lateinit var b: TextView
        b = ui.button(name(s.number(key, default))) {
            AlertDialog.Builder(this).setTitle(label).setSingleChoiceItems(options.map { name(it) }.toTypedArray(), options.indexOf(s.number(key, default))) { d, i ->
                s.set(key, options[i])
                b.text = name(options[i])
                d.dismiss()
            }.show()
        }
        box.addView(b, ui.params(4))
        return box
    }

    private companion object {
        /** Lightning-Adresse nach BIP-353; das ₿ gehört dazu. */
        const val DONATION = "₿fringesight85@phoenixwallet.me"
    }
}
