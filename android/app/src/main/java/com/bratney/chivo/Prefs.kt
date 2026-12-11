package com.bratney.chivo

import android.content.Context

/** Ajustes guardados en el móvil. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("chivo", Context.MODE_PRIVATE)

    var serverUrl: String
        get() = sp.getString("server_url", "") ?: ""
        set(v) = sp.edit().putString("server_url", v.trim()).apply()

    var token: String
        get() = sp.getString("token", "houseboys") ?: "houseboys"
        set(v) = sp.edit().putString("token", v.trim()).apply()

    /** Enviar también una foto (más preciso con fórmulas/dibujos, pero más caro y lento). */
    var sendImage: Boolean
        get() = sp.getBoolean("send_image", false)
        set(v) = sp.edit().putBoolean("send_image", v).apply()

    /** Usa el modelo más potente (Opus) en vez del normal (Sonnet): más acierto en AWS, más caro. */
    var precise: Boolean
        get() = sp.getBoolean("precise", false)
        set(v) = sp.edit().putBoolean("precise", v).apply()

    /** Pide una explicación corta de la respuesta (para estudiar). */
    var explain: Boolean
        get() = sp.getBoolean("explain", true)
        set(v) = sp.edit().putBoolean("explain", v).apply()

    /** Mantener la pantalla encendida mientras el live está activo. */
    var keepScreenOn: Boolean
        get() = sp.getBoolean("keep_screen_on", true)
        set(v) = sp.edit().putBoolean("keep_screen_on", v).apply()

    /** Modo de la app: "camera" o "audio". */
    var mode: String
        get() = sp.getString("mode", "camera") ?: "camera"
        set(v) = sp.edit().putString("mode", v).apply()

    /** Idioma que se escucha en el modo Audio (es-ES, en-US, de-DE). */
    var speechLang: String
        get() = sp.getString("speech_lang", "es-ES") ?: "es-ES"
        set(v) = sp.edit().putString("speech_lang", v).apply()

    val isConfigured: Boolean get() = serverUrl.isNotBlank() && token.isNotBlank()
}
