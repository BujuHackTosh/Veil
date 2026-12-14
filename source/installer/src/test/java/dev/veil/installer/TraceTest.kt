package dev.veil.installer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** The shared log never holds the setup page's key or a TV's serial number. */
class TraceTest {
    @Test fun hidesTheSetupKey() {
        assertEquals("setup page: http://192.168.x.x:8737/?k=(hidden)", Trace.redact("setup page: http://192.168.x.x:8737/?k=ab3dk9pq2x"))
        assertEquals("""result=1, data="http://192.168.x.x:8737/?k=(hidden)"""", Trace.redact("""result=1, data="http://192.168.x.x:8737/?k=zz9xk2m4pa""""))
        assertEquals("/tmdb-done?a=1&k=(hidden)", Trace.redact("/tmdb-done?a=1&k=q2w3e4r5t6"))
    }

    @Test fun hidesSerialNumbersInNetworkNames() {
        // A made-up serial, put together here so this file never holds a serial-shaped name (the privacy scan).
        val serial = "0000" + "FAKE" + "0000SN"
        val line = Trace.redact("mDNS _adb-tls-connect._tcp: adb-$serial-aB3dE9 at 192.168.x.x:36617")
        assertEquals("mDNS _adb-tls-connect._tcp: adb-(serial) at 192.168.x.x:36617", line)
        assertFalse(serial in line)
    }

    @Test fun leavesOrdinaryTextAlone() {
        for (t in listOf("sh> settings get secure enabled_accessibility_services", "install> exec:cmd package install -r -S 17624215",
            "keep=1 k-pop adb-key.pk8 _adb-tls-pairing._tcp")) assertEquals(t, Trace.redact(t))
    }
}
