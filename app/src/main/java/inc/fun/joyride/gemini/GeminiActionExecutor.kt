package inc.`fun`.joyride.gemini

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.WindowManager
import inc.`fun`.joyride.skydive.SkydiveWindows
import inc.`fun`.joyride.skydive.SkydiveEditor
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

internal object GeminiActionExecutor {
    private fun node(id: Int): AccessibilityNodeInfo? =
        SkydiveWindows.instance?.geminiSnapshotNode(id)

    suspend fun apply(action: JSONObject): Throwable? {
        val service = SkydiveWindows.instance
            ?: return IllegalStateException("Accessibility control is disabled")
        val type = action.optString("action")
        if (type in listOf("click", "text", "scroll", "swipe") &&
            !service.geminiSnapshotStillCurrent())
            return IllegalStateException("The screen changed; please repeat the command")
        return when (type) {
            "click" -> {
                val target = node(action.optInt("node", -1))
                if (target?.isEnabled == true && target.isClickable &&
                    target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) null
                else IllegalStateException("The requested node could not be clicked")
            }
            "text" -> {
                val target = node(action.optInt("node", -1))
                    ?: return IllegalStateException("The requested text field was not found")
                if (!action.has("text"))
                    return IllegalArgumentException("Text action is missing its content")
                val text = action.optString("text")
                if (!target.isEnabled || !target.isEditable || target.isPassword ||
                    SkydiveEditor.sensitive(target.inputType) || text.length > 8192)
                    return IllegalArgumentException("The requested field cannot safely accept text")
                target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                }
                if (target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) null
                else IllegalStateException("The requested text field could not be edited")
            }
            "scroll" -> {
                if (!action.has("node"))
                    return IllegalArgumentException("Scroll action is missing its target")
                val target = node(action.optInt("node", -1))
                    ?: return IllegalStateException("The requested scroll area was not found")
                if (!target.isScrollable)
                    return IllegalArgumentException("The requested node is not scrollable")
                val forward = action.optString("direction") != "up"
                if (target.performAction(if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) null
                else IllegalStateException("The screen could not be scrolled")
            }
            "back" -> if (service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)) null
            else IllegalStateException("Back could not be executed")
            "home" -> if (service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)) null
            else IllegalStateException("Home could not be executed")
            "recents" -> if (service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)) null
            else IllegalStateException("Recents could not be executed")
            "swipe" -> swipe(service, action)
            "done" -> null
            else -> IllegalArgumentException("Unsupported Gemini action")
        }
    }

    private suspend fun swipe(service: SkydiveWindows, action: JSONObject): Throwable? {
        val bounds = service.getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds
        val x1 = action.optDouble("x1", Double.NaN)
        val y1 = action.optDouble("y1", Double.NaN)
        val x2 = action.optDouble("x2", Double.NaN)
        val y2 = action.optDouble("y2", Double.NaN)
        if (listOf(x1, y1, x2, y2).any { it.isNaN() } ||
            listOf(x1, x2).any { it < bounds.left || it >= bounds.right } ||
            listOf(y1, y2).any { it < bounds.top || it >= bounds.bottom })
            return IllegalArgumentException("Swipe coordinates are outside the screen")
        val path = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 350))
            .build()
        return suspendCancellableCoroutine { continuation ->
            val accepted = service.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (continuation.isActive) continuation.resume(null)
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (continuation.isActive)
                        continuation.resume(IllegalStateException("Swipe was cancelled"))
                }
            }, null)
            if (!accepted && continuation.isActive)
                continuation.resume(IllegalStateException("Swipe could not be started"))
        }
    }
}
