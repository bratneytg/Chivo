package com.bratney.chivo

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(vm: ScanViewModel, onDone: () -> Unit) {
    val prefs = vm.prefs
    var url by remember { mutableStateOf(prefs.serverUrl) }
    var token by remember { mutableStateOf(prefs.token) }
    var sendImage by remember { mutableStateOf(prefs.sendImage) }
    var precise by remember { mutableStateOf(prefs.precise) }
    var explain by remember { mutableStateOf(prefs.explain) }
    var keepOn by remember { mutableStateOf(prefs.keepScreenOn) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun save() {
        prefs.serverUrl = url
        prefs.token = token
        prefs.sendImage = sendImage
        prefs.precise = precise
        prefs.explain = explain
        prefs.keepScreenOn = keepOn
    }

    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
    ) {
        Text("Ajustes", style = MaterialTheme.typography.headlineMedium, color = Color.White)
        Spacer(Modifier.height(20.dp))

        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text("Servidor") },
            placeholder = { Text("https://hub.tu-red.ts.net:10000") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = token,
            onValueChange = { token = it },
            label = { Text("Contraseña (CHIVO_TOKEN)") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(16.dp))

        SettingSwitch(
            "Modo preciso (Opus)",
            "El modelo más potente, para preguntas difíciles de AWS (Professional/Specialty). Más lento y bastante más caro.",
            precise,
        ) { precise = it }
        Spacer(Modifier.height(12.dp))
        SettingSwitch(
            "Pantalla siempre encendida en live / escuchando",
            "La pantalla no se apaga mientras el modo Auto está activo. Con Auto apagado vuelve a ser la normal.",
            keepOn,
        ) { keepOn = it }
        Spacer(Modifier.height(12.dp))
        SettingSwitch(
            "Explicar la respuesta",
            "Por qué es la correcta y el concepto clave de AWS, para estudiar.",
            explain,
        ) { explain = it }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Enviar también la imagen", color = Color.White)
                Text(
                    "Más preciso con fórmulas, gráficos o dibujos. Más lento y gasta más.",
                    color = Color(0xFF9AA0AA),
                    fontSize = 12.sp,
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(checked = sendImage, onCheckedChange = { sendImage = it })
        }

        Spacer(Modifier.height(24.dp))
        Row {
            OutlinedButton(
                enabled = !testing,
                onClick = {
                    save()
                    testing = true
                    testResult = null
                    scope.launch {
                        testResult = vm.testConnection()
                        testing = false
                    }
                },
            ) { Text(if (testing) "Probando…" else "Probar conexión") }
            Spacer(Modifier.width(12.dp))
            Button(
                enabled = url.isNotBlank() && token.isNotBlank(),
                onClick = { save(); onDone() },
            ) { Text("Guardar") }
        }
        testResult?.let {
            Spacer(Modifier.height(12.dp))
            Text(it, color = if (it.startsWith("Error")) Color(0xFFFF7A7A) else ChivoGreen)
        }

        Spacer(Modifier.height(32.dp))
        Text(
            "Entrenamiento para exámenes de AWS. El móvil lee el texto con la cámara y cada 3 s manda la " +
                "pregunta del centro a tu servidor, que la resuelve con Claude. Respuesta única y múltiple " +
                "(elige 2/3) se marcan en verde, verdadero en verde y falso en rojo, los pasos a ordenar en " +
                "azul con su número y las parejas en ámbar.\n\n" +
                "Modo Audio: escucha con el micrófono el problema o reto que se describe y, por WebSocket, tu " +
                "servidor va recomendando en directo el servicio de AWS que mejor encaja. Los ajustes de modo " +
                "preciso y pantalla encendida también se aplican al modo Audio.",
            color = Color(0xFF9AA0AA),
            fontSize = 13.sp,
        )
    }
}

@Composable
private fun SettingSwitch(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White)
            Text(subtitle, color = Color(0xFF9AA0AA), fontSize = 12.sp)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
