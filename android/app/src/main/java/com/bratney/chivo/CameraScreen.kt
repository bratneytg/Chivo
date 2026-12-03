package com.bratney.chivo

import android.graphics.Paint
import android.graphics.Typeface
import android.util.Size
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.mlkit.vision.MlKitAnalyzer
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as GSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.Executors

@Composable
fun CameraScreen(vm: ScanViewModel, onSettings: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val state by vm.state.collectAsStateWithLifecycle()
    var torch by remember { mutableStateOf(false) }

    val executor = remember { Executors.newSingleThreadExecutor() }
    val recognizer = remember { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    val controller = remember {
        LifecycleCameraController(context).apply {
            setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
            previewResolutionSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                .build()
            // Resolución alta para que el OCR lea bien la letra pequeña
            imageAnalysisResolutionSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(
                    ResolutionStrategy(
                        Size(1920, 1080),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
                    )
                )
                .build()
            imageAnalysisBackpressureStrategy = ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
            setImageAnalysisAnalyzer(
                executor,
                MlKitAnalyzer(
                    listOf(recognizer),
                    ImageAnalysis.COORDINATE_SYSTEM_VIEW_REFERENCED,
                    executor,
                ) { result ->
                    result?.getValue(recognizer)?.let { vm.onText(it) }
                },
            )
        }
    }

    DisposableEffect(lifecycleOwner) {
        previewView.controller = controller
        controller.bindToLifecycle(lifecycleOwner)
        vm.snapshot = { previewView.bitmap }
        onDispose {
            vm.snapshot = null
            controller.unbind()
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            controller.clearImageAnalysisAnalyzer()
            recognizer.close()
            executor.shutdown()
        }
    }

    val density = LocalDensity.current
    val labelPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.BLACK
            typeface = Typeface.DEFAULT_BOLD
            textSize = with(density) { 16.sp.toPx() }
        }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())

        // Marcas verdes sobre la opción correcta
        Canvas(Modifier.fillMaxSize()) {
            val pad = 6.dp.toPx()
            val corner = CornerRadius(8.dp.toPx())
            for (h in state.highlights) {
                val left = h.box.left - pad
                val top = h.box.top - pad
                val w = h.box.width() + pad * 2
                val hgt = h.box.height() + pad * 2
                drawRoundRect(ChivoGreen.copy(alpha = 0.28f), Offset(left, top), GSize(w, hgt), corner)
                drawRoundRect(ChivoGreen, Offset(left, top), GSize(w, hgt), corner, style = Stroke(3.dp.toPx()))
                val tag = "✓ " + h.label.uppercase()
                val tw = labelPaint.measureText(tag) + 12.dp.toPx()
                val th = 24.dp.toPx()
                val tx = (left - tw - 4.dp.toPx()).coerceAtLeast(0f)
                val ty = top + (hgt - th) / 2
                drawRoundRect(ChivoGreen, Offset(tx, ty), GSize(tw, th), CornerRadius(th / 2))
                drawIntoCanvas {
                    it.nativeCanvas.drawText(tag, tx + 6.dp.toPx(), ty + th * 0.72f, labelPaint)
                }
            }
        }

        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            TopBar(
                state = state,
                torch = torch,
                onTorch = { torch = !torch; controller.enableTorch(torch) },
                onSettings = onSettings,
            )
            Spacer(Modifier.weight(1f))
            BottomPanel(
                state = state,
                onScan = vm::scanNow,
                onAuto = vm::setAuto,
                onClear = vm::clear,
                onDismissError = vm::dismissError,
            )
        }
    }
}

@Composable
private fun TopBar(state: UiState, torch: Boolean, onTorch: () -> Unit, onSettings: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val (txt, color) = when {
            state.busy -> "Resolviendo…" to Color(0xFFFFC857)
            state.quizInView -> "Pregunta detectada" to ChivoGreen
            else -> "Apunta a una pregunta" to Color.White
        }
        Row(
            Modifier
                .clip(RoundedCornerShape(50))
                .background(Color.Black.copy(alpha = 0.6f))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.busy) {
                CircularProgressIndicator(Modifier.size(14.dp), color = color, strokeWidth = 2.dp)
            } else {
                Box(Modifier.size(10.dp).clip(CircleShape).background(color))
            }
            Spacer(Modifier.width(8.dp))
            Text(txt, color = Color.White, fontSize = 14.sp)
        }
        Spacer(Modifier.weight(1f))
        RoundIcon(onClick = onTorch) {
            Icon(if (torch) Icons.Filled.FlashlightOn else Icons.Filled.FlashlightOff, "Linterna", tint = Color.White)
        }
        Spacer(Modifier.width(8.dp))
        RoundIcon(onClick = onSettings) {
            Icon(Icons.Filled.Settings, "Ajustes", tint = Color.White)
        }
    }
}

@Composable
private fun RoundIcon(onClick: () -> Unit, content: @Composable () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.6f)),
    ) { content() }
}

@Composable
private fun BottomPanel(
    state: UiState,
    onScan: () -> Unit,
    onAuto: (Boolean) -> Unit,
    onClear: () -> Unit,
    onDismissError: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(8.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0xE6101318))
            .padding(12.dp),
    ) {
        state.error?.let {
            Text(
                "⚠ $it",
                color = Color(0xFFFF7A7A),
                fontSize = 13.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onDismissError() }
                    .padding(bottom = 8.dp),
            )
        }
        state.info?.let {
            Text(it, color = Color(0xFFBBBBBB), fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))
        }

        if (state.cards.isEmpty()) {
            Text(
                "Encuadra el enunciado y sus opciones. La respuesta correcta se marcará en verde.",
                color = Color(0xFFBBBBBB),
                fontSize = 14.sp,
            )
        } else {
            LazyColumn(Modifier.heightIn(max = 190.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(state.cards) { i, c -> AnswerRow(c, big = i == 0) }
            }
        }

        Spacer(Modifier.padding(top = 10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(onClick = onScan, enabled = !state.busy) {
                Icon(Icons.Filled.CenterFocusStrong, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Escanear")
            }
            Spacer(Modifier.width(8.dp))
            IconButton(onClick = onClear) { Icon(Icons.Filled.DeleteSweep, "Limpiar", tint = Color.White) }
            Spacer(Modifier.weight(1f))
            Text("Auto", color = Color.White, fontSize = 14.sp)
            Spacer(Modifier.width(6.dp))
            Switch(checked = state.auto, onCheckedChange = onAuto)
        }
    }
}

@Composable
private fun AnswerRow(c: AnswerCard, big: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(if (big) 52.dp else 36.dp)
                .clip(CircleShape)
                .background(ChivoGreen),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                c.label.ifBlank { "✓" },
                color = Color(0xFF0F1115),
                fontWeight = FontWeight.Bold,
                fontSize = if (big) 24.sp else 16.sp,
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                c.answer,
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                fontSize = if (big) 17.sp else 14.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                c.question,
                color = Color(0xFF9AA0AA),
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        val pct = (c.confidence * 100).toInt()
        Text(
            "$pct%",
            color = if (pct >= 70) ChivoGreen else Color(0xFFFFC857),
            fontSize = 13.sp,
        )
    }
}
