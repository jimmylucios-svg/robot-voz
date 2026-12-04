package com.robotvoz

import android.content.Context

object Prefs {
    private fun p(ctx: Context) = ctx.getSharedPreferences("robot", Context.MODE_PRIVATE)

    fun enabled(ctx: Context): Boolean = p(ctx).getBoolean("enabled", false)
    fun setEnabled(ctx: Context, value: Boolean) = p(ctx).edit().putBoolean("enabled", value).apply()

    /** Palabra para llamar al robot (por defecto "robot", se puede decir "Oye robot"). */
    fun wakeWord(ctx: Context): String = p(ctx).getString("wake", "robot")?.takeIf { it.isNotBlank() } ?: "robot"
    fun setWakeWord(ctx: Context, value: String) = p(ctx).edit().putString("wake", value.trim()).apply()

    /** Código de país para WhatsApp cuando el contacto no lo tiene (Perú = 51). */
    fun countryCode(ctx: Context): String = p(ctx).getString("cc", "51") ?: "51"
    fun setCountryCode(ctx: Context, value: String) =
        p(ctx).edit().putString("cc", value.filter { it.isDigit() }).apply()
}
