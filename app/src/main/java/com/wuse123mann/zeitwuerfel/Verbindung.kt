package com.wuse123mann.zeitwuerfel

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Bluetooth-LE-Verbindung zum Würfel. Läuft im [WuerfelService], die Oberfläche liest nur [status]
 * und schickt Befehle über [befehl].
 */
object Verbindung : BleGeraet(
    tag = "Zeitwuerfel",
    service = UUID.fromString("7a3e0001-2f5d-4c1b-9b0e-5a7c3e9d0001"),
    chZustand = UUID.fromString("7a3e0002-2f5d-4c1b-9b0e-5a7c3e9d0001"),
    chEreignis = UUID.fromString("7a3e0003-2f5d-4c1b-9b0e-5a7c3e9d0001"),
    chSteuerung = UUID.fromString("7a3e0004-2f5d-4c1b-9b0e-5a7c3e9d0001"),
    chInfo = UUID.fromString("7a3e0005-2f5d-4c1b-9b0e-5a7c3e9d0001"),
) {
    const val CMD_COLORS = 0x04
    const val CMD_CALIBRATE = 0x05
    const val CMD_SHOW_FACE = 0x06
    const val CMD_LIGHT = 0x07
    const val CMD_PAUSE_FACE = 0x08
    const val CMD_UPDATE = 0x09
    const val CMD_RESET_CAL = 0x0A

    override var gespeicherteAdresse: String?
        get() = einst.adresse
        set(v) { einst.adresse = v }

    override fun einrichten() {
        benachrichtigungAn(chZustand)
        benachrichtigungAn(chEreignis)
        uhrzeitSetzen()
        einstellungenSenden()
        lesen(chInfo)
        lesen(chZustand)
        befehl(CMD_DUMP)
    }

    override fun empfangen(uuid: UUID, v: ByteArray) {
        val b = ByteBuffer.wrap(v).order(ByteOrder.LITTLE_ENDIAN)
        when (uuid) {
            chEreignis -> if (v.size >= 9) {
                val seq = b.int.toLong() and 0xFFFFFFFFL
                var zeit = b.int.toLong() and 0xFFFFFFFFL
                val seite = b.get().toInt() and 0xFF
                if (zeit < 1_600_000_000L) zeit = System.currentTimeMillis() / 1000  // Würfel ohne Uhrzeit
                if (seite in 0..5) {
                    val s = einst.seiten()[seite]
                    val pause = seite == einst.pauseSeite
                    db.einfuegen(zeit, seite, if (pause) "Pause" else s.name, s.farbe, pause)
                }
                seqErhalten(seq)
                beiAenderung?.invoke()
            }
            chZustand -> if (v.size >= 2) {
                val seite = v[0].toInt() and 0xFF
                _status.value = _status.value.copy(
                    seite = if (seite in 0..5) seite else -1,
                    akku = v[1].toInt() and 0xFF,
                )
            }
            chInfo -> _status.value = _status.value.copy(firmware = String(v))
        }
    }

    /** Farben, Pause-Seite und Licht an den Würfel schicken (die App ist maßgeblich). */
    fun einstellungenSenden() {
        if (!bereit) return
        val farben = ByteArray(1 + 18)
        farben[0] = CMD_COLORS.toByte()
        einst.seiten().forEachIndexed { i, s ->
            farben[1 + i * 3] = ((s.farbe shr 16) and 0xFF).toByte()
            farben[2 + i * 3] = ((s.farbe shr 8) and 0xFF).toByte()
            farben[3 + i * 3] = (s.farbe and 0xFF).toByte()
        }
        schreiben(farben)
        schreiben(byteArrayOf(CMD_PAUSE_FACE.toByte(), einst.pauseSeite.toByte()))
        schreiben(byteArrayOf(CMD_LIGHT.toByte(), einst.helligkeit.toByte(), if (einst.dauerlicht) 1 else 0))
    }
}

/** Farben und Pause-Seite haben sich geändert: an beide Geräte schicken. */
fun projekteSenden() {
    Verbindung.einstellungenSenden()
    Buzzer.einstellungenSenden()
}
