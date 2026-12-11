package com.bratney.chivo

import android.content.res.Configuration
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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.geometry.Size as GSize

val OrderBlue = Color(0xFF4DA3FF)
val MatchAmber = Color(0xFFFFC857)
val FalseRed = Color(0xFFFF6B6B)

fun colorOf(kind: MarkKind) = when (kind) {
    MarkKind.CORRECT -> ChivoGreen
    MarkKind.FALSE -> FalseRed
    MarkKind.ORDER -> OrderBlue
    MarkKind.MATCH -> MatchAmber
}

@Composable
fun CameraScreen(vm: ScanViewModel, onSettings: () -> Unit, onMode: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val state by vm.state.collectAsStateWithLifecycle()
    var torch by remember { mutableStateOf(false) }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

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
            // Resolución alta para que el OCR lea bien la letra pequeña de las preguntas largas de AWS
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
                vm.analysisExecutor,
                MlKitAnalyzer(
                    listOf(vm.recognizer),
                    ImageAnalysis.COORDINATE_SYSTEM_VIEW_REFERENCED,
                    vm.analysisExecutor,
                ) { result ->
                    val text = runCatching { result?.getValue(vm.recognizer) }.getOrNull()
                    if (text != null) vm.onText(text)
                },
            )
        }
    }

    // Pantalla siempre encendida mientras el live está activo (si está activado en Ajustes)
    val view = LocalView.current
    val keepOn = remember { vm.prefs.keepScreenOn }
    DisposableEffect(keepOn, state.auto) {
        view.keepScreenOn = keepOn && state.auto
        onDispose { view.keepScreenOn = false }
    }

    DisposableEffect(lifecycleOwner) {
        previewView.controller = controller
        controller.bindToLifecycle(lifecycleOwner)
        vm.snapshot = { previewView.bitmap }
        onDispose {
            vm.snapshot = null
            runCatching { controller.unbind() }
        }
    }

    // La estructura es la misma en vertical y horizontal (solo cambian tamaños), así la cámara no se reinicia
    // al girar. Vertical: cámara arriba y panel abajo. Horizontal: cámara a la izquierda y panel a la derecha,
    // sin tapar la pregunta.
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .safeDrawingPadding()
    ) {
        val cameraMod = if (landscape) {
            Modifier.fillMaxHeight().fillMaxWidth(0.62f).align(Alignment.CenterStart)
        } else {
            Modifier.fillMaxWidth().fillMaxHeight(0.64f).align(Alignment.TopCenter)
        }
        val panelMod = if (landscape) {
            Modifier.fillMaxHeight().fillMaxWidth(0.38f).align(Alignment.CenterEnd)
        } else {
            Modifier.fillMaxWidth().fillMaxHeight(0.36f).align(Alignment.BottomCenter)
        }

        Box(
            cameraMod
                .clipToBounds()
                .onSizeChanged { vm.setViewSize(it.width, it.height) }
        ) {
            AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
            MarksOverlay(state.highlights)
            TopBar(
                state = state,
                torch = torch,
                onTorch = { torch = !torch; controller.enableTorch(torch) },
                onSettings = onSettings,
                onMode = onMode,
                compact = landscape,
            )
            // Punto de mira: la pregunta más cercana al centro es la que se resuelve
            Box(
                Modifier
                    .align(Alignment.Center)
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.55f))
            )
        }

        AnswerPanel(
            modifier = panelMod,
            state = state,
            onScan = vm::scanNow,
            onAuto = vm::setAuto,
            onClear = vm::clear,
            onDismissError = vm::dismissError,
        )
    }
}

@Composable
private fun MarksOverlay(highlights: List<Highlight>) {
    val density = LocalDensity.current
    val labelPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.BLACK
            typeface = Typeface.DEFAULT_BOLD
            textSize = with(density) { 14.sp.toPx() }
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        val pad = 5.dp.toPx()
        val corner = CornerRadius(8.dp.toPx())
        for (h in highlights) {
            val c = colorOf(h.kind)
            val left = (h.box.left - pad).coerceAtLeast(0f)
            val top = h.box.top - pad
            val w = (h.box.right + pad).coerceAtMost(size.width) - left
            val hgt = h.box.height() + pad * 2
            if (w <= 0f) continue
            drawRoundRect(c.copy(alpha = 0.25f), Offset(left, top), GSize(w, hgt), corner)
            drawRoundRect(c, Offset(left, top), GSize(w, hgt), corner, style = Stroke(3.dp.toPx()))

            // Etiqueta: a la izquierda de la opción si cabe; si no, encima, dentro de la pantalla
            val tw = labelPaint.measureText(h.badge) + 12.dp.toPx()
            val th = 22.dp.toPx()
            var tx = left - tw - 4.dp.toPx()
            var ty = top + minOf(hgt, 3 * th) / 2 - th / 2
            if (tx < 0f) {
                tx = left.coerceAtMost(size.width - tw).coerceAtLeast(0f)
                ty = (top - th - 2.dp.toPx()).coerceAtLeast(0f)
            }
            drawRoundRect(c, Offset(tx, ty), GSize(tw, th), CornerRadius(th / 2))
            drawIntoCanvas {
                it.nativeCanvas.drawText(h.badge, tx + 6.dp.toPx(), ty + th * 0.72f, labelPaint)
            }
        }
    }
}

@Composable
private fun TopBar(
    state: UiState,
    torch: Boolean,
    onTorch: () -> Unit,
    onSettings: () -> Unit,
    onMode: (String) -> Unit,
    compact: Boolean,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ModeSwitch(MODE_CAMERA, onMode, compact = compact)
        Spacer(Modifier.width(6.dp))
        val (txt, color) = when {
            state.busy -> "Resolviendo…" to MatchAmber
            !state.auto -> "En pausa" to Color(0xFF9AA0AA)
            else -> "Buscando…" to ChivoGreen
        }
        Box(Modifier.weight(1f)) {
        Row(
            Modifier
                .clip(RoundedCornerShape(50))
                .background(Color.Black.copy(alpha = 0.6f))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.busy) {
                CircularProgressIndicator(Modifier.size(14.dp), color = color, strokeWidth = 2.dp)
            } else {
                Box(Modifier.size(10.dp).clip(CircleShape).background(color))
            }
            Spacer(Modifier.width(8.dp))
            Text(txt, color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        }
        Spacer(Modifier.width(6.dp))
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
private fun AnswerPanel(
    modifier: Modifier,
    state: UiState,
    onScan: () -> Unit,
    onAuto: (Boolean) -> Unit,
    onClear: () -> Unit,
    onDismissError: () -> Unit,
) {
    Column(
        modifier
            .padding(6.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xFF101318))
            .padding(12.dp),
    ) {
        // Contenido desplazable: la explicación puede ser larga
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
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
            val a = state.answer
            if (a == null) {
                Text(
                    "Pon la pregunta en el centro (punto blanco) con todas sus opciones a la vista. " +
                        "Verde = correcta/verdadera · Rojo = falsa · Azul = orden · Ámbar = pareja.",
                    color = Color(0xFFBBBBBB),
                    fontSize = 14.sp,
                )
            } else {
                AnswerContent(a)
            }
        }

        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(onClick = onScan, enabled = !state.busy) {
                Icon(Icons.Filled.CenterFocusStrong, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Escanear", maxLines = 1)
            }
            IconButton(onClick = onClear) { Icon(Icons.Filled.DeleteSweep, "Limpiar", tint = Color.White) }
            Spacer(Modifier.weight(1f))
            Text("Auto", color = Color.White, fontSize = 14.sp)
            Spacer(Modifier.width(6.dp))
            Switch(checked = state.auto, onCheckedChange = onAuto)
        }
    }
}

@Composable
private fun AnswerContent(a: AnswerView) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val color = colorOf(a.options.firstOrNull()?.kind ?: MarkKind.CORRECT)
        Text(
            a.typeLabel,
            color = color,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val pct = (a.confidence * 100).toInt()
        Text("$pct%", color = if (pct >= 70) ChivoGreen else MatchAmber, fontSize = 12.sp)
    }
    if (a.question.isNotBlank()) {
        Text(
            a.question,
            color = Color(0xFF9AA0AA),
            fontSize = 12.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
        )
    }
    for (o in a.options) {
        Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(colorOf(o.kind)),
                contentAlignment = Alignment.Center,
            ) {
                Text(o.badge, color = Color(0xFF0F1115), fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1)
            }
            Spacer(Modifier.width(10.dp))
            Text(
                o.text,
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    if (a.topic.isNotBlank()) {
        Text(
            "Clave: ${a.topic}",
            color = OrderBlue,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
    if (a.explanation.isNotBlank()) {
        Spacer(Modifier.height(4.dp))
        Text(a.explanation, color = Color(0xFFCCCCCC), fontSize = 13.sp)
    }
}
