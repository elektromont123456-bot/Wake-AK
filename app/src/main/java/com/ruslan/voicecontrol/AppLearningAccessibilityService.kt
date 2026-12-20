package com.ruslan.voicecontrol

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONObject

class AppLearningAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile private var active: AppLearningAccessibilityService? = null
        fun performSavedAction(json: String): String {
            val service = active ?: return "Управление экраном не включено. Включи Wake-AK в специальных возможностях Android."
            return try {
                if (service.runSavedAction(JSONObject(json))) "Выполняю обученное действие."
                else "Не нашёл сохранённую кнопку. Открой нужный экран приложения и обучи действие заново."
            } catch (_: Exception) { "Не удалось выполнить действие. Попробуй записать кнопку ещё раз." }
        }
    }

    override fun onServiceConnected() { super.onServiceConnected(); active = this }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_VIEW_CLICKED) return
        val prefs = getSharedPreferences("voice_settings", MODE_PRIVATE)
        if (!prefs.getBoolean("learning_active", false)) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName) return
        val expectedPackage = prefs.getString("learning_target_package", null) ?: return
        if (pkg != expectedPackage) return
        val node = event.source ?: return
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.isEmpty) { node.recycle(); return }
        val label = listOf(node.text?.toString(), node.contentDescription?.toString(),
            node.viewIdResourceName?.substringAfterLast('/')).firstOrNull { !it.isNullOrBlank() } ?: "Кнопка"
        val data = JSONObject().apply {
            put("package", pkg); put("viewId", node?.viewIdResourceName ?: "")
            put("text", node.text?.toString() ?: "")
            put("description", node.contentDescription?.toString() ?: "")
            put("label", label); put("centerX", rect.centerX()); put("centerY", rect.centerY())
        }
        prefs.edit().putString("pending_learning", data.toString()).putBoolean("learning_active", false).apply()
        node?.recycle()
    }

    private fun runSavedAction(action: JSONObject): Boolean {
        val targetPackage = action.optString("package")
        if (targetPackage.isBlank()) return false
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString() != targetPackage) return false
        val target = findMatchingNode(root, action.optString("viewId"), action.optString("text"), action.optString("description"))
        if (target != null) {
            val clicked = target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            target.recycle()
            if (clicked) return true
        }
        val x = action.optInt("centerX", -1); val y = action.optInt("centerY", -1)
        if (x < 0 || y < 0 || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 80)).build()
        return dispatchGesture(gesture, null, null)
    }

    private fun findMatchingNode(node: AccessibilityNodeInfo, viewId: String, text: String, description: String): AccessibilityNodeInfo? {
        val matches = (viewId.isNotBlank() && node.viewIdResourceName == viewId) ||
            (text.isNotBlank() && node.text?.toString() == text) ||
            (description.isNotBlank() && node.contentDescription?.toString() == description)
        if (matches) {
            val clickable = if (node.isClickable) node else node.parent
            if (clickable != null) return AccessibilityNodeInfo.obtain(clickable)
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findMatchingNode(child, viewId, text, description)
            child.recycle()
            if (found != null) return found
        }
        return null
    }
    override fun onInterrupt() {}
    override fun onDestroy() { if (active === this) active = null; super.onDestroy() }
}
