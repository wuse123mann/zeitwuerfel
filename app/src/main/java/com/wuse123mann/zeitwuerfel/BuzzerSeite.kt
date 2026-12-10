package com.wuse123mann.zeitwuerfel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Reiter „Buzzer“: Verbindung, Licht, Ausrichtung, Update – und alle Zeiten löschen. */
@Composable
fun BuzzerSeite(db: Datenbank, einst: Einstellungen) {
    var allesLoeschen by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        BuzzerKarte(einst)
        OutlinedButton({ allesLoeschen = true }, Modifier.fillMaxWidth()) { Text("Alle Zeiten löschen") }
    }

    if (allesLoeschen) AlertDialog(
        onDismissRequest = { allesLoeschen = false },
        title = { Text("Alle Zeiten löschen?") },
        text = { Text("Das kann nicht rückgängig gemacht werden.") },
        confirmButton = { TextButton({ db.alleLoeschen(); allesLoeschen = false }) { Text("Löschen") } },
        dismissButton = { TextButton({ allesLoeschen = false }) { Text("Abbrechen") } },
    )
}
