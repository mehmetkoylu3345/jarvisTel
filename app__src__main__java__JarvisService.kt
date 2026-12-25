package com.jarvis.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class JarvisService : AccessibilityService() {

    companion object {
        @Volatile private var armedUntil = 0L
        @Volatile private var inst: JarvisService? = null
        @Volatile var unlockLog = "—"
        @Volatile var screenReadOn = false
        @Volatile var lastScreen = ""
        @Volatile var lastScreenPkg = ""
        @Volatile var lastScreenTime = 0L

        fun setScreenRead(on: Boolean) {
            screenReadOn = on
            if (!on) lastScreen = ""
            inst?.applyScope()
        }

        fun screenInfo(): String {
            if (!isOn()) return "EKRAN_OKUMA_KAPALI: Erişilebilirlik hizmeti açık değil. Kullanıcıya ⚙ menüsünden açmasını söyle."
            if (!screenReadOn) return "EKRAN_OKUMA_KAPALI: Ekran okuma özelliği kapalı. Kullanıcıya ⚙ menüsünden “Ekran okuma” seçeneğini açmasını söyle."
            if (lastScreen.isBlank()) return "Okunabilir bir ekran metni yakalanamadı. Kullanıcı önce başka bir uygulamada ilgili ekranı açıp sonra Karrivan’i çağırmalı."
            val age = (System.currentTimeMillis() - lastScreenTime) / 1000
            return "Ekran içeriği (uygulama: $lastScreenPkg, $age sn önce):\n" + lastScreen.take(5000)
        }

        fun isOn(): Boolean = inst != null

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

        /** Kilitliyse (ve kullanıcı izin verdiyse) önce kilidi açmayı dener, sonra [then] çalışır. */
        fun unlockThen(ctx: Context, then: () -> Unit) {
            val svc = inst
            val prefs = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
            val pin = PinVault.load(ctx)
            if (svc == null || pin == null || !prefs.getBoolean("pin_unlock", false)) {
                then()
                return
            }
            Handler(Looper.getMainLooper()).post { svc.beginUnlock(pin, then) }
        }
    }

    private val handler = Handler(Looper.getMainLooper())

    // ---------------------------------------------------------------- WhatsApp gönder tuşu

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

    private val allowedPkgs = arrayOf(
        "com.whatsapp", "com.whatsapp.w4b", "com.android.systemui", "com.android.keyguard", "com.miui.keyguard"
    )

    fun applyScope() {
        try {
            val info = serviceInfo ?: return
            info.packageNames = if (screenReadOn) null else allowedPkgs
            serviceInfo = info
        } catch (e: Exception) {}
    }

    private var lastS = ""

    private fun collect(n: AccessibilityNodeInfo?, sb: StringBuilder) {
        if (n == null || sb.length > 6000) return
        if (!n.isPassword && n.isVisibleToUser) {
            val t = n.text?.toString()?.trim() ?: ""
            val d = n.contentDescription?.toString()?.trim() ?: ""
            val x = if (t.isNotEmpty()) t else d
            if (x.isNotEmpty() && x != lastS) {
                sb.append(x).append('\n')
                lastS = x
            }
        }
        for (i in 0 until n.childCount) collect(n.getChild(i), sb)
    }

    private val capture = Runnable {
        try {
            val root = rootInActiveWindow
            val pkg = root?.packageName?.toString()
            if (root != null && pkg != null && pkg != packageName && pkg != "com.android.systemui") {
                lastS = ""
                val sb = StringBuilder()
                collect(root, sb)
                val t = sb.toString().trim()
                if (t.isNotEmpty()) {
                    lastScreen = t
                    lastScreenPkg = pkg
                    lastScreenTime = System.currentTimeMillis()
                }
            }
        } catch (e: Exception) {}
    }

    override fun onServiceConnected() {
        inst = this
        screenReadOn = getSharedPreferences("jarvis", Context.MODE_PRIVATE).getBoolean("screen_read", false)
        applyScope()
        BatteryAlert.ensure(this)
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (inst === this) inst = null
        handler.removeCallbacksAndMessages(null)
        return super.onUnbind(intent)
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
        if (screenReadOn && e != null) {
            val p = e.packageName?.toString()
            if (p != null && p != packageName && p != "com.android.systemui") {
                handler.removeCallbacks(capture)
                handler.postDelayed(capture, 800)
            }
        }
        if (System.currentTimeMillis() > armedUntil) return
        if (trySend()) armedUntil = 0
    }

    private fun trySend(): Boolean = try {
        val root = rootInActiveWindow
        val pkg = root?.packageName?.toString()
        pkg != null && pkg.startsWith("com.whatsapp") && findSend(root)
    } catch (e: Exception) {
        CrashLog.record(this, "erişilebilirlik: mesaj gönderme", e, false)
        false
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

    // ---------------------------------------------------------------- kilit açma (deneysel)

    private var pendingThen: (() -> Unit)? = null
    private var unlockPin = ""
    private var unlockTries = 0
    private var typing = false

    private fun keyguardLocked(): Boolean =
        (getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked

    fun beginUnlock(pin: String, then: () -> Unit) {
        if (!keyguardLocked()) {
            then()
            return
        }
        pendingThen = then
        unlockPin = pin
        unlockTries = 0
        typing = false
        unlockLog = "Ekran uyandırılıyor"
        wakeScreen()
        handler.removeCallbacks(unlockStep)
        handler.postDelayed(unlockStep, 900)
    }

    @Suppress("DEPRECATION")
    private fun wakeScreen() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val wl = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "Karrivan:unlock"
            )
            wl.acquire(15000)
        } catch (e: Exception) {}
    }

    private val unlockStep = object : Runnable {
        override fun run() {
            if (!keyguardLocked()) {
                finishUnlock(true, "")
                return
            }
            if (typing) {
                handler.postDelayed(this, 500)
                return
            }
            unlockTries++
            if (unlockTries > 25) {
                finishUnlock(false, "zaman aşımı (PIN ekranı bulunamadı)")
                return
            }
            if (runCatching { findDigit(rootInActiveWindow, '1') }.getOrNull() != null) {
                typePin()
            } else {
                unlockLog = "PIN ekranı aranıyor ($unlockTries)"
                swipeUp()
                handler.postDelayed(this, 900)
            }
        }
    }

    private fun swipeUp() {
        try {
            val dm = resources.displayMetrics
            val x = dm.widthPixels / 2f
            val path = Path()
            path.moveTo(x, dm.heightPixels * 0.85f)
            path.lineTo(x, dm.heightPixels * 0.25f)
            val g = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, 300))
                .build()
            dispatchGesture(g, null, null)
        } catch (e: Exception) {}
    }

    private fun findDigit(n: AccessibilityNodeInfo?, d: Char): AccessibilityNodeInfo? {
        if (n == null) return null
        val s = d.toString()
        val t = n.text?.toString()?.trim()
        val c = n.contentDescription?.toString()?.trim()
        if (t == s || c == s) return n
        for (i in 0 until n.childCount) {
            val r = findDigit(n.getChild(i), d)
            if (r != null) return r
        }
        return null
    }

    private fun clickEnter(n: AccessibilityNodeInfo?): Boolean {
        if (n == null) return false
        val id = n.viewIdResourceName ?: ""
        val c = n.contentDescription?.toString()?.trim() ?: ""
        if (id.endsWith("key_enter") || c.equals("Enter", true) || c.equals("Giriş", true) ||
            c.equals("Tamam", true) || c.equals("OK", true)
        ) {
            if (clickNode(n)) return true
        }
        for (i in 0 until n.childCount) {
            if (clickEnter(n.getChild(i))) return true
        }
        return false
    }

    private fun typePin() {
        typing = true
        unlockLog = "PIN giriliyor"
        val digits = unlockPin.filter { it.isDigit() }
        var idx = 0
        val step = object : Runnable {
            override fun run() {
                val root = runCatching { rootInActiveWindow }.getOrNull()
                if (idx < digits.length) {
                    val clicked = runCatching { clickNode(findDigit(root, digits[idx])) }.getOrDefault(false)
                    if (!clicked) {
                        finishUnlock(false, "tuş bulunamadı (${digits[idx]})")
                        return
                    }
                    idx++
                    handler.postDelayed(this, 220)
                } else {
                    runCatching { clickEnter(root) }
                    handler.postDelayed({
                        if (keyguardLocked()) finishUnlock(false, "PIN kabul edilmedi") else finishUnlock(true, "")
                    }, 1600)
                }
            }
        }
        handler.post(step)
    }

    private fun finishUnlock(ok: Boolean, why: String) {
        typing = false
        unlockLog = if (ok) "Kilit açıldı" else "Açılamadı: $why"
        val prefs = getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        if (ok) {
            prefs.edit().putInt("pin_fail", 0).apply()
        } else if (why == "PIN kabul edilmedi") {
            val f = prefs.getInt("pin_fail", 0) + 1
            prefs.edit().putInt("pin_fail", f).apply()
            if (f >= 2) {
                prefs.edit().putBoolean("pin_unlock", false).apply()
                unlockLog += " — yanlış PIN riski nedeniyle özellik kapatıldı"
            }
        }
        val t = pendingThen
        pendingThen = null
        t?.invoke()
    }

    override fun onInterrupt() {}
}
