package ir.telequeue.app

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class TelegramPasteAccessibilityService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var lastPastedText: String? = null
    private var lastPastedAt: Long = 0L
    private var pendingClearCheck: Runnable? = null

    companion object {
        @Volatile
        var instance: TelegramPasteAccessibilityService? = null
            private set

        private val TELEGRAM_PACKAGES = setOf(
            "org.telegram.messenger",
            "org.telegram.messenger.web",
            "org.thunderdog.challegram",
            "org.telegram.plus",
            "ir.ilmili.telegraph"
        )
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        super.onDestroy()
        instance = null
        pendingClearCheck?.let { handler.removeCallbacks(it) }
    }

    override fun onInterrupt() {
        QueueStateCoordinator.stop()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg !in TELEGRAM_PACKAGES) return
        if (!QueueStateCoordinator.isRunning) return

        // پس از جایگذاری، کمی صبر می‌کنیم تا رویداد تغییر متن خود ما اشتباه گرفته نشود
        if (System.currentTimeMillis() - lastPastedAt < 450L) return

        val editNode = findTelegramInputNode(rootInActiveWindow) ?: return
        val currentText = extractActualText(editNode)

        // اگر فیلد تایپ خالی شده (کاربر دکمه ارسال را زده)، پیام بعدی را جایگذاری کن
        if (currentText.isEmpty() && QueueStateCoordinator.waitingForClear) {
            pendingClearCheck?.let { handler.removeCallbacks(it) }
            val task = Runnable {
                val latestNode = findTelegramInputNode(rootInActiveWindow) ?: return@Runnable
                if (extractActualText(latestNode).isEmpty() && QueueStateCoordinator.isRunning) {
                    val nextMsg = QueueStateCoordinator.consumeNextOnClear(this)
                    if (nextMsg != null) {
                        pasteIntoNode(latestNode, nextMsg)
                    }
                }
            }
            pendingClearCheck = task
            handler.postDelayed(task, 320L)
        }
    }

    fun pasteNow(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val editNode = findTelegramInputNode(root) ?: return false
        return pasteIntoNode(editNode, text)
    }

    private fun pasteIntoNode(node: AccessibilityNodeInfo, text: String): Boolean {
        lastPastedText = text
        lastPastedAt = System.currentTimeMillis()

        // فوکوس روی فیلد تایپ تلگرام و جایگذاری بدون کلیک روی دکمه ارسال
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val setSuccess = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (setSuccess) {
            return true
        }

        // روش پشتیبان با کلیپ‌بورد و ACTION_PASTE
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("TeleQueue", text))
        return node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    private fun extractActualText(node: AccessibilityNodeInfo): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText) {
            return ""
        }
        val raw = node.text?.toString() ?: ""
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            node.hintText?.toString()
        } else {
            null
        }
        if (hint != null && raw == hint) return ""
        return raw.trim()
    }

    private fun findTelegramInputNode(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (root == null) return null
        if (root.isEditable && root.isVisibleToUser) {
            return root
        }
        for (i in 0 until root.childCount) {
            val child = root.getChild(i) ?: continue
            val match = findTelegramInputNode(child)
            if (match != null) return match
        }
        return null
    }
}
