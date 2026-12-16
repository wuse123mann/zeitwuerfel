package com.wuse123mann.zeitwuerfel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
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

/** Einstellungen für den Zeitbuzzer (timeBuzzer-Nachbau). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BuzzerKarte(einst: Einstellungen) {
    val ctx = LocalContext.current
    val status by Buzzer.status.collectAsState()
    val wlanInfo by BuzzerWlan.info.collectAsState()
    val verbunden = status.erreichbar
    var hell by remember { mutableFloatStateOf(einst.buzzerHelligkeit.toFloat()) }
    var start by remember { mutableFloatStateOf(einst.buzzerStartLed.toFloat()) }
    var ringUm by remember { mutableStateOf(einst.buzzerRingUmgekehrt) }
    var drehUm by remember { mutableStateOf(einst.buzzerDrehUmgekehrt) }
    var halb by remember { mutableStateOf(einst.buzzerHalbeRasten) }
    var bluetooth by remember { mutableStateOf(einst.buzzerBluetooth) }
    var update by remember { mutableStateOf(false) }
    val fw by FirmwareUpdate.stand.collectAsState()
    val dateiWaehlen = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) FirmwareUpdate.dateiEinspielen(ctx, uri) }
    // Ohne WLAN verbindet sich die App mit dem Update-WLAN des Buzzers – dafür „Geräte in der Nähe“ (WLAN)
    var nachErlaubnis by remember { mutableStateOf<(() -> Unit)?>(null) }
    val wlanErlaubnis = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { nachErlaubnis?.invoke(); nachErlaubnis = null }
    fun mitErlaubnis(los: () -> Unit) {
        val imWlan = status.wlan == 2 && status.ip.isNotEmpty()
        if (imWlan || ctx.checkSelfPermission(android.Manifest.permission.NEARBY_WIFI_DEVICES) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED) los()
        else { nachErlaubnis = los; wlanErlaubnis.launch(android.Manifest.permission.NEARBY_WIFI_DEVICES) }
    }
    var updateAp by remember { mutableStateOf(false) }   // zweiter Schritt: mit dem Update-WLAN verbinden
    var laufendGanz by remember { mutableStateOf(einst.buzzerLaufendGanz) }
    var auswahlGanz by remember { mutableStateOf(einst.buzzerAuswahlGanz) }
    var pausenModus by remember { mutableIntStateOf(einst.buzzerPausenModus) }
    var pausenFarbe by remember { mutableIntStateOf(einst.buzzerPausenFarbe) }
    var effektMin by remember { mutableIntStateOf(einst.buzzerEffektMinuten) }
    var wlanDialog by remember { mutableStateOf<String?>(null) }  // null = zu, "" = neu, sonst Name

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Zeitbuzzer", style = MaterialTheme.typography.titleLarge)
            Text(status.verbindungText())
            if (status.zustand != Zustand.VERBUNDEN && !status.ueberWlan && wlanInfo.meldung.isNotEmpty()) {
                Text(
                    "WLAN: ${wlanInfo.meldung}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton({ BuzzerWlan.jetztVersuchen() }) { Text("Über WLAN verbinden") }
            }
            if (status.zustand == Zustand.AUS) {
                Button({ BuzzerService.starten(ctx) }) { Text("Verbindung starten") }
            }
            SchalterZeile(
                "Bluetooth verwenden",
                if (bluetooth) "Aus: Die App sucht nie mehr per Bluetooth und verbindet nur über WLAN."
                else if (einst.buzzerIp == null) "Achtung: Der Buzzer war noch nie über WLAN erreichbar – zum Einrichten Bluetooth einschalten."
                else "Nur WLAN. Zum Einrichten eines neuen Buzzers oder WLANs wieder einschalten.",
                bluetooth, true,
            ) {
                bluetooth = it; einst.buzzerBluetooth = it; Buzzer.bluetoothUmschalten()
            }
            if (verbunden) {
                val name = einst.seiten().getOrNull(status.seite)?.name ?: "nichts (gestoppt)"
                Text("Läuft am Buzzer: $name")
            }
            if (status.firmware.isNotEmpty()) Text("Firmware ${status.firmware}")
            Text(
                "Drehen wählt ein Projekt, kurz Drücken startet bzw. stoppt. Lang Drücken (1 s) in der " +
                    "Auswahl korrigiert: Die Zeit seit dem letzten Wechsel gehört dann zum gewählten Projekt. " +
                    "Das Display zeigt den Namen des laufenden Projekts.",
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
            Text("Ring-Anzeige", style = MaterialTheme.typography.titleMedium)
            Text("Laufendes Projekt", style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(true to "Ganzer Ring", false to "Nur sein Abschnitt").forEach { (ganz, text) ->
                    FilterChip(
                        selected = laufendGanz == ganz,
                        onClick = { laufendGanz = ganz; einst.buzzerLaufendGanz = ganz; Buzzer.ringModusSenden() },
                        label = { Text(text) },
                    )
                }
            }
            Text("Beim Drehen (Projekt wählen)", style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(true to "Ganzer Ring", false to "Alle Projekte als Abschnitte").forEach { (ganz, text) ->
                    FilterChip(
                        selected = auswahlGanz == ganz,
                        onClick = { auswahlGanz = ganz; einst.buzzerAuswahlGanz = ganz; Buzzer.ringModusSenden() },
                        label = { Text(text) },
                    )
                }
            }
            Text(
                if (auswahlGanz) "Der Ring leuchtet in der Farbe des gewählten Projekts, den Namen zeigt das Display."
                else "Alle Projekte teilen sich die 24 LEDs, das gewählte leuchtet hell, das laufende hat einen weißen Punkt.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            HorizontalDivider()
            Text("Ring bei Stopp", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0 to "Aus", 1 to "Eigene Farbe", 2 to "Zufällige Effekte").forEach { (m, text) ->
                    FilterChip(
                        selected = pausenModus == m,
                        onClick = { pausenModus = m; einst.buzzerPausenModus = m; Buzzer.effekteSenden() },
                        label = { Text(text) },
                    )
                }
            }
            if (pausenModus == 1) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Farben.auswahl.forEach { f ->
                        Box(
                            Modifier.size(32.dp).clip(CircleShape).background(Color(f))
                                .then(
                                    if (f == pausenFarbe) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                                    else Modifier
                                )
                                .clickable { pausenFarbe = f; einst.buzzerPausenFarbe = f; Buzzer.effekteSenden() }
                        )
                    }
                }
            }
            if (pausenModus == 2) Text(
                "Regenbogen, Komet, Atmen, Funkeln, Feuer, Scanner und Farbrad wechseln zufällig alle 40 s.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (pausenModus != 0) {
                Text("Ausschalten nach", style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(15 to "15 min", 60 to "1 h", 240 to "4 h", 0 to "nie").forEach { (m, text) ->
                        FilterChip(
                            selected = effektMin == m,
                            onClick = { effektMin = m; einst.buzzerEffektMinuten = m; Buzzer.effekteSenden() },
                            label = { Text(text) },
                        )
                    }
                }
                Text(
                    "Drehen am Knopf schaltet den Ring wieder ein.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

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
            Text("WLAN", style = MaterialTheme.typography.titleMedium)
            Text(
                when {
                    !verbunden -> "Buzzer nicht verbunden"
                    status.wlan == 2 -> "Verbunden mit ${status.wlanAktiv.ifEmpty { "WLAN" }}" +
                        (if (status.ip.isNotEmpty()) " · ${status.ip}" else "")
                    status.wlan == 1 -> "Suche WLAN …"
                    status.wlan == 3 -> "Kein gespeichertes WLAN erreichbar (oder Passwort falsch)"
                    else -> "Kein WLAN gespeichert"
                }
            )
            // Ausführlicher Stand vom Buzzer: was er gerade tut, warum es nicht klappt, was er sieht
            if (verbunden && status.wlanStatus.isNotEmpty()) {
                Card(
                    colors = androidx.compose.material3.CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        status.wlanStatus,
                        Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else if (verbunden && status.wlanListe.isNotEmpty()) {
                Text(
                    "Genauen WLAN-Status zeigt die Firmware ab 1.6.5.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (verbunden && status.wlan != 2 && status.wlanListe.isNotEmpty()) {
                OutlinedButton({ Buzzer.befehl(Buzzer.CMD_WLAN_NEU) }) { Text("WLAN jetzt neu verbinden") }
            }
            Text(
                "Bis zu ${Buzzer.MAX_WLANS} WLANs, z. B. Büro und Home-Office: Der Buzzer nimmt das stärkste, das " +
                    "gerade erreichbar ist. Mit WLAN holt er sich die Uhrzeit aus dem Internet, und Updates " +
                    "laufen über dein WLAN. Nur 2,4 GHz.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            status.wlanListe.forEach { name ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Outlined.Wifi, null,
                        tint = if (name == status.wlanAktiv && status.wlan == 2) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(name)
                        if (name == status.wlanAktiv && status.wlan == 2) Text(
                            "verbunden",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    TextButton({ wlanDialog = name }, enabled = verbunden) { Text("Passwort") }
                    IconButton({ Buzzer.wlanEntfernen(name) }, enabled = verbunden) {
                        Icon(Icons.Outlined.Delete, "$name entfernen")
                    }
                }
            }
            OutlinedButton(
                { wlanDialog = "" }, Modifier.fillMaxWidth(),
                enabled = verbunden && status.wlanListe.size < Buzzer.MAX_WLANS,
            ) { Text("WLAN hinzufügen") }

            HorizontalDivider()
            OutlinedButton({ FirmwareUpdate.zuruecksetzen(); update = true }, Modifier.fillMaxWidth(), enabled = verbunden || fw.aktiv) {
                Text("Firmware-Update")
            }
            if (fw.aktiv || fw.fertig || fw.fehler != null) Card(
                colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        fw.fehler?.let { "Update fehlgeschlagen: $it" } ?: fw.schritt,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (fw.fehler != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (fw.aktiv) {
                        if (fw.fortschritt >= 0f) androidx.compose.material3.LinearProgressIndicator(
                            progress = { fw.fortschritt }, modifier = Modifier.fillMaxWidth(),
                        ) else androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
                    } else TextButton({ FirmwareUpdate.zuruecksetzen() }) { Text("OK") }
                }
            }
            OutlinedButton({ Buzzer.neuSuchen() }, Modifier.fillMaxWidth()) { Text("Anderen Buzzer suchen") }
        }
    }

    if (update) AlertDialog(
        onDismissRequest = { update = false },
        title = { Text("Firmware-Update") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Jetzt: Firmware ${status.firmware.ifEmpty { "?" }}. " +
                        if (status.wlan == 2 && status.ip.isNotEmpty())
                            "Die App spielt die Firmware über dein WLAN ein (Buzzer ${status.ip}); der Buzzer blinkt dabei blau und startet danach neu."
                        else
                            "Der Buzzer ist in keinem WLAN: Die App verbindet sich kurz selbst mit seinem WLAN „Zeitbuzzer-Update“ – " +
                                "Android fragt dabei einmal nach, bitte bestätigen."
                )
                Button({
                    update = false
                    mitErlaubnis { FirmwareUpdate.neuesteEinspielen(ctx) }
                }, Modifier.fillMaxWidth()) { Text("Neueste Firmware einspielen") }
                OutlinedButton({
                    update = false
                    mitErlaubnis { dateiWaehlen.launch(arrayOf("application/octet-stream", "*/*")) }
                }, Modifier.fillMaxWidth()) { Text("Datei wählen (.bin) …") }
                Text(
                    "Oder wie bisher über den Browser:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton({
                val ip = status.ip.takeIf { status.wlan == 2 && it.isNotEmpty() }
                Buzzer.befehl(Buzzer.CMD_UPDATE)
                update = false
                if (ip != null) {
                    // kurz warten, bis die Update-Seite am Buzzer läuft
                    android.os.Handler(android.os.Looper.getMainLooper())
                        .postDelayed({ browserOeffnen(ctx, "http://$ip/") }, 3000)
                } else {
                    updateAp = true
                }
            }) { Text("Im Browser") }
        },
        dismissButton = { TextButton({ update = false }) { Text("Abbrechen") } },
    )

    if (updateAp) AlertDialog(
        onDismissRequest = { updateAp = false },
        title = { Text("Mit dem Buzzer verbinden") },
        text = {
            Text(
                "1. Verbinde das Handy mit dem WLAN „Zeitbuzzer-Update“ (Passwort: zeitbuzzer). " +
                    "Fragt Android, ob du ohne Internet verbunden bleiben willst: Ja.\n\n" +
                    "2. Dann „Im Browser öffnen“. Lädt die Seite nicht, schalte kurz die mobilen Daten aus."
            )
        },
        confirmButton = {
            TextButton({ browserOeffnen(ctx, "http://192.168.4.1/"); updateAp = false }) { Text("Im Browser öffnen") }
        },
        dismissButton = {
            TextButton({
                try {
                    ctx.startActivity(android.content.Intent(android.provider.Settings.Panel.ACTION_WIFI))
                } catch (_: Exception) {
                    ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_WIFI_SETTINGS))
                }
            }) { Text("WLAN wählen") }
        },
    )

    wlanDialog?.let { name ->
        WlanDialog(name.ifEmpty { null }, { wlanDialog = null }) { ssid, pw ->
            Buzzer.wlanHinzufuegen(ssid, pw)
            wlanDialog = null
        }
    }
}

@Composable
internal fun SchalterZeile(titel: String, hinweis: String, an: Boolean, enabled: Boolean, aendern: (Boolean) -> Unit) {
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

@Composable
private fun WlanDialog(name: String?, schliessen: () -> Unit, speichern: (String, String) -> Unit) {
    val neu = name == null
    var ssid by remember { mutableStateOf(name ?: "") }
    var pw by remember { mutableStateOf("") }
    var zeigen by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = schliessen,
        title = { Text(if (neu) "WLAN hinzufügen" else "Passwort für $name") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (neu) OutlinedTextField(ssid, { ssid = it }, label = { Text("WLAN-Name (SSID)") }, singleLine = true)
                OutlinedTextField(
                    pw, { pw = it }, label = { Text("Passwort") }, singleLine = true,
                    visualTransformation = if (zeigen) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(zeigen, { zeigen = it })
                    Text("Passwort anzeigen")
                }
                Text(
                    "Das Passwort wird nur im Buzzer gespeichert, nicht in der App.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton({ speichern(ssid.trim(), pw) }, enabled = ssid.isNotBlank()) { Text("Speichern") }
        },
        dismissButton = { TextButton(schliessen) { Text("Abbrechen") } },
    )
}

/** Update-Seite des Buzzers im Browser öffnen. */
private fun browserOeffnen(ctx: android.content.Context, url: String) {
    try {
        ctx.startActivity(
            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (_: Exception) {
        android.widget.Toast.makeText(ctx, "Kein Browser gefunden – öffne $url von Hand", android.widget.Toast.LENGTH_LONG).show()
    }
}
