package com.wuse123mann.zeitwuerfel

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

data class MailApp(val paket: String, val name: String)

/**
 * Apps, die eine Mail mit Anhang verschicken können: zuerst die, die mailto: verstehen
 * (echte Mail-Apps wie FairEmail, Gmail, K-9); findet sich keine, alle, die Dateien annehmen.
 */
fun mailApps(ctx: Context): List<MailApp> {
    val pm = ctx.packageManager
    val flags = PackageManager.ResolveInfoFlags.of(0)
    val mailto = pm.queryIntentActivities(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")), flags)
        .map { it.activityInfo.packageName }.toSet()
    val senden = pm.queryIntentActivities(Intent(Intent.ACTION_SEND).setType("text/csv"), flags)
    val auswahl = senden.filter { it.activityInfo.packageName in mailto }.ifEmpty { senden }
    return auswahl.map { MailApp(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
        .distinctBy { it.paket }
        .sortedBy { it.name.lowercase() }
}

fun appName(ctx: Context, paket: String): String? = try {
    val pm = ctx.packageManager
    pm.getApplicationLabel(pm.getApplicationInfo(paket, PackageManager.ApplicationInfoFlags.of(0))).toString()
} catch (_: PackageManager.NameNotFoundException) {
    null
}

/** Einstellungen für „Per Mail an …“: Empfänger und Mail-App. */
@Composable
fun MailKarte(einst: Einstellungen) {
    val ctx = LocalContext.current
    var adresse by remember { mutableStateOf(einst.berichtMail ?: "") }
    var gespeichert by remember { mutableStateOf(einst.berichtMail) }
    var paket by remember { mutableStateOf(einst.mailApp) }
    var auswahl by remember { mutableStateOf(false) }
    val gueltig = adresse.isBlank() || android.util.Patterns.EMAIL_ADDRESS.matcher(adresse.trim()).matches()

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Wochenbericht per Mail", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                adresse,
                { adresse = it },
                Modifier.fillMaxWidth(),
                label = { Text("An (Empfänger)") },
                singleLine = true,
                isError = !gueltig,
                supportingText = {
                    when {
                        !gueltig -> Text("Keine gültige E-Mail-Adresse")
                        gespeichert != null && adresse.trim() == gespeichert -> Text("Gespeichert ✓")
                        adresse.isBlank() && gespeichert == null -> Text("Noch keine Adresse gespeichert")
                        else -> Text("Noch nicht gespeichert")
                    }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    {
                        val a = adresse.trim()
                        einst.berichtMail = a
                        gespeichert = a
                        adresse = a
                    },
                    enabled = adresse.isNotBlank() && gueltig && adresse.trim() != gespeichert,
                ) { Text("Speichern") }
                if (gespeichert != null) OutlinedButton({
                    einst.berichtMail = null
                    gespeichert = null
                    adresse = ""
                }) { Text("Löschen") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Mail-App")
                    Text(
                        paket?.let { appName(ctx, it) ?: "$it (nicht installiert)" } ?: "Jedes Mal fragen",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedButton({ auswahl = true }) { Text("Auswählen") }
            }
        }
    }

    if (auswahl) {
        val apps = remember { mailApps(ctx) }
        AlertDialog(
            onDismissRequest = { auswahl = false },
            title = { Text("Mail-App wählen") },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    AppZeile("Jedes Mal fragen", paket == null) {
                        paket = null; einst.mailApp = null; auswahl = false
                    }
                    apps.forEach { app ->
                        AppZeile(app.name, paket == app.paket) {
                            paket = app.paket; einst.mailApp = app.paket; auswahl = false
                        }
                    }
                    if (apps.isEmpty()) Text("Keine App gefunden, die Mails mit Anhang verschicken kann.")
                }
            },
            confirmButton = { TextButton({ auswahl = false }) { Text("Schließen") } },
        )
    }
}

@Composable
private fun AppZeile(name: String, gewaehlt: Boolean, waehlen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = waehlen).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(gewaehlt, waehlen)
        Text(name)
    }
}
