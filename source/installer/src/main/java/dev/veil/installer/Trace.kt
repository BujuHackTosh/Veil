package dev.veil.installer

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What the installer did, with times, for "Share log" (and `adb logcat -s VeilInstaller`). Kept in memory only. */
object Trace {
    private val lines = ArrayList<String>()
    private val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    @Synchronized fun add(text: String) {
        Log.i("VeilInstaller", text)
        lines += "${time.format(Date())} [${Thread.currentThread().name}] $text"
        if (lines.size > 2000) lines.subList(0, 500).clear()
    }

    fun error(text: String, e: Throwable) = add("$text: ${e.javaClass.name}: ${e.message}\n    " +
        e.stackTrace.take(8).joinToString("\n    ") + (e.cause?.let { "\n    caused by ${it.javaClass.name}: ${it.message}" } ?: ""))

    @Synchronized fun text(): String = lines.joinToString("\n")

    /**
     * Saves a crash (and the log before it) to a file, so the next start can add it to "Share log".
     * Android would otherwise only close the app.
     */
    fun catchCrashes(dir: java.io.File) {
        val file = java.io.File(dir, "last-crash.txt")
        if (file.exists()) {
            synchronized(this) { lines.add(0, "---- the app closed unexpectedly last time ----\n${file.readText()}\n---- this run ----") }
            file.delete()
        }
        val android = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                error("CRASH on ${thread.name}", e)
                file.writeText(text().takeLast(30_000))
            }
            android?.uncaughtException(thread, e)
        }
    }
}
