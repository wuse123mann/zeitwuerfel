package com.wuse123mann.zeitwuerfel

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate

@Composable
fun HeuteSeite(db: Datenbank, einst: Einstellungen) {
    val version by db.version.collectAsState()
    val status by Verbindung.status.collectAsState()
    val buzzer by Buzzer.status.collectAsState()
    val jetzt by jetztSekunden()
    val heute = LocalDate.now()
    val (von, bis) = tagesgrenzen(heute)

    // Liste nur alle 15 s neu rechnen, die große Uhr läuft sekündlich
    val abschnitte = remember(version, jetzt / 15, heute) { db.abschnitte(von, bis) }
    val letztes = remember(version) { db.letztes() }
    val gesamt = abschnitte.sumOf { it.dauer } +
        (abschnitte.lastOrNull()?.takeIf { it.laeuft }?.let { jetzt - it.ende } ?: 0)

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // ---------------------------------------------- laufendes Projekt
        val laeuft = letztes != null && !letztes.pause
        val farbe = if (laeuft) Color(letztes!!.farbe) else MaterialTheme.colorScheme.surfaceVariant
        val schrift = if (laeuft) textAuf(letztes!!.farbe) else MaterialTheme.colorScheme.onSurfaceVariant
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(farbe).padding(24.dp)
        ) {
            Text(
                when {
                    letztes == null -> "Noch keine Zeiten"
                    laeuft -> letztes.projekt
                    else -> "Pause"
                },
                color = schrift, fontSize = 28.sp, fontWeight = FontWeight.Bold,
            )
            if (letztes != null) {
                Text(
                    stoppuhr(jetzt - letztes.zeit),
                    color = schrift, fontSize = 48.sp, fontWeight = FontWeight.Light,
                )
                Text("seit ${uhrzeit(letztes.zeit)}", color = schrift.copy(alpha = 0.8f))
            } else {
                Text("Dreh den Würfel auf eine Seite oder drück den Buzzer, dann geht's los.", color = schrift)
            }
        }

        Text(
            "Würfel: " + status.zustand.text + (if (status.akku >= 0) " · Akku ${status.akku} %" else "") +
                (if (einst.buzzerAktiv) " · Buzzer: " + buzzer.zustand.text else ""),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // ---------------------------------------------- Tagessumme
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Row {
                    Text("Heute gearbeitet", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    Text(dauerText(gesamt), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
                val ziel = einst.tagesziel * 3600
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { (gesamt / ziel).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                )
                Text(
                    "Ziel ${dauerText(ziel.toLong())}" +
                        if (gesamt < ziel) " · noch ${dauerText((ziel - gesamt).toLong())}" else " · erreicht ✓",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 4.dp),
                )
                if (abschnitte.isNotEmpty()) {
                    Spacer(Modifier.height(16.dp))
                    Zeitleiste(abschnitte, von)
                }
            }
        }

        // ---------------------------------------------- je Projekt
        val liste = summen(abschnitte)
        if (liste.isNotEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Nach Projekt", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    val max = liste.first().third
                    liste.forEach { (name, f, s) -> SummenZeile(name, f, s, max) }
                }
            }
        }
    }
}
