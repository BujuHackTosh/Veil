package dev.veil.launcher.setup

import android.content.Context
import android.net.ConnectivityManager
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URLDecoder

/** Just enough HTTP for the TV's small local pages: one request per connection, no keep-alive. */
internal object MiniHttp {
    class Request(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>, val raw: ByteArray,
                  /** The body was bigger than allowed: nothing of it was read; answer 413. */
                  val tooBig: Boolean = false) {
        val body: String get() = String(raw, Charsets.UTF_8)
    }

    fun read(input: InputStream, maxBody: Int = 65_536): Request? = read(input) { _, _ -> maxBody }

    /**
     * [maxBody] decides from the path and headers how big a body may be read; a bigger one isn't read at all
     * ([Request.tooBig]). The request line and headers must arrive within 10 s, and a small body too, so a slow
     * sender can't hold a worker for long (a big upload, allowed only for a paired phone, may take its time).
     */
    fun read(input: InputStream, maxBody: (path: String, headers: Map<String, String>) -> Int): Request? {
        val inp = BufferedInputStream(input)
        val deadline = System.nanoTime() + 10_000_000_000L
        fun late() = System.nanoTime() > deadline
        fun line(): String? {
            val b = ByteArrayOutputStream()
            while (true) {
                if (late()) return null
                val c = inp.read()
                if (c == -1) return if (b.size() == 0) null else b.toString("UTF-8")
                if (c == '\n'.code) return b.toString("UTF-8").trimEnd('\r')
                b.write(c)
                if (b.size() > 8192) return null
            }
        }
        val first = line() ?: return null
        val parts = first.split(' ')
        if (parts.size < 2) return null
        val headers = HashMap<String, String>()
        var count = 0
        while (true) {
            val l = line() ?: break
            if (l.isEmpty() || ++count > 100) break
            val i = l.indexOf(':')
            if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
        }
        if (late()) return null
        val target = parts[1]
        val limit = maxBody(target.substringBefore('?'), headers)
        val asked = headers["content-length"]?.toLongOrNull()?.coerceAtLeast(0) ?: 0
        val tooBig = asked > limit
        val len = if (tooBig) 0 else asked.toInt()
        val body = ByteArray(len)
        var got = 0
        while (got < len) {
            if (len <= 65_536 && late()) return null
            val n = inp.read(body, got, len - got); if (n < 0) break; got += n
        }
        if (got < len) return null // cut short: never act on half a request
        val q = target.substringAfter('?', "")
        val query = q.split('&').filter { '=' in it }.associate {
            val k = runCatching { URLDecoder.decode(it.substringBefore('='), "UTF-8") }.getOrDefault("")
            k to runCatching { URLDecoder.decode(it.substringAfter('='), "UTF-8") }.getOrDefault("")
        }
        return Request(parts[0], target.substringBefore('?'), query, headers, body, tooBig)
    }

    fun send(out: OutputStream, status: String, type: String, body: ByteArray, extra: String = "") {
        val head = "HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\nConnection: close\r\nReferrer-Policy: no-referrer\r\n" +
            "X-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\n$extra\r\n"
        out.write(head.toByteArray()); out.write(body); out.flush()
    }

    fun json(out: OutputStream, j: JSONObject, status: String = "200 OK") =
        send(out, status, "application/json; charset=utf-8", j.toString().toByteArray())

    fun text(out: OutputStream, status: String, text: String) =
        send(out, status, "text/plain; charset=utf-8", text.toByteArray())

    /** The TV's IPv4 address on the current network. */
    fun lanAddress(context: Context): String? = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        cm.getLinkProperties(cm.activeNetwork)?.linkAddresses
            ?.map { it.address }?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
    }.getOrNull()

    /** A device on the home network (private, link-local or loopback address), not the internet or a VPN's range. */
    fun isLan(a: InetAddress?): Boolean = a != null && (
        a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress ||
            (a is Inet6Address && (a.address[0].toInt() and 0xFE) == 0xFC) // IPv6 unique local (fc00::/7)
        )
}
