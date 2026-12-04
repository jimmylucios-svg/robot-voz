package com.robotvoz

import android.content.Context
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/** Descarga y guarda el modelo de voz en español de Vosk (unos 40 MB, una sola vez). */
object ModelManager {
    private const val MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-es-0.42.zip"

    fun dir(ctx: Context) = File(ctx.filesDir, "vosk-model")
    fun isReady(ctx: Context) = File(dir(ctx), "ready").exists()

    /** Bloqueante: llamar desde un hilo secundario. `progress` recibe 0..100. */
    @Throws(IOException::class)
    fun download(ctx: Context, progress: (Int) -> Unit) {
        val tmp = File(ctx.filesDir, "vosk-tmp")
        tmp.deleteRecursively()
        tmp.mkdirs()
        val base = tmp.canonicalPath + File.separator

        val conn = URL(MODEL_URL).openConnection() as HttpURLConnection
        conn.connectTimeout = 20000
        conn.readTimeout = 30000
        conn.instanceFollowRedirects = true
        try {
            conn.connect()
            if (conn.responseCode !in 200..299) throw IOException("El servidor respondió ${conn.responseCode}")
            val total = conn.contentLengthLong
            var lastPct = -1
            val counting = CountingStream(BufferedInputStream(conn.inputStream)) { read ->
                if (total > 0) {
                    val pct = ((read * 100) / total).toInt().coerceIn(0, 100)
                    if (pct != lastPct) { lastPct = pct; progress(pct) }
                }
            }
            ZipInputStream(counting).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    // Quita la carpeta superior "vosk-model-small-es-0.42/"
                    val name = entry.name.substringAfter('/', "")
                    if (name.isNotEmpty()) {
                        val out = File(tmp, name)
                        if (!out.canonicalPath.startsWith(base)) throw IOException("Archivo de modelo inválido")
                        if (entry.isDirectory) {
                            out.mkdirs()
                        } else {
                            out.parentFile?.mkdirs()
                            FileOutputStream(out).use { zis.copyTo(it) }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        } finally {
            conn.disconnect()
        }

        val target = dir(ctx)
        target.deleteRecursively()
        if (!tmp.renameTo(target)) throw IOException("No se pudo guardar el modelo")
        File(target, "ready").writeText("ok")
        progress(100)
    }

    private class CountingStream(input: InputStream, private val onRead: (Long) -> Unit) :
        FilterInputStream(input) {
        private var count = 0L

        override fun read(): Int {
            val r = super.read()
            if (r >= 0) { count++; onRead(count) }
            return r
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val r = super.read(b, off, len)
            if (r > 0) { count += r; onRead(count) }
            return r
        }
    }
}
