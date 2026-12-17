package dev.veil.launcher.companion

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * The phones paired with the companion: a long-lived token each, listed on the TV by the name the phone gave.
 * Only a SHA-256 of every token is stored (the phone keeps the token itself), so the TV's settings never hold
 * anything a copied backup could use. "Forget phones" on the TV revokes them all.
 */
object Phones {
    /** A guest (invited from a paired phone) can only use what's playing, the remote and search, until [expires]. */
    data class Phone(val id: String, val name: String, val added: Long, val seen: Long, val guest: Boolean = false, val expires: Long = 0) {
        val expired: Boolean get() = expires > 0 && System.currentTimeMillis() > expires
    }
    private class Entry(val phone: Phone, val hash: ByteArray)

    private const val MAX = 20
    private lateinit var prefs: SharedPreferences
    private val random = SecureRandom()
    private var entries = listOf<Entry>()

    /** For the TV's "Phone companion" screen. */
    var list by mutableStateOf(listOf<Phone>())
        private set

    @Synchronized fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.getSharedPreferences("companion", Context.MODE_PRIVATE)
        entries = runCatching {
            val a = JSONArray(prefs.getString("phones", "[]"))
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Entry(
                    Phone(o.getString("id"), o.getString("name"), o.getLong("added"), o.optLong("seen", o.getLong("added")),
                        o.optBoolean("guest"), o.optLong("expires")),
                    Base64.decode(o.getString("hash"), Base64.NO_WRAP),
                )
            }
        }.getOrDefault(emptyList())
        publish(save = false)
    }

    /** Pairs a new phone and returns its token (shown to nobody but that phone). */
    @Synchronized fun add(name: String, guestHours: Int = 0): Pair<Phone, String> {
        val token = randomString(32)
        val now = System.currentTimeMillis()
        val phone = Phone(randomString(8), cleanName(name), now, now,
            guest = guestHours > 0, expires = if (guestHours > 0) now + guestHours * 3_600_000L else 0)
        // Oldest-used phones make room once the list is full.
        entries = (entries + Entry(phone, sha(token))).sortedByDescending { it.phone.seen }.take(MAX)
        publish()
        return phone to token
    }

    /** The phone this token belongs to, or null. Notes when it was last used (saved at most every 10 minutes). */
    @Synchronized fun check(token: String?): Phone? {
        if (token.isNullOrBlank() || token.length > 100) return null
        val h = sha(token)
        val e = entries.firstOrNull { MessageDigest.isEqual(it.hash, h) } ?: return null
        if (e.phone.expired) { entries = entries - e; publish(); return null } // a guest whose time is up
        val now = System.currentTimeMillis()
        if (now - e.phone.seen > 60_000) {
            val saveNow = now - e.phone.seen > 600_000
            entries = entries.map { if (it === e) Entry(e.phone.copy(seen = now), e.hash) else it }
            publish(save = saveNow)
        }
        return e.phone.copy(seen = now)
    }

    /** The current list, right now (for the server's threads; [list] is the main thread's copy). */
    @Synchronized fun snapshot(): List<Phone> = entries.map { it.phone }.filter { !it.expired }.sortedByDescending { it.seen }

    @Synchronized fun forget(id: String) {
        entries = entries.filter { it.phone.id != id }
        publish()
    }

    @Synchronized fun forgetAll() {
        entries = emptyList()
        publish()
    }

    private fun publish(save: Boolean = true) {
        if (save) {
            val a = JSONArray()
            entries.forEach {
                a.put(JSONObject().put("id", it.phone.id).put("name", it.phone.name).put("added", it.phone.added)
                    .put("seen", it.phone.seen).put("hash", Base64.encodeToString(it.hash, Base64.NO_WRAP))
                    .put("guest", it.phone.guest).put("expires", it.phone.expires))
            }
            prefs.edit().putString("phones", a.toString()).apply()
        }
        val l = entries.map { it.phone }.filter { !it.expired }.sortedByDescending { it.seen }
        // Compose state is read on the main thread; the server calls this from its own threads.
        android.os.Handler(android.os.Looper.getMainLooper()).post { list = l }
    }

    private fun cleanName(name: String): String =
        name.filter { !it.isISOControl() }.trim().take(40).ifEmpty { "Phone" }

    private fun sha(s: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(s.toByteArray())

    private fun randomString(bytes: Int): String =
        Base64.encodeToString(ByteArray(bytes).also { random.nextBytes(it) }, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
}
