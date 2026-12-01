package com.jarvis.app

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class JarvisService : AccessibilityService() {

    companion object {
        @Volatile private var armedUntil = 0L
        fun arm() { armedUntil = System.currentTimeMillis() + 20000 }
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        if (System.currentTimeMillis() > armedUntil) return
        val pkg = e?.packageName?.toString() ?: return
        if (!pkg.startsWith("com.whatsapp")) return
        val root = rootInActiveWindow ?: return

        val byId = root.findAccessibilityNodeInfosByViewId("$pkg:id/send")
        for (n in byId) {
            if (clickNode(n)) { armedUntil = 0; return }
        }
        for (t in listOf("Gönder", "Send")) {
            for (n in root.findAccessibilityNodeInfosByText(t)) {
                if (n.contentDescription?.toString().equals(t, true) && clickNode(n)) {
                    armedUntil = 0
                    return
                }
            }
        }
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
