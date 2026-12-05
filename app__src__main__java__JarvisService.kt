package com.jarvis.app

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class JarvisService : AccessibilityService() {

    companion object {
        @Volatile private var armedUntil = 0L
        @Volatile private var inst: JarvisService? = null

        fun arm() {
            armedUntil = System.currentTimeMillis() + 25000
            inst?.startPolling()
        }

        fun nav(cmd: String): Boolean {
            val svc = inst ?: return false
            val act = when (cmd) {
                "home" -> AccessibilityService.GLOBAL_ACTION_HOME
                "back" -> AccessibilityService.GLOBAL_ACTION_BACK
                "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
                "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
                "quicksettings" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
                "powermenu" -> AccessibilityService.GLOBAL_ACTION_POWER_DIALOG
                "screenshot" -> if (Build.VERSION.SDK_INT >= 28) AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT else return false
                "lock" -> if (Build.VERSION.SDK_INT >= 28) AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN else return false
                else -> return false
            }
            return svc.performGlobalAction(act)
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val poll = object : Runnable {
        override fun run() {
            if (System.currentTimeMillis() > armedUntil) return
            if (trySend()) {
                armedUntil = 0
                return
            }
            handler.postDelayed(this, 700)
        }
    }

    override fun onServiceConnected() {
        inst = this
    }

    override fun onDestroy() {
        if (inst === this) inst = null
        super.onDestroy()
    }

    fun startPolling() {
        handler.removeCallbacks(poll)
        handler.postDelayed(poll, 1500)
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        if (System.currentTimeMillis() > armedUntil) return
        if (trySend()) armedUntil = 0
    }

    private fun trySend(): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString() ?: return false
        if (!pkg.startsWith("com.whatsapp")) return false
        return findSend(root)
    }

    private fun findSend(n: AccessibilityNodeInfo?): Boolean {
        if (n == null) return false
        val id = n.viewIdResourceName ?: ""
        val d = n.contentDescription?.toString()?.trim() ?: ""
        if (id.endsWith(":id/send") || d.equals("Gönder", true) || d.equals("Send", true)) {
            if (clickNode(n)) return true
        }
        for (i in 0 until n.childCount) {
            if (findSend(n.getChild(i))) return true
        }
        return false
    }

    private fun clickNode(n: AccessibilityNodeInfo?): Boolean {
        var x = n
        while (x != null) {
            if (x.isClickable && x.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            x = x.parent
        }
        return false
    }

    override fun onInterrupt() {}
}
