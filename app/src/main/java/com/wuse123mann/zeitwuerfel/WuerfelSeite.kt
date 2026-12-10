package com.wuse123mann.zeitwuerfel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun WuerfelSeite(db: Datenbank, einst: Einstellungen) {
    val status by Verbindung.status.collectAsState()
    val verbunden = status.zustand == Zustand.VERBUNDEN
    var hell by remember { mutableFloatStateOf(einst.helligkeit.toFloat()) }
    var dauer by remember { mutableStateOf(einst.dauerlicht) }
    var kalibrieren by remember { mutableStateOf(false) }
    var update by remember { mutableStateOf(false) }
    var allesLoeschen by remember { mutableStateOf(false) }
    val ctx = LocalContext.current

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Würfel", style = MaterialTheme.typography.titleLarge)
                Text(status.zustand.text)
                if (status.akku >= 0) Text("Akku: ${status.akku} %")
                if (status.seite >= 0) Text("Oben liegt: Seite ${status.seite + 1}")
                if (status.firmware.isNotEmpty()) Text("Firmware ${status.firmware}")
                if (status.zustand == Zustand.AUS) {
                    Button({ WuerfelService.starten(ctx) }) { Text("Verbindung starten") }
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("Licht", style = MaterialTheme.typography.titleMedium)
                Text("Helligkeit", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = hell, onValueChange = { hell = it }, valueRange = 10f..255f,
                    onValueChangeFinished = { einst.helligkeit = hell.toInt(); Verbindung.einstellungenSenden() },
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Dauerlicht")
                        Text(
                            "Seite leuchtet gedimmt weiter statt nach 6 s auszugehen (braucht mehr Akku)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(dauer, { dauer = it; einst.dauerlicht = it; Verbindung.einstellungenSenden() })
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Einrichten", style = MaterialTheme.typography.titleMedium)
                Button({ kalibrieren = true }, Modifier.fillMaxWidth(), enabled = verbunden) { Text("Seiten kalibrieren") }
                OutlinedButton({ update = true }, Modifier.fillMaxWidth(), enabled = verbunden) { Text("Firmware-Update per WLAN") }
                OutlinedButton({ Verbindung.neuSuchen() }, Modifier.fillMaxWidth()) { Text("Anderen Würfel suchen") }
            }
        }

        BuzzerKarte(einst)

        OutlinedButton({ allesLoeschen = true }, Modifier.fillMaxWidth()) { Text("Alle Zeiten löschen") }
    }

    if (kalibrieren) KalibrierDialog { kalibrieren = false }

    if (update) AlertDialog(
        onDismissRequest = { update = false },
        title = { Text("Firmware-Update") },
        text = {
            Text(
                "Der Würfel öffnet für 10 Minuten das WLAN „Zeitwuerfel-Update“ (Passwort: zeitwuerfel) " +
                    "und blinkt blau. Verbinde dich damit, öffne http://192.168.4.1 und lade die Datei " +
                    "firmware.bin aus dem GitHub-Release hoch."
            )
        },
        confirmButton = { TextButton({ Verbindung.befehl(Verbindung.CMD_UPDATE); update = false }) { Text("Starten") } },
        dismissButton = { TextButton({ update = false }) { Text("Abbrechen") } },
    )

    if (allesLoeschen) AlertDialog(
        onDismissRequest = { allesLoeschen = false },
        title = { Text("Alle Zeiten löschen?") },
        text = { Text("Das kann nicht rückgängig gemacht werden.") },
        confirmButton = { TextButton({ db.alleLoeschen(); allesLoeschen = false }) { Text("Löschen") } },
        dismissButton = { TextButton({ allesLoeschen = false }) { Text("Abbrechen") } },
    )
}

/** Führt durch alle 6 Seiten: LED leuchtet weiß → Seite nach oben → Weiter. */
@Composable
private fun KalibrierDialog(fertig: () -> Unit) {
    var schritt by remember { mutableIntStateOf(0) }
    var wartet by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    androidx.compose.runtime.LaunchedEffect(schritt) {
        if (schritt < 6) Verbindung.befehl(Verbindung.CMD_SHOW_FACE, schritt)
    }

    fun beenden() {
        Verbindung.befehl(Verbindung.CMD_SHOW_FACE, 0xFF)
        fertig()
    }

    AlertDialog(
        onDismissRequest = {},
        title = { Text(if (schritt < 6) "Seite ${schritt + 1} von 6" else "Fertig") },
        text = {
            Text(
                if (schritt < 6)
                    "Leg den Würfel so auf den Tisch, dass die weiß leuchtende Seite nach oben zeigt. " +
                        "Halt ihn ruhig und tippe dann auf „Weiter“."
                else "Alle Seiten sind eingelernt. Der Würfel erkennt jetzt, welche Seite oben liegt."
            )
        },
        confirmButton = {
            TextButton(
                {
                    if (schritt >= 6) { beenden(); return@TextButton }
                    wartet = true
                    scope.launch {
                        Verbindung.befehl(Verbindung.CMD_CALIBRATE, schritt)
                        delay(800)
                        wartet = false
                        schritt++
                        if (schritt >= 6) Verbindung.befehl(Verbindung.CMD_SHOW_FACE, 0xFF)
                    }
                },
                enabled = !wartet,
            ) { Text(if (schritt < 6) "Weiter" else "Schließen") }
        },
        dismissButton = { if (schritt < 6) TextButton({ beenden() }) { Text("Abbrechen") } },
    )
}
