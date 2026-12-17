package dev.veil.installer

import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbStream
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.TimeUnit

/** A command that didn't finish within its time limit (the connection itself is still fine). */
class CommandTimeout(message: String) : java.io.IOException(message)

/**
 * This app's ADB identity and connection. The TV remembers the key after pairing (it's listed under
 * Wireless debugging > Paired devices as "Veil Installer"), so the next run only needs a connection.
 * The key never leaves the phone.
 *
 * One thing at a time: pairing, connecting, commands and installs wait for each other ([lock]), so a
 * background "paired before?" connect can't overlap a pairing. A dropped connection is reopened once
 * (same address) and the command is run again: every command Veil's installer sends is safe to repeat.
 *
 * Plain JVM apart from the library, so it also runs in the PC test (see AdbTvTest).
 */
class Adb(dir: File, api: Int) : AbsAdbConnectionManager() {
    private val lock = Any()
    private val key: PrivateKey
    private val cert: Certificate
    @Volatile private var target: Pair<String, Int>? = null
    /** The TV this is connected to (its address on the Wi-Fi), or null. */
    val host: String? get() = target?.first

    init {
        setApi(api)
        setTimeout(20, TimeUnit.SECONDS)
        val keyFile = File(dir, "adb-key.pk8")
        val certFile = File(dir, "adb-cert.der")
        if (keyFile.exists() && certFile.exists()) {
            key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
            cert = certFile.inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
        } else {
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            val name = X500Name("CN=Veil Installer")
            val now = System.currentTimeMillis()
            val holder = JcaX509v3CertificateBuilder(
                name, BigInteger.valueOf(now), Date(now - 86_400_000L), Date(now + 30L * 365 * 86_400_000L), name, pair.public,
            ).build(JcaContentSignerBuilder("SHA256withRSA").build(pair.private))
            cert = JcaX509CertificateConverter().getCertificate(holder)
            key = pair.private
            keyFile.writeBytes(key.encoded)
            certFile.writeBytes(cert.encoded)
        }
    }

    override fun getPrivateKey(): PrivateKey = key
    override fun getCertificate(): Certificate = cert
    override fun getDeviceName(): String = "Veil Installer"

    fun pairWith(host: String, port: Int, code: String): Boolean = synchronized(lock) { pair(host, port, code) }

    /** Connects (or keeps the connection when it's already to this address). */
    fun connectTo(host: String, port: Int, timeoutSeconds: Long = 20): Boolean = synchronized(lock) {
        if (isConnected && target == host to port) return true
        runCatching { disconnect() }
        setTimeout(timeoutSeconds, TimeUnit.SECONDS)
        try {
            val ok = connect(host, port)
            if (ok) target = host to port
            ok
        } finally { setTimeout(20, TimeUnit.SECONDS) }
    }

    /** Drops the connection and opens it again to the same address. */
    private fun reconnect(why: Throwable): Boolean {
        val (host, port) = target ?: return false
        Trace.add("   connection lost (${why.javaClass.simpleName}: ${why.message}); reconnecting to $host:$port")
        runCatching { disconnect() }
        val ok = runCatching { connect(host, port) }.getOrDefault(false)
        Trace.add("   reconnect = $ok")
        return ok
    }

    /** Runs [block]; if the connection broke (not a time-out), reconnects once and runs it again. */
    private fun <T> retrying(block: () -> T): T = synchronized(lock) {
        try { block() }
        catch (e: CommandTimeout) { throw e }
        catch (e: Exception) {
            if (e is InterruptedException || !reconnect(e)) throw e
            block()
        }
    }

    /**
     * Runs a shell command on the TV and returns everything it printed (carriage returns removed).
     * The command ends by printing [END], and reading stops there: the library sometimes misses the end
     * of a stream and would wait forever (it waits again after a "close" that came with data still queued).
     * [quiet]: the answer (and anything after the start of the command) isn't written to the log: the TV's
     * ID or name, saved settings.
     */
    fun sh(cmd: String, limitSeconds: Long = 20, quiet: Boolean = false): String = retrying {
        val start = System.currentTimeMillis()
        Trace.add("sh> ${if (quiet && cmd.length > 40) cmd.take(40) + "… (rest not logged)" else cmd.take(160)}")
        val stream = openStream("shell:$cmd; echo $END")
        Trace.add("   stream open (${System.currentTimeMillis() - start} ms)")
        val (raw, timedOut) = readUntil(stream, limitSeconds) { END in it }
        val text = raw.replace("\r", "").substringBefore(END).trim()
        val shown = if (quiet) "(${text.length} characters, not logged)" else text.take(200).replace("\n", " | ")
        Trace.add("   ${if (timedOut) "TIMED OUT" else "done"} in ${System.currentTimeMillis() - start} ms: $shown")
        if (timedOut) throw CommandTimeout("The TV didn't answer within $limitSeconds s (${if (quiet) cmd.take(40) + "…" else cmd})")
        text
    }

    /**
     * Installs an APK on the TV by streaming it, like "adb install" does ("cmd package install -S"),
     * with [progress] from 0 to 1. Returns what the package manager answered ("Success" or "Failure [...]").
     * If the connection drops during the upload, it reconnects and uploads again (once).
     */
    fun install(apk: File, replace: Boolean, progress: (Float) -> Unit): String = retrying {
        val size = apk.length()
        val flags = if (replace) "-r " else ""
        var result = "Failure [could not start the install]"
        for (service in listOf("exec:cmd package install $flags-S $size", "exec:pm install $flags-S $size")) {
            Trace.add("install> $service")
            val stream = openStream(service)
            val out = stream.openOutputStream()
            var sent = 0L
            apk.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    sent += n
                    progress(sent.toFloat() / size)
                }
            }
            out.flush()
            // The answer is one line: "Success" or "Failure [...]" (or an error when "cmd" doesn't exist).
            val (raw, timedOut) = readUntil(stream, 180) { t ->
                t.endsWith("\n") && Regex("Success|Failure|INSTALL_|not found|Can't find service|Error").containsMatchIn(t)
            }
            val text = raw.replace("\r", "").trim()
            Trace.add("   sent $sent bytes, ${if (timedOut) "TIMED OUT, " else ""}answer: ${text.take(300)}")
            if (timedOut) throw CommandTimeout("The TV didn't confirm the install within 3 minutes")
            // An unknown "cmd" (very old TVs) answers with neither: try "pm install" instead.
            if ("Success" in text || "Failure" in text || "INSTALL_" in text) { result = text; break }
        }
        result
    }

    /**
     * Reads [stream] until [done] says the text so far is complete, the stream ends, or [limitSeconds]
     * pass (then the stream is closed). Returns the text and whether it timed out. The library throws
     * "Stream closed." at the end in some timings; that's the end too.
     */
    private fun readUntil(stream: AdbStream, limitSeconds: Long, done: (String) -> Boolean): Pair<String, Boolean> {
        val timedOut = java.util.concurrent.atomic.AtomicBoolean(false)
        val watchdog = Thread {
            try { Thread.sleep(limitSeconds * 1000); timedOut.set(true); runCatching { stream.close() } } catch (_: InterruptedException) {}
        }.apply { isDaemon = true; start() }
        val out = ByteArrayOutputStream()
        try {
            val input = stream.openInputStream()
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (done(out.toString(Charsets.UTF_8.name()))) break
            }
        } catch (e: java.io.IOException) {
            if (!timedOut.get() && e.message != "Stream closed." && !stream.isClosed) throw e
        } finally {
            watchdog.interrupt()
            runCatching { stream.close() }
        }
        return out.toString(Charsets.UTF_8.name()) to timedOut.get()
    }

    companion object {
        private const val END = ":veil-end:"
        @Volatile private var instance: Adb? = null
        fun get(context: android.content.Context): Adb = instance ?: synchronized(this) {
            instance ?: Adb(context.applicationContext.filesDir, android.os.Build.VERSION.SDK_INT).also { instance = it }
        }

        /** Forgets the open connection (the key stays), for "try again" after a failure. */
        fun reset() = synchronized(this) { runCatching { instance?.close() }; instance = null }
    }
}
