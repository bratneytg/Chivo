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

data class SolvedItem(
    val questionLine: Int,
    val answerLine: Int,
    val label: String,
    val answer: String,
    val question: String,
    val confidence: Double,
)

/** Cliente del servidor Chivo. */
class ChivoApi(private val prefs: Prefs) {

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

    private fun errorFrom(code: Int, body: String): IOException {
        val msg = runCatching { JSONObject(body).optString("error") }.getOrNull().orEmpty()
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

    suspend fun solve(lines: List<String>, imageJpegBase64: String?): List<SolvedItem> =
        withContext(Dispatchers.IO) {
            val json = JSONObject().put("lines", JSONArray(lines))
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
                    SolvedItem(
                        questionLine = o.optInt("question_line", -1),
                        answerLine = o.optInt("answer_line", -1),
                        label = o.optString("label"),
                        answer = o.optString("answer"),
                        question = o.optString("question"),
                        confidence = o.optDouble("confidence", 0.0),
                    )
                }.filter { it.answerLine in lines.indices && it.questionLine in lines.indices }
            }
        }

    /** Comprueba servidor, contraseña y que Claude responde (gasta 1 token). */
    suspend fun ping(): String = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(base() + "/api/ping")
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
