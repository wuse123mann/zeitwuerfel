package com.wuse123mann.zeitwuerfel

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Hält die Verbindung zum Buzzer auch im Hintergrund. */
class BuzzerService : Service() {

    companion object {
        private const val KANAL = "buzzer"
        private const val NR = 1

        fun darfStarten(c: Context) =
            c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
                c.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED

        fun starten(c: Context) {
            if (darfStarten(c)) c.startForegroundService(Intent(c, BuzzerService::class.java))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(KANAL, "Laufendes Projekt", NotificationManager.IMPORTANCE_LOW)
        )
        startForeground(NR, benachrichtigung(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        Buzzer.start(this)
        BuzzerWlan.start(this)
        scope.launch(Dispatchers.IO) { BuzzerWlan.schleife() }
        val db = Datenbank.von(this)
        scope.launch {
            combine(Buzzer.status, db.version) { _, _ -> }.collect {
                nm.notify(NR, benachrichtigung())
            }
        }
        // Jede Änderung (am Buzzer oder in der App bearbeitet) zeigt der Buzzer an
        scope.launch {
            db.version.collect { Buzzer.aktuellSenden() }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        scope.cancel()
        Buzzer.stopp()
        BuzzerWlan.stopp()
        super.onDestroy()
    }

    private fun benachrichtigung(): Notification {
        val letztes = Datenbank.von(this).letztes()
        val status = Buzzer.status.value
        val oeffnen = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val b = Notification.Builder(this, KANAL)
            .setSmallIcon(R.drawable.ic_stat_buzzer)
            .setContentIntent(oeffnen)
            .setOngoing(true)
            .setSubText(status.verbindungText())
        if (letztes != null && !letztes.pause) {
            b.setContentTitle(letztes.projekt)
                .setColor(letztes.farbe)
                .setWhen(letztes.zeit * 1000)
                .setShowWhen(true)
                .setUsesChronometer(true)
        } else {
            b.setContentTitle(if (letztes == null) "Zeitbuzzer" else "Gestoppt")
                .setShowWhen(false)
        }
        return b.build()
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        BuzzerService.starten(context)
    }
}
