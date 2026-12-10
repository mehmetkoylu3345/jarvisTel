package com.jarvis.app

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.speech.tts.TextToSpeech
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class Msg(val sender: String, val text: String, val app: String, val time: Long, val action: Notification.Action?)

class MemNotifService : NotificationListenerService() {

    companion object {
        private val recent = ArrayList<Msg>()
        @Volatile var connected = false
        private val tr = Locale("tr", "TR")
        private val names = mapOf(
            "com.whatsapp" to "WhatsApp",
            "com.whatsapp.w4b" to "WhatsApp Business",
            "org.telegram.messenger" to "Telegram",
            "com.google.android.apps.messaging" to "Mesajlar",
            "com.samsung.android.messaging" to "Mesajlar",
            "com.android.mms" to "SMS",
            "org.thoughtcrime.securesms" to "Signal",
            "com.facebook.orca" to "Messenger",
            "com.instagram.android" to "Instagram"
        )

        fun snapshot(): List<Msg> = synchronized(recent) {
            val cut = System.currentTimeMillis() - 8L * 3600L * 1000L
            recent.removeAll { it.time < cut }
            recent.toList()
        }

        fun summary(): String {
            if (!connected) {
                return "BİLDİRİM_ERİŞİMİ_KAPALI: Bildirim erişimi verilmemiş. Kullanıcıya ⚙ menüsünden “Mesaj okuma (bildirim erişimi)” iznini vermesini söyle."
            }
            val l = snapshot()
            if (l.isEmpty()) return "Son 8 saatte yeni mesaj bildirimi yok."
            val f = SimpleDateFormat("HH:mm", tr)
            return l.takeLast(25).joinToString("\n") { "- ${it.sender} (${it.app}, ${f.format(Date(it.time))}): ${it.text}" }
        }

        /** Başarılıysa "OK", değilse kullanıcıya gösterilecek hata metni döner. */
        fun reply(ctx: Context, sender: String, text: String): String {
            val s = sender.lowercase(tr)
            val m = snapshot().lastOrNull {
                val n = it.sender.lowercase(tr)
                it.action != null && (n.contains(s) || s.contains(n))
            } ?: return "Bu kişiden cevaplanabilir yeni bir mesaj bildirimi bulamadım."
            val a = m.action ?: return "Bu mesaj bildirimi cevaplanamıyor."
            val ris = a.remoteInputs ?: return "Bu mesaj bildirimi cevaplanamıyor."
            val intent = Intent()
            val b = Bundle()
            for (r in ris) b.putCharSequence(r.resultKey, text)
            RemoteInput.addResultsToIntent(ris, intent, b)
            return try {
                a.actionIntent.send(ctx, 0, intent)
                "OK"
            } catch (e: Exception) {
                "Cevap gönderilemedi: " + (e.message ?: "hata")
            }
        }
    }

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val pending = ArrayList<String>()

    private fun carSpeak(t: String) {
        val prefs = getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        WakeService.pauseFor(10000)
        if (tts == null) {
            tts = TextToSpeech(applicationContext) { st ->
                if (st == TextToSpeech.SUCCESS) {
                    tts?.language = Locale("tr", "TR")
                    tts?.setSpeechRate(prefs.getInt("tts_rate", 100) / 100f)
                    tts?.setPitch(prefs.getInt("tts_pitch", 100) / 100f)
                    ttsReady = true
                    for (x in pending) tts?.speak(x, TextToSpeech.QUEUE_ADD, null, "car")
                    pending.clear()
                }
            }
        }
        if (ttsReady) tts?.speak(t, TextToSpeech.QUEUE_ADD, null, "car") else pending.add(t)
    }

    override fun onDestroy() {
        try { tts?.shutdown() } catch (e: Exception) {}
        super.onDestroy()
    }

    override fun onListenerConnected() {
        connected = true
        BatteryAlert.ensure(this)
    }

    override fun onListenerDisconnected() {
        connected = false
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName == packageName) return
        val n = sbn.notification ?: return
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        val known = names.containsKey(sbn.packageName)
        if (!known && n.category != Notification.CATEGORY_MESSAGE) return
        val ex = n.extras ?: return
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return
        val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString() ?: return
        var act: Notification.Action? = null
        val acts = n.actions
        if (acts != null) {
            for (a in acts) {
                val ri = a.remoteInputs
                if (ri != null && ri.isNotEmpty()) {
                    act = a
                    break
                }
            }
        }
        val app = names[sbn.packageName] ?: sbn.packageName
        val now = System.currentTimeMillis()
        synchronized(recent) {
            if (recent.any { it.sender == title && it.text == text && now - it.time < 60000L }) return
            recent.add(Msg(title, text, app, now, act))
            while (recent.size > 120) recent.removeAt(0)
        }
        if (CarMode.active && getSharedPreferences("jarvis", Context.MODE_PRIVATE).getBoolean("car_read", true)) {
            carSpeak("Yeni mesaj. $title. " + text.take(300))
        }
    }
}
