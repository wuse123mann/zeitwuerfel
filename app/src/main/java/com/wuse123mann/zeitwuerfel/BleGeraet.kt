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

/** Was die Oberfläche über das Gerät wissen muss. */
data class GeraetStatus(
    val zustand: Zustand = Zustand.AUS,
    val seite: Int = -1,
    val firmware: String = "",
    /** 0 = kein WLAN eingerichtet, 1 = verbindet, 2 = verbunden, 3 = keine Verbindung */
    val wlan: Int = 0,
    val ip: String = "",
    /** WLAN, mit dem der Buzzer gerade verbunden ist (leer = keins). */
    val wlanAktiv: String = "",
    /** Alle im Buzzer gespeicherten WLANs. */
    val wlanListe: List<String> = emptyList(),
    /** Abgleich gerade über WLAN statt Bluetooth. */
    val ueberWlan: Boolean = false,
    /** WLAN-Diagnose des Buzzers als Klartext (ab Firmware 1.6.5). */
    val wlanStatus: String = "",
)

/** Per Bluetooth oder WLAN erreichbar. */
val GeraetStatus.erreichbar get() = zustand == Zustand.VERBUNDEN || ueberWlan

fun GeraetStatus.verbindungText(): String = when {
    zustand == Zustand.VERBUNDEN -> "Verbunden über Bluetooth"
    ueberWlan -> "Verbunden über WLAN" + if (ip.isNotEmpty()) " ($ip)" else ""
    else -> zustand.text
}

enum class Zustand(val text: String) {
    AUS("Nicht aktiv"),
    SUCHE("Suche …"),
    VERBINDE("Verbinde …"),
    VERBUNDEN("Verbunden"),
    NUR_WLAN("Nicht erreichbar (nur WLAN, Bluetooth in der App aus)"),
}

/**
 * Bluetooth-LE-Verbindung zu einem Gerät: Suchen, Verbinden, GATT-Warteschlange, Bestätigen der
 * Ereignisse. Aufbau: Zustand, Ereignis, Steuerung, Info.
 */
@SuppressLint("MissingPermission")
abstract class BleGeraet(
    private val tag: String,
    val service: UUID,
    protected val chZustand: UUID,
    protected val chEreignis: UUID,
    protected val chSteuerung: UUID,
    protected val chInfo: UUID,
) {
    companion object {
        private val CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val CMD_SET_TIME = 0x01
        const val CMD_DUMP = 0x02
        const val CMD_ACK = 0x03
    }

    protected val _status = MutableStateFlow(GeraetStatus())
    val status: StateFlow<GeraetStatus> = _status

    protected lateinit var ctx: Context
    protected lateinit var db: Datenbank
    protected lateinit var einst: Einstellungen
    protected val handler = Handler(Looper.getMainLooper())
    private var gatt: BluetoothGatt? = null
    private var aktiv = false
    private var scannt = false

    /** Hinweis, wenn sich die laufende Seite ändert (für die Benachrichtigung). */
    var beiAenderung: (() -> Unit)? = null

    /** Die zuletzt verbundene Geräteadresse, damit nicht ein fremdes Gerät gekoppelt wird. */
    protected abstract var gespeicherteAdresse: String?

    /** Nach dem Verbinden: Benachrichtigungen einschalten, Uhrzeit und Einstellungen senden … */
    protected abstract fun einrichten()

    /** Daten vom Gerät (Lesen oder Benachrichtigung). */
    protected abstract fun empfangen(uuid: UUID, v: ByteArray)

    protected val bereit get() = ::einst.isInitialized && ::db.isInitialized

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

    /** Befehl an das Gerät; Unterklassen können einen anderen Weg (z. B. WLAN) wählen. */
    protected open fun schreiben(daten: ByteArray) = bleSchreiben(daten)

    protected fun bleSchreiben(daten: ByteArray) = einreihen { g ->
        val ch = g.getService(service)?.getCharacteristic(chSteuerung) ?: return@einreihen false
        g.writeCharacteristic(ch, daten, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) ==
            android.bluetooth.BluetoothStatusCodes.SUCCESS
    }

    protected fun benachrichtigungAn(uuid: UUID) = einreihen { g ->
        val ch = g.getService(service)?.getCharacteristic(uuid) ?: return@einreihen false
        g.setCharacteristicNotification(ch, true)
        val d = ch.getDescriptor(CCCD) ?: return@einreihen false
        g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ==
            android.bluetooth.BluetoothStatusCodes.SUCCESS
    }

    protected fun lesen(uuid: UUID) = einreihen { g ->
        val ch = g.getService(service)?.getCharacteristic(uuid) ?: return@einreihen false
        g.readCharacteristic(ch)
    }

    // ------------------------------------------------------------ Start/Stopp
    fun start(context: Context) {
        ctx = context.applicationContext
        db = Datenbank.von(ctx)
        einst = Einstellungen(ctx)
        if (aktiv) return
        aktiv = true
        ctx.registerReceiver(
            btZustand,
            android.content.IntentFilter(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED),
            Context.RECEIVER_NOT_EXPORTED,
        )
        suchen()
    }

    /**
     * Bluetooth am Handy aus- oder eingeschaltet. Beim Ausschalten meldet Android das Trennen der
     * Verbindung nicht immer – ohne das hier bliebe der Status „verbunden“ hängen.
     */
    private val btZustand = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: android.content.Intent) {
            when (i.getIntExtra(android.bluetooth.BluetoothAdapter.EXTRA_STATE, -1)) {
                android.bluetooth.BluetoothAdapter.STATE_TURNING_OFF,
                android.bluetooth.BluetoothAdapter.STATE_OFF -> handler.post {
                    scannt = false
                    try { gatt?.close() } catch (_: Exception) {}
                    gatt = null
                    schlange.clear(); beschaeftigt = false
                    if (aktiv) _status.value = _status.value.copy(zustand = sucheOderNurWlan())
                    nachBluetoothAus()
                }
                android.bluetooth.BluetoothAdapter.STATE_ON -> handler.post { if (aktiv) suchen() }
            }
        }
    }

    /** Für Unterklassen: Bluetooth ist weg (z. B. sofort über WLAN weitermachen). */
    protected open fun nachBluetoothAus() {}

    fun stopp() {
        if (aktiv) try { ctx.unregisterReceiver(btZustand) } catch (_: Exception) {}
        aktiv = false
        scanStopp()
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        _status.value = GeraetStatus(Zustand.AUS)
    }

    fun neuSuchen() {
        if (bereit) gespeicherteAdresse = null
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        if (aktiv) suchen()
    }

    private val adapter get() = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

    /** Darf per Bluetooth gesucht/verbunden werden? (Unterklassen: Einstellung „nur WLAN“) */
    protected open val bluetoothErlaubt: Boolean get() = true

    private fun sucheOderNurWlan() = if (bluetoothErlaubt) Zustand.SUCHE else Zustand.NUR_WLAN

    /** Einstellung „Bluetooth verwenden“ geändert: Suche beenden bzw. wieder aufnehmen. */
    fun bluetoothUmschalten() {
        if (!aktiv) return
        if (bluetoothErlaubt) {
            _status.value = _status.value.copy(zustand = Zustand.SUCHE)
            suchen()
        } else {
            scanStopp()
            try { gatt?.disconnect(); gatt?.close() } catch (_: Exception) {}
            gatt = null
            schlange.clear(); beschaeftigt = false
            _status.value = _status.value.copy(zustand = Zustand.NUR_WLAN)
            nachBluetoothAus()
        }
    }

    private fun suchen() {
        if (!aktiv || gatt != null) return
        if (!bluetoothErlaubt) {
            scanStopp()
            _status.value = _status.value.copy(zustand = Zustand.NUR_WLAN)
            return
        }
        val a = adapter
        if (a == null || !a.isEnabled) {
            _status.value = _status.value.copy(zustand = Zustand.SUCHE)
            handler.postDelayed({ suchen() }, 10_000)
            return
        }
        _status.value = _status.value.copy(zustand = Zustand.SUCHE)
        val scanner = a.bluetoothLeScanner ?: return
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(service)).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build()
        if (!scannt) {
            try {
                scanner.startScan(listOf(filter), settings, scanCallback)
                scannt = true
            } catch (e: Exception) {
                Log.w(tag, "Scan fehlgeschlagen", e)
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
            val gespeichert = gespeicherteAdresse
            if (gespeichert != null && gespeichert != result.device.address) return
            scanStopp()
            gespeicherteAdresse = result.device.address
            verbinden(result.device)
        }

        override fun onScanFailed(errorCode: Int) {
            scannt = false
            handler.postDelayed({ suchen() }, 15_000)
        }
    }

    private fun verbinden(device: BluetoothDevice) {
        handler.post {
            if (gatt != null || !aktiv) return@post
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
                    _status.value = _status.value.copy(zustand = if (aktiv) sucheOderNurWlan() else Zustand.AUS)
                    nachBluetoothAus()
                    handler.postDelayed({ suchen() }, 2_000)
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g.getService(service) == null) { g.disconnect(); return }
            g.requestMtu(185)
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            handler.post {
                _status.value = _status.value.copy(zustand = Zustand.VERBUNDEN)
                hoechsteSeq = 0
                einrichten()
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = fertig()
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) = fertig()

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            handler.post { empfangen(c.uuid, value) }
            fertig()
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            handler.post { empfangen(c.uuid, value) }
        }
    }

    // ------------------------------------------------------------ Ereignisse bestätigen
    private var hoechsteSeq = 0L
    private val bestaetigen = Runnable {
        if (hoechsteSeq > 0) schreiben(le(CMD_ACK, hoechsteSeq.toInt()))
    }

    /** Ereignis [seq] ist gespeichert; kurz danach wird alles bis zur höchsten Nummer bestätigt. */
    protected fun seqErhalten(seq: Long) {
        if (seq > hoechsteSeq) hoechsteSeq = seq
        handler.removeCallbacks(bestaetigen)
        handler.postDelayed(bestaetigen, 400)
    }

    // ------------------------------------------------------------ Befehle
    protected fun le(cmd: Int, wert: Int): ByteArray =
        ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN).put(cmd.toByte()).putInt(wert).array()

    fun uhrzeitSetzen() = schreiben(le(CMD_SET_TIME, (System.currentTimeMillis() / 1000).toInt()))

    fun befehl(vararg bytes: Int) = schreiben(ByteArray(bytes.size) { bytes[it].toByte() })

    val bleVerbunden get() = _status.value.zustand == Zustand.VERBUNDEN

    open val verbunden get() = bleVerbunden
}
