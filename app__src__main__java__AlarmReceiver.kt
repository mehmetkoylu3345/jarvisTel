package com.jarvis.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val n = i.getStringExtra("n") ?: return
        val t = i.getStringExtra("t") ?: ""
        val id = i.getIntExtra("id", 1)
        val go = Intent(c, SendActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("n", n).putExtra("t", t).putExtra("id", id)
        val pi = PendingIntent.getActivity(c, id, go, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        try {
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel("jarvis_send", "Jarvis zamanlı mesaj", NotificationManager.IMPORTANCE_HIGH)
            )
            val nt = Notification.Builder(c, "jarvis_send")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Jarvis: mesaj zamanı")
                .setContentText("Göndermek için dokun: $t")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            nm.notify(id, nt)
        } catch (e: Exception) {}
        try { c.startActivity(go) } catch (e: Exception) {}
    }
}
