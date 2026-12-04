package com.bratney.chivo

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.util.Base64
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

data class Highlight(val box: Rect, val label: String)

data class AnswerCard(
    val label: String,
    val answer: String,
    val question: String,
    val confidence: Double,
)

data class UiState(
    val highlights: List<Highlight> = emptyList(),
    val cards: List<AnswerCard> = emptyList(),
    val quizInView: Boolean = false,
    val busy: Boolean = false,
    val auto: Boolean = true,
    val error: String? = null,
    val info: String? = null,
)

/**
 * Recibe el texto OCR de cada fotograma:
 *  - dibuja en verde las respuestas ya conocidas que estén a la vista (siguen a la cámara),
 *  - detecta cuándo hay una pregunta tipo test nueva y estable, y la manda al servidor.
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

    // El OCR y su hilo viven tanto como la app (no se destruyen al ir a Ajustes):
    // cerrarlos mientras la cámara aún entrega fotogramas era lo que hacía que la app se cerrara.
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
                    android.util.Log.w("Chivo", "fallo analizando fotograma", e)
                }
            }
        } catch (e: RejectedExecutionException) {
        }
    }

    override fun onCleared() {
        closed = true
        worker.shutdown()
        runCatching { recognizer.close() }
    }

    /** Lo pone la pantalla de cámara: devuelve lo que se ve en la vista previa (hilo principal). */
    @Volatile var snapshot: (() -> Bitmap?)? = null

    private class Known(val qNorm: String, val aNorm: String, val label: String)

    // Se leen desde el hilo del analizador y se escriben desde el principal: listas inmutables + @Volatile
    @Volatile private var known: List<Known> = emptyList()
    /** Huella del texto de la última respuesta mostrada: si la cámara sigue viendo lo mismo no se repite. */
    @Volatile private var answeredFingerprint: Set<String> = emptySet()
    @Volatile private var busy = false
    @Volatile private var forceScan = false
    @Volatile private var lastSendAt = 0L
    private var prevFingerprint: Set<String> = emptySet()

    // ---------- acciones de la interfaz ----------

    fun scanNow() {
        forceScan = true
        _state.update { it.copy(error = null) }
    }

    fun setAuto(on: Boolean) = _state.update { it.copy(auto = on) }

    fun clear() {
        known = emptyList()
        answeredFingerprint = emptySet()
        _state.update { it.copy(cards = emptyList(), highlights = emptyList(), error = null, info = null) }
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
            android.util.Log.w("Chivo", "fallo procesando texto", e)
        }
    }

    private fun processText(text: Text) {
        val lines = text.textBlocks
            .flatMap { it.lines }
            .filter { it.boundingBox != null && it.text.isNotBlank() }
        val norms = lines.map { TextMatch.normalize(it.text) }

        val highlights = computeHighlights(lines, norms)

        val optionCount = lines.count { TextMatch.OPTION.containsMatchIn(it.text) }
        val quizInView = optionCount >= 2

        val fp = norms.flatMap { TextMatch.words(it) }.toSet()
        // Evita mandar un fotograma movido: basta con que se parezca algo al anterior
        val steady = TextMatch.jaccard(fp, prevFingerprint) >= 0.55
        prevFingerprint = fp

        _state.update { it.copy(highlights = highlights, quizInView = quizInView) }

        if (busy || lines.isEmpty()) return
        val now = SystemClock.elapsedRealtime()
        val manual = forceScan
        val shouldSend = if (manual) {
            true
        } else {
            // Modo live: cada 3 s se manda lo que se ve, haya o no "a) b) c)" detectados,
            // salvo que sea exactamente lo mismo que ya está respondido en pantalla.
            _state.value.auto && prefs.isConfigured &&
                now - lastSendAt >= SCAN_INTERVAL_MS &&
                lines.size >= 2 && fp.size >= 3 && steady &&
                TextMatch.jaccard(fp, answeredFingerprint) < 0.85
        }
        if (!shouldSend) return

        forceScan = false
        busy = true
        lastSendAt = now
        send(lines.map { it.text }, norms, fp, manual)
    }

    private fun computeHighlights(lines: List<Text.Line>, norms: List<String>): List<Highlight> {
        val out = ArrayList<Highlight>()
        for (k in known) {
            // La pregunta tiene que estar a la vista para no marcar opciones iguales de otras preguntas
            var qi = -1
            var best = 0.72
            for (i in norms.indices) {
                val s = TextMatch.similarity(norms[i], k.qNorm)
                if (s > best) { best = s; qi = i }
            }
            // Si el enunciado no se ve, se marca igualmente la opción si coincide muy bien
            val qTop = if (qi >= 0) lines[qi].boundingBox!!.top else Int.MIN_VALUE
            val minSim = if (qi >= 0) 0.75 else 0.85
            var ai = -1
            var aTop = Int.MAX_VALUE
            for (i in norms.indices) {
                val box = lines[i].boundingBox!!
                if (qi >= 0 && box.top < qTop - 8) continue
                if (TextMatch.similarity(norms[i], k.aNorm) >= minSim && box.top < aTop) {
                    ai = i; aTop = box.top
                }
            }
            if (ai >= 0) out += Highlight(Rect(lines[ai].boundingBox!!), k.label)
        }
        return out
    }

    // ---------- petición al servidor ----------

    private fun send(lines: List<String>, norms: List<String>, fp: Set<String>, manual: Boolean) {
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                val image = if (prefs.sendImage) {
                    snapshot?.invoke()?.let { bmp -> withContext(Dispatchers.Default) { encode(bmp) } }
                } else null

                val items = api.solve(lines, image)

                // Sin pregunta a la vista: se deja la respuesta anterior y se sigue buscando
                val newKnown = ArrayList<Known>()
                val newCards = ArrayList<AnswerCard>()
                for (item in items) {
                    val qNorm = norms[item.questionLine]
                    val aNorm = norms[item.answerLine]
                    if (aNorm.isEmpty()) continue
                    newKnown += Known(qNorm, aNorm, item.label.ifBlank { "✓" })
                    newCards += AnswerCard(item.label.uppercase(), item.answer, item.question, item.confidence)
                }
                if (newCards.isNotEmpty()) {
                    // Solo se queda en pantalla la última respuesta: la anterior se borra
                    known = newKnown
                    answeredFingerprint = fp
                    _state.update { it.copy(cards = newCards, info = null) }
                } else if (manual) {
                    _state.update { it.copy(info = "No veo ninguna pregunta: encuadra enunciado y opciones") }
                }
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: e.javaClass.simpleName) }
            } finally {
                busy = false
                _state.update { it.copy(busy = false) }
            }
        }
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
