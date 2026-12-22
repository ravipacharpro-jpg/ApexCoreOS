package com.apexcore.os.phone

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

data class IndexedUiNode(
    val id: Int,
    val label: String,
    val editable: Boolean,
    val bounds: Rect
)

/**
 * SkySurf & OpenPhoneUse inspired AccessibilityService:
 * reads interactive screen elements, caches bounds, and executes tap, type, scroll, and app launch.
 */
class ApexAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: ApexAccessibilityService? = null
            private set

        fun isConnected(): Boolean = instance != null
    }

    @Volatile
    private var lastNodes: List<IndexedUiNode> = emptyList()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun readScreenSummary(maxItems: Int = 30): List<String> {
        val root = rootInActiveWindow ?: return emptyList()
        val collected = mutableListOf<IndexedUiNode>()
        collectNodes(root, collected, maxItems)
        lastNodes = collected
        return collected.map { node ->
            val kind = if (node.editable) "field" else "btn"
            "[${node.id}] $kind: ${node.label}"
        }
    }

    private fun collectNodes(
        node: AccessibilityNodeInfo?,
        out: MutableList<IndexedUiNode>,
        maxItems: Int
    ) {
        if (node == null || out.size >= maxItems) return
        val label = (node.text ?: node.contentDescription)?.toString()?.trim().orEmpty()
        if (label.isNotEmpty() && !node.isPassword && (node.isClickable || node.isEditable)) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (!rect.isEmpty) {
                out.add(
                    IndexedUiNode(
                        id = out.size + 1,
                        label = label,
                        editable = node.isEditable,
                        bounds = rect
                    )
                )
            }
        }
        for (i in 0 until node.childCount) {
            if (out.size >= maxItems) break
            collectNodes(node.getChild(i), out, maxItems)
        }
    }

    fun tapByIndex(index: Int): Boolean {
        val target = lastNodes.firstOrNull { it.id == index } ?: return false
        return tapPoint(target.bounds.centerX().toFloat(), target.bounds.centerY().toFloat())
    }

    fun tapByLabel(query: String): Boolean {
        if (lastNodes.isEmpty()) readScreenSummary()
        val target = lastNodes.firstOrNull {
            it.label.contains(query, ignoreCase = true)
        } ?: return false
        return tapPoint(target.bounds.centerX().toFloat(), target.bounds.centerY().toFloat())
    }

    fun tapPoint(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 80))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun typeText(indexOrNull: Int?, text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val targetNode = if (indexOrNull != null) {
            val cached = lastNodes.firstOrNull { it.id == indexOrNull }
            if (cached != null) findEditableNear(root, cached.bounds) else findFirstEditable(root)
        } else {
            root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFirstEditable(root)
        } ?: return false

        if (targetNode.isPassword) return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun findEditableNear(node: AccessibilityNodeInfo?, targetBounds: Rect): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable) {
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r == targetBounds) return node
        }
        for (i in 0 until node.childCount) {
            findEditableNear(node.getChild(i), targetBounds)?.let { return it }
        }
        return null
    }

    private fun findFirstEditable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable && !node.isPassword) return node
        for (i in 0 until node.childCount) {
            findFirstEditable(node.getChild(i))?.let { return it }
        }
        return null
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
