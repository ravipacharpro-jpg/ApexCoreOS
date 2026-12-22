package com.apexcore.os.phone

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * SkySurf & OpenPhoneUse inspired AccessibilityService:
 * reads interactive screen elements as compact text and executes taps/scrolls/global actions.
 */
class ApexAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: ApexAccessibilityService? = null
            private set

        fun isConnected(): Boolean = instance != null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Screen state updates on demand when agents query readScreenSummary()
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun readScreenSummary(maxItems: Int = 25): List<String> {
        val root = rootInActiveWindow ?: return emptyList()
        val items = mutableListOf<String>()
        collectNodes(root, items, maxItems)
        return items
    }

    private fun collectNodes(node: AccessibilityNodeInfo?, out: MutableList<String>, maxItems: Int) {
        if (node == null || out.size >= maxItems) return
        val label = (node.text ?: node.contentDescription)?.toString()?.trim().orEmpty()
        if (label.isNotEmpty() && !node.isPassword && (node.isClickable || node.isEditable)) {
            val kind = if (node.isEditable) "field" else "btn"
            out.add("[${out.size + 1}] $kind: $label")
        }
        for (i in 0 until node.childCount) {
            if (out.size >= maxItems) break
            collectNodes(node.getChild(i), out, maxItems)
        }
    }

    fun scroll(down: Boolean): Boolean {
        val metrics = resources.displayMetrics
        val x = metrics.widthPixels / 2f
        val startY = if (down) metrics.heightPixels * 0.72f else metrics.heightPixels * 0.28f
        val endY = if (down) metrics.heightPixels * 0.28f else metrics.heightPixels * 0.72f
        val path = Path().apply {
            moveTo(x, startY)
            lineTo(x, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 260))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun launchAppByName(query: String): Boolean {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(intent, 0)
        val match = apps.firstOrNull {
            it.loadLabel(pm).toString().contains(query, ignoreCase = true)
        } ?: return false
        val launchIntent = pm.getLaunchIntentForPackage(match.activityInfo.packageName) ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(launchIntent)
        return true
    }
}
