package com.robotvoz

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Entiende las órdenes (comandos fijos en español) y las ejecuta. */
class CommandProcessor(private val io: RobotIO) {

    private val ctx get() = io.context
    private val handler = Handler(Looper.getMainLooper())
    private val es = Locale("es")

    companion object {
        const val HELP =
            "Puedo abrir apps, poner alarmas y temporizadores, encender la linterna, llamar, " +
                "mandar WhatsApp o SMS, traducir, decirte la hora, la fecha o la batería, hacer cuentas, " +
                "buscar en internet y controlar la pantalla: toca, escribe, desliza, atrás e inicio. " +
                "Por ejemplo: oye robot, dile a mamá que llego tarde."

        private val LANG_ALT: String by lazy { Actions.LANGUAGES.keys.joinToString("|") }
    }

    fun handle(input: Utterance) {
        val u = stripFillers(input)
        if (u.isEmpty) {
            io.expectCommand()
            return
        }
        try {
            if (!dispatch(u)) unknown(u)
        } catch (e: Exception) {
            Log.e("CommandProcessor", "Error", e)
            io.say("Algo salió mal al hacer eso.")
        }
    }

    private fun stripFillers(u0: Utterance): Utterance {
        var u = u0
        val leading = listOf(
            listOf("por", "favor"), listOf("porfa"), listOf("puedes"), listOf("podrias"),
            listOf("quiero", "que"), listOf("necesito", "que"), listOf("oye"), listOf("hey"), listOf("ey")
        )
        var changed = true
        while (changed && !u.isEmpty) {
            changed = false
            for (l in leading) {
                if (u.tokens.size >= l.size && u.tokens.subList(0, l.size) == l) {
                    u = u.slice(l.size); changed = true; break
                }
            }
        }
        val t = u.tokens
        if (t.size >= 2 && t.takeLast(2) == listOf("por", "favor")) u = u.slice(0, t.size - 2)
        else if (t.isNotEmpty() && t.last() == "porfa") u = u.slice(0, t.size - 1)
        return u
    }

    private fun dispatch(u: Utterance): Boolean =
        tryStop(u) || tryHelp(u) || tryCancel(u) || tryTranslate(u) || tryMessage(u) ||
            tryGlobal(u) || tryVolume(u) || tryTorch(u) || tryInfo(u) || tryCalc(u) ||
            tryAlarm(u) || tryTimer(u) || tryCall(u) || tryYoutube(u) || tryScreen(u) ||
            tryOpen(u) || trySearch(u) || tryQuestion(u)

    private fun unknown(u: Utterance) {
        io.say("No entendí: ${u.raw}. Di ayuda para saber qué puedo hacer.")
    }

    private fun re(pattern: String) = Regex(pattern)

    // ---------------- Generales ----------------

    private fun tryStop(u: Utterance): Boolean {
        if (!re("^(apagate|desactivate|deja de escuchar|descansa|adios|duermete)( robot)?$").matches(u.text)) return false
        io.say("Me apago. Para volver a usarme, abre la app y actívame.")
        io.stopRobot()
        return true
    }

    private fun tryHelp(u: Utterance): Boolean {
        if (!re("^(ayuda|ayudame)$|que (puedes|sabes) hacer|comandos").containsMatchIn(u.text)) return false
        io.say(HELP)
        return true
    }

    private fun tryCancel(u: Utterance): Boolean {
        val t = u.text
        if (re("^(gracias|muchas gracias|gracias robot)$").matches(t)) { io.say("De nada."); return true }
        if (re("^(cancela|cancelar|nada|olvidalo|no|nada mas|ya esta|eso es todo)$").matches(t)) {
            io.say("De acuerdo."); return true
        }
        return false
    }

    // ---------------- Traducir ----------------

    private fun tryTranslate(u: Utterance): Boolean {
        val t = u.text
        val verb = "(?:traduce|traducir|traduceme|traduzca|como se traduce)"
        val patterns = listOf(
            // traduce al inglés buenos días
            re("^$verb(?: al| a| en)? ($LANG_ALT) (.+)$") to Pair(1, 2),
            // traduce buenos días al inglés
            re("^$verb (.+?) (?:al|a|en) ($LANG_ALT)$") to Pair(2, 1),
            // cómo se dice buenos días en inglés
            re("^como se dice (.+?) en ($LANG_ALT)$") to Pair(2, 1),
            // dime en inglés buenos días
            re("^(?:dime|di|dilo)(?: en)? ($LANG_ALT) (.+)$") to Pair(1, 2)
        )
        for ((rx, groups) in patterns) {
            val m = rx.find(t) ?: continue
            val lang = m.groups[groups.first]?.value ?: continue
            val phraseRange = m.groups[groups.second]?.range ?: continue
            val phrase = u.originalOf(phraseRange)
            if (phrase.isBlank()) continue
            Actions.translate(io, phrase, lang)
            return true
        }
        if (re("^$verb").containsMatchIn(t)) {
            io.say("Dime el idioma y la frase. Por ejemplo: traduce al inglés buenos días.")
            return true
        }
        return false
    }

    // ---------------- Mensajes ----------------

    private val WA_WORDS = setOf("whatsapp", "whatsap", "wasap", "guasap", "watsap", "guatsap", "wasa", "wassap")

    private fun tryMessage(u: Utterance): Boolean {
        val t = u.text
        val channelWords = "(?:mensaje(?: de texto)?|mensajito|sms|${WA_WORDS.joinToString("|")})"
        val m1 = re(
            "^(?:manda|mandale|mandar|envia|enviale|enviar|escribe|escribele|escribir|pon|ponle)" +
                "(?: un| una| el)? $channelWords(?: (?:por|de) (?:${WA_WORDS.joinToString("|")}|sms))? (?:a|para) (.+)$"
        ).find(t)
        val m2 = if (m1 == null) re("^(?:dile|avisale|escribele|mandale|enviale|comentale|cuentale) a (.+)$").find(t) else null
        val m = m1 ?: m2 ?: return false
        val restRange = m.groups[1]?.range ?: return false
        val rest = u.slice(u.text.substring(0, restRange.first).count { it == ' ' })

        // Canal: WhatsApp salvo que diga "sms" o "mensaje de texto".
        val prefix = t.substring(0, restRange.first)
        val wantsSms = prefix.contains("sms") || prefix.contains("mensaje de texto")
        val wantsWa = WA_WORDS.any { prefix.contains(it) }
        val waPkg = Actions.whatsappPackage(ctx)
        val useWhatsApp = when {
            wantsWa -> true
            wantsSms -> false
            else -> waPkg != null
        }

        // Separar contacto y texto: "juan que llego tarde"
        val seps = listOf(listOf("que", "dice"), listOf("que", "diga"), listOf("diciendo"), listOf("con", "el", "texto"), listOf("que"))
        var sepAt = -1
        var sepLen = 0
        loop@ for (i in 1 until rest.tokens.size) {
            for (s in seps) {
                if (i + s.size <= rest.tokens.size && rest.tokens.subList(i, i + s.size) == s) {
                    sepAt = i; sepLen = s.size; break@loop
                }
            }
        }
        if (sepAt < 0) {
            io.say("¿Qué le digo? Dilo todo junto, por ejemplo: dile a Juan que llego tarde.")
            return true
        }
        val who = rest.original(0, sepAt)
        val body = TextUtil.capitalize(rest.original(sepAt + sepLen))
        if (body.isBlank()) {
            io.say("No escuché el mensaje. Inténtalo de nuevo.")
            return true
        }
        if (!Actions.has(ctx, Manifest.permission.READ_CONTACTS)) {
            io.say("Necesito permiso para ver tus contactos. Ábreme y dámelo.")
            return true
        }
        val contact = Actions.findContact(ctx, who)
        if (contact == null) {
            io.say("No encontré a $who en tus contactos.")
            return true
        }

        if (useWhatsApp) {
            if (waPkg == null) {
                io.say("No tienes WhatsApp instalado.")
                return true
            }
            io.confirm("¿Envío por WhatsApp a ${contact.name}: $body?") { sendWhatsApp(contact, body) }
        } else {
            if (!Actions.has(ctx, Manifest.permission.SEND_SMS)) {
                io.say("Necesito permiso para enviar SMS. Ábreme y dámelo.")
                return true
            }
            io.confirm("¿Envío un SMS a ${contact.name}: $body?") {
                if (Actions.sendSms(ctx, contact.number, body)) io.say("Mensaje enviado a ${contact.name}.")
                else io.say("No pude enviar el SMS.")
            }
        }
        return true
    }

    private fun sendWhatsApp(contact: Actions.Contact, body: String) {
        val number = Actions.whatsappNumber(contact.number, Prefs.countryCode(ctx))
        val pkg = Actions.openWhatsAppChat(ctx, number, body)
        if (pkg == null) {
            io.say("No pude abrir WhatsApp.")
            return
        }
        val acc = RobotAccessibilityService.instance
        if (acc == null) {
            io.say("Abrí el chat con tu mensaje. Presiona enviar. Si activas el control de apps, lo envío yo.")
            return
        }
        acc.pressWhatsAppSend(pkg) { ok ->
            if (ok) io.say("Enviado a ${contact.name}.")
            else io.say("Abrí el chat pero no pude presionar enviar. Hazlo tú, por favor.")
        }
    }

    // ---------------- Pantalla (accesibilidad) ----------------

    private fun acc(): RobotAccessibilityService? {
        val a = RobotAccessibilityService.instance
        if (a == null) io.say("Para eso activa el control de apps en la configuración del robot.")
        return a
    }

    private fun tryGlobal(u: Utterance): Boolean {
        val t = u.text
        val action = when {
            re("^(atras|ve atras|vuelve|volver|vuelve atras|regresa|regresar|retrocede)$").matches(t) ->
                AccessibilityService.GLOBAL_ACTION_BACK
            re("^(inicio|ve al inicio|ir al inicio|vete al inicio|pantalla de inicio|pantalla principal|escritorio|home|sal|salir|sal de aqui)$").matches(t) ->
                AccessibilityService.GLOBAL_ACTION_HOME
            re("^(recientes|apps recientes|aplicaciones recientes|multitarea|abre recientes)$").matches(t) ->
                AccessibilityService.GLOBAL_ACTION_RECENTS
            re("^(abre |muestra |muestrame |baja |ver |ensename )?(las |mis )?notificaciones$").matches(t) ->
                AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            re("^(abre )?(los )?(ajustes|configuracion) rapid(os|a)$").matches(t) ->
                AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            else -> null
        }
        if (action != null) {
            acc()?.global(action)
            return true
        }
        if (re("^(toma |haz |saca |hazme )?(una )?(captura( de pantalla)?|pantallazo|screenshot)$").matches(t)) {
            val a = acc() ?: return true
            if (!a.takeScreenshot()) io.say("Tu Android no permite capturas desde aquí.")
            return true
        }
        if (re("^(bloquea|bloquear|apaga)( la)? pantalla$").matches(t)) {
            val a = acc() ?: return true
            if (!a.lockScreen()) io.say("Tu Android no permite bloquear la pantalla desde aquí.")
            return true
        }
        return false
    }

    private fun tryScreen(u: Utterance): Boolean {
        val t = u.text

        // Tocar
        re("^(?:toca|tocar|pulsa|presiona|aprieta|dale a|dale clic a|dale click a|haz clic en|haz click en|clic en|click en|selecciona|elige)(?: en)?(?: el| la| los| las)?(?: boton| opcion| icono)?(?: de)? (.+)$")
            .find(t)?.let { m ->
                val target = u.originalOf(m.groups[1]!!.range)
                val a = acc() ?: return true
                if (!a.clickText(target)) io.say("No encontré $target en la pantalla.")
                return true
            }

        // Escribir
        re("^(?:escribe|escribir|teclea|pon el texto|escribe el texto) (.+)$").find(t)?.let { m ->
            val text = u.originalOf(m.groups[1]!!.range)
            val a = acc() ?: return true
            if (!a.typeText(text)) io.say("No encontré dónde escribir. Toca primero el campo de texto.")
            return true
        }

        // Enviar
        if (re("^(envia|enviar|envialo|mandalo|manda|enviar mensaje|envia el mensaje)$").matches(t)) {
            val a = acc() ?: return true
            if (!a.pressSend()) io.say("No encontré el botón de enviar.")
            return true
        }

        // Deslizar
        val dir = re("(arriba|abajo|izquierda|derecha)$").find(t)?.groupValues?.get(1)
        val isSwipeVerb = re("^(desliza|deslizar|scroll|haz scroll|pasa|mueve)\\b").containsMatchIn(t)
        val isContentVerb = re("^(baja|bajale|sube|subele|mas|ve mas|ve|ir|muevete)( la pantalla| un poco)?( hacia| para| a la)?( (arriba|abajo|izquierda|derecha))?$").matches(t) ||
            re("^(arriba|abajo|izquierda|derecha)$").matches(t)
        if (isSwipeVerb || isContentVerb) {
            val finger: RobotAccessibilityService.Direction? = when {
                isSwipeVerb -> when (dir) {
                    "arriba" -> RobotAccessibilityService.Direction.UP
                    "abajo" -> RobotAccessibilityService.Direction.DOWN
                    "izquierda" -> RobotAccessibilityService.Direction.LEFT
                    "derecha" -> RobotAccessibilityService.Direction.RIGHT
                    else -> RobotAccessibilityService.Direction.UP
                }
                else -> {
                    // "baja" = ver más contenido de abajo = el dedo sube.
                    val d = dir ?: when {
                        t.startsWith("baja") -> "abajo"
                        t.startsWith("sube") -> "arriba"
                        else -> null
                    }
                    when (d) {
                        "abajo" -> RobotAccessibilityService.Direction.UP
                        "arriba" -> RobotAccessibilityService.Direction.DOWN
                        "izquierda" -> RobotAccessibilityService.Direction.RIGHT
                        "derecha" -> RobotAccessibilityService.Direction.LEFT
                        else -> null
                    }
                }
            }
            if (finger != null) {
                acc()?.swipe(finger)
                return true
            }
        }
        return false
    }

    // ---------------- Teléfono ----------------

    private fun tryVolume(u: Utterance): Boolean {
        val t = u.text
        if (!t.contains("volumen") && !re("^(silencio|silencia|mutea|sin sonido|quita el sonido)$").matches(t)) return false
        when {
            re("(maximo|al tope|a tope|todo)").containsMatchIn(t) -> Actions.volumePercent(ctx, 100)
            re("^(silencio|silencia|mutea|sin sonido|quita el sonido)$|(quita|silencia|mutea)( el)? volumen|volumen (a|en) cero").containsMatchIn(t) ->
                Actions.volumePercent(ctx, 0)
            re("mitad|medio").containsMatchIn(t) -> Actions.volumePercent(ctx, 50)
            re("^(sube|subir|subele|aumenta|mas)").containsMatchIn(t) -> Actions.volume(ctx, AudioManager.ADJUST_RAISE)
            re("^(baja|bajar|bajale|disminuye|reduce|menos)").containsMatchIn(t) -> Actions.volume(ctx, AudioManager.ADJUST_LOWER)
            else -> {
                // "volumen al 50" / "pon el volumen en 30"
                val idx = u.tokens.indexOfFirst { TextUtil.isNumberWord(it) }
                val n = if (idx >= 0) TextUtil.numberAt(u.tokens, idx) else null
                if (n == null) { io.say("¿Subo o bajo el volumen?"); return true }
                Actions.volumePercent(ctx, n.value.toInt())
            }
        }
        return true
    }

    private fun tryTorch(u: Utterance): Boolean {
        val t = u.text
        val isTorch = re("\\b(linterna|flash|lampara)\\b").containsMatchIn(t) ||
            re("^(prende|enciende|apaga|activa|desactiva) (la )?luz$").matches(t)
        if (!isTorch) return false
        val off = re("\\b(apaga|apagar|apagala|desactiva|quita)\\b").containsMatchIn(t)
        if (!Actions.torch(ctx, !off)) io.say("No pude usar la linterna.")
        return true
    }

    private fun tryInfo(u: Utterance): Boolean {
        val t = u.text
        val now = Calendar.getInstance()
        if (re("\\b(que hora|la hora|hora es|horas son)\\b").containsMatchIn(t) || t == "hora") {
            io.say(timeSentence(now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE)))
            return true
        }
        if (re("(que dia|que fecha|fecha de hoy|dia es hoy|a cuanto estamos|la fecha)").containsMatchIn(t)) {
            val s = SimpleDateFormat("EEEE d 'de' MMMM 'de' yyyy", es).format(Date())
            io.say("Hoy es $s.")
            return true
        }
        if (re("\\bbateria\\b|\\bcarga\\b.*\\b(tengo|queda)").containsMatchIn(t)) {
            val (pct, charging) = Actions.battery(ctx)
            io.say("Tienes $pct por ciento de batería" + if (charging) ", y se está cargando." else ".")
            return true
        }
        return false
    }

    private fun timeSentence(h24: Int, min: Int): String {
        val h12 = if (h24 % 12 == 0) 12 else h24 % 12
        val part = when (h24) {
            in 0..5 -> "de la madrugada"
            in 6..11 -> "de la mañana"
            12 -> "del mediodía"
            in 13..19 -> "de la tarde"
            else -> "de la noche"
        }
        val art = if (h12 == 1) "Es la" else "Son las"
        val m = if (min == 0) "en punto" else "y $min"
        return "$art $h12 $m $part."
    }

    // ---------------- Cuentas ----------------

    private fun tryCalc(u: Utterance): Boolean {
        val m = re("^(?:cuanto es|cuanto son|cuanto da|calcula|calculame|resuelve|cuanto seria) (.+)$").find(u.text) ?: return false
        val start = u.text.substring(0, m.groups[1]!!.range.first).count { it == ' ' }
        val result = evaluate(u.tokens.subList(start, u.tokens.size))
        if (result == null) {
            io.say("No pude hacer esa cuenta. Prueba así: cuánto es doce por tres.")
        } else if (result.isInfinite() || result.isNaN()) {
            io.say("No se puede dividir entre cero.")
        } else {
            io.say("Son ${TextUtil.formatNumber(result)}.")
        }
        return true
    }

    /** Evalúa "doce por tres mas cinco". Respeta * y / antes que + y -. */
    private fun evaluate(tokens: List<String>): Double? {
        val nums = mutableListOf<Double>()
        val ops = mutableListOf<Char>()
        var expectNumber = true
        var i = 0
        while (i < tokens.size) {
            val t = tokens[i]
            if (expectNumber) {
                if (t in setOf("el", "la", "los", "las", "de")) { i++; continue }
                val n = TextUtil.numberAt(tokens, i) ?: return null
                var value = n.value.toDouble()
                i += n.count
                // "punto cinco" / "coma cinco" para decimales
                if (i < tokens.size && (tokens[i] == "punto" || tokens[i] == "coma")) {
                    val dec = TextUtil.numberAt(tokens, i + 1)
                    if (dec != null) {
                        val digits = dec.value.toString().length
                        value += dec.value / Math.pow(10.0, digits.toDouble())
                        i += 1 + dec.count
                    }
                }
                // "20 por ciento de 300"
                if (i + 1 < tokens.size && tokens[i] == "por" && tokens[i + 1] == "ciento") {
                    value /= 100.0
                    i += 2
                    if (i < tokens.size && tokens[i] == "de") {
                        nums.add(value); ops.add('*'); i++
                        continue
                    }
                }
                nums.add(value)
                expectNumber = false
            } else {
                val op = when (t) {
                    "mas", "sumado", "suma" -> '+'
                    "menos", "restado" -> '-'
                    "por", "x", "multiplicado", "veces" -> '*'
                    "entre", "dividido", "sobre" -> '/'
                    else -> return null
                }
                i++
                // "multiplicado por", "dividido entre", "sumado a"...
                if (i < tokens.size && tokens[i] in setOf("por", "entre", "a", "para")) i++
                ops.add(op)
                expectNumber = true
            }
        }
        if (nums.isEmpty() || nums.size != ops.size + 1) return null
        // Primero * y /
        val n2 = mutableListOf(nums[0])
        val o2 = mutableListOf<Char>()
        for (k in ops.indices) {
            val b = nums[k + 1]
            when (ops[k]) {
                '*' -> n2[n2.size - 1] = n2.last() * b
                '/' -> n2[n2.size - 1] = n2.last() / b
                else -> { o2.add(ops[k]); n2.add(b) }
            }
        }
        var acc = n2[0]
        for (k in o2.indices) acc = if (o2[k] == '+') acc + n2[k + 1] else acc - n2[k + 1]
        return acc
    }

    // ---------------- Alarmas y temporizadores ----------------

    private fun tryAlarm(u: Utterance): Boolean {
        val t = u.text
        if (!re("\\balarma\\b|despiertame|levantame").containsMatchIn(t)) return false
        val tokens = u.tokens

        // "alarma en 20 minutos" / "dentro de una hora"
        val rel = re("\\b(?:en|dentro de) ").findAll(t).lastOrNull()
        if (rel != null) {
            val idx = t.substring(0, rel.range.last + 1).count { it == ' ' }
            val secs = parseDuration(tokens, idx)
            if (secs != null) {
                val c = Calendar.getInstance().apply { add(Calendar.SECOND, secs) }
                val h = c.get(Calendar.HOUR_OF_DAY)
                val mi = c.get(Calendar.MINUTE)
                if (Actions.setAlarm(ctx, h, mi)) io.say("Alarma puesta. ${timeSentence(h, mi)}")
                else io.say("No pude poner la alarma.")
                return true
            }
        }

        // "a las siete y media de la mañana"
        val at = (0 until tokens.size - 1).firstOrNull {
            tokens[it] == "a" && (tokens[it + 1] == "las" || tokens[it + 1] == "la")
        }
        val time = if (at != null) parseTime(tokens, at + 2) else {
            // "alarma 7 30"
            val first = tokens.indexOfFirst { TextUtil.isNumberWord(it) }
            if (first >= 0) parseTime(tokens, first) else null
        }
        if (time == null) {
            io.say("¿A qué hora? Por ejemplo: pon una alarma a las seis y media de la mañana.")
            return true
        }
        if (Actions.setAlarm(ctx, time.first, time.second)) {
            io.say("Alarma puesta. ${timeSentence(time.first, time.second)}")
        } else {
            io.say("No pude poner la alarma. ¿Tienes una app de reloj?")
        }
        return true
    }

    /** Devuelve (hora 0-23, minuto) */
    private fun parseTime(tokens: List<String>, start: Int): Pair<Int, Int>? {
        var i = start
        var hour: Int
        var minute = 0
        when {
            i < tokens.size && tokens[i] == "mediodia" -> { hour = 12; i++ }
            i < tokens.size && tokens[i] == "medianoche" -> { hour = 0; i++ }
            else -> {
                val h = TextUtil.numberAt(tokens, i) ?: return null
                hour = h.value.toInt()
                i += h.count
            }
        }
        if (i < tokens.size) {
            when (tokens[i]) {
                "y" -> {
                    when {
                        i + 1 < tokens.size && tokens[i + 1] == "media" -> { minute = 30; i += 2 }
                        i + 1 < tokens.size && tokens[i + 1] == "cuarto" -> { minute = 15; i += 2 }
                        else -> TextUtil.numberAt(tokens, i + 1)?.let { minute = it.value.toInt(); i += 1 + it.count }
                    }
                }
                "menos" -> {
                    val sub = when {
                        i + 1 < tokens.size && tokens[i + 1] == "cuarto" -> { i += 2; 15 }
                        else -> TextUtil.numberAt(tokens, i + 1)?.let { i += 1 + it.count; it.value.toInt() }
                    }
                    if (sub != null) {
                        minute = 60 - sub
                        hour = if (hour == 1) 12 else hour - 1
                    }
                }
                else -> TextUtil.numberAt(tokens, i)?.let {
                    if (it.value in 0..59) { minute = it.value.toInt(); i += it.count }
                }
            }
        }
        val rest = tokens.subList(minOf(i, tokens.size), tokens.size).joinToString(" ")
        when {
            re("\\b(tarde|noche|pm)\\b").containsMatchIn(rest) -> {
                if (hour in 1..11) hour += 12
                if (hour == 12 && rest.contains("noche")) hour = 0
            }
            re("\\b(manana|madrugada|am)\\b").containsMatchIn(rest) -> if (hour == 12) hour = 0
            re("\\bmediodia\\b").containsMatchIn(rest) -> if (hour in 1..3) hour += 12
        }
        if (hour !in 0..23 || minute !in 0..59) return null
        return hour to minute
    }

    /** Segundos a partir de "5 minutos", "una hora y media", "media hora", "30 segundos"... */
    private fun parseDuration(tokens: List<String>, start: Int): Int? {
        var total = 0
        var i = start
        while (i < tokens.size) {
            val t = tokens[i]
            if (t == "media" && i + 1 < tokens.size && tokens[i + 1].startsWith("hora")) { total += 1800; i += 2; continue }
            if (t == "medio" && i + 1 < tokens.size && tokens[i + 1].startsWith("minuto")) { total += 30; i += 2; continue }
            val n = TextUtil.numberAt(tokens, i)
            if (n == null) { i++; continue }
            val unitIdx = i + n.count
            if (unitIdx >= tokens.size) break
            val unit = tokens[unitIdx]
            val mult = when {
                unit.startsWith("hora") -> 3600
                unit.startsWith("minuto") || unit == "min" -> 60
                unit.startsWith("segundo") || unit == "seg" -> 1
                else -> 0
            }
            if (mult == 0) { i = unitIdx; continue }
            total += (n.value * mult).toInt()
            i = unitIdx + 1
            if (i + 1 < tokens.size && tokens[i] == "y" && tokens[i + 1] == "media") {
                total += mult / 2
                i += 2
            }
        }
        return if (total > 0) total else null
    }

    private fun describeDuration(secs: Int): String {
        val h = secs / 3600
        val m = (secs % 3600) / 60
        val s = secs % 60
        val parts = mutableListOf<String>()
        if (h > 0) parts.add(if (h == 1) "1 hora" else "$h horas")
        if (m > 0) parts.add(if (m == 1) "1 minuto" else "$m minutos")
        if (s > 0) parts.add(if (s == 1) "1 segundo" else "$s segundos")
        return parts.joinToString(" y ")
    }

    private fun tryTimer(u: Utterance): Boolean {
        val t = u.text
        if (!re("\\b(temporizador|cronometro|cuenta regresiva|timer)\\b|^avisame en\\b").containsMatchIn(t)) return false
        val secs = parseDuration(u.tokens, 0)
        if (secs == null) {
            io.say("¿De cuánto tiempo? Por ejemplo: temporizador de cinco minutos.")
            return true
        }
        if (Actions.setTimer(ctx, secs)) io.say("Temporizador de ${describeDuration(secs)}.")
        else io.say("No pude poner el temporizador.")
        return true
    }

    // ---------------- Llamar ----------------

    private fun tryCall(u: Utterance): Boolean {
        val m = re("^(?:llama|llamar|llamale|llamame a|marca|marcale|marcar|telefonea)(?: a| al)? (.+)$").find(u.text) ?: return false
        val range = m.groups[1]!!.range
        val target = u.originalOf(range)
        val start = u.text.substring(0, range.first).count { it == ' ' }
        val digits = TextUtil.digitsFrom(u.tokens.subList(start, u.tokens.size))
        if (digits != null) {
            io.say("Llamando al $digits.")
            handler.postDelayed({ Actions.call(ctx, digits) }, 1500)
            return true
        }
        if (!Actions.has(ctx, Manifest.permission.READ_CONTACTS)) {
            io.say("Necesito permiso para ver tus contactos. Ábreme y dámelo.")
            return true
        }
        val c = Actions.findContact(ctx, target)
        if (c == null) {
            io.say("No encontré a $target en tus contactos.")
            return true
        }
        io.say("Llamando a ${c.name}.")
        handler.postDelayed({ Actions.call(ctx, c.number) }, 1500)
        return true
    }

    // ---------------- Apps, búsquedas y preguntas ----------------

    private fun tryYoutube(u: Utterance): Boolean {
        val m = re("^(?:pon|reproduce|busca|ponme)(?: la cancion| la musica de| musica de| el video de| el video| videos de)? (.+?) en (?:youtube|yutub|you tube)$").find(u.text)
            ?: return false
        val q = u.originalOf(m.groups[1]!!.range)
        io.say("Buscando $q en YouTube.")
        Actions.youtubeSearch(ctx, q)
        return true
    }

    private fun tryOpen(u: Utterance): Boolean {
        val m = re("^(?:abre|abrir|abra|abreme|inicia|iniciar|ejecuta|lanza|entra a|entra en|ve a|vamos a|muestrame)(?: la| el)?(?: app| aplicacion)?(?: de)? (.+)$")
            .find(u.text) ?: return false
        val name = u.originalOf(m.groups[1]!!.range)
        val app = Actions.findApp(ctx, name)
        if (app == null) {
            io.say("No encontré la app $name.")
            return true
        }
        if (!Actions.openApp(ctx, app)) io.say("No pude abrir ${app.label}.")
        return true
    }

    private fun trySearch(u: Utterance): Boolean {
        val m = re("^(?:busca|buscar|buscame|googlea|investiga)(?: en google| en internet)?(?: sobre| acerca de| que es)? (.+)$")
            .find(u.text) ?: return false
        val q = u.originalOf(m.groups[1]!!.range)
        io.say("Buscando $q.")
        Actions.webSearch(ctx, q)
        return true
    }

    private fun tryQuestion(u: Utterance): Boolean {
        if (!re("^(que|quien|quienes|como|cuando|donde|por que|porque|cual|cuales|cuanto|cuantos|cuanta|cuantas|sabes|dime)\\b").containsMatchIn(u.text)) return false
        io.say("Lo busco en internet.")
        Actions.webSearch(ctx, u.raw)
        return true
    }
}
