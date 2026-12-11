package com.bratney.chivo

import android.content.res.Configuration
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val LANGS = listOf("es-ES" to "ES", "en-US" to "EN", "de-DE" to "DE")
private val CardBg = Color(0xFF15181E)
private val Muted = Color(0xFF9AA0AA)

@Composable
fun AudioScreen(vm: AudioViewModel, onSettings: () -> Unit, onMode: (String) -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    // Conexión mientras la pantalla está abierta; micro y conexión se paran al salir o al pasar a segundo plano
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        vm.connect()
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_STOP -> vm.pause()
                Lifecycle.Event.ON_START -> vm.connect()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(obs)
            vm.pause()
        }
    }

    // Pantalla encendida mientras escucha (si está activado en Ajustes)
    val view = LocalView.current
    val keepOn = remember { vm.prefs.keepScreenOn }
    DisposableEffect(keepOn, state.listening) {
        view.keepScreenOn = keepOn && state.listening
        onDispose { view.keepScreenOn = false }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .safeDrawingPadding()
            .padding(8.dp)
    ) {
        AudioTopBar(state, onSettings, onMode)
        Spacer(Modifier.height(8.dp))
        if (landscape) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1.2f)) { RecommendationCard(state, Modifier.fillMaxSize()) }
                Column(Modifier.weight(1f)) {
                    TranscriptCard(state, Modifier.weight(1f))
                    Spacer(Modifier.height(8.dp))
                    Controls(state, vm)
                }
            }
        } else {
            RecommendationCard(state, Modifier.weight(1.5f))
            Spacer(Modifier.height(8.dp))
            TranscriptCard(state, Modifier.weight(1f))
            Spacer(Modifier.height(8.dp))
            Controls(state, vm)
        }
    }
}

@Composable
private fun AudioTopBar(state: AudioState, onSettings: () -> Unit, onMode: (String) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        ModeSwitch(MODE_AUDIO, onMode)
        Spacer(Modifier.width(8.dp))
        val (txt, color) = when {
            state.conn == Conn.CONNECTING -> "Conectando…" to MatchAmber
            state.conn == Conn.OFF -> "Sin conexión" to FalseRed
            state.analyzing -> "Analizando…" to MatchAmber
            state.listening -> "Escuchando" to ChivoGreen
            else -> "Conectado" to Muted
        }
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            if (state.analyzing) {
                CircularProgressIndicator(Modifier.size(12.dp), color = color, strokeWidth = 2.dp)
            } else {
                Box(Modifier.size(9.dp).clip(CircleShape).background(color))
            }
            Spacer(Modifier.width(6.dp))
            Text(txt, color = Color.White, fontSize = 13.sp, maxLines = 1)
        }
        IconButton(
            onClick = onSettings,
            modifier = Modifier.clip(CircleShape).background(Color.Black.copy(alpha = 0.6f)),
        ) { Icon(Icons.Filled.Settings, "Ajustes", tint = Color.White) }
    }
}

@Composable
private fun Card(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(CardBg)
            .padding(14.dp),
        content = content,
    )
}

@Composable
private fun RecommendationCard(state: AudioState, modifier: Modifier) {
    Card(modifier) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            state.error?.let {
                Text("⚠ $it", color = FalseRed, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))
            }
            val r = state.rec
            if (r == null) {
                Text("Servicio de AWS recomendado", color = Muted, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                Text(
                    "Pulsa el micrófono y deja que escuche el problema o reto. La recomendación aparece aquí " +
                        "y se va ajustando según se describen más requisitos.",
                    color = Color(0xFFBBBBBB),
                    fontSize = 15.sp,
                )
            } else {
                RecommendationContent(r, state.previous)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecommendationContent(r: Recommendation, previous: List<String>) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Servicio recomendado" + if (r.category.isNotBlank()) " · ${r.category}" else "",
                    color = Muted,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                )
                val pct = (r.confidence * 100).toInt()
                Text("$pct%", color = if (pct >= 70) ChivoGreen else MatchAmber, fontSize = 12.sp)
            }
            Text(r.service, color = ChivoGreen, fontSize = 26.sp, fontWeight = FontWeight.Bold, lineHeight = 30.sp)
            if (previous.isNotEmpty()) {
                Text(
                    "Antes: " + previous.joinToString(" → "),
                    color = Muted,
                    fontSize = 11.sp,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(r.why, color = Color.White, fontSize = 15.sp)

            if (r.architecture.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    r.architecture,
                    color = OrderBlue,
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF0E1A2B))
                        .padding(10.dp),
                )
            }
            if (r.requirements.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    r.requirements.forEach {
                        Text(
                            it,
                            color = Color.White,
                            fontSize = 12.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .border(1.dp, Color(0xFF2E3440), RoundedCornerShape(50))
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }
            if (r.alternatives.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Text("Alternativas", color = Muted, fontSize = 12.sp)
                r.alternatives.forEach {
                    Row(Modifier.padding(top = 4.dp)) {
                        Text(it.service, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text("  ${it.note}", color = Color(0xFFBBBBBB), fontSize = 13.sp)
                    }
                }
            }
            if (r.tip.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Text("💡 ${r.tip}", color = MatchAmber, fontSize = 13.sp)
            }
            if (r.change.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text("Cambio: ${r.change}", color = OrderBlue, fontSize = 12.sp)
            }
            if (r.missing.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text("Falta saber: ${r.missing}", color = Muted, fontSize = 12.sp)
            }
            if (r.challenge.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Text("Reto entendido: ${r.challenge}", color = Muted, fontSize = 12.sp, fontStyle = FontStyle.Italic)
            }
}

@Composable
private fun TranscriptCard(state: AudioState, modifier: Modifier) {
    val scroll = rememberScrollState()
    LaunchedEffect(state.finals.size, state.partial) { scroll.animateScrollTo(scroll.maxValue) }
    Card(modifier) {
        Text("Lo que estoy oyendo", color = Muted, fontSize = 12.sp)
        Spacer(Modifier.height(4.dp))
        Column(Modifier.weight(1f).verticalScroll(scroll)) {
            if (state.finals.isEmpty() && state.partial.isBlank()) {
                Text(
                    if (state.listening) "Habla o acerca el móvil a quien habla…" else "Micrófono apagado",
                    color = Color(0xFF666B75),
                    fontSize = 14.sp,
                )
            }
            state.finals.takeLast(40).forEach {
                Text(it, color = Color(0xFFDDDDDD), fontSize = 14.sp, modifier = Modifier.padding(bottom = 4.dp))
            }
            if (state.partial.isNotBlank()) {
                Text(state.partial, color = Muted, fontSize = 14.sp, fontStyle = FontStyle.Italic)
            }
        }
    }
}

@Composable
private fun Controls(state: AudioState, vm: AudioViewModel) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        // Botón de micro con anillo que late con el volumen de la voz
        val pulse by animateFloatAsState(if (state.listening) 1f + state.level * 0.25f else 1f, label = "pulse")
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(72.dp)) {
            if (state.listening) {
                Box(
                    Modifier
                        .size(64.dp)
                        .scale(pulse)
                        .clip(CircleShape)
                        .background(ChivoGreen.copy(alpha = 0.25f))
                )
            }
            Box(
                Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(if (state.listening) ChivoGreen else Color(0xFF2A2F3A))
                    .clickable { vm.toggleListening() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (state.listening) Icons.Filled.Mic else Icons.Filled.MicOff,
                    if (state.listening) "Dejar de escuchar" else "Escuchar",
                    tint = if (state.listening) Color(0xFF0F1115) else Color.White,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilledTonalButton(onClick = vm::analyzeNow, enabled = !state.analyzing) {
                    Icon(Icons.Filled.AutoAwesome, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Analizar", maxLines = 1, fontSize = 13.sp)
                }
                IconButton(onClick = vm::newProblem) {
                    Icon(Icons.Filled.RestartAlt, "Nuevo problema", tint = Color.White)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Idioma:", color = Muted, fontSize = 12.sp)
                LANGS.forEach { (code, label) ->
                    val sel = state.lang == code
                    Text(
                        label,
                        color = if (sel) Color(0xFF0F1115) else Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .padding(start = 6.dp)
                            .clip(RoundedCornerShape(50))
                            .background(if (sel) ChivoGreen else Color(0xFF2A2F3A))
                            .clickable { vm.setLang(code) }
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}
