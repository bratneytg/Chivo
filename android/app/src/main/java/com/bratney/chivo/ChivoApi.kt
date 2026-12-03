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
        return IOException(
            when (code) {
                401 -> "Contraseña (token) incorrecta"
                429 -> "Demasiadas peticiones, espera un momento"
                else -> "Error del servidor $code ${msg}".trim()
            }
        )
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
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw errorFrom(resp.code, body)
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

    /** Comprueba servidor y contraseña sin gastar llamadas a la IA. */
    suspend fun ping(): String = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(base() + "/api/ping")
            .header("Authorization", "Bearer " + prefs.token.trim())
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw errorFrom(resp.code, body)
            "Conectado · modelo " + JSONObject(body).optString("model")
        }
    }
}
