package com.wuse123mann.zeitwuerfel

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Today
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val ctx = LocalContext.current
            val farben = if (isSystemInDarkTheme()) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
            MaterialTheme(colorScheme = farben) { App() }
        }
    }
}

private data class Reiter(val titel: String, val icon: ImageVector)

@Composable
private fun App() {
    val ctx = LocalContext.current
    val db = remember { Datenbank.von(ctx) }
    val einst = remember { Einstellungen(ctx) }

    val rechte = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        WuerfelService.starten(ctx)
    }
    LaunchedEffect(Unit) {
        rechte.launch(
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.POST_NOTIFICATIONS,
            )
        )
    }

    val reiter = listOf(
        Reiter("Heute", Icons.Outlined.Today),
        Reiter("Verlauf", Icons.Outlined.BarChart),
        Reiter("Projekte", Icons.Outlined.Palette),
        Reiter("Würfel", Icons.Outlined.Bluetooth),
    )
    var aktiv by rememberSaveable { mutableIntStateOf(0) }

    Scaffold(
        bottomBar = {
            NavigationBar {
                reiter.forEachIndexed { i, r ->
                    NavigationBarItem(
                        selected = aktiv == i,
                        onClick = { aktiv = i },
                        icon = { Icon(r.icon, null) },
                        label = { Text(r.titel) },
                    )
                }
            }
        }
    ) { innen ->
        Box(Modifier.padding(innen)) {
            when (aktiv) {
                0 -> HeuteSeite(db, einst)
                1 -> VerlaufSeite(db, einst)
                2 -> ProjekteSeite(einst)
                else -> WuerfelSeite(db, einst)
            }
        }
    }
}
