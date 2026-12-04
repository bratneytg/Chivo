package com.bratney.chivo

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/** Qué se dibuja: verde = correcta/verdadera, rojo = falsa, azul = posición al ordenar, ámbar = pareja. */
enum class MarkKind { CORRECT, FALSE, ORDER, MATCH }

data class Highlight(val box: Rect, val badge: String, val kind: MarkKind)

data class OptionView(val badge: String, val text: String, val kind: MarkKind)

/** La respuesta que se muestra en el panel: siempre una sola pregunta, la última resuelta. */
data class AnswerView(
    val typeLabel: String,
    val question: String,
    val topic: String,
    val options: List<OptionView>,
    val explanation: String,
    val confidence: Double,
)

data class UiState(
    val highlights: List<Highlight> = emptyList(),
    val answer: AnswerView? = null,
    val busy: Boolean = false,
    val auto: Boolean = true,
    val error: String? = null,
    val info: String? = null,
)

/**
 * Recibe el texto OCR de cada fotograma:
 *  - dibuja las marcas de la pregunta resuelta que está a la vista (siguen a la cámara),
 *  - cada 3 s manda lo que ve al servidor (pregunta del centro de la cámara) y sustituye la respuesta.
 */
class ScanViewModel(app: Application) : AndroidViewModel(app) {

    companion object {
        /** Cada cuánto se manda lo que ve la cámara en modo live. */
        const val SCAN_INTERVAL_MS = 3000L
    }

    val prefs = Prefs(app)
    private val api = ChivoApi(prefs)

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state

    // El OCR y su hilo viven tanto como la app (no se destruyen al ir a Ajustes ni al girar).
    val recognizer: TextRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()
    @Volatile private var closed = false
    val analysisExecutor = Executor { task ->
        if (closed) return@Executor
        try {
            worker.execute {
                try {
                    task.run()
                } catch (e: Exception) {
                    Log.w("Chivo", "fallo analizando fotograma", e)
                }
            }
        } catch (e: RejectedExecutionException) {
            Log.w("Chivo", "fotograma descartado", e)
        }
    }

    override fun onCleared() {
        closed = true
        worker.shutdown()
        runCatching { recognizer.close() }
    }

    /** Lo pone la pantalla de cámara: devuelve lo que se ve en la vista previa (hilo principal). */
    @Volatile var snapshot: (() -> Bitmap?)? = null

    /** Tamaño de la vista de cámara, para saber qué pregunta está en el centro. */
    @Volatile private var viewW = 0
    @Volatile private var viewH = 0
    fun setViewSize(w: Int, h: Int) {
        if (w != viewW || h != viewH) {
            viewW = w
            viewH = h
            // Al girar la pantalla todo el texto cambia de sitio: se fuerza a buscar de nuevo
            answeredFingerprint = emptySet()
        }
    }

    /** Cada marca guarda el texto de las líneas que ocupa la opción para volver a encontrarla. */
    private class Mark(val lineNorms: List<String>, val badge: String, val kind: MarkKind)
    private class Current(val qNorm: String, val marks: List<Mark>)

    // Se leen desde el hilo del analizador y se escriben desde el principal
    @Volatile private var current: Current? = null
    @Volatile private var answeredFingerprint: Set<String> = emptySet()
    @Volatile private var busy = false
    @Volatile private var forceScan = false
    @Volatile private var lastSendAt = 0L
    private var prevFingerprint: Set<String> = emptySet()

    // ---------- acciones de la interfaz ----------

    fun scanNow() {
        forceScan = true
        _state.update { it.copy(error = null, info = null) }
    }

    fun setAuto(on: Boolean) = _state.update { it.copy(auto = on) }

    fun clear() {
        current = null
        answeredFingerprint = emptySet()
        _state.update { it.copy(answer = null, highlights = emptyList(), error = null, info = null) }
    }

    fun dismissError() = _state.update { it.copy(error = null) }

    suspend fun testConnection(): String = try {
        api.ping()
    } catch (e: Exception) {
        "Error: " + (e.message ?: e.javaClass.simpleName)
    }

    // ---------- procesado de cada fotograma (hilo del analizador) ----------

    fun onText(text: Text) {
        try {
            processText(text)
        } catch (e: Exception) {
            Log.w("Chivo", "fallo procesando texto", e)
        }
    }

    private fun processText(text: Text) {
        val lines = text.textBlocks
            .flatMap { it.lines }
            .filter { it.boundingBox != null && it.text.isNotBlank() }
            // orden de lectura: de arriba abajo y de izquierda a derecha
            .sortedWith(compareBy({ it.boundingBox!!.top / 12 }, { it.boundingBox!!.left }))
        val norms = lines.map { TextMatch.normalize(it.text) }

        val highlights = computeHighlights(lines, norms)
        _state.update { it.copy(highlights = highlights) }

        val fp = norms.flatMap { TextMatch.words(it) }.toSet()
        // Evita mandar un fotograma movido: basta con que se parezca algo al anterior
        val steady = TextMatch.jaccard(fp, prevFingerprint) >= 0.55
        prevFingerprint = fp

        if (busy || lines.isEmpty()) return
        val now = SystemClock.elapsedRealtime()
        val manual = forceScan
        val shouldSend = manual || (
            _state.value.auto && prefs.isConfigured &&
                now - lastSendAt >= SCAN_INTERVAL_MS &&
                lines.size >= 2 && fp.size >= 3 && steady &&
                TextMatch.jaccard(fp, answeredFingerprint) < 0.85
            )
        if (!shouldSend) return

        forceScan = false
        busy = true
        lastSendAt = now
        send(lines.map { it.text }, norms, fp, focusLine(lines), manual)
    }

    /** Línea más cercana al centro de la cámara: el servidor resuelve la pregunta que la contiene. */
    private fun focusLine(lines: List<Text.Line>): Int? {
        if (viewW <= 0 || viewH <= 0) return null
        val cx = viewW / 2f
        val cy = viewH / 2f
        var best = -1
        var bestD = Float.MAX_VALUE
        lines.forEachIndexed { i, l ->
            val b = l.boundingBox!!
            if (b.bottom < 0 || b.top > viewH || b.right < 0 || b.left > viewW) return@forEachIndexed
            val dx = (b.exactCenterX() - cx) * 0.5f // pesa más la distancia vertical
            val dy = b.exactCenterY() - cy
            val d = dx * dx + dy * dy
            if (d < bestD) { bestD = d; best = i }
        }
        return best.takeIf { it >= 0 }
    }

    private fun computeHighlights(lines: List<Text.Line>, norms: List<String>): List<Highlight> {
        val cur = current ?: return emptyList()
        // Con el enunciado a la vista solo se buscan opciones debajo de él (evita marcar otra pregunta)
        var qi = -1
        var best = 0.72
        for (i in norms.indices) {
            val s = TextMatch.similarity(norms[i], cur.qNorm)
            if (s > best) { best = s; qi = i }
        }
        val qTop = if (qi >= 0) lines[qi].boundingBox!!.top - 8 else Int.MIN_VALUE
        val minSim = if (qi >= 0) 0.75 else 0.85

        val used = HashSet<Int>()
        val out = ArrayList<Highlight>()
        for (m in cur.marks) {
            var box: Rect? = null
            for (ln in m.lineNorms) {
                if (ln.isEmpty()) continue
                var bi = -1
                var bs = minSim
                for (i in norms.indices) {
                    if (i in used || lines[i].boundingBox!!.top < qTop) continue
                    val s = TextMatch.similarity(norms[i], ln)
                    if (s > bs) { bs = s; bi = i }
                }
                if (bi < 0) continue
                used += bi
                val b = lines[bi].boundingBox!!
                box = box?.apply { union(b) } ?: Rect(b)
            }
            if (box != null) out += Highlight(box, m.badge, m.kind)
        }
        return out
    }

    // ---------- petición al servidor ----------

    private fun send(lines: List<String>, norms: List<String>, fp: Set<String>, focus: Int?, manual: Boolean) {
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                val image = if (prefs.sendImage) {
                    snapshot?.invoke()?.let { bmp -> withContext(Dispatchers.Default) { encode(bmp) } }
                } else null

                val item = api.solve(lines, image, focus).firstOrNull()

                if (item != null) {
                    // Solo queda en pantalla la última pregunta: la anterior se borra
                    current = Current(norms[item.questionLine], item.answers.flatMap { toMarks(item, it, norms) })
                    answeredFingerprint = fp
                    _state.update { it.copy(answer = toView(item), info = null) }
                } else if (manual) {
                    _state.update { it.copy(info = "No veo ninguna pregunta: encuadra enunciado y opciones") }
                }
                // Sin pregunta a la vista: se deja la respuesta anterior y se sigue buscando
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: e.javaClass.simpleName) }
            } finally {
                busy = false
                _state.update { it.copy(busy = false) }
            }
        }
    }

    private fun kindOf(item: SolvedItem, a: SolvedAnswer? = null) = when (item.type) {
        "ordering" -> MarkKind.ORDER
        "matching" -> MarkKind.MATCH
        "truefalse" -> if (a?.verdict == false) MarkKind.FALSE else MarkKind.CORRECT
        else -> MarkKind.CORRECT
    }

    private fun tfLabel(a: SolvedAnswer) =
        a.label.ifBlank { if (a.verdict == false) "Falso" else "Verdadero" }

    private fun badgeOf(item: SolvedItem, a: SolvedAnswer, index: Int): String = when (item.type) {
        "ordering" -> (a.order ?: (index + 1)).toString()
        "matching" -> "→ " + (a.match ?: "?").let { if (it.length > 22) it.take(21) + "…" else it }
        "truefalse" -> (if (a.verdict == false) "✗ " else "✓ ") + tfLabel(a).uppercase()
        else -> "✓ " + a.label.uppercase().ifBlank { ('A' + index).toString() }
    }

    private fun toMarks(item: SolvedItem, a: SolvedAnswer, norms: List<String>): List<Mark> {
        val idx = item.answers.indexOf(a)
        val ln = (a.startLine..maxOf(a.startLine, a.endLine)).mapNotNull { norms.getOrNull(it) }
        val marks = mutableListOf(Mark(ln, badgeOf(item, a, idx), kindOf(item, a)))
        // Verdadero/falso con la opción a pulsar a la vista: se marca también esa opción
        val opt = a.optionLine?.let { norms.getOrNull(it) }
        if (item.type == "truefalse" && !opt.isNullOrEmpty() && a.optionLine !in a.startLine..a.endLine) {
            marks += Mark(listOf(opt), "✓", MarkKind.CORRECT)
        }
        return marks
    }

    private fun toView(item: SolvedItem): AnswerView {
        val typeLabel = when (item.type) {
            "multiple" -> "Respuesta múltiple · elige ${item.select}"
            "ordering" -> "Ordenar pasos"
            "matching" -> "Emparejar"
            "truefalse" -> if (item.answers.size > 1) "Verdadero / Falso · ${item.answers.size} afirmaciones" else "Verdadero / Falso"
            else -> "Respuesta única"
        }
        val options = item.answers.mapIndexed { i, a ->
            val badge = when (item.type) {
                "ordering" -> (a.order ?: (i + 1)).toString()
                "matching" -> a.label.uppercase().ifBlank { "•" }
                "truefalse" -> tfLabel(a).take(1).uppercase()
                else -> a.label.uppercase().ifBlank { "✓" }
            }
            val text = when (item.type) {
                "matching" -> "${a.text}  →  ${a.match ?: "?"}"
                "truefalse" -> "${tfLabel(a)}: ${a.text}"
                else -> a.text
            }
            OptionView(badge, text, kindOf(item, a))
        }
        return AnswerView(typeLabel, item.question, item.topic, options, item.explanation, item.confidence)
    }

    private fun encode(src: Bitmap): String {
        val max = 1280
        val scale = minOf(1f, max.toFloat() / maxOf(src.width, src.height))
        val bmp = if (scale < 1f) {
            Bitmap.createScaledBitmap(src, (src.width * scale).toInt(), (src.height * scale).toInt(), true)
        } else src
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 75, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }
}
