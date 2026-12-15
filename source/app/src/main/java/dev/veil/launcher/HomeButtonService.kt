package dev.veil.launcher

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.util.Log
import org.json.JSONObject

/**
 * Makes the remote's Home button open Veil. It only looks at the Home key and at which
 * app's window comes to the front. All other keys pass through.
 *
 * For the phone companion it can also type: only when a paired phone asks, it looks at the one text field
 * that has focus on the TV and puts the phone's text into it, and presses Back or Home. It reads nothing else.
 */
class HomeButtonService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_HOME) return false
        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) goHome()
        return true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        // Fallback: if Google's home screen still comes up (e.g. after a system event), replace it.
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString() ?: return
        // Only the TV's own home *screen* (not its other screens, like an apps list or settings).
        if (pkg == GOOGLE_HOME && cls.endsWith("HomeActivity")) { goHome(); return }
        if (otherHomes.any { (p, c) -> p == pkg && c == cls }) goHome()
    }

    override fun onInterrupt() = Unit

    fun goHome() {
        try {
            startActivity(
                Intent(this, MainActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP,
                ),
            )
        } catch (_: Exception) {
            // Never crash the service; Google's home screen remains as a fallback.
        }
    }

    // ---- Phone companion: typing, Back, Home ----

    /**
     * The text field you're on: the focused node if it's editable, else an editable field inside it (Compose
     * apps often focus a box around the field until OK is pressed), else a focused editable field in any of
     * the screen's windows (the TV keyboard can take the active window). Looks no further than that.
     */
    private fun field(): AccessibilityNodeInfo? = runCatching {
        val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused?.isEditable == true) return@runCatching focused
        focused?.let { editableIn(it, 60) }?.let { return@runCatching it }
        windows.asSequence().mapNotNull { w -> w.root }.mapNotNull { root ->
            root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { f -> if (f.isEditable) f else editableIn(f, 60) }
        }.firstOrNull().also {
            val what = "${focused?.className} in ${focused?.packageName}"
            if (it == null && what != lastMiss) Log.i(TAG, "no text field: focus on $what")
            lastMiss = if (it == null) what else null
        }
    }.onFailure { Log.w(TAG, "field lookup failed", it) }.getOrNull()

    private var lastMiss: String? = null

    /** The first editable node in [n]'s subtree, looking at no more than [budget] nodes. */
    private fun editableIn(n: AccessibilityNodeInfo, budget: Int): AccessibilityNodeInfo? {
        val queue = ArrayDeque(listOf(n))
        var left = budget
        while (queue.isNotEmpty() && left-- > 0) {
            val x = queue.removeFirst()
            if (x.isEditable) return x
            for (i in 0 until x.childCount) x.getChild(i)?.let { queue.addLast(it) }
        }
        return null
    }

    /** {"field": bool, "hint": "...", "text": "..." (never for passwords), "password": bool}. */
    fun fieldState(): JSONObject {
        val n = field() ?: return JSONObject().put("field", false)
        val hint = n.hintText?.toString().orEmpty()
        val text = if (n.isPassword || n.isShowingHintText) "" else n.text?.toString().orEmpty()
        return JSONObject().put("field", true).put("hint", hint.take(80)).put("text", text.take(500)).put("password", n.isPassword)
    }

    /** Replaces the focused field's text, cursor at the end. */
    fun setText(text: String): Boolean {
        val n = field() ?: return false
        val ok = n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        })
        if (!ok) Log.i(TAG, "set text refused by ${n.className} in ${n.packageName}")
        if (ok) n.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, text.length)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, text.length)
        })
        return ok
    }

    /** The keyboard's Enter / Search / Go on the focused field. */
    fun enter(): Boolean = field()?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id) == true

    fun back(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)

    /** The companion's sleep timer: screen off, which on a TV box is standby. */
    fun sleep(): Boolean = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)

    /** The remote's arrows and OK (Android 13+: accessibility services can press them). */
    fun dpad(key: String): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 33) return false
        return performGlobalAction(when (key) {
            "up" -> GLOBAL_ACTION_DPAD_UP
            "down" -> GLOBAL_ACTION_DPAD_DOWN
            "left" -> GLOBAL_ACTION_DPAD_LEFT
            "right" -> GLOBAL_ACTION_DPAD_RIGHT
            "ok" -> GLOBAL_ACTION_DPAD_CENTER
            else -> return false
        })
    }

    /**
     * The home screens other than Veil installed on this TV (package, activity), e.g. Android TV's
     * com.google.android.tvlauncher or a TV maker's own launcher. Android's boot-time "FallbackHome"
     * in Settings is left out.
     */
    private val otherHomes: List<Pair<String, String>> by lazy {
        runCatching {
            packageManager.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY,
            ).map { it.activityInfo.packageName to it.activityInfo.name }
                .filter { (p, _) -> p != packageName && p != "com.android.settings" && p != "com.android.tv.settings" }
        }.getOrDefault(emptyList())
    }

    companion object {
        private const val GOOGLE_HOME = "com.google.android.apps.tv.launcherx"
        private const val TAG = "VeilCompanion"
        /** The running service (null when it's off), for the phone companion. */
        @Volatile var instance: HomeButtonService? = null
            private set
    }
}
