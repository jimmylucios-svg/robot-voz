package com.robotvoz

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Permite al robot tocar, escribir y deslizar en otras apps.
 * Además, mientras está activo, Android deja que el robot abra apps desde segundo plano.
 */
class RobotAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: RobotAccessibilityService? = null
            private set

        fun isEnabled(ctx: Context): Boolean {
            if (instance != null) return true
            val list = Settings.Secure.getString(
                ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            return list.split(':').any {
                ComponentName.unflattenFromString(it)?.packageName == ctx.packageName
            }
        }
    }

    enum class Direction { UP, DOWN, LEFT, RIGHT }

    private val handler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        // Al encender el teléfono, este servicio arranca solo: aprovechamos para encender el robot.
        if (Prefs.enabled(this) && !RobotService.running) RobotService.start(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    // ---------------- Acciones ----------------

    fun global(action: Int): Boolean = performGlobalAction(action)

    private fun roots(): List<AccessibilityNodeInfo> {
        val list = mutableListOf<AccessibilityNodeInfo>()
        rootInActiveWindow?.let { list.add(it) }
        try {
            for (w in windows) {
                val r = w.root ?: continue
                if (list.none { it == r }) list.add(r)
            }
        } catch (_: Exception) {}
        return list
    }

    private fun collect(node: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>, depth: Int = 0) {
        if (node == null || depth > 60) return
        out.add(node)
        for (i in 0 until node.childCount) collect(node.getChild(i), out, depth + 1)
    }

    private fun labelOf(n: AccessibilityNodeInfo): String {
        val t = n.text?.toString().orEmpty()
        val d = n.contentDescription?.toString().orEmpty()
        return if (t.isNotBlank()) t else d
    }

    /** Toca el elemento de la pantalla cuyo texto se parezca más a `query`. */
    fun clickText(query: String): Boolean {
        val q = TextUtil.norm(query)
        if (q.isEmpty()) return false
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        for (r in roots()) collect(r, nodes)
        var best: AccessibilityNodeInfo? = null
        var bestScore = 0.0
        for (n in nodes) {
            if (!n.isVisibleToUser) continue
            val labels = listOf(n.text?.toString().orEmpty(), n.contentDescription?.toString().orEmpty())
            for (label in labels) {
                if (label.isBlank()) continue
                val l = TextUtil.norm(label)
                val score = when {
                    l == q -> 1.0
                    l.startsWith(q) -> 0.9
                    l.contains(q) -> 0.8
                    else -> TextUtil.matchScore(q, l) * 0.9
                }
                if (score > bestScore) { bestScore = score; best = n }
            }
        }
        val target = best ?: return false
        if (bestScore < 0.65) return false
        return clickNode(target)
    }

    private fun clickNode(node: AccessibilityNodeInfo): Boolean {
        var n: AccessibilityNodeInfo? = node
        while (n != null) {
            if (n.isClickable && n.isEnabled) {
                if (n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            }
            n = n.parent
        }
        // Si nada es "clicable", tocamos en el centro del elemento.
        val r = Rect()
        node.getBoundsInScreen(r)
        if (r.isEmpty) return false
        return tap(r.exactCenterX(), r.exactCenterY())
    }

    fun tap(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        return dispatchGesture(g, null, null)
    }

    /** Escribe texto en el campo seleccionado (o en el primero editable de la pantalla). */
    fun typeText(text: String): Boolean {
        var field: AccessibilityNodeInfo? = null
        for (r in roots()) {
            field = r.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (field != null && field.isEditable) break
            field = null
        }
        if (field == null) {
            val nodes = mutableListOf<AccessibilityNodeInfo>()
            for (r in roots()) collect(r, nodes)
            field = nodes.firstOrNull { it.isEditable && it.isVisibleToUser }
        }
        val f = field ?: return false
        val current = if (f.isShowingHintText) "" else f.text?.toString().orEmpty()
        val newText = if (current.isBlank()) text else "$current $text"
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newText)
        }
        return f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /** Desliza el dedo en la dirección indicada. */
    fun swipe(fingerDirection: Direction): Boolean {
        val m = resources.displayMetrics
        val w = m.widthPixels.toFloat()
        val h = m.heightPixels.toFloat()
        val path = Path()
        when (fingerDirection) {
            Direction.UP -> { path.moveTo(w / 2, h * 0.72f); path.lineTo(w / 2, h * 0.28f) }
            Direction.DOWN -> { path.moveTo(w / 2, h * 0.28f); path.lineTo(w / 2, h * 0.72f) }
            Direction.LEFT -> { path.moveTo(w * 0.85f, h / 2); path.lineTo(w * 0.15f, h / 2) }
            Direction.RIGHT -> { path.moveTo(w * 0.15f, h / 2); path.lineTo(w * 0.85f, h / 2) }
        }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 350))
            .build()
        return dispatchGesture(g, null, null)
    }

    /**
     * Espera a que se abra el chat de WhatsApp y presiona "Enviar".
     * `done(true)` si lo logró.
     */
    fun pressWhatsAppSend(pkg: String, done: (Boolean) -> Unit) {
        var attempts = 0
        val tryOnce = object : Runnable {
            override fun run() {
                attempts++
                if (clickWhatsAppSendNow(pkg)) { done(true); return }
                if (attempts >= 12) { done(false); return }
                handler.postDelayed(this, 700)
            }
        }
        handler.postDelayed(tryOnce, 1500)
    }

    private fun clickWhatsAppSendNow(pkg: String): Boolean {
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString() != pkg) return false
        val byId = root.findAccessibilityNodeInfosByViewId("$pkg:id/send")
        for (n in byId) if (n.isVisibleToUser && clickNode(n)) return true
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collect(root, nodes)
        val send = nodes.firstOrNull {
            it.isVisibleToUser && TextUtil.norm(it.contentDescription?.toString().orEmpty()) in setOf("enviar", "send")
        } ?: return false
        return clickNode(send)
    }

    /** Presiona un botón de "Enviar" en la app que esté abierta. */
    fun pressSend(): Boolean {
        val root = rootInActiveWindow
        val pkg = root?.packageName?.toString()
        if (pkg != null && pkg.startsWith("com.whatsapp") && clickWhatsAppSendNow(pkg)) return true
        return clickText("enviar") || clickText("send")
    }

    fun takeScreenshot(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) global(GLOBAL_ACTION_TAKE_SCREENSHOT) else false

    fun lockScreen(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) global(GLOBAL_ACTION_LOCK_SCREEN) else false
}
