package uz.bilol.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class BilolAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: BilolAccessibilityService? = null

        fun isEnabled(): Boolean = instance != null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Hodisalarni kuzatish shart emas — faqat ovozli buyruq kelganda ekranni boshqaramiz.
    }

    override fun onInterrupt() {
        // Hech narsa qilmaymiz
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun goHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)

    fun goBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)

    fun openRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)

    fun openNotifications(): Boolean = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)

    fun openQuickSettings(): Boolean = performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)

    fun takeScreenshot(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
        } else {
            false
        }
    }

    fun lockScreen(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        } else {
            false
        }
    }

    fun scroll(forward: Boolean): Boolean {
        val root = rootInActiveWindow
        if (root != null) {
            val action = if (forward) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            } else {
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            }
            if (tryScrollNode(root, action)) return true
        }
        // Fallback: ekran markazidan surish (swipe)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val dm = resources.displayMetrics
            val x = dm.widthPixels * 0.5f
            val yStart = if (forward) dm.heightPixels * 0.75f else dm.heightPixels * 0.30f
            val yEnd = if (forward) dm.heightPixels * 0.25f else dm.heightPixels * 0.78f
            val path = Path().apply {
                moveTo(x, yStart)
                lineTo(x, yEnd)
            }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, 320))
                .build()
            return dispatchGesture(gesture, null, null)
        }
        return false
    }

    private fun tryScrollNode(node: AccessibilityNodeInfo, action: Int): Boolean {
        if (node.isScrollable) {
            if (node.performAction(action)) return true
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (tryScrollNode(child, action)) return true
        }
        return false
    }

    fun clickByText(query: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val q = query.trim().lowercase()
        if (q.isEmpty()) return false
        val target = findNodeByText(root, q) ?: return false
        var cur: AccessibilityNodeInfo? = target
        while (cur != null) {
            if (cur.isClickable) {
                return cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            cur = cur.parent
        }
        return false
    }

    private fun findNodeByText(node: AccessibilityNodeInfo, query: String): AccessibilityNodeInfo? {
        val txt = node.text?.toString()?.lowercase().orEmpty()
        val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
        if (txt.contains(query) || desc.contains(query)) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findNodeByText(child, query)
            if (found != null) return found
        }
        return null
    }

    fun typeText(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val target = if (focused != null && focused.isEditable) focused else findEditableNode(root)
        target ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun findEditableNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findEditableNode(child)
            if (found != null) return found
        }
        return null
    }

    fun readScreenSummary(maxChars: Int = 380): String {
        val root = rootInActiveWindow ?: return ""
        val parts = mutableListOf<String>()
        val seen = HashSet<String>()
        collectText(root, parts, seen, 30)
        val joined = parts.joinToString(". ").trim()
        return if (joined.length > maxChars) joined.take(maxChars) + "..." else joined
    }

    private fun collectText(
        node: AccessibilityNodeInfo,
        out: MutableList<String>,
        seen: MutableSet<String>,
        limit: Int
    ) {
        if (out.size >= limit) return
        val txt = node.text?.toString()?.trim().orEmpty()
        if (txt.length >= 2 && seen.add(txt)) {
            out.add(txt)
        }
        for (i in 0 until node.childCount) {
            if (out.size >= limit) return
            val child = node.getChild(i) ?: continue
            collectText(child, out, seen, limit)
        }
    }
}
