package com.bratney.chivo

import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

enum class Conn { OFF, CONNECTING, ON }

data class Alternative(val service: String, val note: String)

/** Recomendación de AWS que llega del servidor. */
data class Recommendation(
    val challenge: String,
    val requirements: List<String>,
    val service: String,
    val category: String,
    val why: String,
    val alternatives: List<Alternative>,
    val architecture: String,
    val tip: String,
    val missing: String,
    val change: String,
    val confidence: Double,
)

data class AudioState(
    val listening: Boolean = false,
    val conn: Conn = Conn.OFF,
    val finals: List<String> = emptyList(),
    val partial: String = "",
    val analyzing: Boolean = false,
    val rec: Recommendation? = null,
    /** Servicios recomendados antes en este mismo problema (el más reciente al final). */
    val previous: List<String> = emptyList(),
    val level: Float = 0f,
    val lang: String = "es-ES",
    val error: String? = null,
)

/**
 * Modo Audio:
 *  - escucha el micrófono sin parar con el reconocimiento de voz de Android (se reinicia solo tras cada pausa),
 *  - manda el texto en vivo por WebSocket al servidor (frases completas y lo que se está diciendo),
 *  - recibe por el mismo WebSocket el servicio de AWS recomendado, que se va actualizando.
 */
class AudioViewModel(app: Application) : AndroidViewModel(app) {

    val prefs = Prefs(app)
    private val api = ChivoApi(prefs)
    private val main = Handler(Looper.getMainLooper())

    private val _state = MutableStateFlow(AudioState(lang = prefs.speechLang))
    val state: StateFlow<AudioState> = _state

    // ---------- WebSocket ----------

    private val client = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .build()
    private var socket: WebSocket? = null
    private var wantSocket = false
    private var retryMs = 1000L
    private var lastPartialSentAt = 0L

    fun connect() {
        wantSocket = true
        if (socket != null) return
        val url = try {
            api.audioSocketUrl()
        } catch (e: Exception) {
            _state.update { it.copy(error = e.message) }
            return
        }
        _state.update { it.copy(conn = Conn.CONNECTING) }
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer " + prefs.token.trim())
            .build()
        socket = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                retryMs = 1000L
                _state.update { it.copy(conn = Conn.ON, error = null) }
                // Al (re)conectar se manda todo lo escuchado para no perder contexto
                val s = _state.value
                send(
                    JSONObject()
                        .put("type", "sync")
                        .put("finals", JSONArray(s.finals))
                        .put("partial", s.partial)
                        .put("precise", prefs.precise)
                )
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching { handleServer(JSONObject(text)) }
                    .onFailure { Log.w("Chivo", "mensaje raro del servidor", it) }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = dropped(webSocket, null)

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val msg = when (response?.code) {
                    401 -> "Contraseña incorrecta (no coincide con CHIVO_TOKEN del servidor)"
                    404 -> "El servidor no tiene el modo Audio: actualízalo (git pull y docker compose up -d --build)"
                    null -> "Sin conexión con el servidor, reintentando…"
                    else -> "Error del servidor ${response.code}, reintentando…"
                }
                dropped(webSocket, msg)
            }
        })
    }

    private fun dropped(ws: WebSocket, error: String?) {
        if (socket !== ws) return
        socket = null
        _state.update { it.copy(conn = Conn.OFF, analyzing = false, error = error ?: it.error) }
        if (wantSocket) {
            val wait = retryMs
            retryMs = (retryMs * 2).coerceAtMost(15000L)
            main.postDelayed({ if (wantSocket) connect() }, wait)
        }
    }

    fun disconnect() {
        wantSocket = false
        main.removeCallbacksAndMessages(null)
        socket?.close(1000, null)
        socket = null
        _state.update { it.copy(conn = Conn.OFF, analyzing = false) }
    }

    private fun send(o: JSONObject) {
        socket?.send(o.toString())
    }

    private fun handleServer(m: JSONObject) {
        when (m.optString("type")) {
            "status" -> _state.update { it.copy(analyzing = m.optBoolean("analyzing")) }
            "error" -> _state.update { it.copy(error = m.optString("error")) }
            "recommendation" -> {
                val d = m.getJSONObject("data")
                val alts = d.optJSONArray("alternatives") ?: JSONArray()
                val reqs = d.optJSONArray("requirements") ?: JSONArray()
                val rec = Recommendation(
                    challenge = d.optString("challenge"),
                    requirements = (0 until reqs.length()).map { reqs.optString(it) },
                    service = d.optString("service"),
                    category = d.optString("category"),
                    why = d.optString("why"),
                    alternatives = (0 until alts.length()).map {
                        val a = alts.getJSONObject(it)
                        Alternative(a.optString("service"), a.optString("note"))
                    },
                    architecture = d.optString("architecture"),
                    tip = d.optString("tip"),
                    missing = d.optString("missing"),
                    change = d.optString("change"),
                    confidence = d.optDouble("confidence", 0.0),
                )
                _state.update { s ->
                    val old = s.rec?.service
                    val prev = if (old != null && old != rec.service) (s.previous + old).takeLast(4) else s.previous
                    s.copy(rec = rec, previous = prev, error = null)
                }
            }
        }
    }

    // ---------- reconocimiento de voz continuo ----------

    private var recognizer: SpeechRecognizer? = null

    fun toggleListening() = if (_state.value.listening) stopListening() else startListening()

    fun startListening() {
        if (_state.value.listening) return
        if (!SpeechRecognizer.isRecognitionAvailable(getApplication())) {
            _state.update {
                it.copy(error = "Este móvil no tiene reconocimiento de voz. Instala o actualiza la app de Google.")
            }
            return
        }
        _state.update { it.copy(listening = true, error = null) }
        connect()
        listenAgain(recreate = true, delayMs = 0)
    }

    fun stopListening() {
        _state.update { it.copy(listening = false, level = 0f) }
        commitPartial()
        recognizer?.let { runCatching { it.cancel() }; runCatching { it.destroy() } }
        recognizer = null
    }

    fun setLang(lang: String) {
        prefs.speechLang = lang
        _state.update { it.copy(lang = lang) }
        if (_state.value.listening) listenAgain(recreate = true, delayMs = 0)
    }

    /** Borra lo escuchado y la recomendación para empezar un problema nuevo. */
    fun newProblem() {
        _state.update { it.copy(finals = emptyList(), partial = "", rec = null, previous = emptyList(), error = null) }
        send(JSONObject().put("type", "reset"))
    }

    fun analyzeNow() {
        if (socket == null) connect()
        send(JSONObject().put("type", "analyze"))
    }

    fun dismissError() = _state.update { it.copy(error = null) }

    private fun recognizerIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, _state.value.lang)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        // Intenta que no corte en cada pausa corta (algunos móviles lo ignoran; por eso se reinicia solo)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 15000L)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getApplication<Application>().packageName)
    }

    private fun listenAgain(recreate: Boolean, delayMs: Long) {
        main.postDelayed({
            if (!_state.value.listening) return@postDelayed
            try {
                if (recreate || recognizer == null) {
                    recognizer?.let { runCatching { it.destroy() } }
                    recognizer = SpeechRecognizer.createSpeechRecognizer(getApplication()).apply {
                        setRecognitionListener(listener)
                    }
                }
                recognizer?.startListening(recognizerIntent())
            } catch (e: Exception) {
                Log.w("Chivo", "no se pudo arrancar el reconocimiento", e)
                listenAgain(recreate = true, delayMs = 1000)
            }
        }, delayMs)
    }

    /** Si se corta a mitad de frase, lo que se llevaba dicho se guarda como frase completa. */
    private fun commitPartial() {
        val p = _state.value.partial.trim()
        if (p.isNotEmpty()) addFinal(p)
    }

    private fun addFinal(text: String) {
        _state.update { it.copy(finals = (it.finals + text).takeLast(200), partial = "") }
        send(JSONObject().put("type", "final").put("text", text))
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onRmsChanged(rmsdB: Float) {
            val lvl = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            _state.update { it.copy(level = lvl) }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull().orEmpty().trim()
            if (text.isEmpty()) return
            _state.update { it.copy(partial = text) }
            val now = System.currentTimeMillis()
            if (now - lastPartialSentAt > 1000) {
                lastPartialSentAt = now
                send(JSONObject().put("type", "partial").put("text", text))
            }
        }

        override fun onResults(results: Bundle?) {
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull().orEmpty().trim()
            if (text.isNotEmpty()) addFinal(text) else commitPartial()
            listenAgain(recreate = false, delayMs = 100)
        }

        override fun onError(error: Int) {
            commitPartial()
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> listenAgain(recreate = false, delayMs = 100)

                SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                SpeechRecognizer.ERROR_CLIENT -> listenAgain(recreate = true, delayMs = 400)

                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    _state.update { it.copy(error = "Falta el permiso de micrófono") }
                    stopListening()
                }

                SpeechRecognizer.ERROR_NETWORK,
                SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                SpeechRecognizer.ERROR_SERVER -> {
                    _state.update { it.copy(error = "El reconocimiento de voz necesita internet, reintentando…") }
                    listenAgain(recreate = true, delayMs = 1500)
                }

                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> {
                    _state.update {
                        it.copy(error = "El idioma ${it.lang} no está disponible para reconocer voz en este móvil")
                    }
                    stopListening()
                }

                else -> listenAgain(recreate = true, delayMs = 500)
            }
        }
    }

    /** La app pasa a segundo plano o se sale del modo: se para el micro y se cierra la conexión. */
    fun pause() {
        stopListening()
        disconnect()
    }

    override fun onCleared() {
        pause()
        client.dispatcher.executorService.shutdown()
    }
}
