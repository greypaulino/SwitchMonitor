package com.greypaulino.switchmonitor.data

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/**
 * Lets the computer that is showing this phone's screen touch it: taps, swipes and the Back / Home / Recents keys.
 * It exists only while the person turned it on in Android's Accessibility settings, and it obeys only the computer that
 * the screen is being shown on, only while that is happening. It reads nothing from the screen.
 */
class MirrorControl : AccessibilityService() {
    override fun onServiceConnected() { instance = this; on.value = true; runCatching { unrotate() } }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (MirrorService.active.value) checkPinSoon()
        // Only after the person tapped "turn on USB tethering": the Settings page in front is worked on, for a few seconds.
        if (UsbTether.armedUntil != 0L && UsbTether.isSettings(event?.packageName)) UsbTether.work(this)
    }
    override fun onInterrupt() { }
    override fun onUnbind(intent: android.content.Intent?): Boolean { android.util.Log.w("MirrorControl", "unbound"); instance = null; on.value = false; return super.onUnbind(intent) }
    override fun onDestroy() { android.util.Log.w("MirrorControl", "destroyed"); instance = null; on.value = false; super.onDestroy() }

    @Volatile private var busy = 0L
    @Volatile private var hidden = false

    /** Android 13+: the service writes into the field the way a keyboard does (no flicker, the field knows what is its own text and what is a hint). */
    @androidx.annotation.RequiresApi(33)
    override fun onCreateInputMethod(): android.accessibilityservice.InputMethod = android.accessibilityservice.InputMethod(this)

    private fun connection(): android.accessibilityservice.InputMethod.AccessibilityInputConnection? =
        if (Build.VERSION.SDK_INT >= 33) inputMethod?.currentInputConnection else null

    private fun press(ic: android.accessibilityservice.InputMethod.AccessibilityInputConnection, code: Int, meta: Int = 0) {
        val t = android.os.SystemClock.uptimeMillis()
        ic.sendKeyEvent(android.view.KeyEvent(t, t, android.view.KeyEvent.ACTION_DOWN, code, 0, meta))
        ic.sendKeyEvent(android.view.KeyEvent(t, t, android.view.KeyEvent.ACTION_UP, code, 0, meta))
    }

    private fun edit(ic: android.accessibilityservice.InputMethod.AccessibilityInputConnection, key: String, shift: Boolean, ctrl: Boolean) {
        val meta = (if (shift) android.view.KeyEvent.META_SHIFT_ON else 0) or (if (ctrl) android.view.KeyEvent.META_CTRL_ON else 0)
        val around = ic.getSurroundingText(20000, 20000, 0)
        val selected = around?.let { if (it.selectionStart != it.selectionEnd) it.text.substring(minOf(it.selectionStart, it.selectionEnd), maxOf(it.selectionStart, it.selectionEnd)) else "" }.orEmpty()
        when (key) {
            "backspace" -> if (selected.isNotEmpty()) ic.commitText("", 1, null) else if (ctrl) press(ic, android.view.KeyEvent.KEYCODE_DEL, meta) else ic.deleteSurroundingText(1, 0)
            "delete" -> if (selected.isNotEmpty()) ic.commitText("", 1, null) else if (ctrl) press(ic, android.view.KeyEvent.KEYCODE_FORWARD_DEL, meta) else ic.deleteSurroundingText(0, 1)
            "left" -> press(ic, android.view.KeyEvent.KEYCODE_DPAD_LEFT, meta)
            "right" -> press(ic, android.view.KeyEvent.KEYCODE_DPAD_RIGHT, meta)
            "home" -> press(ic, android.view.KeyEvent.KEYCODE_MOVE_HOME, meta)
            "end" -> press(ic, android.view.KeyEvent.KEYCODE_MOVE_END, meta)
            "all" -> ic.performContextMenuAction(android.R.id.selectAll)
            "enter" -> {
                val info = if (Build.VERSION.SDK_INT >= 33) inputMethod?.currentInputEditorInfo else null
                val action = (info?.imeOptions ?: 0) and android.view.inputmethod.EditorInfo.IME_MASK_ACTION
                val multi = info != null && (info.inputType and android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
                if (!multi && action != android.view.inputmethod.EditorInfo.IME_ACTION_NONE && action != android.view.inputmethod.EditorInfo.IME_ACTION_UNSPECIFIED) ic.performEditorAction(action)
                else press(ic, android.view.KeyEvent.KEYCODE_ENTER)
            }
            "copy", "cut" -> if (selected.isNotEmpty()) {
                Remote.sendToTarget(JSONObject().put("type", "clip").put("id", java.util.UUID.randomUUID().toString().replace("-", ""))
                    .put("text", selected.take(100_000)).put("from", MyDevices.deviceId), targetDevice())
                if (key == "cut") ic.commitText("", 1, null)
            }
        }
    }

    private fun gesture(path: Path, ms: Long) {
        if (Build.VERSION.SDK_INT < 24) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now < busy) return   // the last one is still going: a flood of commands is not queued up
        busy = now + ms + 30
        val stroke = GestureDescription.StrokeDescription(path, 0, ms.coerceAtLeast(1))
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    // ---- Typing: into the field that has the cursor, from the keyboard of the computer ----

    private var shadow: Triple<String, Int, Int>? = null   // what was just written, for the moment Android has not shown it yet
    private var shadowAt = 0L

    private var notedAt = 0L

    /** Tells the computer why something did not work (it goes to its log), at most every two seconds. */
    private fun note(text: String) {
        android.util.Log.w("MirrorControl", text)
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - notedAt < 2000) return
        notedAt = now
        Remote.sendToTarget(JSONObject().put("type", "mirrorNote").put("text", text), MirrorService.targetDevice())
    }

    private fun focusedEditable(n: android.view.accessibility.AccessibilityNodeInfo, depth: Int = 0): android.view.accessibility.AccessibilityNodeInfo? {
        if (depth > 40) return null
        if (n.isEditable && n.isFocused) return n
        for (i in 0 until n.childCount) n.getChild(i)?.let { c -> focusedEditable(c, depth + 1)?.let { return it } }
        return null
    }

    private fun field(): android.view.accessibility.AccessibilityNodeInfo? {
        val root = rootInActiveWindow
        if (root == null) { note("Typing: Android gave no access to the screen's fields. Turn SwitchMonitor off and on again in Accessibility."); return null }
        root.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT)?.let { if (it.isEditable) return it }
        root.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)?.let { if (it.isEditable) return it }
        focusedEditable(root)?.let { return it }
        note("Typing: no text field has the cursor. Tap one first.")
        return null
    }

    // ---- What is under the mouse of the computer: text, something to press, or nothing ----

    private var probedAt = 0L
    private var lastKind = ""

    private fun deepest(n: android.view.accessibility.AccessibilityNodeInfo, x: Int, y: Int, depth: Int): android.view.accessibility.AccessibilityNodeInfo? {
        if (depth > 40) return null
        val r = android.graphics.Rect()
        n.getBoundsInScreen(r)
        if (!n.isVisibleToUser || !r.contains(x, y)) return null
        for (i in n.childCount - 1 downTo 0) n.getChild(i)?.let { c -> deepest(c, x, y, depth + 1)?.let { return it } }
        return n
    }

    private fun probe(px: Float, py: Float) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - probedAt < 60) return
        probedAt = now
        val root = rootInActiveWindow ?: return
        val (w, h) = size()
        val hit = deepest(root, (px * w).toInt(), (py * h).toInt(), 0)
        var kind = "arrow"
        if (hit != null) {
            if (hit.isEditable || (Build.VERSION.SDK_INT >= 33 && hit.isTextSelectable)) kind = "text"
            else {
                var p: android.view.accessibility.AccessibilityNodeInfo? = hit
                var d = 0
                while (p != null && d < 8) { if (p.isClickable || p.isLongClickable) { kind = "hand"; break }; p = p.parent; d++ }
            }
        }
        if (kind == lastKind) return
        lastKind = kind
        Remote.sendToTarget(JSONObject().put("type", "mirrorCursor").put("kind", kind), MirrorService.targetDevice())
    }

    /** While the computer drives the phone its own keyboard stays down; with the screen no longer shown it comes back. */
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val restore = Runnable { hidden = false; applyKeyboard(false) }

    /** A command from the computer's keyboard or mouse: the phone's own keyboard stays down while that goes on, and comes back a few seconds after it stops. */
    private fun drive() {
        if (!hidden) { hidden = true; applyKeyboard(true) }
        main.removeCallbacks(restore)
        main.postDelayed(restore, 8000)
    }

    private fun applyKeyboard(hidden: Boolean) {
        if (Build.VERSION.SDK_INT < 24) return
        runCatching { softKeyboardController.setShowMode(if (hidden) android.accessibilityservice.AccessibilityService.SHOW_MODE_HIDDEN else android.accessibilityservice.AccessibilityService.SHOW_MODE_AUTO) }
    }

    /** The text of the field, where the cursor (or the selection) is: start and end. */
    private fun read(n: android.view.accessibility.AccessibilityNodeInfo): Triple<String, Int, Int> {
        val now = android.os.SystemClock.elapsedRealtime()
        shadow?.let { if (now - shadowAt < 300) return it }
        val hint = Build.VERSION.SDK_INT >= 26 && (n.isShowingHintText || (n.hintText != null && n.text?.toString() == n.hintText.toString()))
        val text = if (hint) "" else n.text?.toString() ?: ""
        var a = n.textSelectionStart
        var b = n.textSelectionEnd
        if (hint || a < 0 || b < 0 || a > text.length || b > text.length) { a = text.length; b = a }
        return Triple(text, minOf(a, b), maxOf(a, b))
    }

    private fun write(n: android.view.accessibility.AccessibilityNodeInfo, text: String, cursorStart: Int, cursorEnd: Int = cursorStart) {
        n.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT,
            android.os.Bundle().apply { putCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) })
        n.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_SELECTION, android.os.Bundle().apply {
            putInt(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursorStart)
            putInt(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursorEnd)
        })
        shadow = Triple(text, cursorStart, cursorEnd)
        shadowAt = android.os.SystemClock.elapsedRealtime()
    }

    // ---- The lock screen has no text field: what is typed on the computer presses the keys of its number pad ----

    // Android leaves the PIN pad out of the captured picture: the computer draws dots over it. Only how many digits are told, never which.
    private var pinDigits = 0
    private var pinTold = -1   // -1: the computer draws nothing
    private var pinWaiting = false
    private val pinCheck = Runnable { pinWaiting = false; tellPin() }

    private fun checkPinSoon() {
        if (pinWaiting) return
        pinWaiting = true
        main.postDelayed(pinCheck, 200)
    }

    private fun tellPin() {
        val pad = MirrorService.active.value && getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked &&
            rootInActiveWindow?.findAccessibilityNodeInfosByViewId("com.android.systemui:id/key1")?.any { it.isVisibleToUser } == true
        if (!pad) pinDigits = 0
        val say = if (pad) pinDigits else -1
        if (say == pinTold) return
        pinTold = say
        Remote.sendToTarget(JSONObject().put("type", "mirrorPin").put("count", say), MirrorService.targetDevice())
    }

    private val pinLength = 4

    // All the digits are in and the phone stays locked: with no Enter key to press, Android has already refused it and emptied the pad.
    private val pinRefused = Runnable {
        val enter = rootInActiveWindow?.findAccessibilityNodeInfosByViewId("com.android.systemui:id/key_enter")?.any { it.isVisibleToUser } == true
        if (!enter) { pinDigits = 0; tellPin() }
    }

    private fun pinTyped(id: String) {
        main.removeCallbacks(pinRefused)
        pinDigits = when (id) {
            "delete_button" -> (pinDigits - 1).coerceAtLeast(0)
            "key_enter" -> 0
            else -> if (pinDigits >= pinLength) 0 else pinDigits + 1   // one more than the PIN holds starts over
        }
        tellPin()
        if (pinDigits == pinLength) main.postDelayed(pinRefused, 1200)
    }

    /** A click of the computer's mouse that lands on a key of the pad counts too. */
    private fun pinTapped(x: Int, y: Int) {
        if (!getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) return
        val root = rootInActiveWindow ?: return
        val box = android.graphics.Rect()
        for (id in (0..9).map { "key$it" } + listOf("delete_button", "key_enter")) {
            val key = root.findAccessibilityNodeInfosByViewId("com.android.systemui:id/$id").firstOrNull { it.isVisibleToUser } ?: continue
            key.getBoundsInScreen(box)
            if (box.contains(x, y)) { pinTyped(id); return }
        }
    }

    private fun lockKey(id: String): Boolean {
        if (!getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) return false
        val key = rootInActiveWindow?.findAccessibilityNodeInfosByViewId("com.android.systemui:id/$id")?.firstOrNull { it.isVisibleToUser } ?: return false
        val done = key.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
        if (done) pinTyped(id)
        return done
    }

    @Synchronized private fun typeText(s: String) {
        // Every digit must reach the pad; anything else (or no pad in front) goes on to the text field.
        if (s.isNotEmpty() && s.all { it in '0'..'9' } && s.all { lockKey("key$it") }) return
        connection()?.let { it.commitText(s, 1, null); return }
        val n = field() ?: return
        val (text, lo, hi) = read(n)
        write(n, text.substring(0, lo) + s + text.substring(hi), lo + s.length)
    }

    @Synchronized private fun editField(key: String, shift: Boolean, ctrl: Boolean) {
        if (key == "backspace" && lockKey("delete_button")) return
        if (key == "enter" && lockKey("key_enter")) return
        connection()?.let { edit(it, key, shift, ctrl); return }
        val n = field() ?: return
        val (text, lo, hi) = read(n)
        when (key) {
            "backspace" -> if (hi > lo) write(n, text.removeRange(lo, hi), lo) else if (lo > 0) write(n, text.removeRange(lo - 1, lo), lo - 1)
            "delete" -> if (hi > lo) write(n, text.removeRange(lo, hi), lo) else if (lo < text.length) write(n, text.removeRange(lo, lo + 1), lo)
            "left" -> { val p = if (hi > lo) lo else (lo - 1).coerceAtLeast(0); write(n, text, p) }
            "right" -> { val p = if (hi > lo) hi else (hi + 1).coerceAtMost(text.length); write(n, text, p) }
            "home" -> write(n, text, 0)
            "end" -> write(n, text, text.length)
            "all" -> write(n, text, 0, text.length)
            "enter" -> {
                // "Search", "Go", "Send"... when the field has such a key; a new line when it is a longer text.
                val done = Build.VERSION.SDK_INT >= 30 && n.performAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                if (!done && n.isMultiLine) write(n, text.substring(0, lo) + "\n" + text.substring(hi), lo + 1)
            }
            "copy", "cut" -> {
                if (hi > lo) {
                    // What is selected goes to the computer's clipboard the way the shared clipboard sends it.
                    Remote.sendToTarget(JSONObject().put("type", "clip").put("id", java.util.UUID.randomUUID().toString().replace("-", ""))
                        .put("text", text.substring(lo, hi).take(100_000)).put("from", MyDevices.deviceId), targetDevice())
                    if (key == "cut") write(n, text.removeRange(lo, hi), lo)
                }
            }
        }
    }

    private fun targetDevice() = MirrorService.targetDevice()

    // Kept on disk: an update or a crash while the screen is turned must not leave the person's rotation setting changed.
    private fun rotationKept() = getSharedPreferences("rotation", android.content.Context.MODE_PRIVATE)

    /** Turns the phone's screen on its side or upright, as the person asked on the computer. Needs the "change system settings" access, which only the person can give. */
    private fun rotate(landscape: Boolean) {
        if (!android.provider.Settings.System.canWrite(this)) {
            note("To turn the screen, allow SwitchMonitor to change system settings (Android Settings, Apps, SwitchMonitor, Modify system settings).")
            runCatching {
                startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_WRITE_SETTINGS, android.net.Uri.parse("package:$packageName")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            return
        }
        val resolver = contentResolver
        if (!rotationKept().contains("auto")) {
            rotationKept().edit()
                .putInt("auto", android.provider.Settings.System.getInt(resolver, android.provider.Settings.System.ACCELEROMETER_ROTATION, 0))
                .putInt("turn", android.provider.Settings.System.getInt(resolver, android.provider.Settings.System.USER_ROTATION, 0))
                .commit()
        }
        android.provider.Settings.System.putInt(resolver, android.provider.Settings.System.ACCELEROMETER_ROTATION, 0)
        android.provider.Settings.System.putInt(resolver, android.provider.Settings.System.USER_ROTATION, if (landscape) android.view.Surface.ROTATION_90 else android.view.Surface.ROTATION_0)
    }

    /** The phone turns as it did before the computer turned it. */
    private fun unrotate() {
        val kept = rotationKept()
        if (!kept.contains("auto") || !android.provider.Settings.System.canWrite(this)) return
        android.provider.Settings.System.putInt(contentResolver, android.provider.Settings.System.USER_ROTATION, kept.getInt("turn", 0))
        android.provider.Settings.System.putInt(contentResolver, android.provider.Settings.System.ACCELEROMETER_ROTATION, kept.getInt("auto", 0))
        kept.edit().clear().commit()
    }

    private fun size(): Pair<Int, Int> {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION") getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(metrics)
        return metrics.widthPixels to metrics.heightPixels
    }

    // ---- The mouse of another device: Android has no pointer of its own, so one is drawn and its clicks are touches ----

    private var cursor: android.view.View? = null
    private var cx = -1f
    private var cy = -1f
    private var pressedAt = 0L
    private var pressX = 0f
    private var pressY = 0f
    private var wheelX = 0
    private var wheelY = 0
    private var shiftHeld = false
    private var ctrlHeld = false
    private val hideCursor = Runnable { cursor?.animate()?.alpha(0f)?.setDuration(300)?.start() }

    private fun showCursor() {
        val manager = getSystemService(android.view.WindowManager::class.java)
        val side = (22 * resources.displayMetrics.density).toInt()
        val place = android.view.WindowManager.LayoutParams(side, side, android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            android.graphics.PixelFormat.TRANSLUCENT).apply { gravity = android.view.Gravity.TOP or android.view.Gravity.LEFT; x = (cx - side / 2).toInt(); y = (cy - side / 2).toInt() }
        if (Build.VERSION.SDK_INT >= 28) place.layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        val shown = cursor
        if (shown == null) {
            val dot = android.view.View(this).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(0x667FC8FF)
                    setStroke((2 * resources.displayMetrics.density).toInt(), 0xFF7FC8FF.toInt())
                }
            }
            runCatching { manager.addView(dot, place); cursor = dot }
        } else runCatching { shown.animate().cancel(); shown.alpha = 1f; manager.updateViewLayout(shown, place) }
        main.removeCallbacks(hideCursor)
        main.postDelayed(hideCursor, 2000)
    }

    private val wheel = object : Runnable {
        override fun run() {
            if (wheelX == 0 && wheelY == 0) return
            if (android.os.SystemClock.elapsedRealtime() < busy) { main.postDelayed(this, 40); return }
            val (w, h) = size()
            // A notch (120) moves what is under the pointer about an eighth of the screen, the way a finger would.
            val dx = (-wheelX / 120f * w / 8f).coerceIn(-w / 2f, w / 2f)
            val dy = (wheelY / 120f * h / 8f).coerceIn(-h / 2f, h / 2f)
            wheelX = 0; wheelY = 0
            val fromX = cx.coerceIn(1f, w - 2f)
            val fromY = cy.coerceIn(1f, h - 2f)
            gesture(Path().apply { moveTo(fromX, fromY); lineTo((fromX + dx).coerceIn(1f, w - 2f), (fromY + dy).coerceIn(1f, h - 2f)) }, 220)
        }
    }

    private fun point(m: JSONObject) {
        val (w, h) = size()
        if (cx < 0) { cx = w / 2f; cy = h / 2f }
        when (m.optString("op")) {
            "move" -> { cx += m.optInt("dx") * 1.6f; cy += m.optInt("dy") * 1.6f }
            "at" -> { cx = m.optInt("x") / 65535f * w; cy = m.optInt("y") / 65535f * h }
        }
        cx = cx.coerceIn(0f, w - 1f)
        cy = cy.coerceIn(0f, h - 1f)
        when (m.optString("op")) {
            "move", "at" -> showCursor()
            "btn" -> {
                showCursor()
                val down = m.optBoolean("down")
                when (m.optString("b")) {
                    "right" -> if (down) performGlobalAction(GLOBAL_ACTION_BACK)
                    "middle" -> if (down) performGlobalAction(GLOBAL_ACTION_HOME)
                    else -> if (down) { pressedAt = android.os.SystemClock.elapsedRealtime(); pressX = cx; pressY = cy }
                    else if (pressedAt != 0L) {
                        val held = android.os.SystemClock.elapsedRealtime() - pressedAt
                        pressedAt = 0
                        val still = kotlin.math.hypot(cx - pressX, cy - pressY) < 24
                        if (still) gesture(Path().apply { moveTo(pressX, pressY); lineTo(pressX + 1, pressY) }, if (held > 500) 700 else 40)
                        else gesture(Path().apply { moveTo(pressX, pressY); lineTo(cx, cy) }, held.coerceIn(150, 1000))
                    }
                }
            }
            "wheel" -> {
                if (m.optBoolean("h")) wheelX += m.optInt("d") else wheelY += m.optInt("d")
                main.removeCallbacks(wheel)
                main.postDelayed(wheel, 60)
            }
            "text" -> typeText(m.optString("s").take(200))
            "key" -> {
                val down = !m.optBoolean("up")
                when (val vk = m.optInt("vk")) {
                    16, 160, 161 -> shiftHeld = down
                    17, 162, 163 -> ctrlHeld = down
                    27 -> if (down) performGlobalAction(GLOBAL_ACTION_BACK)
                    else -> if (down) mapOf(8 to "backspace", 13 to "enter", 46 to "delete", 37 to "left", 39 to "right", 36 to "home", 35 to "end")[vk]
                        ?.let { editField(it, shiftHeld, ctrlHeld) }
                }
            }
        }
    }

    private fun run(m: JSONObject) {
        val (w, h) = size()
        fun x(name: String) = (m.optDouble(name, -1.0).toFloat()).takeIf { it in 0f..1f }
        when (m.optString("op")) {
            "tap", "hold" -> {
                val px = x("x") ?: return
                val py = x("y") ?: return
                pinTapped((px * w).toInt(), (py * h).toInt())
                gesture(Path().apply { moveTo(px * w, py * h); lineTo(px * w + 1, py * h) }, if (m.optString("op") == "hold") 700 else 40)
            }
            "swipe" -> {
                val x1 = x("x") ?: return
                val y1 = x("y") ?: return
                val x2 = x("x2") ?: return
                val y2 = x("y2") ?: return
                gesture(Path().apply { moveTo(x1 * w, y1 * h); lineTo(x2 * w, y2 * h) }, m.optLong("ms", 250).coerceIn(30, 2000))
            }
            "rotate" -> rotate(m.optString("to") == "landscape")
            "probe" -> { val px = x("x") ?: return; val py = x("y") ?: return; probe(px, py) }
            "text" -> typeText(m.optString("s").take(5000))
            "edit" -> editField(m.optString("key"), m.optBoolean("shift"), m.optBoolean("ctrl"))
            "key" -> when (m.optString("key")) {
                "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
                "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
                "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            }
        }
    }

    companion object {
        @Volatile private var instance: MirrorControl? = null

        /** Whether the person turned this on in Android's Accessibility settings. */
        val on = MutableStateFlow(false)

        val enabled get() = instance != null

        /** The running service, whose standing lets it open Settings without the person tapping anything. */
        fun service(): Context? = instance



        /** Whether it is turned on in Android's Accessibility settings (read from the settings, not from whether it is running now). */
        fun allowed(context: Context): Boolean {
            val name = android.content.ComponentName(context, MirrorControl::class.java).flattenToString()
            val list = android.provider.Settings.Secure.getString(context.contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            return list.split(':').any { it.equals(name, ignoreCase = true) }
        }

        /** A command from [device]: done only while this screen is being shown on that very computer. */
        fun handle(device: String, message: JSONObject) {
            val service = instance ?: return
            if (!MirrorService.active.value || !MirrorService.isTarget(device)) return
            if (!MirrorService.control.value) return   // shown only to be watched
            if (message.optString("op") != "probe") {
                service.drive()
                // The screen went dark while being shown: the first click or key from the computer wakes it.
                if (!service.getSystemService(android.os.PowerManager::class.java).isInteractive) {
                    com.greypaulino.switchmonitor.WakeShareActivity.open(service)
                    return
                }
            }
            runCatching { service.run(message) }
        }

        /** The mouse and keyboard of another device of the group, on this screen. */
        fun mouse(message: JSONObject) {
            val service = instance ?: return
            service.main.post { runCatching { service.point(message) } }
        }

        /** Locks the phone, as its power button would. */
        fun lock() { if (Build.VERSION.SDK_INT >= 28) instance?.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) }

        /** The screen is not being shown any more: the phone's own keyboard may come up again. */
        fun release() { instance?.let { it.pinTold = -1; it.pinDigits = 0; it.main.removeCallbacks(it.restore); it.hidden = false; it.applyKeyboard(false); runCatching { it.unrotate() } } }

        private const val SECURE = "android.permission.WRITE_SECURE_SETTINGS"

        private fun canWriteSettings(context: Context) =
            context.checkSelfPermission(SECURE) == android.content.pm.PackageManager.PERMISSION_GRANTED

        private fun write(context: Context, on: Boolean): Boolean {
            val name = android.content.ComponentName(context, MirrorControl::class.java).flattenToString()
            val resolver = context.contentResolver
            val list = (android.provider.Settings.Secure.getString(resolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "")
                .split(':').filter { it.isNotEmpty() && !it.equals(name, ignoreCase = true) }
            return runCatching {
                android.provider.Settings.Secure.putString(resolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (if (on) list + name else list).joinToString(":"))
                if (on) android.provider.Settings.Secure.putInt(resolver, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 1)
                true
            }.getOrDefault(false)
        }

        /**
         * The switch of the Screen tab. When Android was told once (adb) to let this app change that setting, it turns the service on or
         * off by itself; otherwise it opens Accessibility settings, where the person does it. What the person chose is remembered.
         */
        fun setAllowed(context: Context, on: Boolean) {
            context.getSharedPreferences("switchmonitor", Context.MODE_PRIVATE).edit().putBoolean("touch", on).apply()
            if (canWriteSettings(context) && write(context, on)) return
            if (on) openSettings(context)
        }

        /** Android turns the service off when the app is force-stopped (swiping it away on some phones): it is turned on again if the person wanted it and this is allowed. */
        fun ensure(context: Context) {
            if (!context.getSharedPreferences("switchmonitor", Context.MODE_PRIVATE).getBoolean("touch", false)) return
            if (!allowed(context) && canWriteSettings(context)) write(context, true)
        }

        fun openSettings(context: Context) {
            Remote.notice("Find SwitchMonitor and turn it on. If Android says it is restricted: App info, the three dots, Allow restricted settings.")
            runCatching {
                context.startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }
}
