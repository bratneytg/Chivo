package com.bratney.chivo

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class SolvedAnswer(
    val startLine: Int,
    val endLine: Int,
    val label: String,
    val text: String,
    val order: Int?,
    val match: String?,
    /** Solo en verdadero/falso: si la afirmación es verdadera. */
    val verdict: Boolean?,
    /** Solo en verdadero/falso: línea de la opción a pulsar ("Verdadero"/"Falso"), si se ve. */
    val optionLine: Int?,
)

/** Pregunta de examen resuelta. type: single | multiple | ordering | matching | truefalse */
data class SolvedItem(
    val type: String,
    val questionLine: Int,
    val question: String,
    val select: Int,
    val answers: List<SolvedAnswer>,
    val explanation: String,
    val topic: String,
    val confidence: Double,
)

/** Cliente del servidor Chivo. */
class ChivoApi(private val prefs: Prefs) {

    companion object {
        const val NOT_CHIVO =
            "Esa URL no es de Chivo: está respondiendo otro servicio de tu servidor. " +
                "Usa la dirección de Chivo (p. ej. https://tu-servidor.ts.net:10000 o http://IP-de-casa:8795)"
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(50, TimeUnit.SECONDS)
        .build()

    private fun base(): String {
        val b = prefs.serverUrl.trim().trimEnd('/')
        if (b.isEmpty()) throw IOException("Configura el servidor en Ajustes")
        return if (b.startsWith("http://") || b.startsWith("https://")) b else "http://$b"
    }

    /** Dirección del WebSocket del modo Audio (ws:// o wss:// según la URL del servidor). */
    fun audioSocketUrl(): String =
        base().replaceFirst("https://", "wss://").replaceFirst("http://", "ws://") + "/ws/audio"

    private fun errorFrom(code: Int, body: String): IOException {
        val json = runCatching { JSONObject(body) }.getOrNull()
        val msg = json?.optString("error").orEmpty()
        if (code == 404 || code == 405) return IOException(NOT_CHIVO)
        if (msg.isNotBlank() && code != 401) return IOException(msg)
        return IOException(
            when (code) {
                401 -> "Contraseña incorrecta (no coincide con CHIVO_TOKEN del servidor)"
                404 -> "No es la dirección de Chivo: revisa la URL del servidor"
                429 -> "Demasiadas peticiones, espera un momento"
                502, 503, 504 ->
                    "El servidor no responde ($code): comprueba que el contenedor está arrancado " +
                        "(docker ps / docker logs chivo) y que Funnel apunta a http://127.0.0.1:8795"
                else -> "Error del servidor $code"
            }
        )
    }

    private fun networkError(e: Exception): IOException = IOException(
        when (e) {
            is java.net.UnknownHostException -> "No encuentro el servidor: revisa la URL"
            is java.net.ConnectException -> "No se puede conectar al servidor (¿apagado o puerto mal?)"
            is java.net.SocketTimeoutException -> "El servidor tarda demasiado en responder"
            is javax.net.ssl.SSLException -> "Error de HTTPS: usa https:// con Funnel o http:// con la IP de casa"
            else -> e.message ?: e.javaClass.simpleName
        }
    )

    private fun <T> call(req: Request, parse: (String) -> T): T {
        val resp = try {
            client.newCall(req).execute()
        } catch (e: IOException) {
            throw networkError(e)
        }
        resp.use {
            val body = it.body?.string().orEmpty()
            if (!it.isSuccessful) throw errorFrom(it.code, body)
            return try {
                parse(body)
            } catch (e: org.json.JSONException) {
                throw IOException("Respuesta rara del servidor: ¿la URL apunta a Chivo?")
            }
        }
    }

    suspend fun solve(
        lines: List<String>,
        imageJpegBase64: String?,
        focus: Int?,
    ): List<SolvedItem> = withContext(Dispatchers.IO) {
        val json = JSONObject()
            .put("lines", JSONArray(lines))
            .put("explain", prefs.explain)
            .put("precise", prefs.precise)
        if (focus != null) json.put("focus", focus)
        if (imageJpegBase64 != null) json.put("image", imageJpegBase64)
        val req = Request.Builder()
            .url(base() + "/api/solve")
            .header("Authorization", "Bearer " + prefs.token.trim())
            .post(json.toString().toRequestBody("application/json".toMediaType()))
            .build()
        call(req) { body ->
            val arr = JSONObject(body).optJSONArray("items") ?: JSONArray()
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val ans = o.optJSONArray("answers") ?: JSONArray()
                SolvedItem(
                    type = o.optString("type", "single"),
                    questionLine = o.optInt("question_line", -1),
                    question = o.optString("question"),
                    select = o.optInt("select", 1),
                    answers = (0 until ans.length()).map { j ->
                        val a = ans.getJSONObject(j)
                        SolvedAnswer(
                            startLine = a.optInt("start_line", -1),
                            endLine = a.optInt("end_line", a.optInt("start_line", -1)),
                            label = a.optString("label"),
                            text = a.optString("text"),
                            order = if (a.has("order")) a.optInt("order") else null,
                            match = a.optString("match").ifBlank { null },
                            verdict = if (a.has("verdict")) a.optBoolean("verdict") else null,
                            optionLine = a.optInt("option_line", -1).takeIf { it in lines.indices },
                        )
                    }.filter { it.startLine in lines.indices },
                    explanation = o.optString("explanation"),
                    topic = o.optString("topic"),
                    confidence = o.optDouble("confidence", 0.0),
                )
            }.filter { it.questionLine in lines.indices && it.answers.isNotEmpty() }
        }
    }

    /** Comprueba que la URL es Chivo, la contraseña y que Claude responde (gasta 1 token). */
    suspend fun ping(): String = withContext(Dispatchers.IO) {
        // 1) ¿Esta URL es Chivo? (sin contraseña)
        val health = Request.Builder().url(base() + "/health").get().build()
        call(health) { body ->
            val o = runCatching { JSONObject(body) }.getOrNull()
            if (o?.optString("service") != "chivo") throw IOException(NOT_CHIVO)
        }
        // 2) Contraseña + Claude
        val req = Request.Builder()
            .url(base() + "/api/ping" + if (prefs.precise) "?precise=1" else "")
            .header("Authorization", "Bearer " + prefs.token.trim())
            .get()
            .build()
        call(req) { body ->
            val o = JSONObject(body)
            if (o.optBoolean("ok")) {
                "Todo OK · modelo " + o.optString("model")
            } else {
                throw IOException("Servidor conectado, pero Claude falla: " + o.optString("error"))
            }
        }
    }
}
