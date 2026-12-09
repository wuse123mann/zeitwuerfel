package com.wuse123mann.zeitwuerfel

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Aktuelle Zeit in Sekunden, aktualisiert sich selbst. */
@Composable
fun jetztSekunden(takt: Long = 1000): State<Long> = produceState(Instant.now().epochSecond) {
    while (true) {
        value = Instant.now().epochSecond
        delay(takt)
    }
}

val uhr: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

fun uhrzeit(sek: Long): String =
    LocalDateTime.ofInstant(Instant.ofEpochSecond(sek), ZoneId.systemDefault()).format(uhr)

fun stoppuhr(sek: Long): String {
    val s = maxOf(0, sek)
    return "%d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60)
}

/** Balken über den Tag: jedes Projekt in seiner Farbe, Stunden darunter. */
@Composable
fun Zeitleiste(abschnitte: List<Abschnitt>, tagVon: Long, modifier: Modifier = Modifier) {
    val ersteStunde = abschnitte.minOfOrNull { ((it.start - tagVon) / 3600).toInt() }?.coerceAtMost(7) ?: 7
    val letzteStunde = abschnitte.maxOfOrNull { ((it.ende - tagVon + 3599) / 3600).toInt() }?.coerceAtLeast(17) ?: 17
    val von = tagVon + ersteStunde * 3600L
    val spanne = (letzteStunde - ersteStunde) * 3600f
    val leer = MaterialTheme.colorScheme.surfaceVariant
    Column(modifier) {
        Canvas(Modifier.fillMaxWidth().height(28.dp).clip(RoundedCornerShape(8.dp))) {
            drawRect(leer)
            for (a in abschnitte) {
                val x0 = (a.start - von) / spanne * size.width
                val x1 = (a.ende - von) / spanne * size.width
                drawRoundRect(
                    Color(a.ereignis.farbe), Offset(x0, 0f), Size(maxOf(2f, x1 - x0), size.height),
                    CornerRadius(3f, 3f)
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 2.dp)) {
            val schritt = if (letzteStunde - ersteStunde > 12) 3 else 2
            for (h in ersteStunde..letzteStunde step schritt) {
                Text(
                    "$h", Modifier.weight(schritt.toFloat()),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Zeile mit Farbpunkt, Name, Dauer und Anteilsbalken. */
@Composable
fun SummenZeile(name: String, farbe: Int, sekunden: Long, maximum: Long) {
    Column(Modifier.padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(12.dp).clip(CircleShape).background(Color(farbe)))
            Spacer(Modifier.width(10.dp))
            Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(dauerText(sekunden), fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
        }
        Spacer(Modifier.height(4.dp))
        Box(
            Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Box(
                Modifier.fillMaxWidth(if (maximum > 0) sekunden.toFloat() / maximum else 0f)
                    .height(6.dp).clip(RoundedCornerShape(3.dp)).background(Color(farbe))
            )
        }
    }
}

/** Gut lesbare Schriftfarbe auf einer Projektfarbe. */
fun textAuf(farbe: Int): Color {
    val r = (farbe shr 16) and 0xFF
    val g = (farbe shr 8) and 0xFF
    val b = farbe and 0xFF
    return if (0.299 * r + 0.587 * g + 0.114 * b > 160) Color.Black else Color.White
}
