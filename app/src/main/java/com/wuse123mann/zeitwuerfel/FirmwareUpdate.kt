package com.wuse123mann.zeitwuerfel

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.net.wifi.WifiNetworkSpecifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume

/**
 * Firmware-Update direkt aus der App (ohne Browser):
 * 1. Firmware holen – neueste aus dem GitHub-Release oder eine gewählte .bin-Datei
 * 2. Buzzer in den Update-Modus schalten (wie bisher, Befehl 0x09)
 * 3. Im eigenen WLAN: an die IP des Buzzers hochladen. Ohne WLAN: die App verbindet sich selbst mit
 *    dem WLAN „Zeitbuzzer-Update“ (Android fragt einmal nach) und lädt an 192.168.4.1 hoch.
 * 4. Der Buzzer prüft und startet neu.
 */
object FirmwareUpdate {
    const val RELEASE_URL =
        "https://github.com/wuse123mann/zeitwuerfel/releases/latest/download/zeitbuzzer-firmware-update.bin"
    private const val AP_SSID = "Zeitbuzzer-Update"
    private const val AP_PASSWORT = "zeitbuzzer"
    private const val AP_IP = "192.168.4.1"

    data class Stand(
        val aktiv: Boolean = false,
        val schritt: String = "",
        val fortschritt: Float = -1f,      // -1 = unbestimmt
        val fertig: Boolean = false,
        val fehler: String? = null,
    )

    private val _stand = MutableStateFlow(Stand())
    val stand: StateFlow<Stand> = _stand
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    fun zuruecksetzen() { if (!_stand.value.aktiv) _stand.value = Stand() }

    /** Neueste Firmware aus dem GitHub-Release laden und einspielen. */
    fun neuesteEinspielen(ctx: Context) = starten(ctx) { herunterladen() }

    /** Gewählte Datei einspielen. */
    fun dateiEinspielen(ctx: Context, uri: Uri) = starten(ctx) {
        ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Datei nicht lesbar")
    }

    private fun starten(ctx: Context, holen: suspend () -> ByteArray) {
        if (_stand.value.aktiv) return
        val app = ctx.applicationContext
        val status = Buzzer.status.value
        val imWlan = status.wlan == 2 && status.ip.isNotEmpty()
        val ip = if (imWlan) status.ip else AP_IP
        _stand.value = Stand(aktiv = true, schritt = "Firmware wird geholt …")
        scope.launch {
            var apNetz: Pair<ConnectivityManager, ConnectivityManager.NetworkCallback>? = null
            try {
                val daten = holen()
                pruefen(daten)
                schritt("Buzzer wechselt in den Update-Modus …")
                withContext(Dispatchers.Main) { Buzzer.befehl(Buzzer.CMD_UPDATE) }
                delay(3000)
                val netz: Network? = if (imWlan) {
                    BuzzerWlan.wlanNetzwerk
                } else {
                    schritt("Verbinde mit dem WLAN „$AP_SSID“ – bitte in der Android-Abfrage bestätigen …")
                    val (cm, cb, n) = apVerbinden(app) ?: error(
                        "Keine Verbindung mit „$AP_SSID“. Ist der Buzzer im Update-Modus (blinkt blau)?"
                    )
                    apNetz = cm to cb
                    n
                }
                schritt("Warte auf die Update-Seite des Buzzers …")
                val bereit = withTimeoutOrNull(25_000) {
                    while (anfragen(netz, "http://$ip/") == null) delay(1000)
                    true
                }
                if (bereit != true) error("Buzzer unter $ip nicht erreichbar")
                hochladen(netz, "http://$ip/update", daten)
                _stand.value = Stand(fertig = true, schritt = "Fertig – der Buzzer startet neu und verbindet sich gleich wieder.")
            } catch (e: Exception) {
                _stand.value = Stand(fehler = e.message ?: e.toString())
            } finally {
                apNetz?.let { (cm, cb) -> try { cm.unregisterNetworkCallback(cb) } catch (_: Exception) {} }
            }
        }
    }

    private fun schritt(text: String, fortschritt: Float = -1f) {
        _stand.value = _stand.value.copy(schritt = text, fortschritt = fortschritt)
    }

    /** Grobe Prüfung: ESP32-Programmabbild (beginnt mit 0xE9) und passt in die Partition. */
    private fun pruefen(d: ByteArray) {
        if (d.size < 100_000 || (d[0].toInt() and 0xFF) != 0xE9)
            error("Das ist keine Buzzer-Firmware (zeitbuzzer-firmware-update.bin wählen, nicht …-komplett.bin)")
        if (d.size > 1_900_000) error("Datei zu groß für den Buzzer")
    }

    private fun herunterladen(): ByteArray {
        schritt("Lade die neueste Firmware von GitHub …", 0f)
        val c = URL(RELEASE_URL).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        if (c.responseCode != 200) error("Download fehlgeschlagen (HTTP ${c.responseCode})")
        val laenge = c.contentLength
        val aus = java.io.ByteArrayOutputStream(if (laenge > 0) laenge else 1_200_000)
        c.inputStream.use { ein ->
            val puffer = ByteArray(8192)
            while (true) {
                val n = ein.read(puffer)
                if (n < 0) break
                aus.write(puffer, 0, n)
                if (laenge > 0) schritt("Lade die neueste Firmware von GitHub …", aus.size().toFloat() / laenge)
            }
        }
        c.disconnect()
        return aus.toByteArray()
    }

    /** Mit dem Update-WLAN des Buzzers verbinden (nur für diese App, Android fragt einmal nach). */
    private suspend fun apVerbinden(ctx: Context): Triple<ConnectivityManager, ConnectivityManager.NetworkCallback, Network>? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val anfrage = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(
                WifiNetworkSpecifier.Builder().setSsid(AP_SSID).setWpa2Passphrase(AP_PASSWORT).build()
            )
            .build()
        var callback: ConnectivityManager.NetworkCallback? = null
        val netz = withTimeoutOrNull(90_000) {
            suspendCancellableCoroutine<Network?> { k ->
                val cb = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(n: Network) { if (k.isActive) k.resume(n) }
                    override fun onUnavailable() { if (k.isActive) k.resume(null) }
                }
                callback = cb
                cm.requestNetwork(anfrage, cb)
                k.invokeOnCancellation { try { cm.unregisterNetworkCallback(cb) } catch (_: Exception) {} }
            }
        }
        val cb = callback ?: return null
        if (netz == null) {
            try { cm.unregisterNetworkCallback(cb) } catch (_: Exception) {}
            return null
        }
        return Triple(cm, cb, netz)
    }

    private fun verbindung(netz: Network?, url: String): HttpURLConnection {
        val u = URL(url)
        return (netz?.openConnection(u) ?: u.openConnection()) as HttpURLConnection
    }

    private fun anfragen(netz: Network?, url: String): String? = try {
        val c = verbindung(netz, url)
        c.connectTimeout = 2500
        c.readTimeout = 3000
        val t = if (c.responseCode == 200) c.inputStream.bufferedReader().use { it.readText() } else null
        c.disconnect()
        t
    } catch (_: Exception) {
        null
    }

    /** Als multipart/form-data hochladen (wie das Formular der Update-Seite), mit Fortschritt. */
    private fun hochladen(netz: Network?, url: String, daten: ByteArray) {
        val grenze = "----zeitbuzzer${System.currentTimeMillis()}"
        val kopf = ("--$grenze\r\nContent-Disposition: form-data; name=\"f\"; filename=\"firmware.bin\"\r\n" +
            "Content-Type: application/octet-stream\r\n\r\n").toByteArray()
        val ende = "\r\n--$grenze--\r\n".toByteArray()
        val c = verbindung(netz, url)
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 5000
        c.readTimeout = 60_000
        c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$grenze")
        c.setFixedLengthStreamingMode(kopf.size + daten.size + ende.size)
        schritt("Übertrage Firmware …", 0f)
        c.outputStream.use { o ->
            o.write(kopf)
            var pos = 0
            while (pos < daten.size) {
                val n = minOf(4096, daten.size - pos)
                o.write(daten, pos, n)
                pos += n
                schritt("Übertrage Firmware … ${pos / 1024} / ${daten.size / 1024} KB", pos.toFloat() / daten.size)
            }
            o.write(ende)
        }
        schritt("Buzzer prüft und schreibt die Firmware …")
        val antwort = try {
            c.inputStream.bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            // Der Buzzer startet direkt nach der Antwort neu – eine abgebrochene Antwort ist meist ok
            "OK?"
        } finally {
            c.disconnect()
        }
        if (antwort.contains("Fehler")) error("Der Buzzer meldet einen Fehler beim Update – bitte nochmal versuchen")
    }
}
