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
    @Volatile private var sentFingerprints: List<Set<String>> = emptyList()
    @Volatile private var emptyFingerprints: List<Set<String>> = emptyList()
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
        sentFingerprints = emptyList()
        emptyFingerprints = emptyList()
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
        val stable = TextMatch.jaccard(fp, prevFingerprint) >= 0.8
        prevFingerprint = fp

        _state.update { it.copy(highlights = highlights, quizInView = quizInView) }

        if (busy || lines.isEmpty()) return
        val now = SystemClock.elapsedRealtime()
        val manual = forceScan
        val shouldSend = if (manual) {
            true
        } else {
            _state.value.auto && prefs.isConfigured && quizInView && stable &&
                now - lastSendAt > 1500 &&
                sentFingerprints.none { TextMatch.jaccard(fp, it) >= 0.7 } &&
                emptyFingerprints.none { TextMatch.jaccard(fp, it) >= 0.9 }
        }
        if (!shouldSend) return

        forceScan = false
        busy = true
        lastSendAt = now
        send(lines.map { it.text }, norms, fp)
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
            if (qi < 0) continue
            val qTop = lines[qi].boundingBox!!.top
            var ai = -1
            var aTop = Int.MAX_VALUE
            for (i in norms.indices) {
                val box = lines[i].boundingBox!!
                if (box.top < qTop - 8) continue
                if (TextMatch.similarity(norms[i], k.aNorm) >= 0.75 && box.top < aTop) {
                    ai = i; aTop = box.top
                }
            }
            if (ai >= 0) out += Highlight(Rect(lines[ai].boundingBox!!), k.label)
        }
        return out
    }

    // ---------- petición al servidor ----------

    private fun send(lines: List<String>, norms: List<String>, fp: Set<String>) {
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                val image = if (prefs.sendImage) {
                    snapshot?.invoke()?.let { bmp -> withContext(Dispatchers.Default) { encode(bmp) } }
                } else null

                val items = api.solve(lines, image)

                if (items.isEmpty()) {
                    emptyFingerprints = (emptyFingerprints + listOf(fp)).takeLast(30)
                    _state.update { it.copy(info = "No veo una pregunta completa: encuadra enunciado y opciones") }
                } else {
                    var newKnown = known
                    val newCards = ArrayList<AnswerCard>()
                    for (item in items) {
                        val qNorm = norms[item.questionLine]
                        val aNorm = norms[item.answerLine]
                        if (qNorm.isEmpty() || aNorm.isEmpty()) continue
                        newKnown = newKnown.filterNot { k -> TextMatch.similarity(k.qNorm, qNorm) >= 0.85 } +
                            Known(qNorm, aNorm, item.label.ifBlank { "✓" })
                        newCards += AnswerCard(item.label.uppercase(), item.answer, item.question, item.confidence)
                    }
                    known = newKnown.takeLast(50)
                    sentFingerprints = (sentFingerprints + listOf(fp)).takeLast(30)
                    _state.update { s ->
                        s.copy(cards = (newCards + s.cards).distinctBy { c -> c.question }.take(20), info = null)
                    }
                }
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: e.javaClass.simpleName) }
            } finally {
                busy = false
                lastSendAt = SystemClock.elapsedRealtime()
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
