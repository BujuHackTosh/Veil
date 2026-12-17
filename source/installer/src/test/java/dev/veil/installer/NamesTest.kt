package dev.veil.installer

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The phone app names TVs exactly like the report server (reports/worker.js), install.ps1 and install.sh.
 * These expected names come from running the same samples through all three (they agree).
 */
class NamesTest {
    private val cases = listOf(
        listOf("google", "Google", "Google TV Streamer", "kirkwood") to "Google TV Streamer 4K",
        listOf("google", "Google", "Chromecast", "sabrina") to "Chromecast with Google TV (4K)",
        listOf("google", "Google", "Chromecast HD", "boreal") to "Chromecast with Google TV (HD)",
        listOf("NVIDIA", "NVIDIA", "SHIELD Android TV", "mdarcy") to "NVIDIA SHIELD TV Pro",
        listOf("NVIDIA", "NVIDIA", "SHIELD Android TV", "foster") to "NVIDIA SHIELD TV",
        listOf("Philips", "TPV", "8807 4K UHD", "PH8807") to "Philips 8807 4K UHD",
        listOf("TPV", "TPV", "55PUS8808", "kalea") to "Philips 55PUS8808",
        listOf("TCL", "TCL", "Smart TV Pro", "G10") to "TCL Smart TV Pro",
        listOf("tcl", "TCL", "TCL C805", "marlin") to "TCL C805",
        listOf("onn", "onn", "onn. 4K Streaming Box", "dopinder") to "onn. 4K Streaming Box",
        listOf("Walmart", "Walmart", "4K Streaming Box", "dopinder") to "onn. 4K Streaming Box",
        listOf("xiaomi", "Xiaomi", "MiTV-AXFR0", "pucheng") to "Xiaomi MiTV-AXFR0",
        listOf("Hisense", "Hisense", "HISENSE U8", "hs") to "HISENSE U8",
        listOf("SONY", "Sony", "BRAVIA 4K VH2", "BRAVIA_VH2") to "Sony BRAVIA 4K VH2",
        listOf("Android", "alps", "X96 Max Plus", "x96") to "X96 Max Plus",
        listOf("rockchip", "rockchip", "H96 Max", "rk3318") to "H96 Max",
        listOf("Amlogic", "Amlogic", "unknown", "full") to "unknown",
        listOf("MECOOL", "MECOOL", "KM2 Plus", "KM2") to "MECOOL KM2 Plus",
        listOf("homatics", "Homatics", "Box R 4K Plus", "dune") to "Homatics Box R 4K Plus",
        listOf("SKYWORTH", "SKYWORTH", "SKYWORTH TV", "sk") to "SKYWORTH TV",
    )

    @Test fun sameNamesAsTheOtherInstallers() {
        for ((input, expected) in cases) {
            val (brand, manufacturer, model, device) = input
            assertEquals("$input", expected, Names.pretty(brand, manufacturer, model, device))
        }
    }

    @Test fun cleanKeepsOnlySafeCharacters() {
        assertEquals("Google TV Streamer", Names.clean("Google TV Streamer"))
        assertEquals("abc", Names.clean("  a<b>c  "))
        assertEquals("unknown", Names.clean("<>"))
        assertEquals(48, Names.clean("x".repeat(80)).length)
    }
}
