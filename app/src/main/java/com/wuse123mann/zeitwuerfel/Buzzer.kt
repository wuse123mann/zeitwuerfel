package com.wuse123mann.zeitwuerfel

import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Verbindung zum Zeitbuzzer (timeBuzzer-Nachbau): Bluetooth LE, und im selben WLAN alternativ über
 * HTTP ([BuzzerWlan]). Bluetooth hat Vorrang; ist es nicht verbunden, geht alles über WLAN.
 * [GeraetStatus.seite] ist das laufende Projekt.
 */
object Buzzer : BleGeraet(
    tag = "Zeitbuzzer",
    service = UUID.fromString("7a3e1001-2f5d-4c1b-9b0e-5a7c3e9d0001"),
    chZustand = UUID.fromString("7a3e1002-2f5d-4c1b-9b0e-5a7c3e9d0001"),
    chEreignis = UUID.fromString("7a3e1003-2f5d-4c1b-9b0e-5a7c3e9d0001"),
    chSteuerung = UUID.fromString("7a3e1004-2f5d-4c1b-9b0e-5a7c3e9d0001"),
    chInfo = UUID.fromString("7a3e1005-2f5d-4c1b-9b0e-5a7c3e9d0001"),
) {
    const val CMD_COLORS = 0x04
    const val CMD_SHOW_FACE = 0x06
    const val CMD_LIGHT = 0x07
    const val CMD_PAUSE_FACE = 0x08
    const val CMD_UPDATE = 0x09
    const val CMD_AKTUELL = 0x0B
    const val CMD_AUSRICHT = 0x0D
    const val CMD_NAME = 0x0E
    const val CMD_WLAN = 0x0F
    const val CMD_WLAN_WEG = 0x10
    const val CMD_PROJEKTE = 0x11
    const val CMD_EFFEKTE = 0x12
    const val CMD_RINGMODUS = 0x13
    const val CMD_TOKEN = 0x14
    const val CMD_SAETTIGUNG = 0x15
    const val CMD_WLAN_NEU = 0x16
    const val CMD_GRUPPEN = 0x17
    const val CMD_GRUPPENAME = 0x18
    const val CMD_ZUORDNUNG = 0x19
    const val MAX_WLANS = 5
    private val chWlans = UUID.fromString("7a3e1006-2f5d-4c1b-9b0e-5a7c3e9d0001")
    private val chWlanStatus = UUID.fromString("7a3e1007-2f5d-4c1b-9b0e-5a7c3e9d0001")
    private const val MAX_NAME = 32

    private const val STOPP = 0xFE
    private const val ART_KORREKTUR = 1
    private const val ART_BEENDET = 2

    override var gespeicherteAdresse: String?
        get() = einst.buzzerAdresse
        set(v) { einst.buzzerAdresse = v }

    override val verbunden get() = bleVerbunden || _status.value.ueberWlan

    override fun schreiben(daten: ByteArray) {
        if (bleVerbunden) bleSchreiben(daten)
        else if (_status.value.ueberWlan) BuzzerWlan.senden(daten)
    }

    /** Zugangs-Token für WLAN (nur per Bluetooth). */
    private fun tokenSenden() {
        val t = einst.buzzerToken.toByteArray(Charsets.UTF_8)
        bleSchreiben(byteArrayOf(CMD_TOKEN.toByte(), t.size.toByte()) + t)
    }

    override fun einrichten() {
        tokenSenden()
        benachrichtigungAn(chZustand)
        benachrichtigungAn(chEreignis)
        benachrichtigungAn(chWlans)
        benachrichtigungAn(chWlanStatus)
        uhrzeitSetzen()
        einstellungenSenden()
        lesen(chInfo)
        lesen(chZustand)
        lesen(chWlans)
        lesen(chWlanStatus)
        befehl(CMD_DUMP)
        // nachdem die gespeicherten Wechsel da sind, den gemeinsamen Stand schicken
        handler.postDelayed({ aktuellSenden() }, 2_000)
    }

    override fun empfangen(uuid: UUID, v: ByteArray) {
        val b = ByteBuffer.wrap(v).order(ByteOrder.LITTLE_ENDIAN)
        when (uuid) {
            chEreignis -> if (v.size >= 10) {
                val seq = b.int.toLong() and 0xFFFFFFFFL
                val zeit = b.int.toLong() and 0xFFFFFFFFL
                val projekt = b.get().toInt() and 0xFF
                val art = b.get().toInt() and 0xFF
                ereignis(zeit, projekt, art)
                seqErhalten(seq)
                beiAenderung?.invoke()
            }
            chZustand -> if (v.isNotEmpty()) {
                val a = v[0].toInt() and 0xFF
                var s = _status.value.copy(seite = if (a < Einstellungen.MAX_PROJEKTE) a else -1)
                if (v.size >= 8) {
                    val ip = (4..7).joinToString(".") { (v[it].toInt() and 0xFF).toString() }
                    s = s.copy(wlan = v[3].toInt() and 0xFF, ip = if (ip == "0.0.0.0") "" else ip)
                    if (ip != "0.0.0.0") einst.buzzerIp = ip   // für den Abgleich über WLAN
                }
                _status.value = s
            }
            chInfo -> _status.value = _status.value.copy(firmware = String(v))
            chWlanStatus -> _status.value = _status.value.copy(wlanStatus = String(v, Charsets.UTF_8))
            chWlans -> {
                val zeilen = String(v, Charsets.UTF_8).split('\n')
                _status.value = _status.value.copy(
                    wlanAktiv = zeilen.firstOrNull().orEmpty(),
                    wlanListe = zeilen.drop(1).filter { it.isNotBlank() },
                )
            }
        }
    }

    /** Ein Wechsel vom Buzzer (über Bluetooth oder WLAN) in die Datenbank. */
    private fun ereignis(zeitRoh: Long, projekt: Int, art: Int) {
        val zeit = if (zeitRoh < 1_600_000_000L) System.currentTimeMillis() / 1000 else zeitRoh  // ohne Uhrzeit
        val seiten = einst.seiten()
        val p = einst.pauseSeite
        when {
            projekt == STOPP ->
                db.einfuegen(zeit, p, if (art == ART_BEENDET) BEENDET else "Pause", seiten[p].farbe, true)
            projekt in seiten.indices && art == ART_KORREKTUR ->
                db.korrigieren(zeit, projekt, einst.buchungsName(projekt), seiten[projekt].farbe, projekt == p)
            projekt in seiten.indices ->
                db.einfuegen(zeit, projekt, einst.buchungsName(projekt), seiten[projekt].farbe, projekt == p)
        }
    }

    /** Antwort von /api/sync (Hauptthread): Zustand übernehmen, Wechsel speichern und bestätigen. */
    fun wlanDaten(j: JSONObject) {
        if (!bereit || bleVerbunden) return
        val neu = !_status.value.ueberWlan
        val a = j.optInt("aktuell", 255)
        val liste = j.optJSONArray("wlanListe")
        _status.value = _status.value.copy(
            ueberWlan = true,
            seite = if (a < Einstellungen.MAX_PROJEKTE) a else -1,
            firmware = j.optString("fw", _status.value.firmware),
            wlan = j.optInt("wlan", 2),
            ip = j.optString("ip", ""),
            wlanAktiv = j.optString("wlanAktiv", ""),
            wlanListe = if (liste == null) emptyList() else (0 until liste.length()).map { liste.getString(it) },
            wlanStatus = j.optString("wlanStatus", _status.value.wlanStatus),
        )
        val ev = j.optJSONArray("ereignisse")
        var hoechste = 0L
        if (ev != null) for (i in 0 until ev.length()) {
            val e = ev.getJSONArray(i)
            ereignis(e.getLong(1), e.getInt(2), e.getInt(3))
            hoechste = maxOf(hoechste, e.getLong(0))
        }
        if (hoechste > 0) {
            schreiben(le(CMD_ACK, hoechste.toInt()))
            beiAenderung?.invoke()
        }
        if (neu) {  // gerade über WLAN gefunden: Uhrzeit und Einstellungen wie beim Verbinden
            uhrzeitSetzen()
            einstellungenSenden()
            aktuellSenden()
        }
    }

    override fun nachBluetoothAus() = BuzzerWlan.jetztVersuchen()

    override val bluetoothErlaubt get() = einst.buzzerBluetooth

    /** WLAN nicht (mehr) erreichbar. */
    fun wlanWeg() {
        if (_status.value.ueberWlan) _status.value = _status.value.copy(ueberWlan = false)
    }

    /** Farben, Pause-Projekt, Helligkeit und Ausrichtung des Rings schicken. */
    fun einstellungenSenden() {
        if (!bereit || !verbunden) return
        val seiten = einst.seiten()
        fun rgb(f: Int) = byteArrayOf(((f shr 16) and 0xFF).toByte(), ((f shr 8) and 0xFF).toByte(), (f and 0xFF).toByte())
        // Firmware bis 1.3: genau 6 Farben; ab 1.4: Anzahl + Farben
        val sechs = (0 until 6).map { seiten.getOrNull(it)?.farbe ?: 0x808080 }
        schreiben(byteArrayOf(CMD_COLORS.toByte()) + sechs.fold(ByteArray(0)) { a, f -> a + rgb(f) })
        schreiben(byteArrayOf(CMD_PROJEKTE.toByte(), seiten.size.toByte()) +
            seiten.fold(ByteArray(0)) { a, s -> a + rgb(s.farbe) })
        effekteSenden()
        ringModusSenden()
        befehl(CMD_PAUSE_FACE, einst.pauseSeite)
        befehl(CMD_LIGHT, einst.buzzerHelligkeit)
        befehl(CMD_SAETTIGUNG, einst.buzzerSaettigung.coerceIn(0, 100))
        namenSenden()
        gruppenSenden()
    }

    /** Zwei Ebenen: Gruppen (Farbe, Name) und welche Tätigkeit in welcher Gruppe ist. Keine Gruppen = eine Ebene. */
    fun gruppenSenden() {
        if (!bereit || !verbunden) return
        val gruppen = einst.gruppen()
        val seiten = einst.seiten()
        fun rgb(f: Int) = byteArrayOf(((f shr 16) and 0xFF).toByte(), ((f shr 8) and 0xFF).toByte(), (f and 0xFF).toByte())
        gruppen.forEachIndexed { i, g ->
            var n = g.name.trim()
            while (n.toByteArray(Charsets.UTF_8).size > MAX_NAME) n = n.dropLast(1)
            schreiben(byteArrayOf(CMD_GRUPPENAME.toByte(), i.toByte()) + n.toByteArray(Charsets.UTF_8))
        }
        val pause = einst.pauseSeite
        schreiben(byteArrayOf(CMD_ZUORDNUNG.toByte(), seiten.size.toByte()) +
            ByteArray(seiten.size) { i ->
                val g = seiten[i].gruppe
                if (i == pause || g !in gruppen.indices) 0xFF.toByte() else g.toByte()
            })
        schreiben(byteArrayOf(CMD_GRUPPEN.toByte(), gruppen.size.toByte()) +
            gruppen.fold(ByteArray(0)) { a, g -> a + rgb(g.farbe) })
    }

    /** Nur die Projektfarben schicken (für die Live-Vorschau beim Farbton-Regler). */
    fun farbenSenden() {
        if (!bereit || !verbunden) return
        val seiten = einst.seiten()
        schreiben(byteArrayOf(CMD_PROJEKTE.toByte(), seiten.size.toByte()) +
            seiten.fold(ByteArray(0)) { a, s ->
                a + byteArrayOf(((s.farbe shr 16) and 0xFF).toByte(), ((s.farbe shr 8) and 0xFF).toByte(), (s.farbe and 0xFF).toByte())
            })
    }

    private val gruppenSpaeter = Runnable { gruppenSenden() }
    /** Beim Tippen von Gruppennamen erst nach einer kurzen Pause schicken. */
    fun gruppenSpaeterSenden() {
        handler.removeCallbacks(gruppenSpaeter)
        handler.postDelayed(gruppenSpaeter, 1_000)
    }

    /** Projektnamen fürs Display (UTF-8, auf 32 Byte gekürzt). */
    fun namenSenden() {
        if (!bereit || !verbunden) return
        einst.seiten().forEachIndexed { i, s ->
            var n = s.name.trim()
            while (n.toByteArray(Charsets.UTF_8).size > MAX_NAME) n = n.dropLast(1)
            schreiben(byteArrayOf(CMD_NAME.toByte(), i.toByte()) + n.toByteArray(Charsets.UTF_8))
        }
    }

    /** WLAN im Buzzer speichern (gleicher Name = Passwort ändern). Bis zu [MAX_WLANS]. */
    fun wlanHinzufuegen(ssid: String, passwort: String) {
        if (!bereit || !verbunden || ssid.isBlank()) return
        val s = kuerzen(ssid, 32)
        val p = kuerzen(passwort, 64)
        schreiben(byteArrayOf(CMD_WLAN.toByte(), s.size.toByte()) + s + byteArrayOf(p.size.toByte()) + p)
    }

    /** Ein gespeichertes WLAN im Buzzer vergessen. */
    fun wlanEntfernen(ssid: String) {
        if (!bereit || !verbunden) return
        val s = kuerzen(ssid, 32)
        schreiben(byteArrayOf(CMD_WLAN_WEG.toByte(), s.size.toByte()) + s)
    }

    private fun kuerzen(text: String, max: Int): ByteArray {
        var t = text
        while (t.toByteArray(Charsets.UTF_8).size > max) t = t.dropLast(1)
        return t.toByteArray(Charsets.UTF_8)
    }

    private val namenSpaeter = Runnable { namenSenden() }

    /** Beim Tippen in der App nicht jeden Buchstaben einzeln schicken. */
    fun namenSpaeterSenden() {
        handler.removeCallbacks(namenSpaeter)
        handler.postDelayed(namenSpaeter, 1_000)
    }

    /** Ganzer Ring oder Abschnitt – für das laufende Projekt und beim Drehen. */
    fun ringModusSenden() {
        if (!bereit || !verbunden) return
        befehl(CMD_RINGMODUS, if (einst.buzzerLaufendGanz) 1 else 0, if (einst.buzzerAuswahlGanz) 1 else 0)
    }

    /** Ring bei Stopp: Modus (aus/Farbe/Effekte), Minuten bis aus (0 = immer), Farbe. */
    fun effekteSenden() {
        if (!bereit || !verbunden) return
        val m = einst.buzzerEffektMinuten.coerceIn(0, 65535)
        val f = einst.buzzerPausenFarbe
        befehl(
            CMD_EFFEKTE, einst.buzzerPausenModus.coerceIn(0, 2), m and 0xFF, m shr 8,
            (f shr 16) and 0xFF, (f shr 8) and 0xFF, f and 0xFF,
        )
    }

    /** Startposition und Richtungen des Rings (zeigt am Buzzer kurz die Auswahl als Vorschau). */
    fun ausrichtungSenden() {
        if (!bereit || !verbunden) return
        val bits = (if (einst.buzzerRingUmgekehrt) 1 else 0) or
            (if (einst.buzzerDrehUmgekehrt) 2 else 0) or
            (if (einst.buzzerHalbeRasten) 4 else 0)
        befehl(CMD_AUSRICHT, einst.buzzerStartLed, bits)
    }

    /** Was gerade läuft (egal ob am Buzzer oder in der App geändert) an den Buzzer. */
    fun aktuellSenden() {
        if (!bereit || !verbunden) return
        val l = db.letztes()
        val aktuell = if (l == null || l.pause) 0xFF else l.seite
        val letztesProjekt = db.letztesProjekt()?.seite ?: 0xFF
        befehl(CMD_AKTUELL, aktuell, letztesProjekt, if (l?.istBeendet() == true) 1 else 0)
    }
}

/** Farben und Stopp-Projekt haben sich geändert: an den Buzzer schicken. */
fun projekteSenden() = Buzzer.einstellungenSenden()
