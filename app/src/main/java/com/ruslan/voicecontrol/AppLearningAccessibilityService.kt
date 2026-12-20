package com.ruslan.voicecontrol

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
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
import android.widget.LinearLayout
import android.widget.Button
import android.widget.Toast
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
    private var floatingPanel: LinearLayout? = null
    private var floatingParams: WindowManager.LayoutParams? = null
    private var panelWidth = 230
    private var collapsed = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        active = this
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        showFloatingPanel()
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

            // A clicked widget may be only an icon/text child. Walk upward to
            // capture the nearest clickable parent as well as the original node.
            var clickableNode: AccessibilityNodeInfo? = null
            var ancestor: AccessibilityNodeInfo? = AccessibilityNodeInfo.obtain(node)
            var depth = 0
            while (ancestor != null && depth < 6) {
                if (ancestor.isClickable || ancestor.isLongClickable) {
                    clickableNode = AccessibilityNodeInfo.obtain(ancestor)
                    break
                }
                val parent = ancestor.parent
                ancestor.recycle()
                ancestor = parent
                depth++
            }
            ancestor?.recycle()

            val actionRect = Rect()
            (clickableNode ?: node).getBoundsInScreen(actionRect)
            val actionNode = clickableNode ?: node
            val label = listOf(
                node.text?.toString(),
                node.contentDescription?.toString(),
                actionNode.text?.toString(),
                actionNode.contentDescription?.toString(),
                node.viewIdResourceName?.substringAfterLast('/'),
                actionNode.viewIdResourceName?.substringAfterLast('/')
            ).firstOrNull { !it.isNullOrBlank() } ?: "Кнопка"

            val data = JSONObject().apply {
                put("package", pkg)
                put("viewId", node.viewIdResourceName ?: "")
                put("text", node.text?.toString() ?: "")
                put("description", node.contentDescription?.toString() ?: "")
                put("className", node.className?.toString() ?: "")
                put("clickableViewId", actionNode.viewIdResourceName ?: "")
                put("clickableText", actionNode.text?.toString() ?: "")
                put("clickableDescription", actionNode.contentDescription?.toString() ?: "")
                put("clickableClass", actionNode.className?.toString() ?: "")
                put("label", label)
                put("centerX", actionRect.centerX())
                put("centerY", actionRect.centerY())
                put("bounds", JSONObject().apply {
                    put("left", actionRect.left); put("top", actionRect.top)
                    put("right", actionRect.right); put("bottom", actionRect.bottom)
                })
            }
            clickableNode?.recycle()

            val json = data.toString(2)
            prefs.edit()
                .putString("pending_learning", data.toString())
                .putBoolean("learning_active", false)
                .apply()

            // Copy the captured button description so the user can paste/share it.
            try {
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Wake-AK: код кнопки", json))
                Toast.makeText(this, "Данные кнопки скопированы. Открой Wake-AK и вставь команду.", Toast.LENGTH_LONG).show()
            } catch (_: Exception) {
                Toast.makeText(this, "Кнопка записана в Wake-AK.", Toast.LENGTH_LONG).show()
            }
            removeLearningBadge()
        } finally {
            node.recycle()
        }
    }


    private fun showFloatingPanel() {
        if (floatingPanel != null) return
        val prefs = getSharedPreferences("voice_settings", MODE_PRIVATE)
        panelWidth = prefs.getInt("floating_panel_width", 230).coerceIn(170, 330)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(8, 7, 8, 7)
            background = GradientDrawable().apply {
                setColor(0xEE202832.toInt())
                cornerRadius = 18f
                setStroke(2, 0xFF65B5FF.toInt())
            }
            elevation = 18f
        }
        val header = TextView(this).apply {
            text = "☰  WAKE-AK — перетащи"
            textSize = 14f
            setTextColor(android.graphics.Color.WHITE)
            setPadding(8, 8, 8, 8)
        }
        header.setOnTouchListener(object : android.view.View.OnTouchListener {
            var sx = 0
            var sy = 0
            var rx = 0f
            var ry = 0f
            override fun onTouch(v: android.view.View, e: android.view.MotionEvent): Boolean {
                val lp = floatingParams ?: return false
                if (e.action == android.view.MotionEvent.ACTION_DOWN) {
                    sx = lp.x; sy = lp.y; rx = e.rawX; ry = e.rawY
                    return true
                }
                if (e.action == android.view.MotionEvent.ACTION_MOVE) {
                    lp.x = (sx + (e.rawX-rx).toInt()).coerceAtLeast(0)
                    lp.y = (sy + (e.rawY-ry).toInt()).coerceAtLeast(0)
                    try { windowManager?.updateViewLayout(root, lp) } catch (_: Exception) {}
                    return true
                }
                return e.action == android.view.MotionEvent.ACTION_UP
            }
        })
        root.addView(header)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun addButton(label: String, action: () -> Unit) {
            row.addView(Button(this).apply {
                text = label
                textSize = 10f
                minWidth = 0
                setPadding(2, 2, 2, 2)
                setOnClickListener { action() }
            }, LinearLayout.LayoutParams(0, 44, 1f))
        }
        addButton("Команды") {
            try { startActivity(Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
        }
        addButton("Голос") {
            val running = prefs.getBoolean("voice_service_running", false)
            if (running) {
                stopService(Intent(this, VoiceControlService::class.java))
                prefs.edit().putBoolean("voice_service_running", false).apply()
            } else {
                try {
                    androidx.core.content.ContextCompat.startForegroundService(this, Intent(this, VoiceControlService::class.java))
                    prefs.edit().putBoolean("voice_service_running", true).apply()
                } catch (_: Exception) {}
            }
        }
        addButton("−") { changePanelWidth(-20) }
        addButton("+") { changePanelWidth(20) }
        root.addView(row)
        val fold = TextView(this).apply {
            text = "Свернуть / развернуть"
            gravity = Gravity.CENTER
            textSize = 11f
            setTextColor(android.graphics.Color.WHITE)
            setPadding(4, 7, 4, 4)
            setOnClickListener {
                collapsed = !collapsed
                row.visibility = if (collapsed) android.view.View.GONE else android.view.View.VISIBLE
                val lp = floatingParams
                if (lp != null) {
                    lp.width = if (collapsed) 150 else panelWidth
                    try { windowManager?.updateViewLayout(root, lp) } catch (_: Exception) {}
                }
            }
        }
        root.addView(fold)
        val params = WindowManager.LayoutParams(
            panelWidth, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 12; y = 150 }
        try {
            windowManager?.addView(root, params)
            floatingPanel = root
            floatingParams = params
        } catch (_: Exception) {}
    }

    private fun changePanelWidth(delta: Int) {
        panelWidth = (panelWidth + delta).coerceIn(170, 330)
        getSharedPreferences("voice_settings", MODE_PRIVATE).edit().putInt("floating_panel_width", panelWidth).apply()
        val lp = floatingParams ?: return
        if (!collapsed) {
            lp.width = panelWidth
            try { floatingPanel?.let { windowManager?.updateViewLayout(it, lp) } } catch (_: Exception) {}
        }
    }

    private fun removeFloatingPanel() {
        val panel = floatingPanel ?: return
        try { windowManager?.removeView(panel) } catch (_: Exception) {}
        floatingPanel = null
        floatingParams = null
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
        removeFloatingPanel()
        if (active === this) active = null
        super.onDestroy()
    }
}
