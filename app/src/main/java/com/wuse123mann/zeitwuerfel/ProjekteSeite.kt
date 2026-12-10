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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lightbulb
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
    var ziel by remember { mutableFloatStateOf(einst.tagesziel) }
    val scope = rememberCoroutineScope()
    val status by Verbindung.status.collectAsState()
    val buzzer by Buzzer.status.collectAsState()

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "Jede Würfelseite ist ein Projekt, am Buzzer sind es die sechs Abschnitte des Rings " +
                "(Seite 1 beginnt oben). Mit der Glühbirne leuchtet die Seite am Würfel und der " +
                "Abschnitt am Buzzer auf, so siehst du, welche gemeint ist.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        seiten.forEachIndexed { i, s ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Seite ${i + 1}", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        IconButton({
                            scope.launch {
                                Verbindung.befehl(Verbindung.CMD_SHOW_FACE, i)
                                Buzzer.befehl(Buzzer.CMD_SHOW_FACE, i)
                                delay(4000)
                                Verbindung.befehl(Verbindung.CMD_SHOW_FACE, 0xFF)
                                Buzzer.befehl(Buzzer.CMD_SHOW_FACE, 0xFF)
                            }
                        }, enabled = status.zustand == Zustand.VERBUNDEN || buzzer.zustand == Zustand.VERBUNDEN) {
                            Icon(Icons.Outlined.Lightbulb, "Seite am Würfel und Buzzer zeigen")
                        }
                    }
                    OutlinedTextField(
                        value = s.name,
                        onValueChange = {
                            seiten[i] = s.copy(name = it)
                            einst.speichereSeite(i, seiten[i])
                            Buzzer.namenSpaeterSenden()
                        },
                        label = { Text("Projektname") },
                        singleLine = true,
                        enabled = pause != i,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Farben.auswahl.forEach { f ->
                            Box(
                                Modifier.size(32.dp).clip(CircleShape).background(Color(f))
                                    .then(
                                        if (f == s.farbe) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                                        else Modifier
                                    )
                                    .clickable {
                                        seiten[i] = s.copy(farbe = f)
                                        einst.speichereSeite(i, seiten[i])
                                        projekteSenden()
                                    }
                            )
                        }
                    }
                    Row(
                        Modifier.clickable {
                            pause = i; einst.pauseSeite = i; projekteSenden()
                        },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(pause == i, null)
                        Text("Pause-Seite (zählt nicht, Würfel schläft nach 5 min, am Buzzer = Stopp)")
                    }
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("Tagesziel: ${dauerText((ziel * 3600).toLong())}", style = MaterialTheme.typography.titleMedium)
                Slider(
                    value = ziel,
                    onValueChange = { ziel = (it * 4).toInt() / 4f },
                    onValueChangeFinished = { einst.tagesziel = ziel },
                    valueRange = 1f..12f,
                )
            }
        }
    }
}
