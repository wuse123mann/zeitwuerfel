package com.wuse123mann.zeitwuerfel

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProjekteSeite(einst: Einstellungen) {
    val seiten = remember { mutableStateListOf(*einst.seiten().toTypedArray()) }
    var pause by remember { mutableIntStateOf(einst.pauseSeite) }
    var zielMin by remember { mutableIntStateOf(einst.zielMinuten) }
    val scope = rememberCoroutineScope()
    val buzzer by Buzzer.status.collectAsState()
    var loeschen by remember { mutableStateOf<Int?>(null) }
    val gruppen = remember { mutableStateListOf(*einst.gruppen().toTypedArray()) }
    var gruppeLoeschen by remember { mutableStateOf<Int?>(null) }
    var vorlage by remember { mutableStateOf(false) }
    var ohneGruppeWeg by remember { mutableStateOf(false) }
    fun neuLaden() {
        seiten.clear(); seiten.addAll(einst.seiten())
        gruppen.clear(); gruppen.addAll(einst.gruppen())
        pause = einst.pauseSeite
    }
    // Live-Vorschau am Ring beim Farbton-Regler (gedrosselt), danach Abschnitt wieder ausblenden
    val vorschau = remember { object { var zuletzt = 0L; var ausblenden: kotlinx.coroutines.Job? = null } }
    fun farbeVorschau(i: Int, fertig: Boolean) {
        val jetzt = android.os.SystemClock.uptimeMillis()
        if (!fertig && jetzt - vorschau.zuletzt < 120) return
        vorschau.zuletzt = jetzt
        Buzzer.farbenSenden()
        Buzzer.befehl(Buzzer.CMD_SHOW_FACE, i)
        vorschau.ausblenden?.cancel()
        vorschau.ausblenden = scope.launch {
            delay(if (fertig) 4000 else 8000)
            Buzzer.befehl(Buzzer.CMD_SHOW_FACE, 0xFF)
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "Mit Gruppen hat der Buzzer zwei Ebenen: Drehen wählt die Gruppe, Drücken öffnet ihre Tätigkeiten, " +
                "Drehen wählt die Tätigkeit, Drücken bucht. Auf Gruppen wird nie gebucht. Ohne Gruppen gibt es " +
                "eine Ebene wie bisher. Gelöschte Einträge bleiben im Verlauf erhalten.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // ------------------------------------------------ Gruppen
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Gruppen (obere Ebene)", style = MaterialTheme.typography.titleMedium)
                if (gruppen.isEmpty()) Text(
                    "Keine Gruppen – der Buzzer hat eine Ebene.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                gruppen.forEachIndexed { g, gr ->
                    var offen by remember(g) { mutableStateOf(false) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(20.dp).clip(CircleShape).background(Color(gr.farbe)).clickable { offen = !offen })
                        OutlinedTextField(
                            value = gr.name,
                            onValueChange = {
                                gruppen[g] = gr.copy(name = it)
                                einst.speichereGruppe(g, gruppen[g])
                                Buzzer.gruppenSpaeterSenden()
                            },
                            singleLine = true,
                            modifier = Modifier.weight(1f).padding(start = 12.dp),
                        )
                        IconButton({ gruppeLoeschen = g }) { Icon(Icons.Outlined.Delete, "Gruppe löschen") }
                    }
                    if (offen) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Farben.auswahl.forEach { f ->
                            Box(
                                Modifier.size(28.dp).clip(CircleShape).background(Color(f))
                                    .then(if (f == gr.farbe) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier)
                                    .clickable {
                                        gruppen[g] = gr.copy(farbe = f)
                                        einst.speichereGruppe(g, gruppen[g])
                                        Buzzer.gruppenSenden()
                                    }
                            )
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (gruppen.size < Einstellungen.MAX_GRUPPEN) OutlinedButton({
                        if (einst.gruppeHinzufuegen()) { neuLaden(); Buzzer.gruppenSenden() }
                    }) {
                        Icon(Icons.Outlined.Add, null)
                        Text(" Gruppe")
                    }
                    OutlinedButton({ vorlage = true }) { Text("Vorlage übernehmen") }
                }
            }
        }

        // ------------------------------------------------ Tätigkeiten, nach Gruppen
        (gruppen.indices.toList() + (-1)).forEach { g ->
            val hier = seiten.indices.filter { if (g >= 0) seiten[it].gruppe == g else seiten[it].gruppe !in gruppen.indices }
            if (g >= 0 || hier.isNotEmpty()) Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (g >= 0) gruppen[g].name else if (gruppen.isEmpty()) "Projekte" else "Ohne Gruppe",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                )
                if (g < 0 && gruppen.isNotEmpty() && hier.any { it != pause }) TextButton({ ohneGruppeWeg = true }) {
                    Text("Alle löschen")
                }
            }
            hier.forEach { i ->
                val s = seiten[i]
                var offen by remember(i) { mutableStateOf(false) }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(Modifier.fillMaxWidth().clickable { offen = !offen }, verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(16.dp).clip(CircleShape).background(Color(s.farbe)))
                            Text(
                                if (pause == i) "${s.name}  (Stopp-Feld)" else s.name,
                                Modifier.weight(1f).padding(start = 12.dp),
                            )
                            IconButton({
                                scope.launch {
                                    Buzzer.befehl(Buzzer.CMD_SHOW_FACE, i)
                                    delay(4000)
                                    Buzzer.befehl(Buzzer.CMD_SHOW_FACE, 0xFF)
                                }
                            }, enabled = buzzer.erreichbar) {
                                Icon(Icons.Outlined.Lightbulb, "Am Buzzer zeigen")
                            }
                            if (pause != i && seiten.size > Einstellungen.MIN_PROJEKTE) IconButton({ loeschen = i }) {
                                Icon(Icons.Outlined.Delete, "Löschen")
                            }
                        }
                        if (offen) {
                            OutlinedTextField(
                                value = s.name,
                                onValueChange = {
                                    seiten[i] = s.copy(name = it)
                                    einst.speichereSeite(i, seiten[i])
                                    Buzzer.namenSpaeterSenden()
                                },
                                label = { Text("Name") },
                                singleLine = true,
                                enabled = pause != i,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            if (gruppen.isNotEmpty() && pause != i) {
                                Text("Gruppe", style = MaterialTheme.typography.bodySmall)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    (gruppen.indices.toList() + (-1)).forEach { k ->
                                        androidx.compose.material3.FilterChip(
                                            selected = if (k >= 0) s.gruppe == k else s.gruppe !in gruppen.indices,
                                            onClick = {
                                                seiten[i] = s.copy(gruppe = k)
                                                einst.speichereSeite(i, seiten[i])
                                                Buzzer.gruppenSenden()
                                            },
                                            label = { Text(if (k >= 0) gruppen[k].name else "keine") },
                                        )
                                    }
                                }
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Farben.auswahl.forEach { f ->
                                    Box(
                                        Modifier.size(32.dp).clip(CircleShape).background(Color(f))
                                            .then(if (f == s.farbe) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier)
                                            .clickable {
                                                seiten[i] = s.copy(farbe = f)
                                                einst.speichereSeite(i, seiten[i])
                                                projekteSenden()
                                            }
                                    )
                                }
                            }
                            if (pause != i) FarbtonRegler(
                                s.farbe,
                                aendern = { f ->
                                    seiten[i] = seiten[i].copy(farbe = f)
                                    einst.speichereSeite(i, seiten[i])
                                    farbeVorschau(i, false)
                                },
                                fertig = { farbeVorschau(i, true) },
                                ringAn = buzzer.erreichbar,
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Row(
                                    Modifier.weight(1f).clickable { pause = i; einst.pauseSeite = i; projekteSenden() },
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RadioButton(pause == i, null)
                                    Text("Stopp-Feld (zählt nicht)", style = MaterialTheme.typography.bodySmall)
                                }

                            }
                        }
                    }
                }
            }
            if (seiten.size < Einstellungen.MAX_PROJEKTE && (g >= 0 || gruppen.isEmpty())) OutlinedButton(
                {
                    if (einst.projektHinzufuegen(g)) {
                        neuLaden()
                        projekteSenden()
                        Buzzer.namenSenden()
                    }
                },
                Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Outlined.Add, null)
                Text(
                    (if (g >= 0) "  Tätigkeit in „${gruppen[g].name}“" else "  Projekt hinzufügen") +
                        " (${seiten.size}/${Einstellungen.MAX_PROJEKTE})"
                )
            }
        }

        var melden by remember { mutableStateOf(einst.buchungMelden) }
        val ctx = androidx.compose.ui.platform.LocalContext.current
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                SchalterZeile(
                    "Benachrichtigung bei Buchung",
                    "Bei jedem Wechsel (Projekt, Pause, Beendet) eine Mitteilung – auch am Sperrbildschirm.",
                    melden, true,
                ) {
                    melden = it
                    einst.buchungMelden = it
                    if (!it) BuzzerService.buchungAusblenden(ctx)
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("Soll-Arbeitszeit pro Tag: ${dauerText(zielMin * 60L)}", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Mo–Fr, Wochensoll ${dauerText(zielMin * 5 * 60L)}. Schieben in 5-Minuten-Schritten, − und + ändern um eine Minute.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ zielMin = (zielMin - 1).coerceAtLeast(30); einst.zielMinuten = zielMin }) { Text("−", style = MaterialTheme.typography.titleLarge) }
                    Slider(
                        value = zielMin.toFloat(),
                        onValueChange = { zielMin = Math.round(it / 5f) * 5 },
                        onValueChangeFinished = { einst.zielMinuten = zielMin },
                        valueRange = 30f..720f,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton({ zielMin = (zielMin + 1).coerceAtMost(720); einst.zielMinuten = zielMin }) { Text("+", style = MaterialTheme.typography.titleLarge) }
                }
            }
        }

        MailKarte(einst)
    }

    gruppeLoeschen?.let { g ->
        AlertDialog(
            onDismissRequest = { gruppeLoeschen = null },
            title = { Text("Gruppe „${gruppen.getOrNull(g)?.name}“ löschen?") },
            text = { Text("Ihre Tätigkeiten bleiben erhalten, nur ohne Gruppe.") },
            confirmButton = {
                TextButton({
                    einst.gruppeLoeschen(g)
                    neuLaden()
                    Buzzer.gruppenSenden()
                    gruppeLoeschen = null
                }) { Text("Löschen") }
            },
            dismissButton = { TextButton({ gruppeLoeschen = null }) { Text("Abbrechen") } },
        )
    }

    if (ohneGruppeWeg) {
        val anzahl = seiten.indices.count { it != pause && seiten[it].gruppe !in gruppen.indices }
        AlertDialog(
            onDismissRequest = { ohneGruppeWeg = false },
            title = { Text("$anzahl Tätigkeiten ohne Gruppe löschen?") },
            text = { Text("Sie verschwinden vom Buzzer; das Stopp-Feld bleibt. Bereits erfasste Zeiten bleiben im Verlauf.") },
            confirmButton = {
                TextButton({
                    if (einst.ohneGruppeLoeschen() > 0) {
                        neuLaden()
                        Buzzer.einstellungenSenden()
                        Buzzer.aktuellSenden()
                    }
                    ohneGruppeWeg = false
                }) { Text("Löschen") }
            },
            dismissButton = { TextButton({ ohneGruppeWeg = false }) { Text("Abbrechen") } },
        )
    }

    if (vorlage) AlertDialog(
        onDismissRequest = { vorlage = false },
        title = { Text("Vorlage übernehmen?") },
        text = {
            Text(
                "Legt 4 Gruppen mit 15 Tätigkeiten an: Allgemeines (Allgemeine Tätigkeiten, Regeltermine, " +
                    "Asset und Lagerverwaltung, Patchmanagement), Support (Allgemein, Hardware, virtuell, Software), " +
                    "Shared Service (JSD, Zagreb, Atlassian), Projekte (Allgemein, Softwarepaketierung (AAS-OP-IT), " +
                    "Hardwaretausch, Inventur) und das Stopp-Feld. Die bisherigen Projekte am Buzzer werden ersetzt; " +
                    "erfasste Zeiten bleiben im Verlauf."
            )
        },
        confirmButton = {
            TextButton({
                einst.vorlageUebernehmen()
                neuLaden()
                Buzzer.einstellungenSenden()
                Buzzer.aktuellSenden()
                vorlage = false
            }) { Text("Übernehmen") }
        },
        dismissButton = { TextButton({ vorlage = false }) { Text("Abbrechen") } },
    )

    loeschen?.let { i ->
        AlertDialog(
            onDismissRequest = { loeschen = null },
            title = { Text("„${seiten.getOrNull(i)?.name}“ löschen?") },
            text = { Text("Das Projekt verschwindet vom Buzzer. Bereits erfasste Zeiten bleiben im Verlauf.") },
            confirmButton = {
                TextButton({
                    if (einst.projektLoeschen(i)) {
                        neuLaden()
                        Buzzer.einstellungenSenden()
                        Buzzer.namenSenden()
                        Buzzer.aktuellSenden()
                    }
                    loeschen = null
                }) { Text("Löschen") }
            },
            dismissButton = { TextButton({ loeschen = null }) { Text("Abbrechen") } },
        )
    }
}

/** Farbton stufenlos (volle Sättigung wie bei WLED); der Ring zeigt die Farbe beim Schieben. */
@Composable
private fun FarbtonRegler(farbe: Int, aendern: (Int) -> Unit, fertig: () -> Unit, ringAn: Boolean) {
    val hsv = FloatArray(3).also { android.graphics.Color.colorToHSV(farbe, it) }
    Column {
        Text(
            "Farbton feinjustieren: ${hsv[0].toInt()}°" + if (ringAn) " – der Ring zeigt ihn beim Schieben" else "",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Box(
            Modifier.fillMaxWidth().padding(top = 6.dp).then(Modifier.height(8.dp))
                .clip(androidx.compose.foundation.shape.RoundedCornerShape(4.dp))
                .background(
                    androidx.compose.ui.graphics.Brush.horizontalGradient(
                        listOf(0f, 60f, 120f, 180f, 240f, 300f, 360f).map {
                            Color(android.graphics.Color.HSVToColor(floatArrayOf(it % 360f, 1f, 1f)))
                        }
                    )
                )
        )
        androidx.compose.material3.Slider(
            value = hsv[0],
            onValueChange = { aendern(android.graphics.Color.HSVToColor(floatArrayOf(it, 1f, 1f))) },
            onValueChangeFinished = fertig,
            valueRange = 0f..359f,
        )
    }
}
