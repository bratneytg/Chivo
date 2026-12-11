package com.bratney.chivo

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel

val ChivoGreen = Color(0xFF3DDC84)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = ChivoGreen,
                    onPrimary = Color(0xFF0F1115),
                    background = Color.Black,
                    surface = Color(0xFF15181E),
                )
            ) {
                ChivoApp()
            }
        }
    }
}

@Composable
fun ChivoApp(vm: ScanViewModel = viewModel()) {
    val context = LocalContext.current
    var mode by remember { mutableStateOf(vm.prefs.mode) }
    val permission = if (mode == MODE_AUDIO) Manifest.permission.RECORD_AUDIO else Manifest.permission.CAMERA
    fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
    // Se vuelve a comprobar al cambiar de modo (cada modo necesita su permiso)
    var hasPermission by remember(mode) { mutableStateOf(granted(permission)) }
    var showSettings by remember { mutableStateOf(!vm.prefs.isConfigured) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasPermission = it
    }
    val setMode: (String) -> Unit = {
        vm.prefs.mode = it
        mode = it
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        when {
            showSettings -> {
                BackHandler(enabled = vm.prefs.isConfigured) { showSettings = false }
                SettingsScreen(vm, onDone = { showSettings = false })
            }
            !hasPermission -> PermissionScreen(mode, onMode = setMode) { launcher.launch(permission) }
            mode == MODE_AUDIO -> {
                val audioVm: AudioViewModel = viewModel()
                AudioScreen(audioVm, onSettings = { showSettings = true }, onMode = setMode)
            }
            else -> CameraScreen(vm, onSettings = { showSettings = true }, onMode = setMode)
        }
    }
}

@Composable
private fun PermissionScreen(mode: String, onMode: (String) -> Unit, onRequest: () -> Unit) {
    val audio = mode == MODE_AUDIO
    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(32.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ModeSwitch(mode, onMode)
        Spacer(Modifier.height(32.dp))
        Text(
            if (audio) "El modo Audio necesita el micrófono" else "El modo Cámara necesita la cámara",
            style = MaterialTheme.typography.headlineSmall,
            color = Color.White,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            if (audio) {
                "Escucha el problema o reto que se describe y te recomienda en directo el servicio de AWS que mejor encaja."
            } else {
                "Lee las preguntas con la cámara y marca la opción correcta en verde."
            },
            color = Color.LightGray,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            Button(onClick = onRequest) { Text(if (audio) "Permitir micrófono" else "Permitir cámara") }
        }
    }
}
