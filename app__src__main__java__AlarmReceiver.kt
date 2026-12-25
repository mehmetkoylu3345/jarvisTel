package com.jarvis.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.view.KeyEvent

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val kind = i.getStringExtra("k") ?: "wa"
        val n = i.getStringExtra("n") ?: ""
        val t = i.getStringExtra("t") ?: ""
        val id = i.getIntExtra("id", 1)
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (kind == "wa" || kind == "remind") Scheduled.remove(c, id)

        if (kind == "pray_refresh") {
            val pr = goAsync()
            Thread {
                try {
                    PrayerAlerts.refresh(c.applicationContext)
                } catch (e: Exception) {
                } finally {
                    pr.finish()
                }
            }.start()
            return
        }

        if (kind == "prayer") {
            PrayerAlerts.notify(c, t, n)
            if (c.getSharedPreferences("jarvis", Context.MODE_PRIVATE).getBoolean("pray_voice", false)) {
                BatteryAlert.speak(c, t)
            }
            return
        }

        if (kind == "sleep") {
            try {
                val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
            } catch (e: Exception) {}
            if (i.getBooleanExtra("lock", false)) JarvisService.nav("lock")
            return
        }

        if (kind == "routine") {
            val rid = i.getIntExtra("rid", -1)
            val r = Routines.byId(c, rid) ?: return
            Routines.schedule(c, r)
            if (!r.on) return
            val nid = 5000 + rid
            val go = Intent(c, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("cmd", r.cmd).putExtra("routine", true).putExtra("nid", nid)
            try {
                nm.createNotificationChannel(
                    NotificationChannel("mem_remind", "Karrivan hatırlatıcılar", NotificationManager.IMPORTANCE_HIGH)
                )
                val pi = PendingIntent.getActivity(c, nid, go, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                val nt = Notification.Builder(c, "mem_remind")
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle("Karrivan rutini")
                    .setContentText(r.cmd)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build()
                nm.notify(nid, nt)
            } catch (e: Exception) {}
            val app = c.applicationContext
            JarvisService.unlockThen(app) {
                try { app.startActivity(go) } catch (e: Exception) {}
            }
            return
        }

        if (kind == "remind") {
            try {
                nm.createNotificationChannel(
                    NotificationChannel("mem_remind", "Karrivan hatırlatıcılar", NotificationManager.IMPORTANCE_HIGH)
                )
                val open = PendingIntent.getActivity(
                    c, id, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
                )
                val nt = Notification.Builder(c, "mem_remind")
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle("Karrivan hatırlatıcı")
                    .setContentText(t)
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build()
                nm.notify(id, nt)
            } catch (e: Exception) {}
            return
        }

        if (n.isEmpty()) return
        val go = Intent(c, SendActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("n", n).putExtra("t", t).putExtra("id", id)
        val pi = PendingIntent.getActivity(c, id, go, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        try {
            nm.createNotificationChannel(
                NotificationChannel("jarvis_send", "Karrivan zamanlı mesaj", NotificationManager.IMPORTANCE_HIGH)
            )
            val nt = Notification.Builder(c, "jarvis_send")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Karrivan: mesaj zamanı")
                .setContentText("Göndermek için dokun: $t")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            nm.notify(id, nt)
        } catch (e: Exception) {}
        val app = c.applicationContext
        JarvisService.unlockThen(app) {
            try { app.startActivity(go) } catch (e: Exception) {}
        }
    }
}
