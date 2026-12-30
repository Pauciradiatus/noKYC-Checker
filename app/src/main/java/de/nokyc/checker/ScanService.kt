package de.nokyc.checker

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import de.nokyc.checker.core.Market
import de.nokyc.checker.core.Offer
import de.nokyc.checker.core.Scanner
import de.nokyc.checker.notify.Notifier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Dauerhafter Vordergrunddienst: hält Tor am Leben und prüft die Marktplätze im eingestellten Takt. */
class ScanService : Service() {
    private val onChange = { updateNotification() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        current = this
        Repo.init(this)
        Repo.listen(onChange)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTE_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTE_ID, notification())
        val force = intent?.action == ACTION_NOW
        if (!force && !Repo.settings.flag("monitoring")) {
            finish()
            return START_NOT_STICKY
        }
        if (busy.compareAndSet(false, true)) run(force) else if (force) again = true
        return if (Repo.settings.flag("monitoring")) START_STICKY else START_NOT_STICKY
    }

    private fun run(force: Boolean) {
        val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nokyc:scan")
        lock.acquire(30 * 60_000L)
        worker.execute {
            try {
                scan(force)
                while (again) { again = false; scan(true) }
            } catch (e: Throwable) {
                Repo.log("Prüfung abgebrochen: " + (e.message ?: e.javaClass.simpleName))
            } finally {
                Repo.setActivity(null)
                busy.set(false)
                if (Repo.settings.flag("monitoring")) scheduleNext() else Repo.changed()
                if (lock.isHeld) lock.release()
                if (!Repo.settings.flag("monitoring")) finish()
            }
        }
    }

    private fun intervalMs(m: Market) = (if (m.isBisq) Repo.settings.bisqInterval else Repo.settings.interval) * 60_000L

    private fun scan(force: Boolean) {
        val s = Repo.settings
        val now = System.currentTimeMillis()
        val due = Market.values().filter { s.marketEnabled(it) && (force || now - Repo.state(it).lastTry >= intervalMs(it) - 60_000L) }
        val caps = getSystemService(ConnectivityManager::class.java).let { it.getNetworkCapabilities(it.activeNetwork) }
        if (caps == null) {
            Repo.log("Keine Internetverbindung")
            return
        }
        Repo.setActivity("Tor-Verbindung wird aufgebaut")
        TorManager.await(this, 180_000)
        if (due.isNotEmpty()) {
            Repo.setActivity("BTC-Kurs wird geladen")
            val scanner = Scanner({ TorManager.connector(it) }, Repo.dir(), s.mostroRelays, s.flag("hodl_direct")) { Repo.setActivity(it) }
            try {
                Repo.setPrice(scanner.price())
            } catch (e: Exception) {
                Repo.log(e.message ?: "Kurs nicht erreichbar")
            }
            val price = Repo.recentPrice()
            val metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            val quick = due.filter { !it.isBisq }
            Repo.setActivity("Prüfe " + quick.joinToString(", ") { it.label })
            val pool = Executors.newFixedThreadPool(3)
            for (m in quick) pool.execute { check(scanner, m, price) }
            pool.shutdown()
            pool.awaitTermination(6, TimeUnit.MINUTES)
            report(quick)
            for (m in due.filter { it.isBisq }) {
                if (metered && s.flag("bisq_wifi", true) && !force) {
                    Repo.log("${m.label} wartet auf WLAN")
                    continue
                }
                Repo.setActivity("Prüfe ${m.label}")
                check(scanner, m, price)
                report(listOf(m))
            }
        }
        Notifier.flush()
    }

    private fun check(scanner: Scanner, m: Market, price: Double?) {
        try {
            val r = scanner.fetch(m, price)
            Repo.success(m, r.offers, r.note)
            Repo.log("${m.label}: ${r.offers.size} EUR-Verkaufsangebote" + (r.note?.let { " – $it" } ?: ""))
        } catch (e: Throwable) {
            val text = e.message ?: e.javaClass.simpleName
            Repo.failure(m, text)
            Repo.log("${m.label}: $text")
        }
        Repo.changed()
    }

    private fun report(markets: List<Market>) {
        val fresh: List<Offer> = markets.flatMap { Repo.takeNew(it) }
        if (fresh.isEmpty()) return
        Repo.log("${fresh.size} neue Treffer")
        if (Repo.settings.flag("n_local", true)) Notifier.local(this, fresh)
        Repo.popup = (Repo.popup ?: emptyList()) + fresh
        Repo.changed()
        Notifier.enqueue(fresh)
        Notifier.flush()
    }

    private fun scheduleNext() {
        val now = System.currentTimeMillis()
        val next = Market.values().filter { Repo.settings.marketEnabled(it) }
            .minOfOrNull { Repo.state(it).lastTry + intervalMs(it) } ?: (now + 3600_000L)
        val delay = (next - now).coerceIn(5 * 60_000L, 3 * 3600_000L)
        getSystemService(AlarmManager::class.java)
            .setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + delay, alarm(this))
        nextScan = now + delay
        Repo.changed()
    }

    private fun notification(): Notification {
        val text = Repo.activity ?: if (Repo.settings.flag("monitoring")) "${Repo.matches().size} passende Angebote" else "Einzelprüfung"
        return Notification.Builder(this, Notifier.CH_SERVICE).setSmallIcon(R.drawable.ic_stat).setContentTitle("noKYC Checker läuft")
            .setContentText(text).setContentIntent(Notifier.openApp(this)).setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false).build()
    }

    private fun updateNotification() {
        if (busy.get() || Repo.settings.flag("monitoring")) getSystemService(NotificationManager::class.java).notify(NOTE_ID, notification())
    }

    /** Beendet den gerade laufenden Dienst; das kann nach Aus- und Einschalten eine neue Instanz sein. */
    private fun finish() {
        val service = current ?: return
        service.stopForeground(STOP_FOREGROUND_REMOVE)
        service.stopSelf()
    }

    override fun onDestroy() {
        Repo.unlisten(onChange)
        if (current === this) current = null
        super.onDestroy()
    }

    companion object {
        private const val NOTE_ID = 1
        private const val ACTION_NOW = "now"
        // Gemeinsam für alle Instanzen, damit nie zwei Prüfungen gleichzeitig laufen.
        private val worker = Executors.newSingleThreadExecutor()
        private val busy = AtomicBoolean(false)
        @Volatile private var again = false
        @Volatile private var current: ScanService? = null
        @Volatile var nextScan = 0L
            private set

        private fun alarm(c: Context) = PendingIntent.getForegroundService(c, 1, Intent(c, ScanService::class.java), PendingIntent.FLAG_IMMUTABLE)

        fun checkNow(c: Context) { c.startForegroundService(Intent(c, ScanService::class.java).setAction(ACTION_NOW)) }

        fun setMonitoring(c: Context, on: Boolean) {
            Repo.settings.set("monitoring", on)
            if (on) checkNow(c) else {
                c.getSystemService(AlarmManager::class.java).cancel(alarm(c))
                nextScan = 0
                c.startForegroundService(Intent(c, ScanService::class.java)) // beendet sich selbst
            }
            Repo.changed()
        }
    }
}

/** Nimmt die Überwachung nach Neustart oder App-Aktualisierung wieder auf. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        Repo.init(context)
        if (Repo.settings.flag("monitoring")) runCatching { context.startForegroundService(Intent(context, ScanService::class.java)) }
    }
}

class App : android.app.Application() {
    override fun onCreate() {
        super.onCreate()
        Repo.init(this)
        Notifier.createChannels(this)
    }
}
