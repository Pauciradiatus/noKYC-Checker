package de.nokyc.checker

import android.content.Context
import de.nokyc.checker.net.Connector
import de.nokyc.checker.net.TorConnector
import org.torproject.jni.TorService
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket

/** Startet den eingebauten Tor-Client und verfolgt über dessen Protokolldatei den Verbindungsaufbau. */
object TorManager {
    @Volatile var percent = 0
        private set
    @Volatile var error: String? = null
        private set
    @Volatile private var port = 0
    private var thread: Thread? = null

    val ready get() = percent >= 100 && error == null

    fun statusText(): String = error ?: when {
        ready -> "Tor verbunden"
        port == 0 -> "Tor nicht gestartet"
        else -> "Tor verbindet … $percent %"
    }

    @Synchronized
    fun start(context: Context) {
        if (thread?.isAlive == true) return
        percent = 0
        error = null
        val base = context.applicationContext.getDir("tor", Context.MODE_PRIVATE)
        val data = File(base, "data").apply { mkdirs(); setReadable(false, false); setReadable(true, true); setExecutable(false, false); setExecutable(true, true) }
        val log = File(base, "notice.log").apply { delete() }
        port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val args = arguments(base, data, File(context.cacheDir, "tor"), log, port)
        thread = Thread({
            try {
                val code = TorService().run(args)
                error = "Tor wurde beendet (Code $code): " + lastProblem(log)
            } catch (e: Throwable) {
                error = "Tor startet nicht: " + (e.message ?: e.javaClass.simpleName)
            }
            Repo.changed()
        }, "tor").also { it.isDaemon = true; it.start() }
        Thread({ watch(log) }, "tor-log").also { it.isDaemon = true; it.start() }
    }

    fun arguments(base: File, data: File, cache: File, log: File, port: Int): Array<String> = arrayOf("tor",
        "-f", File(base, "torrc").path, "--defaults-torrc", File(base, "torrc-defaults").path, "--ignore-missing-torrc",
        "--RunAsDaemon", "0", "--ClientOnly", "1", "--AvoidDiskWrites", "1",
        "--DataDirectory", data.path, "--CacheDirectory", cache.path,
        "--SocksPort", "127.0.0.1:$port", "--Log", "notice file ${log.path}")

    private fun watch(log: File) {
        val regex = Regex("Bootstrapped (\\d+)%")
        var last = -1
        while (error == null && percent < 100) {
            val p = runCatching { log.useLines { l -> l.mapNotNull { regex.find(it)?.groupValues?.get(1)?.toInt() }.lastOrNull() } }.getOrNull()
            if (p != null && p != last) {
                last = p
                percent = p
                Repo.changed()
            }
            Thread.sleep(700)
        }
    }

    private fun lastProblem(log: File): String =
        runCatching { log.readLines().lastOrNull { it.contains("[warn]") || it.contains("[err]") }?.substringAfter("] ") }.getOrNull() ?: "Grund unbekannt"

    fun await(context: Context, timeoutMs: Long) {
        start(context)
        val end = System.currentTimeMillis() + timeoutMs
        while (!ready) {
            error?.let { throw IOException(it) }
            if (System.currentTimeMillis() > end) throw IOException("Tor hat nach ${timeoutMs / 1000} Sekunden noch keine Verbindung ($percent %)")
            Thread.sleep(300)
        }
    }

    fun connector(service: String): Connector = TorConnector(port, service)
}
