@file:OptIn(ExperimentalMaterial3Api::class)

package com.wuse123mann.zeitwuerfel

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.filled.Email
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import java.io.File
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.IsoFields
import java.time.temporal.TemporalAdjusters
import java.util.Locale

private val tagFormat = DateTimeFormatter.ofPattern("EEEE, d. MMMM", Locale.GERMAN)
private val kurzTag = DateTimeFormatter.ofPattern("EE d.M.", Locale.GERMAN)

@Composable
fun VerlaufSeite(db: Datenbank, einst: Einstellungen) {
    val version by db.version.collectAsState()
    var tagText by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }
    val tag = LocalDate.parse(tagText)
    var woche by rememberSaveable { mutableStateOf(false) }
    var bearbeiten by remember { mutableStateOf<Ereignis?>(null) }
    var neu by remember { mutableStateOf(false) }
    var mailDialog by remember { mutableStateOf(false) }
    var mailAdresse by remember { mutableStateOf(einst.berichtMail) }
    val ctx = LocalContext.current

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(!woche, { woche = false }, SegmentedButtonDefaults.itemShape(0, 2)) { Text("Tag") }
                SegmentedButton(woche, { woche = true }, SegmentedButtonDefaults.itemShape(1, 2)) { Text("Woche") }
            }

            val montag = tag.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton({ tagText = tag.minusDays(if (woche) 7 else 1).toString() }) { Icon(Icons.Filled.ChevronLeft, "zurück") }
                Text(
                    if (woche) "KW ${tag.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)} · ${montag.format(kurzTag)} – ${montag.plusDays(6).format(kurzTag)}"
                    else tag.format(tagFormat),
                    Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                )
                IconButton({ tagText = tag.plusDays(if (woche) 7 else 1).toString() }) { Icon(Icons.Filled.ChevronRight, "vor") }
            }

            if (woche) {
                val (von, _) = tagesgrenzen(montag)
                val (_, bis) = tagesgrenzen(montag.plusDays(6))
                val abschnitte = remember(version, montag) { db.abschnitte(von, bis) }
                val gesamt = abschnitte.sumOf { it.dauer }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Row {
                            Text("Woche gesamt", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            Text(dauerText(gesamt), fontWeight = FontWeight.Bold)
                        }
                        // Soll Mo–Fr; Saldo nur über Tage bis heute (die Zukunft ist noch offen)
                        val tagSoll = einst.zielMinuten * 60L
                        val heuteT = LocalDate.now()
                        val bisHeute = (0..6).map { montag.plusDays(it.toLong()) }.filter { !it.isAfter(heuteT) }
                        val sollBisHeute = bisHeute.count { arbeitstag(it) } * tagSoll
                        val istBisHeute = bisHeute.sumOf { t ->
                            val (a, b) = tagesgrenzen(t)
                            abschnitte.sumOf { (minOf(it.ende, b) - maxOf(it.start, a)).coerceAtLeast(0) }
                        }
                        Row {
                            Text("Soll (Mo–Fr à ${dauerText(tagSoll)})", Modifier.weight(1f))
                            Text(dauerText(5 * tagSoll))
                        }
                        if (bisHeute.isNotEmpty()) Row {
                            Text(if (bisHeute.size == 7) "Saldo Woche" else "Saldo bis heute", Modifier.weight(1f))
                            Text(
                                saldoText(istBisHeute - sollBisHeute), fontWeight = FontWeight.Bold,
                                color = if (istBisHeute >= sollBisHeute) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        val proTag = (0..6).map { d ->
                            val t = montag.plusDays(d.toLong())
                            val (a, b) = tagesgrenzen(t)
                            t to abschnitte.sumOf { (minOf(it.ende, b) - maxOf(it.start, a)).coerceAtLeast(0) }
                        }
                        val max = proTag.maxOf { it.second }
                        proTag.forEach { (t, s) ->
                            Row(
                                Modifier.fillMaxWidth().clickable { tagText = t.toString(); woche = false }.padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(t.format(kurzTag), Modifier.width(80.dp))
                                Box(Modifier.weight(1f).height(10.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant)) {
                                    Box(
                                        Modifier.fillMaxWidth(if (max > 0) s.toFloat() / max else 0f).height(10.dp)
                                            .clip(CircleShape).background(MaterialTheme.colorScheme.primary)
                                    )
                                }
                                Text(dauerText(s), Modifier.width(72.dp).padding(start = 8.dp))
                                val diff = s - if (arbeitstag(t)) tagSoll else 0L
                                Text(
                                    if (t.isAfter(heuteT) || (diff == 0L && !arbeitstag(t))) "" else saldoText(diff),
                                    Modifier.width(72.dp).padding(start = 4.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (diff >= 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                }
                val bericht = remember(abschnitte, montag) { wochenbericht(abschnitte, montag) }
                if (bericht.isNotEmpty()) Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Wochenbericht nach Projekt", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Alle Zeiten der Woche je Projekt zusammengezählt, darunter die Tage.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(4.dp))
                        val gruppiert = nachGruppen(bericht)
                        gruppiert.forEach { (gruppe, zeilen) ->
                            if (gruppe.isNotEmpty()) Row(Modifier.padding(top = 8.dp, bottom = 2.dp)) {
                                Text(gruppe, Modifier.weight(1f), fontWeight = FontWeight.Bold)
                                Text(dauerText(zeilen.sumOf { it.summe }), fontWeight = FontWeight.Bold)
                            }
                            zeilen.forEach { z ->
                                SummenZeile(teileName(z.name).second, z.farbe, z.summe, bericht.maxOf { it.summe })
                                Text(
                                    tageText(z, montag),
                                    Modifier.padding(start = 22.dp, bottom = 6.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                val adresse = mailAdresse
                Button(
                    { if (adresse.isNullOrBlank()) mailDialog = true else perMail(ctx, db, einst, montag, adresse) },
                    Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Filled.Email, null); Spacer(Modifier.width(8.dp))
                    Text(if (adresse.isNullOrBlank()) "Per Mail senden …" else "Per Mail an $adresse")
                }
                if (!adresse.isNullOrBlank()) Text(
                    "Empfänger ändern",
                    Modifier.clickable { mailDialog = true }.padding(vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton({ berichtTeilen(ctx, bericht, montag, gesamt) }) {
                        Icon(Icons.Filled.Share, null); Spacer(Modifier.width(8.dp)); Text("Bericht teilen")
                    }
                    TextButton({ exportieren(ctx, db, montag) }) {
                        Icon(Icons.Filled.Share, null); Spacer(Modifier.width(8.dp)); Text("CSV teilen")
                    }
                }
            } else {
                val (von, bis) = tagesgrenzen(tag)
                val abschnitte = remember(version, tag) { db.abschnitte(von, bis) }
                val ereignisse = remember(version, tag) { db.ereignisseAm(tag) }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Row {
                            Text("Gesamt", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            Text(dauerText(abschnitte.sumOf { it.dauer }), fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.height(12.dp))
                        Zeitleiste(abschnitte, von)
                    }
                }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(vertical = 8.dp)) {
                        if (ereignisse.isEmpty()) {
                            Text("Keine Wechsel an diesem Tag", Modifier.padding(16.dp))
                        }
                        ereignisse.forEachIndexed { i, e ->
                            if (i > 0) HorizontalDivider()
                            val ende = ereignisse.getOrNull(i + 1)?.zeit
                            Row(
                                Modifier.fillMaxWidth().clickable { bearbeiten = e }.padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(uhrzeit(e.zeit), Modifier.width(56.dp), fontWeight = FontWeight.SemiBold)
                                Box(Modifier.size(12.dp).clip(CircleShape).background(if (e.pause) Color.Gray else Color(e.farbe)))
                                Spacer(Modifier.width(10.dp))
                                Text(e.projekt, Modifier.weight(1f))
                                if (ende != null) Text(dauerText(ende - e.zeit), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                else if (tag == LocalDate.now() && !e.pause) Text("läuft", color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
                Text(
                    "Tippe auf einen Eintrag, um Projekt oder Uhrzeit zu korrigieren.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(72.dp))
            }
        }
        if (!woche) {
            FloatingActionButton({ neu = true }, Modifier.align(Alignment.BottomEnd).padding(16.dp)) {
                Icon(Icons.Filled.Add, "Eintrag hinzufügen")
            }
        }
    }

    bearbeiten?.let { e ->
        EintragDialog(einst, tag, e, { bearbeiten = null }) { zeit, seite ->
            val (name, farbe, pause) = projektVon(einst, seite)
            db.aendern(e.id, name, farbe, pause, seite)
            if (zeit != e.zeit) db.zeitAendern(e.id, zeit)
            bearbeiten = null
        }
    }
    if (mailDialog) {
        var text by remember { mutableStateOf(mailAdresse ?: "") }
        val gueltig = android.util.Patterns.EMAIL_ADDRESS.matcher(text.trim()).matches()
        AlertDialog(
            onDismissRequest = { mailDialog = false },
            title = { Text("Wochenbericht per Mail") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("An diese Adresse geht der Bericht mit der CSV-Datei im Anhang. Deine Mail-App öffnet sich fertig ausgefüllt. Welche Mail-App, stellst du unter Projekte ein.")
                    OutlinedTextField(
                        text, { text = it }, label = { Text("E-Mail-Adresse") }, singleLine = true,
                        isError = text.isNotBlank() && !gueltig,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    )
                }
            },
            confirmButton = {
                TextButton({
                    val a = text.trim()
                    einst.berichtMail = a
                    mailAdresse = a
                    mailDialog = false
                    perMail(ctx, db, einst, LocalDate.parse(tagText).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)), a)
                }, enabled = gueltig) { Text("Speichern & senden") }
            },
            dismissButton = {
                Row {
                    if (mailAdresse != null) TextButton({
                        einst.berichtMail = null; mailAdresse = null; mailDialog = false
                    }) { Text("Entfernen") }
                    TextButton({ mailDialog = false }) { Text("Abbrechen") }
                }
            },
        )
    }
    if (neu) {
        EintragDialog(einst, tag, null, { neu = false }) { zeit, seite ->
            val (name, farbe, pause) = projektVon(einst, seite)
            db.einfuegen(zeit, seite, name, farbe, pause)
            neu = false
        }
    }
}

internal fun projektVon(einst: Einstellungen, seite: Int): Triple<String, Int, Boolean> {
    val s = einst.seiten().let { it.getOrNull(seite) ?: it.first() }
    val pause = seite == einst.pauseSeite
    return Triple(einst.buchungsName(seite), s.farbe, pause)
}

@Composable
private fun EintragDialog(
    einst: Einstellungen,
    tag: LocalDate,
    alt: Ereignis?,
    schliessen: () -> Unit,
    speichern: (Long, Int) -> Unit,
) {
    val zone = ZoneId.systemDefault()
    val start = alt?.let { LocalDateTime.ofInstant(Instant.ofEpochSecond(it.zeit), zone) }
        ?: LocalDateTime.now().let { if (tag == LocalDate.now()) it else tag.atTime(8, 0) }
    val zeit = rememberTimePickerState(start.hour, start.minute, is24Hour = true)
    var seite by remember { mutableIntStateOf((alt?.seite ?: 0).takeIf { it < einst.anzahl } ?: 0) }
    var loeschenFragen by remember { mutableStateOf(false) }
    val db = Datenbank.von(LocalContext.current)

    if (loeschenFragen && alt != null) {
        AlertDialog(
            onDismissRequest = { loeschenFragen = false },
            title = { Text("Eintrag löschen?") },
            text = { Text("Die Zeit wird dann dem vorherigen Projekt zugerechnet.") },
            confirmButton = { TextButton({ db.loeschen(alt.id); schliessen() }) { Text("Löschen") } },
            dismissButton = { TextButton({ loeschenFragen = false }) { Text("Abbrechen") } },
        )
        return
    }

    AlertDialog(
        onDismissRequest = schliessen,
        title = { Text(if (alt == null) "Wechsel hinzufügen" else "Eintrag bearbeiten") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                TimePicker(zeit)
                einst.seiten().forEachIndexed { i, s ->
                    Row(
                        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
                            .background(if (seite == i) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                            .clickable { seite = i }.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(14.dp).clip(CircleShape).background(Color(s.farbe)))
                        Spacer(Modifier.width(10.dp))
                        Text(if (i == einst.pauseSeite) "Pause" else s.name)
                    }
                }
            }
        },
        confirmButton = {
            TextButton({
                val t = tag.atTime(zeit.hour, zeit.minute).atZone(zone).toEpochSecond()
                speichern(t, seite)
            }) { Text("Speichern") }
        },
        dismissButton = {
            Row {
                if (alt != null) TextButton({ loeschenFragen = true }) { Text("Löschen") }
                TextButton(schliessen) { Text("Abbrechen") }
            }
        },
    )
}

private val wochentage = listOf("Mo", "Di", "Mi", "Do", "Fr", "Sa", "So")

/** „Mo 1:00 · Mi 1:00“ – nur Tage mit Zeit. */
private fun tageText(z: Wochenzeile, montag: LocalDate): String =
    z.proTag.withIndex().filter { it.value >= 60 }
        .joinToString(" · ") { (d, s) -> "${wochentage[d]} ${kurzDauer(s)}" }

/** Wochenbericht als Text. */
private fun berichtText(bericht: List<Wochenzeile>, montag: LocalDate, gesamt: Long): String {
    val kw = montag.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)
    val datum = DateTimeFormatter.ofPattern("dd.MM.yyyy")
    val sb = StringBuilder("Zeiten KW $kw (${montag.format(datum)} – ${montag.plusDays(6).format(datum)})\n\n")
    for ((gruppe, zeilen) in nachGruppen(bericht)) {
        if (gruppe.isNotEmpty()) sb.append("$gruppe: ${dauerText(zeilen.sumOf { it.summe })}\n")
        for (z in zeilen) {
            sb.append(if (gruppe.isNotEmpty()) "  ${teileName(z.name).second}" else z.name)
            sb.append(": ${dauerText(z.summe)}")
            val tage = tageText(z, montag)
            if (tage.isNotEmpty()) sb.append(" ($tage)")
            sb.append("\n")
        }
    }
    sb.append("\nGesamt: ${dauerText(gesamt)}\n")
    return sb.toString()
}

/** Wochenbericht als Text teilen (Mail, Teams, WhatsApp …). */
private fun berichtTeilen(ctx: Context, bericht: List<Wochenzeile>, montag: LocalDate, gesamt: Long) {
    val kw = montag.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)
    val senden = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "Zeiten KW $kw")
        putExtra(Intent.EXTRA_TEXT, berichtText(bericht, montag, gesamt))
    }
    ctx.startActivity(Intent.createChooser(senden, "Bericht teilen"))
}

/**
 * Ein Klick: Die gewählte Mail-App (Einstellung unter Projekte) öffnet sich mit Empfänger, Betreff,
 * Bericht als Text und CSV im Anhang. Ohne gewählte App fragt Android, mit welcher.
 */
private fun perMail(ctx: Context, db: Datenbank, einst: Einstellungen, montag: LocalDate, adresse: String) {
    val (von, _) = tagesgrenzen(montag)
    val (_, bis) = tagesgrenzen(montag.plusDays(6))
    val abschnitte = db.abschnitte(von, bis)
    val bericht = wochenbericht(abschnitte, montag)
    val kw = montag.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.dateien", csvDatei(ctx, db, montag))
    val mail = Intent(Intent.ACTION_SEND).apply {
        type = "text/csv"
        putExtra(Intent.EXTRA_EMAIL, arrayOf(adresse))
        putExtra(Intent.EXTRA_SUBJECT, "Zeiten KW $kw ${montag.year}")
        putExtra(Intent.EXTRA_TEXT, berichtText(bericht, montag, abschnitte.sumOf { it.dauer }))
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri("CSV", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val paket = einst.mailApp
    if (paket != null) {
        try {
            ctx.startActivity(Intent(mail).setPackage(paket))
            return
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(ctx, "Gewählte Mail-App nicht gefunden – bitte unter Projekte neu wählen", Toast.LENGTH_LONG).show()
        }
    }
    ctx.startActivity(Intent.createChooser(mail, "Mail-App wählen"))
}

/** CSV über das Teilen-Menü. */
private fun exportieren(ctx: Context, db: Datenbank, montag: LocalDate) {
    val kw = montag.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.dateien", csvDatei(ctx, db, montag))
    val senden = Intent(Intent.ACTION_SEND).apply {
        type = "text/csv"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, "Zeiten KW $kw")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    ctx.startActivity(Intent.createChooser(senden, "Zeiten teilen"))
}

/** CSV mit allen Abschnitten der Woche, Summen je Projekt und Tabelle Projekt × Tag. */
private fun csvDatei(ctx: Context, db: Datenbank, montag: LocalDate): File {
    val (von, _) = tagesgrenzen(montag)
    val (_, bis) = tagesgrenzen(montag.plusDays(6))
    val abschnitte = db.abschnitte(von, bis)
    val zone = ZoneId.systemDefault()
    val datum = DateTimeFormatter.ofPattern("dd.MM.yyyy")
    fun stunden(s: Long) = String.format(Locale.GERMAN, "%.2f", s / 3600.0)
    val sb = StringBuilder("﻿Datum;Gruppe;Tätigkeit;Start;Ende;Dauer (h)\n")
    for (a in abschnitte) {
        val d = LocalDateTime.ofInstant(Instant.ofEpochSecond(a.start), zone).toLocalDate()
        val (g, t) = teileName(a.ereignis.projekt)
        sb.append("${d.format(datum)};$g;$t;${uhrzeit(a.start)};${uhrzeit(a.ende)};${stunden(a.dauer)}\n")
    }
    val bericht = wochenbericht(abschnitte, montag)
    fun tage(werte: LongArray) = werte.joinToString(";") { if (it > 0) stunden(it) else "" }
    sb.append("\nWochenbericht (h)\n")
    sb.append("Gruppe;Tätigkeit;" + (0..6).joinToString(";") { "${wochentage[it]} ${montag.plusDays(it.toLong()).format(DateTimeFormatter.ofPattern("dd.MM."))}" } + ";Summe\n")
    for ((gruppe, zeilen) in nachGruppen(bericht)) {
        for (z in zeilen) sb.append("$gruppe;${teileName(z.name).second};" + tage(z.proTag) + ";" + stunden(z.summe) + "\n")
        if (gruppe.isNotEmpty()) {
            val summe = LongArray(7) { d -> zeilen.sumOf { it.proTag[d] } }
            sb.append("$gruppe;Summe Gruppe;" + tage(summe) + ";" + stunden(zeilen.sumOf { it.summe }) + "\n")
        }
    }
    val tagesSummen = LongArray(7) { d -> bericht.sumOf { it.proTag[d] } }
    sb.append("Gesamt;;" + tage(tagesSummen) + ";" + stunden(abschnitte.sumOf { it.dauer }) + "\n")

    val kw = montag.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)
    val ordner = File(ctx.cacheDir, "export").apply { mkdirs() }
    val datei = File(ordner, "Zeitbuzzer_${montag.year}_KW$kw.csv")
    datei.writeText(sb.toString())
    return datei
}
