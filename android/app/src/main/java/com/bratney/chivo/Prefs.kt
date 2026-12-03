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

    val isConfigured: Boolean get() = serverUrl.isNotBlank() && token.isNotBlank()
}
