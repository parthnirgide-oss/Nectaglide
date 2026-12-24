package com.parth.nectaglide.core

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.parth.nectaglide.data.UiElementNode
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

class ActionAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: ActionAccessibilityService? = null
            private set

        private val _isConnected = MutableStateFlow(false)
        val isConnectedFlow: StateFlow<Boolean> = _isConnected.asStateFlow()

        @Volatile
        var currentForegroundPackage: String = ""
            private set

        val userTapCounter = AtomicLong(0L)
        val lastUiChangeMs = AtomicLong(0L)

        @Volatile
        var onEmergencyStopRequested: (() -> Unit)? = null

        @Volatile
        var onForegroundPackageChanged: ((String) -> Unit)? = null
    }

    private var lastVolDownMs = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isConnected.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                lastUiChangeMs.set(System.currentTimeMillis())
                userTapCounter.incrementAndGet()
                val pkg = event.packageName?.toString().orEmpty()
                if (pkg.isNotBlank() && pkg != currentForegroundPackage) {
                    currentForegroundPackage = pkg
                    onForegroundPackageChanged?.invoke(pkg)
                }
            }
            AccessibilityEvent.TYPE_VIEW_CLICKED,
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED,
            AccessibilityEvent.TYPE_VIEW_SCROLLED,
            AccessibilityEvent.TYPE_VIEW_SELECTED -> {
                lastUiChangeMs.set(System.currentTimeMillis())
                userTapCounter.incrementAndGet()
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                lastUiChangeMs.set(System.currentTimeMillis())
            }
        }
    }

    override fun onInterrupt() {}

    suspend fun awaitUiSettle(quietMs: Long = 160L, maxWaitMs: Long = 950L) {
        val start = System.currentTimeMillis()
        lastUiChangeMs.set(start)
        while (true) {
            val now = System.currentTimeMillis()
            val elapsed = now - start
            val quietFor = now - lastUiChangeMs.get()
            if (elapsed >= maxWaitMs) return
            if (elapsed >= 200L && quietFor >= quietMs) return
            delay(50L)
        }
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event != null &&
            event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN &&
            event.action == KeyEvent.ACTION_DOWN &&
            event.repeatCount == 0
        ) {
            val now = System.currentTimeMillis()
            if (now - lastVolDownMs <= 600L) {
                lastVolDownMs = 0L
                onEmergencyStopRequested?.invoke()
                return true
            }
            lastVolDownMs = now
        }
        return super.onKeyEvent(event)
    }

    override fun onDestroy() {
        instance = null
        _isConnected.value = false
        super.onDestroy()
    }

    fun captureUiNodes(screenWidth: Int, screenHeight: Int): List<UiElementNode> {
        val root = rootInActiveWindow ?: return emptyList()
        val result = mutableListOf<UiElementNode>()
        val seenBounds = HashSet<String>()
        var nextId = 1

        fun traverse(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 28 || result.size >= 75) return

            if (node.isVisibleToUser) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val validBounds = rect.width() >= 18 && rect.height() >= 18 &&
                    rect.right > 0 && rect.bottom > 0 &&
                    rect.left < screenWidth && rect.top < screenHeight

                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val isInteractive = node.isClickable || node.isEditable || node.isCheckable

                if (validBounds && (isInteractive || (text.isNotEmpty() && node.childCount == 0))) {
                    val key = "${rect.left / 12}_${rect.top / 12}_${rect.right / 12}_${rect.bottom / 12}"
                    if (seenBounds.add(key)) {
                        result.add(
                            UiElementNode(
                                id = nextId++,
                                text = text,
                                contentDesc = desc,
                                className = node.className?.toString().orEmpty(),
                                boundsLeft = rect.left.coerceIn(0, screenWidth),
                                boundsTop = rect.top.coerceIn(0, screenHeight),
                                boundsRight = rect.right.coerceIn(0, screenWidth),
                                boundsBottom = rect.bottom.coerceIn(0, screenHeight),
                                clickable = node.isClickable,
                                editable = node.isEditable
                            )
                        )
                    }
                }
            }

            for (i in 0 until node.childCount) {
                traverse(node.getChild(i), depth + 1)
            }
        }

        traverse(root, 0)
        return result
    }

    suspend fun performTap(x: Float, y: Float): Boolean = suspendCancellableCoroutine { cont ->
        val safeX = x.coerceAtLeast(1f)
        val safeY = y.coerceAtLeast(1f)
        val path = Path().apply { moveTo(safeX, safeY) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 65L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                if (cont.isActive) cont.resume(true)
            }
            override fun onCancelled(gestureDescription: GestureDescription?) {
                if (cont.isActive) cont.resume(false)
            }
        }, null)

        if (!dispatched && cont.isActive) cont.resume(false)
    }

    suspend fun performLongPress(x: Float, y: Float, durationMs: Long = 650L): Boolean = suspendCancellableCoroutine { cont ->
        val safeX = x.coerceAtLeast(1f)
        val safeY = y.coerceAtLeast(1f)
        val path = Path().apply { moveTo(safeX, safeY) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(450L, 1800L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                if (cont.isActive) cont.resume(true)
            }
            override fun onCancelled(gestureDescription: GestureDescription?) {
                if (cont.isActive) cont.resume(false)
            }
        }, null)

        if (!dispatched && cont.isActive) cont.resume(false)
    }

    suspend fun performSwipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long = 520L
    ): Boolean = suspendCancellableCoroutine { cont ->
        val path = Path().apply {
            moveTo(x1.coerceAtLeast(1f), y1.coerceAtLeast(1f))
            lineTo(x2.coerceAtLeast(1f), y2.coerceAtLeast(1f))
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(180L, 1200L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                if (cont.isActive) cont.resume(true)
            }
            override fun onCancelled(gestureDescription: GestureDescription?) {
                if (cont.isActive) cont.resume(false)
            }
        }, null)

        if (!dispatched && cont.isActive) cont.resume(false)
    }

    fun performTypeText(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFirstEditable(root) ?: return false

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            return true
        }

        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("nectaglide_input", text))
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        return target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    private fun findFirstEditable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val found = findFirstEditable(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    fun performBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun performHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
    fun performRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)
}
