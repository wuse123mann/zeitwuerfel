package com.wuse123mann.zeitwuerfel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** Einstellungen für den Zeitbuzzer (timeBuzzer-Nachbau) auf der Geräte-Seite. */
@Composable
fun BuzzerKarte(einst: Einstellungen) {
    val ctx = LocalContext.current
    val status by Buzzer.status.collectAsState()
    val verbunden = status.zustand == Zustand.VERBUNDEN
    var aktiv by remember { mutableStateOf(einst.buzzerAktiv) }
    var hell by remember { mutableFloatStateOf(einst.buzzerHelligkeit.toFloat()) }
    var start by remember { mutableFloatStateOf(einst.buzzerStartLed.toFloat()) }
    var ringUm by remember { mutableStateOf(einst.buzzerRingUmgekehrt) }
    var drehUm by remember { mutableStateOf(einst.buzzerDrehUmgekehrt) }
    var halb by remember { mutableStateOf(einst.buzzerHalbeRasten) }
    var update by remember { mutableStateOf(false) }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Zeitbuzzer", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                Switch(aktiv, {
                    aktiv = it
                    einst.buzzerAktiv = it
                    if (it) Buzzer.start(ctx) else Buzzer.stopp()
                })
            }
            if (!aktiv) {
                Text(
                    "Aus. Einschalten, wenn du einen Buzzer gebaut hast.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
            Text(status.zustand.text)
            if (verbunden) {
                val name = if (status.seite in 0..5) einst.seiten()[status.seite].name else "nichts (gestoppt)"
                Text("Läuft am Buzzer: $name")
            }
            if (status.firmware.isNotEmpty()) Text("Firmware ${status.firmware}")
            Text(
                "Drehen wählt ein Projekt, kurz Drücken startet bzw. stoppt. Lang Drücken (1 s) in der " +
                    "Auswahl korrigiert: Die Zeit seit dem letzten Wechsel gehört dann zum gewählten Projekt.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            HorizontalDivider()
            Text("Helligkeit", style = MaterialTheme.typography.titleMedium)
            Slider(
                value = hell, onValueChange = { hell = it }, valueRange = 10f..255f,
                onValueChangeFinished = { einst.buzzerHelligkeit = hell.toInt(); Buzzer.einstellungenSenden() },
            )

            HorizontalDivider()
            Text("Ring ausrichten", style = MaterialTheme.typography.titleMedium)
            Text(
                "Beim Ändern zeigt der Buzzer kurz die Auswahl mit Projekt 1 hell. Stell es so ein, dass " +
                    "Projekt 1 oben beginnt und die Projekte im Uhrzeigersinn folgen.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text("Startposition: LED ${start.toInt() + 1}", style = MaterialTheme.typography.bodyMedium)
            Slider(
                value = start, onValueChange = { start = it }, valueRange = 0f..23f, steps = 22,
                enabled = verbunden,
                onValueChangeFinished = { einst.buzzerStartLed = start.toInt(); Buzzer.ausrichtungSenden() },
            )
            SchalterZeile("Ring andersherum", "LEDs laufen gegen den Uhrzeigersinn", ringUm, verbunden) {
                ringUm = it; einst.buzzerRingUmgekehrt = it; Buzzer.ausrichtungSenden()
            }
            SchalterZeile("Drehrichtung umkehren", "Rechtsdrehen geht in die falsche Richtung", drehUm, verbunden) {
                drehUm = it; einst.buzzerDrehUmgekehrt = it; Buzzer.ausrichtungSenden()
            }
            SchalterZeile("Doppelt empfindlich", "Eine Raste springt nur jedes zweite Mal weiter", halb, verbunden) {
                halb = it; einst.buzzerHalbeRasten = it; Buzzer.ausrichtungSenden()
            }

            HorizontalDivider()
            OutlinedButton({ update = true }, Modifier.fillMaxWidth(), enabled = verbunden) { Text("Firmware-Update per WLAN") }
            OutlinedButton({ Buzzer.neuSuchen() }, Modifier.fillMaxWidth()) { Text("Anderen Buzzer suchen") }
            }
        }
    }

    if (update) AlertDialog(
        onDismissRequest = { update = false },
        title = { Text("Buzzer-Update") },
        text = {
            Text(
                "Der Buzzer öffnet für 10 Minuten das WLAN „Zeitbuzzer-Update“ (Passwort: zeitbuzzer) " +
                    "und blinkt blau. Verbinde dich damit, öffne http://192.168.4.1 und lade die Datei " +
                    "zeitbuzzer-firmware-update.bin aus dem GitHub-Release hoch."
            )
        },
        confirmButton = { TextButton({ Buzzer.befehl(Buzzer.CMD_UPDATE); update = false }) { Text("Starten") } },
        dismissButton = { TextButton({ update = false }) { Text("Abbrechen") } },
    )
}

@Composable
private fun SchalterZeile(titel: String, hinweis: String, an: Boolean, enabled: Boolean, aendern: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(titel)
            Text(
                hinweis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(an, aendern, enabled = enabled)
    }
}
