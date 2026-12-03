package com.bratney.chivo

import java.text.Normalizer

/** Utilidades para comparar texto leído por OCR, que cambia un poco de un fotograma a otro. */
object TextMatch {

    private val marks = Regex("\\p{M}+")
    private val nonWord = Regex("[^\\p{L}\\p{N} ]+")
    private val spaces = Regex("\\s+")

    /** Línea que parece una opción de test: "a)", "B.", "(c)", "3)", "□ ..." */
    val OPTION = Regex("^\\s*(?:[(\\[]?\\s*[a-hA-H1-8]\\s*[)\\].:\\-]|[□○●◯☐❍•◻◽▢]|[(\\[]\\s*[)\\]])\\s*\\S")

    fun normalize(s: String): String {
        val noAccents = marks.replace(Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD), "")
        return spaces.replace(nonWord.replace(noAccents, " "), " ").trim()
    }

    fun words(normalized: String): Set<String> =
        normalized.split(' ').filter { it.length >= 3 }.toSet()

    fun jaccard(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() && b.isEmpty()) return 1.0
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val inter = a.count { it in b }
        return inter.toDouble() / (a.size + b.size - inter)
    }

    /** Parecido entre 0 y 1 basado en la distancia de edición. */
    fun similarity(a: String, b: String): Double {
        if (a == b) return 1.0
        val la = a.length
        val lb = b.length
        if (la == 0 || lb == 0) return 0.0
        val minL = minOf(la, lb).toDouble()
        val maxL = maxOf(la, lb).toDouble()
        if (minL / maxL < 0.6) return 0.0
        var prev = IntArray(lb + 1) { it }
        var cur = IntArray(lb + 1)
        for (i in 1..la) {
            cur[0] = i
            val ca = a[i - 1]
            for (j in 1..lb) {
                val cost = if (ca == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            val t = prev; prev = cur; cur = t
        }
        return 1.0 - prev[lb] / maxL
    }
}
