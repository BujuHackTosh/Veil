package dev.veil.installer

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.math.BigInteger
import java.nio.file.Files
import java.security.KeyFactory
import java.security.Security
import java.security.interfaces.RSAPrivateCrtKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import java.util.Date
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The app's real ADB code ([Adb]) against a real TV, from the PC. Only reads from the TV: nothing is
 * installed or changed (the install test sends a file that isn't an APK, which Android refuses).
 *
 * Skipped unless VEIL_TEST_TV is set to the TV's wireless-debugging address (from `adb mdns services`):
 *   $env:VEIL_TEST_TV="192.168.x.x:37123"; gradle :installer:testDebugUnitTest
 * Uses this computer's own ADB key (~/.android/adbkey), which the TV already trusts if `adb` is paired.
 */
class AdbTvTest {
    companion object {
        private lateinit var adb: Adb
        private lateinit var dir: File

        @BeforeClass @JvmStatic fun connect() {
            val target = System.getenv("VEIL_TEST_TV").orEmpty()
            assumeTrue("VEIL_TEST_TV not set: skipping the TV test", target.contains(":"))
            val pem = File(System.getProperty("user.home"), ".android/adbkey")
            assumeTrue("no ~/.android/adbkey", pem.exists())
            // Read this computer's ADB key before Conscrypt is installed (the JDK's RSA reads it as a CRT key).
            val der = Base64.getMimeDecoder().decode(pem.readText().replace(Regex("-----[A-Z ]+-----"), ""))
            val key = KeyFactory.getInstance("RSA", "SunRsaSign").generatePrivate(PKCS8EncodedKeySpec(der)) as RSAPrivateCrtKey
            val pub = KeyFactory.getInstance("RSA", "SunRsaSign").generatePublic(RSAPublicKeySpec(key.modulus, key.publicExponent))
            val name = X500Name("CN=veil-test")
            val now = System.currentTimeMillis()
            val cert = JcaX509CertificateConverter().getCertificate(
                JcaX509v3CertificateBuilder(name, BigInteger.ONE, Date(now - 86_400_000L), Date(now + 86_400_000L), name, pub)
                    .build(JcaContentSignerBuilder("SHA256withRSA").build(key)),
            )
            dir = Files.createTempDirectory("veil-adb-test").toFile()
            File(dir, "adb-key.pk8").writeBytes(key.encoded)
            File(dir, "adb-cert.der").writeBytes(cert.encoded)
            Security.insertProviderAt(org.conscrypt.Conscrypt.newProvider(), 1) // as InstallerApp does
            adb = Adb(dir, 34)
            val (host, port) = target.split(":")
            assertTrue("connect to $target", adb.connectTo(host, port.toInt()))
        }

        @AfterClass @JvmStatic fun close() {
            if (::adb.isInitialized) runCatching { adb.close() }
            if (::dir.isInitialized) dir.deleteRecursively()
        }
    }

    @Test fun readsAProperty() {
        val model = adb.sh("getprop ro.product.model")
        assertTrue("model: '$model'", model.isNotBlank() && ":veil-end:" !in model)
    }

    @Test fun commandWithoutOutput() = assertEquals("", adb.sh("true"))

    @Test fun largeOutputArrivesWhole() {
        val lines = adb.sh("seq 1 30000").lines()
        assertEquals(30000, lines.size)
        assertEquals("30000", lines.last())
    }

    /** The two stream bugs (a "Stream closed." error, and a read that never ended) were timing-dependent. */
    @Test fun manyCommandsInARow() {
        val sdk = adb.sh("getprop ro.build.version.sdk")
        repeat(80) { assertEquals("command #$it", sdk, adb.sh("getprop ro.build.version.sdk")) }
    }

    @Test fun commandsFromTwoThreadsWaitForEachOther() {
        val pool = Executors.newFixedThreadPool(2)
        val results = (1..20).map { i -> pool.submit<String> { adb.sh("echo $i") } }
        results.forEachIndexed { i, f -> assertEquals("${i + 1}", f.get(60, TimeUnit.SECONDS)) }
        pool.shutdown()
    }

    @Test fun slowCommandTimesOutAndTheConnectionStillWorks() {
        val start = System.currentTimeMillis()
        val e = runCatching { adb.sh("sleep 30", limitSeconds = 2) }.exceptionOrNull()
        assertTrue("expected a time-out, got $e", e is CommandTimeout)
        assertTrue("took ${System.currentTimeMillis() - start} ms", System.currentTimeMillis() - start < 6000)
        assertEquals("ok", adb.sh("echo ok"))
    }

    @Test fun reconnectsAfterTheConnectionDrops() {
        adb.disconnect() // like Wi-Fi dropping out
        assertEquals("back", adb.sh("echo back"))
    }

    @Test fun installAnswerIsRead() {
        val notAnApk = File.createTempFile("not-an-apk", ".apk").apply { writeBytes(ByteArray(4096) { 7 }) }
        try {
            val answer = adb.install(notAnApk, replace = true) {}
            assertTrue("answer: $answer", "Failure" in answer)
        } finally { notAnApk.delete() }
    }
}
