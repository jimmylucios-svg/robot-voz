package com.robotvoz

import java.text.Normalizer
import java.util.Locale

/** Utilidades para entender texto en español dicho por voz. */
object TextUtil {

    private val diacritics = Regex("\\p{Mn}+")
    private val nonAlnum = Regex("[^a-z0-9]+")

    /** Minúsculas, sin tildes ni signos: "¿Qué hora es?" -> "que hora es". */
    fun norm(s: String): String {
        val n = Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(diacritics, "")
        return n.replace(nonAlnum, " ").trim()
    }

    // ---------- Números dichos en palabras ----------

    private val SMALL = mapOf(
        "cero" to 0, "un" to 1, "uno" to 1, "una" to 1, "dos" to 2, "tres" to 3, "cuatro" to 4,
        "cinco" to 5, "seis" to 6, "siete" to 7, "ocho" to 8, "nueve" to 9, "diez" to 10,
        "once" to 11, "doce" to 12, "trece" to 13, "catorce" to 14, "quince" to 15,
        "dieciseis" to 16, "diecisiete" to 17, "dieciocho" to 18, "diecinueve" to 19,
        "veinte" to 20, "veintiun" to 21, "veintiuno" to 21, "veintiuna" to 21, "veintidos" to 22,
        "veintitres" to 23, "veinticuatro" to 24, "veinticinco" to 25, "veintiseis" to 26,
        "veintisiete" to 27, "veintiocho" to 28, "veintinueve" to 29
    )
    private val TENS = mapOf(
        "treinta" to 30, "cuarenta" to 40, "cincuenta" to 50, "sesenta" to 60,
        "setenta" to 70, "ochenta" to 80, "noventa" to 90
    )
    private val HUNDREDS = mapOf(
        "cien" to 100, "ciento" to 100, "doscientos" to 200, "doscientas" to 200,
        "trescientos" to 300, "trescientas" to 300, "cuatrocientos" to 400, "cuatrocientas" to 400,
        "quinientos" to 500, "quinientas" to 500, "seiscientos" to 600, "seiscientas" to 600,
        "setecientos" to 700, "setecientas" to 700, "ochocientos" to 800, "ochocientas" to 800,
        "novecientos" to 900, "novecientas" to 900
    )

    data class Num(val value: Long, val count: Int)

    private enum class Last { NONE, SMALL, TENS, HUND, MIL }

    fun isNumberWord(t: String): Boolean =
        t.toLongOrNull() != null || SMALL.containsKey(t) || TENS.containsKey(t) ||
            HUNDREDS.containsKey(t) || t == "mil"

    /** Lee un número que empieza en tokens[start]. "treinta y cinco" -> 35 (3 palabras). */
    fun numberAt(tokens: List<String>, start: Int): Num? {
        if (start < 0 || start >= tokens.size) return null
        tokens[start].toLongOrNull()?.let { return Num(it, 1) }
        var total = 0L
        var current = 0L
        var last = Last.NONE
        var usedMil = false
        var i = start
        loop@ while (i < tokens.size) {
            val t = tokens[i]
            val small = SMALL[t]
            val tens = TENS[t]
            val hund = HUNDREDS[t]
            when {
                small != null && (last == Last.NONE || last == Last.HUND || last == Last.MIL) -> {
                    current += small; last = Last.SMALL; i++
                }
                tens != null && (last == Last.NONE || last == Last.HUND || last == Last.MIL) -> {
                    current += tens; last = Last.TENS; i++
                }
                hund != null && (last == Last.NONE || last == Last.MIL) -> {
                    current += hund; last = Last.HUND; i++
                }
                t == "mil" && !usedMil -> {
                    total += (if (current == 0L) 1L else current) * 1000L
                    current = 0L; usedMil = true; last = Last.MIL; i++
                }
                t == "y" && last == Last.TENS && i + 1 < tokens.size -> {
                    val next = SMALL[tokens[i + 1]]
                    if (next != null && next in 1..9) {
                        current += next; last = Last.SMALL; i += 2
                    } else break@loop
                }
                else -> break@loop
            }
        }
        if (last == Last.NONE) return null
        return Num(total + current, i - start)
    }

    /** "nueve ocho siete 6 5" -> "98765". Devuelve null si hay algo que no es dígito. */
    fun digitsFrom(tokens: List<String>): String? {
        if (tokens.isEmpty()) return null
        val sb = StringBuilder()
        for (t in tokens) {
            if (t.all { it.isDigit() }) { sb.append(t); continue }
            val v = SMALL[t] ?: return null
            if (v > 9) return null
            sb.append(v)
        }
        return if (sb.length >= 3) sb.toString() else null
    }

    // ---------- Comparación aproximada ----------

    fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            val tmp = prev; prev = cur; cur = tmp
        }
        return prev[b.length]
    }

    fun similarity(a: String, b: String): Double {
        val max = maxOf(a.length, b.length)
        if (max == 0) return 1.0
        return 1.0 - levenshtein(a, b).toDouble() / max
    }

    /** Puntuación 0..1 de qué tan bien `query` coincide con `name`. */
    fun matchScore(query: String, name: String): Double {
        val q = norm(query)
        val n = norm(name)
        if (q.isEmpty() || n.isEmpty()) return 0.0
        val qn = q.replace(" ", "")
        val nn = n.replace(" ", "")
        if (nn == qn) return 1.0
        val words = n.split(" ")
        if (words.any { it == q }) return 0.9
        if (qn.length >= 3 && nn.startsWith(qn)) return 0.85
        if (qn.length >= 4 && nn.contains(qn)) return 0.75
        val whole = similarity(nn, qn)
        val bestWord = words.maxOfOrNull { similarity(it, qn) } ?: 0.0
        return maxOf(whole, bestWord * 0.95)
    }

    fun <T> bestMatch(query: String, items: List<T>, minScore: Double = 0.7, key: (T) -> String): T? {
        var best: T? = null
        var bestScore = 0.0
        for (item in items) {
            val s = matchScore(query, key(item))
            if (s > bestScore) { bestScore = s; best = item }
        }
        return if (bestScore >= minScore) best else null
    }

    // ---------- Sí / No ----------

    private val NO = setOf("no", "cancela", "cancelar", "cancelalo", "nada", "espera", "negativo", "olvidalo")
    private val YES = setOf(
        "si", "claro", "dale", "confirmo", "confirma", "envialo", "enviar", "envia", "ok", "okay",
        "correcto", "hazlo", "adelante", "exacto", "afirmativo", "mandalo", "llama", "perfecto", "listo"
    )

    fun isNo(tokens: List<String>) = tokens.any { it in NO }
    fun isYes(tokens: List<String>) =
        !isNo(tokens) && (tokens.any { it in YES } || tokens.joinToString(" ").contains("de acuerdo"))

    fun capitalize(s: String): String =
        s.trim().replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale("es")) else it.toString() }

    fun formatNumber(v: Double): String {
        if (v.isNaN() || v.isInfinite()) return "un número indefinido"
        val rounded = Math.round(v * 100.0) / 100.0
        return if (rounded == Math.floor(rounded) && kotlin.math.abs(rounded) < 1e15) {
            rounded.toLong().toString()
        } else {
            rounded.toString().replace('.', ',')
        }
    }
}

/**
 * Una frase dicha por el usuario. Guarda las palabras originales (con tildes) y su
 * versión normalizada, con la misma cantidad de palabras, para poder recuperar el
 * texto original de una parte reconocida con expresiones regulares.
 */
class Utterance(raw: String) {
    val words: List<String>
    val tokens: List<String>

    init {
        val w = mutableListOf<String>()
        val t = mutableListOf<String>()
        for (word in raw.trim().split(Regex("\\s+"))) {
            val n = TextUtil.norm(word)
            if (n.isEmpty()) continue
            val parts = n.split(" ")
            if (parts.size == 1) {
                w.add(word); t.add(n)
            } else {
                // p. ej. "7:30" -> "7", "30"
                w.addAll(parts); t.addAll(parts)
            }
        }
        words = w
        tokens = t
    }

    val text: String = tokens.joinToString(" ")
    val raw: String get() = words.joinToString(" ")
    val isEmpty: Boolean get() = tokens.isEmpty()

    fun original(from: Int, to: Int = words.size): String =
        if (from >= to || from >= words.size) "" else words.subList(from, minOf(to, words.size)).joinToString(" ")

    fun slice(from: Int, to: Int = words.size): Utterance = Utterance(original(from, to))

    private fun tokenIndexAt(charIndex: Int): Int = text.substring(0, charIndex).count { it == ' ' }

    /** Texto original correspondiente a un rango de caracteres de [text]. */
    fun originalOf(range: IntRange): String {
        if (range.isEmpty()) return ""
        return original(tokenIndexAt(range.first), tokenIndexAt(range.last) + 1)
    }
}
