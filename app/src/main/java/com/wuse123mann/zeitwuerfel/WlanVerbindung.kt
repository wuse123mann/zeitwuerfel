package com.wuse123mann.zeitwuerfel

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.URL
import java.util.concurrent.Executors

/**
 * Abgleich mit dem Buzzer über WLAN: Er bietet als zeitbuzzer.local (mDNS „_zeitbuzzer._tcp“) eine
 * kleine HTTP-Schnittstelle an. Die IP kommt per Bluetooth oder über die Suche im Netz.
 * Solange Bluetooth verbunden ist, ruht der WLAN-Weg.
 */
object BuzzerWlan {
    private const val TAG = "ZeitbuzzerWlan"
    private val sender = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var einst: Einstellungen
    private var nsd: NsdManager? = null
    private var sucht = false

    fun start(ctx: Context) {
        einst = Einstellungen(ctx.applicationContext)
        if (sucht) return
        val m = ctx.getSystemService(NsdManager::class.java) ?: return
        nsd = m
        try {
            m.discoverServices("_zeitbuzzer._tcp", NsdManager.PROTOCOL_DNS_SD, suche)
            sucht = true
        } catch (e: Exception) {
            Log.w(TAG, "Suche im WLAN nicht möglich", e)
        }
    }

    fun stopp() {
        if (sucht) try { nsd?.stopServiceDiscovery(suche) } catch (_: Exception) {}
        sucht = false
    }

    private val suche = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(typ: String) {}
        override fun onDiscoveryStopped(typ: String) {}
        override fun onStartDiscoveryFailed(typ: String, fehler: Int) { sucht = false }
        override fun onStopDiscoveryFailed(typ: String, fehler: Int) {}
        override fun onServiceLost(info: NsdServiceInfo) {}
        @Suppress("DEPRECATION")
        override fun onServiceFound(info: NsdServiceInfo) {
            try { nsd?.resolveService(info, aufloesen()) } catch (_: Exception) {}
        }
    }

    @Suppress("DEPRECATION")
    private fun aufloesen() = object : NsdManager.ResolveListener {
        override fun onResolveFailed(info: NsdServiceInfo, fehler: Int) {}
        override fun onServiceResolved(info: NsdServiceInfo) {
            val host = info.host
            if (host is Inet4Address) host.hostAddress?.let { einst.buzzerIp = it }
        }
    }

    /** Läuft im Dienst: alle 4 s abgleichen, wenn nicht erreichbar alle 15 s probieren. */
    suspend fun schleife() {
        while (true) {
            val ok = versuchen()
            delay(if (ok) 4_000 else 15_000)
        }
    }

    private fun versuchen(): Boolean {
        if (!::einst.isInitialized) return false
        if (Buzzer.bleVerbunden) {           // Bluetooth hat Vorrang
            main.post { Buzzer.wlanWeg() }
            return true
        }
        val ip = einst.buzzerIp ?: return false
        val text = anfrage("http://$ip/api/sync", null)
        val json = text?.let { try { JSONObject(it) } catch (_: Exception) { null } }
        if (json == null) {
            main.post { Buzzer.wlanWeg() }
            return false
        }
        main.post { Buzzer.wlanDaten(json) }
        return true
    }

    /** Befehl wie über Bluetooth, als Hex-Text; in Reihenfolge, im Hintergrund. */
    fun senden(daten: ByteArray) {
        if (!::einst.isInitialized) return
        val ip = einst.buzzerIp ?: return
        val hex = daten.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        sender.execute { anfrage("http://$ip/api/befehl", hex) }
    }

    private fun anfrage(url: String, text: String?): String? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 2500
        c.readTimeout = 4000
        c.setRequestProperty("X-Token", einst.buzzerToken)
        if (text != null) {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "text/plain")
            c.outputStream.use { it.write(text.toByteArray()) }
        }
        val antwort = if (c.responseCode == 200) c.inputStream.bufferedReader().use { it.readText() } else null
        c.disconnect()
        antwort
    } catch (_: Exception) {
        null
    }
}
