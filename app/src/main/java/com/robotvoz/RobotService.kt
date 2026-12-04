package com.robotvoz

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.util.Locale

/** Lo que el procesador de comandos puede pedirle al robot. */
interface RobotIO {
    val context: Context
    fun say(text: String, locale: Locale? = null)
    fun show(text: String)
    fun confirm(question: String, action: () -> Unit)
    fun expectCommand()
    fun stopRobot()
}

/**
 * Servicio en primer plano que escucha todo el tiempo (sin internet) y reacciona
 * cuando oye la palabra clave.
 */
class RobotService : Service(), RecognitionListener, RobotIO {

    companion object {
        private const val TAG = "RobotService"
        const val ACTION_STOP = "com.robotvoz.STOP"
        const val ACTION_TALK = "com.robotvoz.TALK"
        private const val CHANNEL_RUN = "robot_activo"
        private const val CHANNEL_ALERT = "robot_avisos"
        private const val NOTIF_RUN = 1
        private const val NOTIF_TAP = 2
        private const val COMMAND_WINDOW_MS = 8000L
        private const val CONFIRM_WINDOW_MS = 20000L

        @Volatile
        var running = false
            private set

        fun hasMic(ctx: Context) =
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED

        /** Intenta arrancar el robot. Si Android no lo permite ahora, deja una notificación para tocar. */
        fun start(ctx: Context): Boolean {
            if (!hasMic(ctx) || !ModelManager.isReady(ctx)) return false
            return try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, RobotService::class.java))
                true
            } catch (e: Exception) {
                Log.w(TAG, "No se pudo iniciar en segundo plano", e)
                notifyTapToStart(ctx)
                false
            }
        }

        fun stop(ctx: Context) {
            Prefs.setEnabled(ctx, false)
            ctx.stopService(Intent(ctx, RobotService::class.java))
        }

        fun talk(ctx: Context) {
            try {
                ctx.startService(Intent(ctx, RobotService::class.java).setAction(ACTION_TALK))
            } catch (e: Exception) {
                Log.w(TAG, "talk", e)
            }
        }

        fun ensureChannels(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_RUN, "Robot activo", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Aviso fijo mientras el robot escucha"
                    setShowBadge(false)
                }
            )
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ALERT, "Avisos del robot", NotificationManager.IMPORTANCE_HIGH)
            )
        }

        fun notifyTapToStart(ctx: Context) {
            ensureChannels(ctx)
            val pi = PendingIntent.getActivity(
                ctx, 10,
                Intent(ctx, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_AUTOSTART, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val n = NotificationCompat.Builder(ctx, CHANNEL_ALERT)
                .setSmallIcon(R.drawable.ic_stat_robot)
                .setContentTitle("Toca para activar el robot")
                .setContentText("Android no dejó que el robot se encendiera solo.")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            try {
                ctx.getSystemService(NotificationManager::class.java).notify(NOTIF_TAP, n)
            } catch (e: SecurityException) {
                Log.w(TAG, "Sin permiso de notificaciones", e)
            }
        }
    }

    private enum class Mode { IDLE, COMMAND, CONFIRM }

    private val handler = Handler(Looper.getMainLooper())
    private var mode = Mode.IDLE
    private var model: Model? = null
    private var speech: SpeechService? = null
    private var loading = false
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val spanish: Locale by lazy {
        if (Locale.getDefault().language == "es") Locale.getDefault() else Locale("es", "US")
    }
    private var pendingUtterances = 0
    private var utteranceCounter = 0
    private var pendingConfirm: (() -> Unit)? = null
    private var tone: ToneGenerator? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private lateinit var processor: CommandProcessor
    private var statusLine = "Di \"Oye robot\" y luego lo que quieres."

    private val modeTimeout = Runnable {
        if (mode == Mode.CONFIRM) {
            pendingConfirm = null
            say("No escuché respuesta. Lo cancelé.")
        }
        mode = Mode.IDLE
        updateNotification(statusIdle())
    }

    override val context: Context get() = this

    // ---------------- Ciclo de vida ----------------

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
        processor = CommandProcessor(this)
        tts = TextToSpeech(this) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) {
                tts?.language = spanish
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) { handler.post { utteranceFinished() } }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { handler.post { utteranceFinished() } }
                    override fun onError(utteranceId: String?, errorCode: Int) { handler.post { utteranceFinished() } }
                })
            }
        }
        try {
            tone = ToneGenerator(AudioManager.STREAM_MUSIC, 70)
        } catch (e: RuntimeException) {
            tone = null
        }
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RobotVoz:escucha").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Prefs.setEnabled(this, false)
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!goForeground()) {
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        Prefs.setEnabled(this, true)
        if (speech == null && !loading) loadModelAndListen()
        if (intent?.action == ACTION_TALK) expectCommand()
        return START_STICKY
    }

    private fun goForeground(): Boolean {
        if (!hasMic(this)) return false
        return try {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else 0
            ServiceCompat.startForeground(this, NOTIF_RUN, buildNotification(statusLine), type)
            getSystemService(NotificationManager::class.java).cancel(NOTIF_TAP)
            true
        } catch (e: Exception) {
            Log.w(TAG, "startForeground falló", e)
            notifyTapToStart(this)
            false
        }
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacksAndMessages(null)
        try { speech?.stop(); speech?.shutdown() } catch (_: Exception) {}
        speech = null
        try { model?.close() } catch (_: Exception) {}
        model = null
        tts?.shutdown()
        tts = null
        tone?.release()
        try { wakeLock?.release() } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---------------- Reconocimiento de voz ----------------

    private fun loadModelAndListen() {
        if (!ModelManager.isReady(this)) {
            updateNotification("Falta descargar la voz en español. Abre la app.")
            return
        }
        loading = true
        updateNotification("Preparando el oído del robot…")
        val path = ModelManager.dir(this).absolutePath
        Thread {
            try {
                val m = Model(path)
                handler.post {
                    loading = false
                    if (!running) { m.close(); return@post }
                    model = m
                    startRecognizer()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error cargando modelo", e)
                handler.post {
                    loading = false
                    updateNotification("No se pudo cargar la voz. Vuelve a descargarla desde la app.")
                }
            }
        }.start()
    }

    private fun startRecognizer() {
        val m = model ?: return
        try {
            val rec = Recognizer(m, 16000.0f)
            speech = SpeechService(rec, 16000.0f).also { it.startListening(this) }
            updateNotification(statusIdle())
        } catch (e: Exception) {
            Log.e(TAG, "No se pudo abrir el micrófono", e)
            updateNotification("No pude usar el micrófono. Reintentando…")
            handler.postDelayed({ if (running && speech == null) startRecognizer() }, 5000)
        }
    }

    private fun restartRecognizer() {
        try { speech?.stop(); speech?.shutdown() } catch (_: Exception) {}
        speech = null
        handler.postDelayed({ if (running && speech == null) startRecognizer() }, 2000)
    }

    override fun onPartialResult(hypothesis: String?) {}

    override fun onResult(hypothesis: String?) {
        val text = try {
            JSONObject(hypothesis ?: return).optString("text")
        } catch (e: Exception) {
            ""
        }
        if (text.isNotBlank()) heard(text)
    }

    override fun onFinalResult(hypothesis: String?) {}

    override fun onError(exception: Exception?) {
        Log.e(TAG, "Error de reconocimiento", exception)
        updateNotification("El micrófono falló, reintentando…")
        restartRecognizer()
    }

    override fun onTimeout() {
        restartRecognizer()
    }

    private fun heard(raw: String) {
        val u = Utterance(raw)
        if (u.isEmpty) return
        when (mode) {
            Mode.CONFIRM -> {
                handler.removeCallbacks(modeTimeout)
                mode = Mode.IDLE
                val action = pendingConfirm
                pendingConfirm = null
                when {
                    TextUtil.isNo(u.tokens) -> say("De acuerdo, cancelado.")
                    TextUtil.isYes(u.tokens) -> action?.invoke()
                    else -> say("No te entendí, así que lo cancelé.")
                }
            }
            Mode.COMMAND -> {
                handler.removeCallbacks(modeTimeout)
                mode = Mode.IDLE
                val w = wakeIndex(u)
                run(if (w >= 0) u.slice(w + 1) else u)
            }
            Mode.IDLE -> {
                val w = wakeIndex(u)
                if (w < 0) return
                val rest = u.slice(w + 1)
                if (rest.isEmpty) expectCommand() else run(rest)
            }
        }
    }

    /** Índice de la última palabra de la palabra clave dentro de la frase, o -1. */
    private fun wakeIndex(u: Utterance): Int {
        val wake = TextUtil.norm(Prefs.wakeWord(this)).split(" ").filter { it.isNotEmpty() }
        if (wake.isEmpty()) return -1
        val last = wake.last()
        for (i in u.tokens.indices) {
            val t = u.tokens[i]
            val ok = t == last || (last.length >= 4 && TextUtil.similarity(t, last) >= 0.8)
            if (ok) return i
        }
        return -1
    }

    private fun run(u: Utterance) {
        updateNotification("Tú: ${u.raw}")
        processor.handle(u)
    }

    private fun statusIdle() = "Escuchando. Di \"Oye ${Prefs.wakeWord(this)}\" y lo que quieres."

    // ---------------- RobotIO ----------------

    override fun say(text: String, locale: Locale?) {
        updateNotification("Robot: $text")
        val engine = tts
        if (!ttsReady || engine == null) return
        val lang = locale ?: spanish
        val res = engine.setLanguage(lang)
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
            engine.language = spanish
        }
        pendingUtterances++
        speech?.setPause(true)
        utteranceCounter++
        engine.speak(text, TextToSpeech.QUEUE_ADD, null, "u$utteranceCounter")
    }

    private fun utteranceFinished() {
        pendingUtterances = (pendingUtterances - 1).coerceAtLeast(0)
        if (pendingUtterances == 0) speech?.setPause(false)
    }

    override fun show(text: String) {
        updateNotification(text)
    }

    override fun confirm(question: String, action: () -> Unit) {
        pendingConfirm = action
        mode = Mode.CONFIRM
        say(question)
        handler.removeCallbacks(modeTimeout)
        handler.postDelayed(modeTimeout, CONFIRM_WINDOW_MS)
    }

    override fun expectCommand() {
        mode = Mode.COMMAND
        try { tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 150) } catch (_: Exception) {}
        updateNotification("Te escucho…")
        handler.removeCallbacks(modeTimeout)
        handler.postDelayed(modeTimeout, COMMAND_WINDOW_MS)
    }

    override fun stopRobot() {
        handler.postDelayed({ stop(this) }, 2500)
    }

    // ---------------- Notificación ----------------

    private fun buildNotification(line: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val talk = PendingIntent.getService(
            this, 1, Intent(this, RobotService::class.java).setAction(ACTION_TALK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 2, Intent(this, RobotService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_RUN)
            .setSmallIcon(R.drawable.ic_stat_robot)
            .setContentTitle("Robot de voz activo")
            .setContentText(line)
            .setStyle(NotificationCompat.BigTextStyle().bigText(line))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, "Hablar", talk)
            .addAction(0, "Detener", stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun updateNotification(line: String) {
        statusLine = line
        if (!running) return
        try {
            getSystemService(NotificationManager::class.java).notify(NOTIF_RUN, buildNotification(line))
        } catch (e: SecurityException) {
            // Sin permiso de notificaciones: el robot sigue funcionando igual.
        }
    }
}
