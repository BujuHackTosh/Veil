package dev.veil.launcher.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The TV's "What's new" text, from a release body shaped like the release workflow writes it. */
class UpdateNotesTest {
    @Test fun keepsOnlyTheNotes() {
        val body = "Ad blocking always comes back after a pause.\r\nSign-ins no longer get lost.\r\n\r\n" +
            "Install or update: https://example.org/\r\n\r\nSHA-256 of veil-9.9.9.apk: `abc123`\r\n"
        assertEquals("Ad blocking always comes back after a pause.\nSign-ins no longer get lost.", UpdateCheck.notesOf(body))
    }

    @Test fun listItemsBecomeBulletLines() {
        val body = "- Weather can show **Fahrenheit**.\n- Covers follow `Spotify`.\n\nInstall or update: https://example.org/\n"
        assertEquals("• Weather can show Fahrenheit.\n• Covers follow Spotify.", UpdateCheck.notesOf(body))
    }

    @Test fun emptyAndLong() {
        assertEquals("", UpdateCheck.notesOf(null))
        val long = UpdateCheck.notesOf("word ".repeat(300))
        assertTrue(long.length <= 601 && long.endsWith("…"))
    }
}
