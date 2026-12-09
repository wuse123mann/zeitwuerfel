package com.wuse123mann.zeitwuerfel

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/** Was die Oberfläche über den Würfel wissen muss. */
data class WuerfelStatus(
    val zustand: Zustand = Zustand.AUS,
    val seite: Int = -1,
    val akku: Int = -1,
    val firmware: String = "",
)

enum class Zustand(val text: String) {
    AUS("Nicht aktiv"),
    SUCHE("Suche Würfel …"),
    VERBINDE("Verbinde …"),
    VERBUNDEN("Verbunden"),
}

/**
 * Bluetooth-LE-Verbindung zum Würfel. Läuft im [WuerfelService], die Oberfläche liest nur [status]
 * und schickt Befehle über [befehl].
 */
@SuppressLint("MissingPermission")
object Verbindung {
    private const val TAG = "Zeitwuerfel"
    val SERVICE: UUID = UUID.fromString("7a3e0001-2f5d-4c1b-9b0e-5a7c3e9d0001")
    private val STATE = UUID.fromString("7a3e0002-2f5d-4c1b-9b0e-5a7c3e9d0001")
    private val EVENT = UUID.fromString("7a3e0003-2f5d-4c1b-9b0e-5a7c3e9d0001")
    private val CONTROL = UUID.fromString("7a3e0004-2f5d-4c1b-9b0e-5a7c3e9d0001")
    private val INFO = UUID.fromString("7a3e0005-2f5d-4c1b-9b0e-5a7c3e9d0001")
    private val CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    const val CMD_SET_TIME = 0x01
    const val CMD_DUMP = 0x02
    const val CMD_ACK = 0x03
    const val CMD_COLORS = 0x04
    const val CMD_CALIBRATE = 0x05
    const val CMD_SHOW_FACE = 0x06
    const val CMD_LIGHT = 0x07
    const val CMD_PAUSE_FACE = 0x08
    const val CMD_UPDATE = 0x09
    const val CMD_RESET_CAL = 0x0A

    private val _status = MutableStateFlow(WuerfelStatus())
    val status: StateFlow<WuerfelStatus> = _status

    private lateinit var ctx: Context
    private lateinit var db: Datenbank
    private lateinit var einst: Einstellungen
    private val handler = Handler(Looper.getMainLooper())
    private var gatt: BluetoothGatt? = null
    private var aktiv = false
    private var scannt = false

    /** Hinweis, wenn sich die laufende Seite ändert (für die Benachrichtigung). */
    var beiAenderung: (() -> Unit)? = null

    // ------------------------------------------------------------ GATT-Warteschlange
    // Android erlaubt nur eine GATT-Operation gleichzeitig.
    private val schlange = ArrayDeque<(BluetoothGatt) -> Boolean>()
    private var beschaeftigt = false
    private val weiter = Runnable { naechste() }

    private fun einreihen(op: (BluetoothGatt) -> Boolean) {
        handler.post {
            schlange.addLast(op)
            if (!beschaeftigt) naechste()
        }
    }

    private fun fertig() {
        handler.post {
            handler.removeCallbacks(weiter)
            beschaeftigt = false
            naechste()
        }
    }

    private fun naechste() {
        val g = gatt ?: run { schlange.clear(); beschaeftigt = false; return }
        while (schlange.isNotEmpty()) {
            val op = schlange.removeFirst()
            if (op(g)) {
                beschaeftigt = true
                handler.postDelayed(weiter, 3000)  // falls kein Rückruf kommt
                return
            }
        }
        beschaeftigt = false
    }

    private fun schreiben(daten: ByteArray) = einreihen { g ->
        val ch = g.getService(SERVICE)?.getCharacteristic(CONTROL) ?: return@einreihen false
        g.writeCharacteristic(ch, daten, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) ==
            android.bluetooth.BluetoothStatusCodes.SUCCESS
    }

    private fun benachrichtigungAn(uuid: UUID) = einreihen { g ->
        val ch = g.getService(SERVICE)?.getCharacteristic(uuid) ?: return@einreihen false
        g.setCharacteristicNotification(ch, true)
        val d = ch.getDescriptor(CCCD) ?: return@einreihen false
        g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ==
            android.bluetooth.BluetoothStatusCodes.SUCCESS
    }

    private fun lesen(uuid: UUID) = einreihen { g ->
        val ch = g.getService(SERVICE)?.getCharacteristic(uuid) ?: return@einreihen false
        g.readCharacteristic(ch)
    }

    // ------------------------------------------------------------ Start/Stopp
    fun start(context: Context) {
        ctx = context.applicationContext
        db = Datenbank.von(ctx)
        einst = Einstellungen(ctx)
        if (aktiv) return
        aktiv = true
        suchen()
    }

    fun stopp() {
        aktiv = false
        scanStopp()
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        _status.value = WuerfelStatus(Zustand.AUS)
    }

    fun neuSuchen() {
        einst.adresse = null
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        if (aktiv) suchen()
    }

    private val adapter get() = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

    private fun suchen() {
        if (!aktiv || gatt != null) return
        val a = adapter
        if (a == null || !a.isEnabled) {
            _status.value = _status.value.copy(zustand = Zustand.SUCHE)
            handler.postDelayed({ suchen() }, 10_000)
            return
        }
        _status.value = _status.value.copy(zustand = Zustand.SUCHE)
        val scanner = a.bluetoothLeScanner ?: return
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE)).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build()
        if (!scannt) {
            try {
                scanner.startScan(listOf(filter), settings, scanCallback)
                scannt = true
            } catch (e: Exception) {
                Log.w(TAG, "Scan fehlgeschlagen", e)
                handler.postDelayed({ suchen() }, 15_000)
            }
        }
    }

    private fun scanStopp() {
        if (!scannt) return
        try { adapter?.bluetoothLeScanner?.stopScan(scanCallback) } catch (_: Exception) {}
        scannt = false
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val gespeichert = einst.adresse
            if (gespeichert != null && gespeichert != result.device.address) return
            scanStopp()
            einst.adresse = result.device.address
            verbinden(result.device)
        }

        override fun onScanFailed(errorCode: Int) {
            scannt = false
            handler.postDelayed({ suchen() }, 15_000)
        }
    }

    private fun verbinden(device: BluetoothDevice) {
        handler.post {
            if (gatt != null) return@post
            _status.value = _status.value.copy(zustand = Zustand.VERBINDE)
            gatt = device.connectGatt(ctx, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        }
    }

    // ------------------------------------------------------------ Rückrufe
    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            handler.post {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    g.discoverServices()
                } else {
                    g.close()
                    if (gatt == g) gatt = null
                    schlange.clear(); beschaeftigt = false
                    _status.value = _status.value.copy(zustand = if (aktiv) Zustand.SUCHE else Zustand.AUS)
                    handler.postDelayed({ suchen() }, 2_000)
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g.getService(SERVICE) == null) { g.disconnect(); return }
            g.requestMtu(185)
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            handler.post { einrichten() }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = fertig()
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) = fertig()

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            empfangen(c.uuid, value)
            fertig()
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            empfangen(c.uuid, value)
        }
    }

    private fun einrichten() {
        _status.value = _status.value.copy(zustand = Zustand.VERBUNDEN)
        benachrichtigungAn(STATE)
        benachrichtigungAn(EVENT)
        uhrzeitSetzen()
        einstellungenSenden()
        lesen(INFO)
        lesen(STATE)
        schreiben(byteArrayOf(CMD_DUMP.toByte()))
    }

    // ------------------------------------------------------------ Daten vom Würfel
    private var hoechsteSeq = 0L
    private val bestaetigen = Runnable {
        if (hoechsteSeq > 0) schreiben(le(CMD_ACK, hoechsteSeq.toInt()))
    }

    private fun empfangen(uuid: UUID, v: ByteArray) {
        val b = ByteBuffer.wrap(v).order(ByteOrder.LITTLE_ENDIAN)
        when (uuid) {
            EVENT -> if (v.size >= 9) {
                val seq = b.int.toLong() and 0xFFFFFFFFL
                var zeit = b.int.toLong() and 0xFFFFFFFFL
                val seite = b.get().toInt() and 0xFF
                if (zeit < 1_600_000_000L) zeit = System.currentTimeMillis() / 1000  // Würfel ohne Uhrzeit
                if (seite in 0..5) {
                    val s = einst.seiten()[seite]
                    val pause = seite == einst.pauseSeite
                    db.einfuegen(zeit, seite, if (pause) "Pause" else s.name, s.farbe, pause)
                }
                if (seq > hoechsteSeq) hoechsteSeq = seq
                handler.removeCallbacks(bestaetigen)
                handler.postDelayed(bestaetigen, 400)
                beiAenderung?.invoke()
            }
            STATE -> if (v.size >= 2) {
                val seite = v[0].toInt() and 0xFF
                _status.value = _status.value.copy(
                    seite = if (seite in 0..5) seite else -1,
                    akku = v[1].toInt() and 0xFF,
                )
            }
            INFO -> _status.value = _status.value.copy(firmware = String(v))
        }
    }

    // ------------------------------------------------------------ Befehle
    private fun le(cmd: Int, wert: Int): ByteArray =
        ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN).put(cmd.toByte()).putInt(wert).array()

    fun uhrzeitSetzen() = schreiben(le(CMD_SET_TIME, (System.currentTimeMillis() / 1000).toInt()))

    /** Farben, Pause-Seite und Licht an den Würfel schicken (die App ist maßgeblich). */
    fun einstellungenSenden() {
        if (!::einst.isInitialized) return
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

    fun befehl(vararg bytes: Int) = schreiben(ByteArray(bytes.size) { bytes[it].toByte() })

    val verbunden get() = _status.value.zustand == Zustand.VERBUNDEN
}
