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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.FilterChip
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

/** Name des Eintrags „Aufzeichnung beendet“ (eine Pause, bei der auch keine Pausenuhr läuft). */
const val BEENDET = "Beendet"

fun Ereignis.istBeendet() = pause && projekt == BEENDET

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HeuteSeite(db: Datenbank, einst: Einstellungen) {
    val version by db.version.collectAsState()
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
        val beendet = letztes != null && letztes.istBeendet()
        val farbe = if (laeuft) Color(letztes!!.farbe) else MaterialTheme.colorScheme.surfaceVariant
        val schrift = if (laeuft) textAuf(letztes!!.farbe) else MaterialTheme.colorScheme.onSurfaceVariant
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(farbe).padding(24.dp)
        ) {
            Text(
                when {
                    letztes == null -> "Noch keine Zeiten"
                    laeuft -> letztes.projekt
                    beendet -> "Aufzeichnung beendet"
                    else -> "Gestoppt"
                },
                color = schrift, fontSize = 28.sp, fontWeight = FontWeight.Bold,
            )
            if (letztes != null && !beendet) {
                Text(
                    stoppuhr(jetzt - letztes.zeit),
                    color = schrift, fontSize = 48.sp, fontWeight = FontWeight.Light,
                )
                Text(
                    "seit ${uhrzeit(letztes.zeit)}" + if (laeuft) "" else " · Pause",
                    color = schrift.copy(alpha = 0.8f),
                )
            } else if (beendet) {
                Text(
                    "seit ${uhrzeit(letztes!!.zeit)} · es läuft keine Uhr, bis du wieder startest",
                    color = schrift.copy(alpha = 0.8f),
                )
            } else {
                Text("Dreh am Buzzer und drück, dann geht's los.", color = schrift)
            }
        }

        // ---------------------------------------------- Starten/Stoppen in der App
        // Wirkt sofort in der App; der Buzzer übernimmt den Stand, sobald er erreichbar ist.
        fun umschalten(seite: Int, alsBeendet: Boolean = false) {
            val (name, f, pause) = projektVon(einst, seite)
            val zeit = maxOf(System.currentTimeMillis() / 1000, (letztes?.zeit ?: 0) + 1)
            db.einfuegen(zeit, seite, if (alsBeendet) BEENDET else name, f, pause)
            Buzzer.aktuellSenden()
        }
        if (!beendet && letztes != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (laeuft) Button(
                    { umschalten(einst.pauseSeite) },
                    Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) { Text("Stoppen (Pause)") }
                OutlinedButton(
                    { umschalten(einst.pauseSeite, alsBeendet = true) },
                    Modifier.weight(1f),
                ) { Text("Beenden") }
            }
        }
        val seiten = einst.seiten()
        val gruppen = einst.gruppen()
        // nach Gruppen geordnet (ohne Gruppen: eine Reihe wie bisher)
        (gruppen.indices.toList() + (-1)).forEach { g ->
            val hier = seiten.indices.filter {
                it != einst.pauseSeite && (if (g >= 0) seiten[it].gruppe == g else seiten[it].gruppe !in gruppen.indices)
            }
            if (hier.isEmpty()) return@forEach
            if (g >= 0) Text(
                gruppen[g].name,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                hier.forEach { i ->
                    val s = seiten[i]
                    val aktiv = laeuft && letztes!!.seite == i
                    FilterChip(
                        selected = aktiv,
                        onClick = { if (!aktiv) umschalten(i) },
                        label = { Text(s.name) },
                        leadingIcon = {
                            Spacer(Modifier.size(12.dp).clip(CircleShape).background(Color(s.farbe)))
                        },
                    )
                }
            }
        }

        Text(
            "Buzzer: " + buzzer.verbindungText() +
                if (!buzzer.erreichbar) " · Starten/Stoppen hier gilt sofort, der Buzzer zieht beim nächsten Verbinden nach" else "",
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
                val ziel = if (arbeitstag(heute)) einst.zielMinuten * 60L else 0L
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { if (ziel > 0) (gesamt.toFloat() / ziel).coerceIn(0f, 1f) else 1f },
                    modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                )
                Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (ziel > 0) {
                        ZielZeile("Soll", dauerText(ziel))
                        ZielZeile("Erreicht", "${(gesamt * 100 / ziel)} %")
                        if (gesamt < ziel) {
                            ZielZeile("Noch offen", dauerText(ziel - gesamt))
                            if (laeuft) ZielZeile("Soll erreicht um", uhrzeit(jetzt + ziel - gesamt) + " Uhr")
                        } else {
                            ZielZeile("Mehr als Soll", saldoText(gesamt - ziel), MaterialTheme.colorScheme.primary)
                        }
                    } else {
                        ZielZeile("Soll", "kein Arbeitstag – alles zählt als Plus")
                    }
                }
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

@Composable
private fun ZielZeile(was: String, wert: String, farbe: Color = Color.Unspecified) {
    Row {
        Text(was, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(wert, style = MaterialTheme.typography.bodyMedium, color = farbe, fontWeight = FontWeight.Medium)
    }
}
