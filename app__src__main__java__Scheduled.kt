package com.jarvis.app

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject

class Sched(val id: Int, val kind: String, val n: String, val text: String, val at: Long, val who: String)

object Scheduled {
    private fun prefs(c: Context) = c.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    fun load(ctx: Context): MutableList<Sched> {
        val out = mutableListOf<Sched>()
        try {
            val a = JSONArray(prefs(ctx).getString("sched", "[]") ?: "[]")
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out.add(Sched(o.getInt("id"), o.getString("k"), o.optString("n"), o.optString("t"), o.getLong("at"), o.optString("w")))
            }
        } catch (e: Exception) {}
        return out
    }

    private fun save(ctx: Context, l: List<Sched>) {
        val a = JSONArray()
        for (s in l) {
            a.put(JSONObject().put("id", s.id).put("k", s.kind).put("n", s.n).put("t", s.text).put("at", s.at).put("w", s.who))
        }
        prefs(ctx).edit().putString("sched", a.toString()).apply()
    }

    fun add(ctx: Context, s: Sched) {
        val l = load(ctx)
        l.removeAll { it.id == s.id }
        l.add(s)
        save(ctx, l)
    }

    fun remove(ctx: Context, id: Int) {
        val l = load(ctx)
        if (l.removeAll { it.id == id }) save(ctx, l)
    }

    private fun pi(ctx: Context, s: Sched): PendingIntent {
        val i = Intent(ctx, AlarmReceiver::class.java)
            .putExtra("k", s.kind).putExtra("n", s.n).putExtra("t", s.text).putExtra("id", s.id)
        return PendingIntent.getBroadcast(ctx, s.id, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun schedule(ctx: Context, s: Sched) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val show = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        try {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(s.at, show), pi(ctx, s))
        } catch (e: SecurityException) {
            try {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, s.at, pi(ctx, s))
            } catch (e2: Exception) {}
        }
    }

    fun cancel(ctx: Context, s: Sched) {
        (ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pi(ctx, s))
        remove(ctx, s.id)
    }

    /** Telefon yeniden başlayınca çağrılır: gelecekteki planları yeniden kurar, kaçırılanları işler. */
    fun rescheduleAll(ctx: Context) {
        val now = System.currentTimeMillis()
        for (s in load(ctx)) {
            if (s.at > now) {
                schedule(ctx, s)
            } else if (now - s.at < 20L * 60L * 1000L) {
                // Kısa süre önce kaçırıldı: hemen çalıştır.
                ctx.sendBroadcast(
                    Intent(ctx, AlarmReceiver::class.java)
                        .putExtra("k", s.kind).putExtra("n", s.n).putExtra("t", s.text).putExtra("id", s.id)
                )
            } else {
                try {
                    val nm = ctx.getSystemService(NotificationManager::class.java)
                    nm.createNotificationChannel(
                        NotificationChannel("mem_remind", "Karrivan hatırlatıcılar", NotificationManager.IMPORTANCE_HIGH)
                    )
                    val nt = Notification.Builder(ctx, "mem_remind")
                        .setSmallIcon(android.R.drawable.ic_dialog_info)
                        .setContentTitle("Karrivan: telefon kapalıyken kaçan planlı öğe")
                        .setContentText((if (s.who.isNotEmpty()) s.who else s.n) + ": " + s.text)
                        .setAutoCancel(true)
                        .build()
                    nm.notify(6000 + (s.id and 0xFFF), nt)
                } catch (e: Exception) {}
                remove(ctx, s.id)
            }
        }
    }
}
