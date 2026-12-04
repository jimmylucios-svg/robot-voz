package com.robotvoz

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.telephony.SmsManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import java.util.Locale

/** Acciones concretas que el robot hace en el teléfono. */
object Actions {
    private const val TAG = "Actions"

    data class App(val label: String, val pkg: String)
    data class Contact(val name: String, val number: String)

    fun has(ctx: Context, permission: String) =
        ContextCompat.checkSelfPermission(ctx, permission) == PackageManager.PERMISSION_GRANTED

    /** Abre una actividad. Usa el servicio de accesibilidad si está activo (Android lo permite en segundo plano). */
    fun launch(ctx: Context, intent: Intent): Boolean {
        val c: Context = RobotAccessibilityService.instance ?: ctx
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            c.startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            false
        } catch (e: SecurityException) {
            Log.w(TAG, "launch", e)
            false
        }
    }

    // ---------------- Apps ----------------

    private var appCache: List<App>? = null

    fun apps(ctx: Context, refresh: Boolean = false): List<App> {
        val cached = appCache
        if (cached != null && !refresh) return cached
        val pm = ctx.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val list = pm.queryIntentActivities(main, 0)
            .map { App(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .filter { it.pkg != ctx.packageName }
            .distinctBy { it.pkg }
        appCache = list
        return list
    }

    private val APP_ALIASES = mapOf(
        "guasap" to listOf("whatsapp"), "wasap" to listOf("whatsapp"), "whatsap" to listOf("whatsapp"),
        "watsap" to listOf("whatsapp"), "guatsap" to listOf("whatsapp"), "wasa" to listOf("whatsapp"),
        "yutub" to listOf("youtube"), "you tube" to listOf("youtube"), "yutu" to listOf("youtube"),
        "feisbuk" to listOf("facebook"), "feisbu" to listOf("facebook"), "face" to listOf("facebook"),
        "tik tok" to listOf("tiktok"), "tiktok" to listOf("tiktok"),
        "ajustes" to listOf("ajustes", "configuracion", "settings"),
        "configuracion" to listOf("configuracion", "ajustes", "settings"),
        "camara" to listOf("camara", "camera"),
        "galeria" to listOf("galeria", "fotos", "gallery", "photos"),
        "fotos" to listOf("fotos", "galeria", "photos", "gallery"),
        "mensajes" to listOf("mensajes", "messages"),
        "telefono" to listOf("telefono", "phone"),
        "calculadora" to listOf("calculadora", "calculator"),
        "reloj" to listOf("reloj", "clock"),
        "calendario" to listOf("calendario", "calendar"),
        "musica" to listOf("musica", "music", "spotify"),
        "mapas" to listOf("maps", "mapas"),
        "correo" to listOf("gmail", "correo", "email"),
        "navegador" to listOf("chrome", "navegador", "internet"),
        "tienda" to listOf("play store", "galaxy store"),
        "play store" to listOf("play store"),
        "contactos" to listOf("contactos", "contacts")
    )

    fun findApp(ctx: Context, query: String): App? {
        val q = TextUtil.norm(query)
        val candidates = APP_ALIASES[q] ?: listOf(q)
        fun search(list: List<App>): App? {
            var best: App? = null
            var bestScore = 0.0
            for (c in candidates) for (a in list) {
                val s = TextUtil.matchScore(c, a.label)
                if (s > bestScore) { bestScore = s; best = a }
            }
            return if (bestScore >= 0.7) best else null
        }
        return search(apps(ctx)) ?: search(apps(ctx, refresh = true))
    }

    fun openApp(ctx: Context, app: App): Boolean {
        val i = ctx.packageManager.getLaunchIntentForPackage(app.pkg) ?: return false
        return launch(ctx, i)
    }

    // ---------------- Contactos ----------------

    fun findContact(ctx: Context, query: String): Contact? {
        if (!has(ctx, Manifest.permission.READ_CONTACTS)) return null
        val list = mutableListOf<Contact>()
        val proj = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI, proj, null, null, null
        )?.use { c ->
            val ni = c.getColumnIndex(proj[0])
            val pi = c.getColumnIndex(proj[1])
            while (c.moveToNext()) {
                val name = c.getString(ni) ?: continue
                val num = c.getString(pi) ?: continue
                list.add(Contact(name, num))
            }
        }
        return TextUtil.bestMatch(query, list, 0.72) { it.name }
    }

    // ---------------- Llamadas y mensajes ----------------

    fun call(ctx: Context, number: String): Boolean {
        val uri = Uri.parse("tel:" + Uri.encode(number))
        val action = if (has(ctx, Manifest.permission.CALL_PHONE)) Intent.ACTION_CALL else Intent.ACTION_DIAL
        return launch(ctx, Intent(action, uri))
    }

    fun sendSms(ctx: Context, number: String, body: String): Boolean {
        if (!has(ctx, Manifest.permission.SEND_SMS)) return false
        return try {
            val sms: SmsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ctx.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            }
            val parts = sms.divideMessage(body)
            sms.sendMultipartTextMessage(number, null, parts, null, null)
            true
        } catch (e: Exception) {
            Log.e(TAG, "sms", e)
            false
        }
    }

    fun whatsappPackage(ctx: Context): String? =
        listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull {
            try {
                ctx.packageManager.getPackageInfo(it, 0); true
            } catch (e: PackageManager.NameNotFoundException) {
                false
            }
        }

    /** Convierte un número de la agenda al formato internacional que pide WhatsApp. */
    fun whatsappNumber(raw: String, countryCode: String): String {
        val trimmed = raw.trim()
        var d = trimmed.filter { it.isDigit() }
        if (trimmed.startsWith("+")) return d
        if (d.startsWith("00")) return d.drop(2)
        if (d.startsWith("0")) d = d.drop(1)
        return if (d.length <= 10 && countryCode.isNotEmpty()) countryCode + d else d
    }

    /** Abre el chat con el texto escrito. Devuelve el paquete de WhatsApp usado o null. */
    fun openWhatsAppChat(ctx: Context, number: String, body: String): String? {
        val pkg = whatsappPackage(ctx) ?: return null
        val uri = Uri.parse("https://api.whatsapp.com/send?phone=$number&text=" + Uri.encode(body))
        val ok = launch(ctx, Intent(Intent.ACTION_VIEW, uri).setPackage(pkg))
        return if (ok) pkg else null
    }

    // ---------------- Reloj ----------------

    fun setAlarm(ctx: Context, hour: Int, minute: Int): Boolean =
        launch(
            ctx, Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, hour)
                .putExtra(AlarmClock.EXTRA_MINUTES, minute)
                .putExtra(AlarmClock.EXTRA_MESSAGE, "Robot de voz")
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        )

    fun setTimer(ctx: Context, seconds: Int): Boolean =
        launch(
            ctx, Intent(AlarmClock.ACTION_SET_TIMER)
                .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                .putExtra(AlarmClock.EXTRA_MESSAGE, "Robot de voz")
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        )

    // ---------------- Dispositivo ----------------

    fun torch(ctx: Context, on: Boolean): Boolean {
        return try {
            val cm = ctx.getSystemService(CameraManager::class.java)
            val id = cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return false
            cm.setTorchMode(id, on)
            true
        } catch (e: Exception) {
            Log.w(TAG, "torch", e)
            false
        }
    }

    fun volume(ctx: Context, direction: Int, steps: Int = 2) {
        val am = ctx.getSystemService(AudioManager::class.java)
        repeat(steps) {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
        }
    }

    fun volumePercent(ctx: Context, percent: Int) {
        val am = ctx.getSystemService(AudioManager::class.java)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val v = (max * percent.coerceIn(0, 100) + 50) / 100
        am.setStreamVolume(AudioManager.STREAM_MUSIC, v, AudioManager.FLAG_SHOW_UI)
    }

    fun battery(ctx: Context): Pair<Int, Boolean> {
        val bm = ctx.getSystemService(BatteryManager::class.java)
        return bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) to bm.isCharging
    }

    fun webSearch(ctx: Context, query: String): Boolean =
        launch(ctx, Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(query))))

    fun youtubeSearch(ctx: Context, query: String): Boolean =
        launch(
            ctx, Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(query))
            )
        )

    // ---------------- Traducción ----------------

    /** idioma (sin tildes) -> (código, nombre para decir) */
    val LANGUAGES: Map<String, Pair<String, String>> = linkedMapOf(
        "ingles" to ("en" to "inglés"), "frances" to ("fr" to "francés"),
        "portugues" to ("pt" to "portugués"), "italiano" to ("it" to "italiano"),
        "aleman" to ("de" to "alemán"), "japones" to ("ja" to "japonés"),
        "chino" to ("zh" to "chino"), "coreano" to ("ko" to "coreano"),
        "ruso" to ("ru" to "ruso"), "arabe" to ("ar" to "árabe"),
        "holandes" to ("nl" to "neerlandés"), "catalan" to ("ca" to "catalán"),
        "griego" to ("el" to "griego"), "turco" to ("tr" to "turco"),
        "polaco" to ("pl" to "polaco"), "sueco" to ("sv" to "sueco"),
        "hindi" to ("hi" to "hindi"), "ucraniano" to ("uk" to "ucraniano")
    )

    fun translate(io: RobotIO, text: String, languageKey: String) {
        val (code, name) = LANGUAGES[languageKey] ?: run {
            io.say("No conozco ese idioma.")
            return
        }
        val target = TranslateLanguage.fromLanguageTag(code)
        if (target == null) {
            io.say("No puedo traducir al $name.")
            return
        }
        val translator = Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.SPANISH)
                .setTargetLanguage(target)
                .build()
        )
        RemoteModelManager.getInstance()
            .isModelDownloaded(TranslateRemoteModel.Builder(target).build())
            .addOnSuccessListener { downloaded ->
                if (!downloaded) io.say("Descargo el $name por única vez, dame un momento.")
            }
        translator.downloadModelIfNeeded(DownloadConditions.Builder().build())
            .addOnSuccessListener {
                translator.translate(text)
                    .addOnSuccessListener { result ->
                        io.show("En $name: $result")
                        io.say(result, Locale.forLanguageTag(code))
                        translator.close()
                    }
                    .addOnFailureListener {
                        io.say("No pude traducirlo.")
                        translator.close()
                    }
            }
            .addOnFailureListener {
                io.say("No pude descargar el $name. Revisa tu conexión a internet.")
                translator.close()
            }
    }
}
