package com.robotvoz

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Vuelve a encender el robot al reiniciar el teléfono o al actualizar la app. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (Prefs.enabled(context) && !RobotService.running) RobotService.start(context)
    }
}
