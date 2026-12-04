package com.robotvoz

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat

/** Pantalla de configuración: permisos, descarga de la voz y botón para activar el robot. */
class MainActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_AUTOSTART = "autostart"
        private const val REQ_BASIC = 1
        private const val REQ_PHONE = 2
    }

    private val refreshers = mutableListOf<() -> Unit>()
    private var downloadStatus: String? = null
    private var downloading = false
    private lateinit var mainButton: Button
    private lateinit var testButton: Button
    private lateinit var stateText: TextView

    private val basicPerms: Array<String>
        get() = if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        } else arrayOf(Manifest.permission.RECORD_AUDIO)

    private val phonePerms = arrayOf(
        Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE, Manifest.permission.SEND_SMS
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        RobotService.ensureChannels(this)
        setContentView(buildUi())
        handleAutostart(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleAutostart(intent)
    }

    override fun onResume() {
        super.onResume()
        refresh()
        // El estado del servicio puede tardar un instante en actualizarse.
        mainButton.postDelayed({ refresh() }, 800)
    }

    private fun handleAutostart(i: Intent?) {
        if (i != null && i.getBooleanExtra(EXTRA_AUTOSTART, false)) {
            i.removeExtra(EXTRA_AUTOSTART)
            if (RobotService.start(this)) {
                Toast.makeText(this, "Robot activado", Toast.LENGTH_SHORT).show()
                moveTaskToBack(true)
            }
        }
    }

    // ---------------- Estado ----------------

    private fun has(p: String) = Actions.has(this, p)
    private fun basicOk() = has(Manifest.permission.RECORD_AUDIO)
    private fun phoneOk() = phonePerms.all { has(it) }
    private fun batteryOk() = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
    private fun overlayOk() = Settings.canDrawOverlays(this)

    private fun refresh() {
        refreshers.forEach { it() }
        val ready = ModelManager.isReady(this) && basicOk()
        val on = RobotService.running
        mainButton.isEnabled = ready
        mainButton.text = if (on) "Detener robot" else "Activar robot"
        testButton.isEnabled = on
        stateText.text = when {
            !ModelManager.isReady(this) -> "Primero descarga la voz en español (paso 1)."
            !basicOk() -> "Falta el permiso del micrófono (paso 2)."
            on -> "🟢 El robot está escuchando. Di \"Oye ${Prefs.wakeWord(this)}\" aunque la app esté cerrada."
            else -> "⚪ El robot está apagado."
        }
    }

    // ---------------- Acciones de los pasos ----------------

    private fun downloadModel() {
        if (downloading) return
        downloading = true
        downloadStatus = "Conectando…"
        refresh()
        Thread {
            try {
                ModelManager.download(this) { pct ->
                    runOnUiThread { downloadStatus = "Descargando… $pct %"; refresh() }
                }
                runOnUiThread {
                    downloading = false
                    downloadStatus = null
                    Toast.makeText(this, "Voz descargada", Toast.LENGTH_SHORT).show()
                    refresh()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    downloading = false
                    downloadStatus = "Error al descargar: ${e.message}. Revisa tu internet e inténtalo de nuevo."
                    refresh()
                }
            }
        }.start()
    }

    private fun askPerms(perms: Array<String>, code: Int) {
        val missing = perms.filter { !has(it) }
        if (missing.isEmpty()) return
        ActivityCompat.requestPermissions(this, missing.toTypedArray(), code)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
        val deniedForever = permissions.indices.any {
            grantResults.getOrNull(it) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
                !ActivityCompat.shouldShowRequestPermissionRationale(this, permissions[it])
        }
        if (deniedForever) {
            Toast.makeText(this, "Actívalo en Permisos y vuelve aquí.", Toast.LENGTH_LONG).show()
            VendorSettings.openAppDetails(this)
        }
    }

    @SuppressLint("BatteryLife")
    private fun askBattery() {
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            )
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun askOverlay() {
        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
    }

    private fun toggleRobot() {
        if (RobotService.running) {
            RobotService.stop(this)
        } else {
            Prefs.setEnabled(this, true)
            if (!RobotService.start(this)) {
                Toast.makeText(this, "No se pudo activar. Revisa los pasos 1 y 2.", Toast.LENGTH_LONG).show()
            }
        }
        mainButton.postDelayed({ refresh() }, 600)
    }

    // ---------------- Interfaz ----------------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(40))
        }

        col.addView(TextView(this).apply {
            text = "🤖 Robot de Voz"
            textSize = 26f
            setTypeface(typeface, Typeface.BOLD)
        })
        stateText = TextView(this).apply {
            textSize = 16f
            setPadding(0, dp(8), 0, dp(8))
        }
        col.addView(stateText)

        mainButton = Button(this).apply {
            textSize = 18f
            setOnClickListener { toggleRobot() }
        }
        col.addView(mainButton, LinearLayout.LayoutParams(-1, dp(60)))
        testButton = Button(this).apply {
            text = "Hablarle ahora (sin decir \"Oye robot\")"
            setOnClickListener { RobotService.talk(this@MainActivity) }
        }
        col.addView(testButton)

        col.addView(header("Configuración (una sola vez)"))

        col.addView(step(
            "1. Voz en español",
            { downloadStatus ?: "Descarga el reconocimiento de voz (unos 40 MB). Después funciona sin internet." },
            "Descargar", { ModelManager.isReady(this) }, { downloadModel() }
        ))
        col.addView(step(
            "2. Micrófono y notificaciones",
            { "Para escucharte y mostrar el aviso fijo que mantiene vivo al robot." },
            "Dar permiso", { basicOk() }, { askPerms(basicPerms, REQ_BASIC) }
        ))
        col.addView(step(
            "3. Contactos, llamadas y SMS",
            { "Para \"llama a Juan\" o \"dile a mamá que llego tarde\"." },
            "Dar permiso", { phoneOk() }, { askPerms(phonePerms, REQ_PHONE) }
        ))
        col.addView(step(
            "4. Control de apps (muy importante)",
            {
                "Busca \"Robot de Voz\" en Accesibilidad y actívalo. Sirve para tocar, escribir y deslizar, " +
                    "enviar WhatsApp solo y abrir apps con la pantalla apagada.\n\n" +
                    "Si aparece \"Ajuste restringido\", toca el segundo botón → menú ⋮ arriba a la derecha → " +
                    "\"Permitir ajustes restringidos\", y vuelve a intentarlo."
            },
            "Abrir Accesibilidad", { RobotAccessibilityService.isEnabled(this) },
            { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
            secondText = "Info de la app", secondAction = { VendorSettings.openAppDetails(this) }
        ))
        col.addView(step(
            "5. Batería sin restricciones",
            { "Evita que Android apague al robot para ahorrar batería." },
            "Permitir", { batteryOk() }, { askBattery() }
        ))
        col.addView(step(
            "6. Mostrar sobre otras apps",
            { "Ayuda a abrir apps cuando el robot está en segundo plano." },
            "Permitir", { overlayOk() }, { askOverlay() }
        ))
        col.addView(step(
            "7. Inicio automático (${VendorSettings.brand})",
            {
                "En Xiaomi, Huawei, Honor, Oppo, Realme, Vivo, OnePlus y Asus: activa \"Inicio automático\" " +
                    "o \"Ejecutar en segundo plano\" para Robot de Voz. En Samsung: Batería → \"Sin restricciones\". " +
                    "Si no ves la opción, en Info de la app → Batería elige \"Sin restricciones\"."
            },
            "Abrir ajustes", null, { VendorSettings.openAutostart(this) }
        ))

        col.addView(header("Preferencias"))
        val wake = EditText(this).apply {
            setText(Prefs.wakeWord(this@MainActivity))
            hint = "robot"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val cc = EditText(this).apply {
            setText(Prefs.countryCode(this@MainActivity))
            hint = "51"
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        col.addView(label("Palabra para llamarlo (dirás \"Oye …\"). Mejor una palabra corta y clara:"))
        col.addView(wake)
        col.addView(label("Código de país para WhatsApp (Perú 51, México 52, Colombia 57, España 34…):"))
        col.addView(cc)
        col.addView(Button(this).apply {
            text = "Guardar preferencias"
            setOnClickListener {
                Prefs.setWakeWord(this@MainActivity, wake.text.toString())
                Prefs.setCountryCode(this@MainActivity, cc.text.toString())
                Toast.makeText(this@MainActivity, "Guardado", Toast.LENGTH_SHORT).show()
                refresh()
            }
        })

        col.addView(header("Qué puedes decirle"))
        col.addView(label(EXAMPLES))

        return ScrollView(this).apply { addView(col) }
    }

    private fun header(t: String) = TextView(this).apply {
        text = t
        textSize = 19f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(24), 0, dp(8))
    }

    private fun label(t: String) = TextView(this).apply {
        text = t
        textSize = 15f
        setPadding(0, dp(8), 0, dp(4))
    }

    private fun step(
        title: String,
        desc: () -> String,
        buttonText: String,
        isDone: (() -> Boolean)?,
        action: () -> Unit,
        secondText: String? = null,
        secondAction: (() -> Unit)? = null
    ): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.parseColor("#552E6BE6"))
            }
        }
        val titleView = TextView(this).apply {
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
        }
        val descView = TextView(this).apply {
            textSize = 14f
            setPadding(0, dp(4), 0, dp(8))
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val button = Button(this).apply {
            text = buttonText
            setOnClickListener { action() }
        }
        if (secondText != null && secondAction != null) {
            row.addView(Button(this).apply {
                text = secondText
                setOnClickListener { secondAction() }
            })
        }
        row.addView(button)
        card.addView(titleView)
        card.addView(descView)
        card.addView(row)

        refreshers.add {
            val done = isDone?.invoke()
            val icon = when (done) {
                true -> "✅ "
                false -> "⬜ "
                null -> "• "
            }
            titleView.text = icon + title
            descView.text = desc()
            button.isEnabled = done != true
            button.text = if (done == true) "Listo" else buttonText
        }

        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, dp(6))
            addView(card)
        }
        return wrapper
    }

    private val EXAMPLES = """
        Siempre empieza con "Oye robot…" (o di "Oye robot", espera el pitido y luego la orden).

        📱 Apps y teléfono
        • abre WhatsApp / abre la cámara / ve a ajustes
        • pon una alarma a las seis y media de la mañana
        • alarma en veinte minutos
        • temporizador de cinco minutos
        • enciende la linterna / apaga la linterna
        • sube el volumen / baja el volumen / silencio / volumen al máximo
        • qué hora es / qué día es hoy / cuánta batería tengo

        💬 Llamadas y mensajes (te pide confirmar con "sí")
        • llama a mamá
        • dile a Juan que llego en diez minutos  (WhatsApp)
        • manda un WhatsApp a Ana diciendo feliz cumpleaños
        • envía un SMS a papá que ya llegué

        🖐 Controlar la pantalla
        • toca enviar / toca configuración
        • escribe hola cómo estás
        • baja / sube / desliza a la izquierda
        • atrás / inicio / recientes / notificaciones
        • captura de pantalla / bloquea la pantalla

        🌎 Traducir
        • traduce al inglés dónde está el baño
        • cómo se dice gracias en japonés

        🔎 Cuentas y preguntas
        • cuánto es doce por tres más cinco
        • cuánto es el veinte por ciento de trescientos
        • busca recetas de ceviche / pon salsa en YouTube
        • cualquier otra pregunta (quién, qué, cómo…) se busca en Google

        ⏹ Otros
        • ayuda / gracias / apágate
    """.trimIndent()
}
