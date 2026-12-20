package com.ruslan.voicecontrol

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import org.json.JSONObject

class AppLearningAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile private var active: AppLearningAccessibilityService? = null

        fun performSavedAction(json: String): String {
            val service = active ?: return "Управление экраном не включено. Включи Wake-AK в специальных возможностях Android."
            return try {
                if (service.runSavedAction(JSONObject(json))) "Выполняю обученное действие."
                else "Не нашёл сохранённую кнопку. Открой нужный экран приложения и обучи действие заново."
            } catch (_: Exception) {
                "Не удалось выполнить действие. Попробуй записать кнопку ещё раз."
            }
        }
    }

    private var learningBadge: TextView? = null
    private var windowManager: WindowManager? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        active = this
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val prefs = getSharedPreferences("voice_settings", MODE_PRIVATE)
        if (!prefs.getBoolean("learning_active", false)) {
            removeLearningBadge()
            return
        }

        val expectedPackage = prefs.getString("learning_target_package", null) ?: return
        val eventPackage = event.packageName?.toString()

        // Show a small accessibility overlay when the selected app comes to foreground.
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            eventPackage == expectedPackage) {
            showLearningBadge()
            return
        }

        if (event.eventType != AccessibilityEvent.TYPE_VIEW_CLICKED) return
        val pkg = eventPackage ?: return
        if (pkg == packageName || pkg != expectedPackage) return

        val node = event.source ?: return
        try {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.isEmpty) return

            val label = listOf(
                node.text?.toString(),
                node.contentDescription?.toString(),
                node.viewIdResourceName?.substringAfterLast('/')
            ).firstOrNull { !it.isNullOrBlank() } ?: "Кнопка"

            val data = JSONObject().apply {
                put("package", pkg)
                put("viewId", node.viewIdResourceName ?: "")
                put("text", node.text?.toString() ?: "")
                put("description", node.contentDescription?.toString() ?: "")
                put("label", label)
                put("centerX", rect.centerX())
                put("centerY", rect.centerY())
            }
            prefs.edit()
                .putString("pending_learning", data.toString())
                .putBoolean("learning_active", false)
                .apply()
            removeLearningBadge()
        } finally {
            node.recycle()
        }
    }

    private fun showLearningBadge() {
        if (learningBadge != null) return
        val badge = TextView(this).apply {
            text = "Wake-AK • нажми нужную кнопку"
            textSize = 13f
            setTextColor(android.graphics.Color.WHITE)
            setPadding(18, 12, 18, 12)
            background = GradientDrawable().apply {
                setColor(0xE6222222.toInt())
                cornerRadius = 28f
                setStroke(2, 0xFF65B5FF.toInt())
            }
            elevation = 12f
            setOnClickListener {
                getSharedPreferences("voice_settings", MODE_PRIVATE)
                    .edit().putBoolean("learning_active", false).apply()
                removeLearningBadge()
            }
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 16
            y = 110
        }

        try {
            windowManager?.addView(badge, params)
            learningBadge = badge
        } catch (_: Exception) {
            learningBadge = null
        }
    }

    private fun removeLearningBadge() {
        val badge = learningBadge ?: return
        try {
            windowManager?.removeView(badge)
        } catch (_: Exception) {
        }
        learningBadge = null
    }

    private fun runSavedAction(action: JSONObject): Boolean {
        val targetPackage = action.optString("package")
        if (targetPackage.isBlank()) return false
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString() != targetPackage) return false
        val target = findMatchingNode(
            root,
            action.optString("viewId"),
            action.optString("text"),
            action.optString("description")
        )
        if (target != null) {
            val clicked = target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            target.recycle()
            if (clicked) return true
        }
        val x = action.optInt("centerX", -1)
        val y = action.optInt("centerY", -1)
        if (x < 0 || y < 0 || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 80))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun findMatchingNode(
        node: AccessibilityNodeInfo,
        viewId: String,
        text: String,
        description: String
    ): AccessibilityNodeInfo? {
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

    override fun onDestroy() {
        removeLearningBadge()
        if (active === this) active = null
        super.onDestroy()
    }
}
