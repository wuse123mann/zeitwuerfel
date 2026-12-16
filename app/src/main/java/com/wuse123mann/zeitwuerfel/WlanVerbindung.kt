package com.wuse123mann.zeitwuerfel

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URL
import java.util.concurrent.Executors

/**
 * Abgleich mit dem Buzzer über WLAN: Er bietet als zeitbuzzer.local (mDNS „_zeitbuzzer._tcp“) eine
 * kleine HTTP-Schnittstelle an. Die IP kommt per Bluetooth, über die Suche im Netz oder über den
 * Namen zeitbuzzer.local. Solange Bluetooth verbunden ist, ruht der WLAN-Weg.
 *
 * Robust gegen: Bluetooth am Handy aus, neue IP des Buzzers (anderes WLAN, Router-Neustart),
 * Android schickt Anfragen übers Mobilnetz (alle Anfragen gehen ausdrücklich übers WLAN),
 * einzelne verlorene Antworten (erst nach drei Fehlschlägen gilt der Buzzer als weg).
 */
object BuzzerWlan {
    private const val TAG = "ZeitbuzzerWlan"
    private val sender = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var einst: Einstellungen
    private lateinit var cm: ConnectivityManager
    private var nsd: NsdManager? = null
    private var sucht = false
    @Volatile private var loestAuf = false
    @Volatile private var wlanNetz: Network? = null
    /** Das WLAN des Handys (für Anfragen an den Buzzer, z. B. das Firmware-Update). */
    val wlanNetzwerk: Network? get() = wlanNetz
    private var fehler = 0
    /** Letzte erfolgreiche Antwort (elapsedRealtime); ohne Antwort seit [WEG_NACH_MS] gilt er als weg. */
    @Volatile private var letzterKontakt = 0L
    private const val WEG_NACH_MS = 9_000L
    @Volatile private var abgelehnt = false
    private val wecken = Channel<Unit>(Channel.CONFLATED)

    /** Für die Anzeige in der App: wo zuletzt gesucht wurde und was dabei herauskam. */
    data class Info(val ip: String = "", val handyImWlan: Boolean = false, val meldung: String = "")
    private val _info = MutableStateFlow(Info())
    val info: StateFlow<Info> = _info

    fun start(ctx: Context) {
        val app = ctx.applicationContext
        einst = Einstellungen(app)
        cm = app.getSystemService(ConnectivityManager::class.java)
        nsd = app.getSystemService(NsdManager::class.java)
        // WLAN des Handys verfolgen: Anfragen gehen genau dorthin, und bei jedem neuen WLAN sofort suchen
        val anfrage = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        try {
            cm.registerNetworkCallback(anfrage, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(n: Network) {
                    wlanNetz = n
                    sucheNeuStarten()
                    jetztVersuchen()
                }
                override fun onLost(n: Network) {
                    if (wlanNetz == n) wlanNetz = null
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "WLAN-Beobachtung nicht möglich", e)
        }
        sucheStarten()
    }

    fun stopp() {
        sucheStoppen()
    }

    /** Sofort einen Versuch machen (z. B. Bluetooth gerade weg, Knopf in der App). */
    fun jetztVersuchen() {
        fehler = 0
        wecken.trySend(Unit)
    }

    // ------------------------------------------------------------ Suche im Netz (mDNS)
    private fun sucheStarten() {
        val m = nsd ?: return
        if (sucht) return
        try {
            m.discoverServices("_zeitbuzzer._tcp", NsdManager.PROTOCOL_DNS_SD, suche)
            sucht = true
        } catch (e: Exception) {
            Log.w(TAG, "Suche im WLAN nicht möglich", e)
        }
    }

    private fun sucheStoppen() {
        if (sucht) try { nsd?.stopServiceDiscovery(suche) } catch (_: Exception) {}
        sucht = false
    }

    private fun sucheNeuStarten() {
        main.post {
            sucheStoppen()
            main.postDelayed({ sucheStarten() }, 500)
        }
    }

    private val suche = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(typ: String) {}
        override fun onDiscoveryStopped(typ: String) {}
        override fun onStartDiscoveryFailed(typ: String, fehler: Int) { sucht = false }
        override fun onStopDiscoveryFailed(typ: String, fehler: Int) { sucht = false }
        override fun onServiceLost(info: NsdServiceInfo) {}
        @Suppress("DEPRECATION")
        override fun onServiceFound(info: NsdServiceInfo) {
            if (loestAuf) return           // Android löst immer nur einen Dienst gleichzeitig auf
            loestAuf = true
            try { nsd?.resolveService(info, aufloesen()) } catch (_: Exception) { loestAuf = false }
        }
    }

    @Suppress("DEPRECATION")
    private fun aufloesen() = object : NsdManager.ResolveListener {
        override fun onResolveFailed(info: NsdServiceInfo, fehler: Int) { loestAuf = false }
        override fun onServiceResolved(info: NsdServiceInfo) {
            loestAuf = false
            val host = info.host
            if (host is Inet4Address) host.hostAddress?.let { neueIp(it) }
        }
    }

    private fun neueIp(ip: String) {
        if (ip != einst.buzzerIp) {
            einst.buzzerIp = ip
            jetztVersuchen()
        }
    }

    // ------------------------------------------------------------ Abgleich
    /** Läuft im Dienst: alle 4 s abgleichen; nicht erreichbar: alle 10 s probieren. */
    suspend fun schleife() {
        while (true) {
            val ok = versuchen()
            withTimeoutOrNull(if (ok) 4_000L else 6_000L) { wecken.receive() }
        }
    }

    private fun versuchen(): Boolean {
        if (!::einst.isInitialized) return false
        if (Buzzer.bleVerbunden) {           // Bluetooth hat Vorrang
            fehler = 0
            main.post { Buzzer.wlanWeg() }
            return true
        }
        val imWlan = wlanNetz != null
        var ip = einst.buzzerIp
        var json = ip?.let { abfragen(it) }
        if (json == null && imWlan) {
            // Fallback: über den Namen (Android 12+ löst .local selbst auf)
            val ueberName = namensAufloesung()
            if (ueberName != null && ueberName != ip) {
                json = abfragen(ueberName)
                if (json != null) { einst.buzzerIp = ueberName; ip = ueberName }
            }
        }
        if (json == null) {
            fehler++
            _info.value = Info(
                ip.orEmpty(), imWlan,
                when {
                    !imWlan -> "Handy ist in keinem WLAN"
                    ip == null -> "Adresse des Buzzers noch unbekannt – einmal per Bluetooth verbinden"
                    abgelehnt -> "Buzzer unter $ip lehnt ab – einmal per Bluetooth verbinden (Schlüssel)"
                    else -> "Buzzer unter $ip nicht erreichbar"
                },
            )
            // Eine Runde mit zwei Versuchen und keine Antwort seit 9 s: Buzzer ist weg (z. B. ausgesteckt)
            if (android.os.SystemClock.elapsedRealtime() - letzterKontakt > WEG_NACH_MS) main.post { Buzzer.wlanWeg() }
            if (fehler % 6 == 0) sucheNeuStarten()           // ab und zu frisch im Netz suchen
            return false
        }
        fehler = 0
        letzterKontakt = android.os.SystemClock.elapsedRealtime()
        _info.value = Info(ip.orEmpty(), imWlan, "")
        val j = json
        main.post { Buzzer.wlanDaten(j) }
        return true
    }

    private fun namensAufloesung(): String? = try {
        val netz = wlanNetz
        val adressen = netz?.getAllByName("zeitbuzzer.local") ?: InetAddress.getAllByName("zeitbuzzer.local")
        adressen.firstOrNull { it is Inet4Address }?.hostAddress
    } catch (_: Exception) {
        null
    }

    private fun abfragen(ip: String): JSONObject? {
        repeat(2) {                          // ein zweiter Versuch, falls der Buzzer gerade schlief
            val text = anfrage("http://$ip/api/sync", null)
            if (text != null) return try { JSONObject(text) } catch (_: Exception) { null }
        }
        return null
    }

    /** Befehl wie über Bluetooth, als Hex-Text; in Reihenfolge, im Hintergrund. */
    fun senden(daten: ByteArray) {
        if (!::einst.isInitialized) return
        val ip = einst.buzzerIp ?: return
        val hex = daten.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        sender.execute {
            if (anfrage("http://$ip/api/befehl", hex) == null) anfrage("http://$ip/api/befehl", hex)
        }
    }

    private fun anfrage(url: String, text: String?): String? = try {
        val u = URL(url)
        // ausdrücklich übers WLAN, sonst nimmt Android evtl. das Mobilnetz
        val c = (wlanNetz?.openConnection(u) ?: u.openConnection()) as HttpURLConnection
        c.connectTimeout = 3000
        c.readTimeout = 4000
        c.useCaches = false
        c.setRequestProperty("Connection", "close")
        c.setRequestProperty("X-Token", einst.buzzerToken)
        if (text != null) {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "text/plain")
            c.outputStream.use { it.write(text.toByteArray()) }
        }
        val code = c.responseCode
        val antwort = if (code == 200) c.inputStream.bufferedReader().use { it.readText() } else null
        abgelehnt = code == 401
        c.disconnect()
        antwort
    } catch (_: Exception) {
        null
    }
}
