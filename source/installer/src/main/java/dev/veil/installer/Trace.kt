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
        val clean = redact(text)
        Log.i("VeilInstaller", clean)
        lines += "${time.format(Date())} [${Thread.currentThread().name}] $clean"
        if (lines.size > 2000) lines.subList(0, 500).clear()
    }

    /**
     * People share this log (often in public GitHub issues), so it never holds: the setup page's key ("k=")
     * or a TV's serial number (part of its network name, "adb-<serial>-xxxxxx"). Commands whose output
     * identifies the TV or its owner (its ID, its name) aren't logged at all: see Adb.sh(quiet).
     */
    private val hidden = listOf(
        Regex("""([?&]k=)[A-Za-z0-9]+""") to "\$1(hidden)",
        Regex("""\badb-[A-Za-z0-9]{8,}(-[A-Za-z0-9]+)?""") to "adb-(serial)",
    )
    internal fun redact(text: String) = hidden.fold(text) { t, (re, with) -> re.replace(t, with) }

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
