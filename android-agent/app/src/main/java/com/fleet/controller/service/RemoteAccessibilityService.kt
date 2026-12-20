package com.fleet.controller.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject

class RemoteAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: RemoteAccessibilityService? = null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    private fun screenDimensions(): Pair<Int, Int> {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            bounds.width().coerceAtLeast(1) to bounds.height().coerceAtLeast(1)
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
        }
    }

    fun tap(nx: Double, ny: Double): Boolean {
        val (w, h) = screenDimensions()
        val x = (nx.coerceIn(0.0, 1.0) * w).toFloat()
        val y = (ny.coerceIn(0.0, 1.0) * h).toFloat()
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun swipe(nx1: Double, ny1: Double, nx2: Double, ny2: Double, durationMs: Long): Boolean {
        val (w, h) = screenDimensions()
        val x1 = (nx1.coerceIn(0.0, 1.0) * w).toFloat()
        val y1 = (ny1.coerceIn(0.0, 1.0) * h).toFloat()
        val x2 = (nx2.coerceIn(0.0, 1.0) * w).toFloat()
        val y2 = (ny2.coerceIn(0.0, 1.0) * h).toFloat()
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val dur = durationMs.coerceIn(80L, 2000L)
        val stroke = GestureDescription.StrokeDescription(path, 0L, dur)
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun performAction(actionName: String): Boolean {
        val code = when (actionName.lowercase()) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            "power_dialog" -> GLOBAL_ACTION_POWER_DIALOG
            "lock_screen" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_LOCK_SCREEN else return false
            "take_screenshot" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_TAKE_SCREENSHOT else return false
            else -> return false
        }
        return performGlobalAction(code)
    }

    fun inputText(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findFirstEditable(root)
            ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun findFirstEditable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val match = findFirstEditable(child)
            if (match != null) return match
        }
        return null
    }

    private fun clickNodeMatching(labels: Set<String>): Boolean {
        val root = rootInActiveWindow ?: return false
        fun walk(node: AccessibilityNodeInfo?): Boolean {
            if (node == null) return false
            val t = node.text?.toString()?.trim().orEmpty()
            val d = node.contentDescription?.toString()?.trim().orEmpty()
            val id = node.viewIdResourceName?.substringAfterLast('/')?.lowercase().orEmpty()
            if (node.isVisibleToUser && (labels.contains(t.lowercase()) || labels.contains(d.lowercase()) || labels.contains(id))) {
                var target: AccessibilityNodeInfo? = node
                while (target != null && !target.isClickable) target = target.parent
                if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            }
            for (i in 0 until node.childCount) {
                if (walk(node.getChild(i))) return true
            }
            return false
        }
        return walk(root)
    }

    private fun findPatternBounds(node: AccessibilityNodeInfo?): android.graphics.Rect? {
        if (node == null) return null
        val cls = node.className?.toString().orEmpty().lowercase()
        val vid = node.viewIdResourceName?.lowercase().orEmpty()
        if (cls.contains("pattern") || vid.contains("lockpattern") || vid.contains("patternview")) {
            val r = android.graphics.Rect()
            node.getBoundsInScreen(r)
            if (r.width() > 200 && r.height() > 200) return r
        }
        for (i in 0 until node.childCount) {
            val found = findPatternBounds(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    private fun drawPatternUnlock(patternStr: String): Boolean {
        val rawDots = patternStr.removePrefix("pattern:")
            .split("-", ",", " ")
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it in 1..9 }
        if (rawDots.size < 4) return false

        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()
        val bounds = findPatternBounds(rootInActiveWindow)
        fun dotPt(dot: Int): Pair<Float, Float> {
            val row = (dot - 1) / 3
            val col = (dot - 1) % 3
            return if (bounds != null) {
                val cellW = bounds.width() / 3f
                val cellH = bounds.height() / 3f
                Pair(bounds.left + cellW * (col + 0.5f), bounds.top + cellH * (row + 0.5f))
            } else {
                val colRatios = floatArrayOf(0.22f, 0.50f, 0.78f)
                val rowRatios = floatArrayOf(0.57f, 0.69f, 0.81f)
                Pair(w * colRatios[col], h * rowRatios[row])
            }
        }
        val path = Path()
        val first = dotPt(rawDots[0])
        path.moveTo(first.first, first.second)
        for (i in 1 until rawDots.size) {
            val p = dotPt(rawDots[i])
            path.lineTo(p.first, p.second)
        }
        val duration = (rawDots.size * 150L).coerceIn(450L, 1800L)
        val stroke = GestureDescription.StrokeDescription(path, 0L, duration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchGesture(gesture, null, null)
        Thread.sleep(duration + 500L)
        performGlobalAction(GLOBAL_ACTION_HOME)
        return ok
    }

    fun unlockWithPasscode(passcode: String): Boolean {
        if (passcode.isBlank()) return false
        swipe(0.5, 0.88, 0.5, 0.22, 260L)
        Thread.sleep(650L)

        // 0) Saved 3x3 Pattern Lock (e.g. "pattern:1-4-7-8-9")
        if (passcode.startsWith("pattern:")) {
            return drawPatternUnlock(passcode)
        }

        // 1) Direct password input box (for alphanumeric / password locks)
        if (inputText(passcode)) {
            clickNodeMatching(setOf("enter", "ok", "done", "confirm", "check", "key_enter", "submit"))
            Thread.sleep(550L)
            performGlobalAction(GLOBAL_ACTION_HOME)
            return true
        }

        // 2) Numeric PIN keypad nodes by text / description / viewId
        var tapped = 0
        for (ch in passcode) {
            if (!ch.isDigit()) continue
            val ds = ch.toString()
            if (clickNodeMatching(setOf(ds, "key$ds", "pin_key_$ds", "digit$ds", "num_$ds", "key_$ds"))) {
                tapped++
                Thread.sleep(110L)
            }
        }
        if (tapped > 0) {
            Thread.sleep(140L)
            clickNodeMatching(setOf("enter", "ok", "done", "confirm", "check", "key_enter", "done_button"))
            Thread.sleep(550L)
            performGlobalAction(GLOBAL_ACTION_HOME)
            return true
        }

        // 3) Coordinate keypad fallback (standard Android / HyperOS 3x4 PIN layout)
        val digitCoords = mapOf(
            '1' to (0.22 to 0.56), '2' to (0.50 to 0.56), '3' to (0.78 to 0.56),
            '4' to (0.22 to 0.65), '5' to (0.50 to 0.65), '6' to (0.78 to 0.65),
            '7' to (0.22 to 0.74), '8' to (0.50 to 0.74), '9' to (0.78 to 0.74),
            '0' to (0.50 to 0.83)
        )
        for (ch in passcode) {
            val pt = digitCoords[ch] ?: continue
            tap(pt.first, pt.second)
            Thread.sleep(130L)
        }
        tap(0.78, 0.83)
        Thread.sleep(550L)
        performGlobalAction(GLOBAL_ACTION_HOME)
        return true
    }

    fun dumpUiTree(): JSONArray {
        val arr = JSONArray()
        val root = rootInActiveWindow ?: return arr
        val (w, h) = screenDimensions()
        val rect = Rect()

        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null || arr.length() >= 150) return
            if (node.isVisibleToUser) {
                node.getBoundsInScreen(rect)
                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val viewId = node.viewIdResourceName?.substringAfterLast('/').orEmpty()
                if (node.isClickable || text.isNotEmpty() || desc.isNotEmpty()) {
                    val cx = rect.centerX().toDouble() / w.toDouble()
                    val cy = rect.centerY().toDouble() / h.toDouble()
                    arr.put(JSONObject().apply {
                        put("text", text)
                        put("desc", desc)
                        put("view_id", viewId)
                        put("cls", node.className?.toString()?.substringAfterLast('.').orEmpty())
                        put("clickable", node.isClickable)
                        put("nx", cx.coerceIn(0.0, 1.0))
                        put("ny", cy.coerceIn(0.0, 1.0))
                    })
                }
            }
            for (i in 0 until node.childCount) {
                walk(node.getChild(i))
            }
        }

        walk(root)
        return arr
    }
}
