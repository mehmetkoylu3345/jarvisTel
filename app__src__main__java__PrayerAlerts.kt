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
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object PrayerAlerts {
    val names = listOf("İmsak", "Güneş", "Öğle", "İkindi", "Akşam", "Yatsı")
    private val keys = listOf("Fajr", "Sunrise", "Dhuhr", "Asr", "Maghrib", "Isha")

    private fun prefs(c: Context) = c.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    fun enabled(ctx: Context): Boolean = prefs(ctx).getBoolean("opt_prayer", false)

    private fun pi(ctx: Context, code: Int, kind: String, title: String, time: String): PendingIntent {
        val i = Intent(ctx, AlarmReceiver::class.java)
            .putExtra("k", kind).putExtra("n", time).putExtra("t", title).putExtra("id", code)
        return PendingIntent.getBroadcast(ctx, code, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun setAt(ctx: Context, at: Long, p: PendingIntent) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p)
        } catch (e: SecurityException) {
            try {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p)
            } catch (e2: Exception) {}
        }
    }

    fun cancelAll(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        for (i in 0..5) am.cancel(pi(ctx, 7000 + i, "prayer", "", ""))
        am.cancel(pi(ctx, 7100, "pray_refresh", "", ""))
    }

    fun refreshAsync(ctx: Context) {
        if (!enabled(ctx)) return
        val app = ctx.applicationContext
        Thread {
            try {
                refresh(app)
            } catch (e: Exception) {}
        }.start()
    }

    /** Ağ kullanır; arka plan iş parçacığında çağır. Başarılıysa "ok" döner. */
    fun refresh(ctx: Context): String {
        val p = prefs(ctx)
        if (!enabled(ctx)) {
            cancelAll(ctx)
            return "kapalı"
        }
        val lat = p.getString("pray_lat", "") ?: ""
        val lon = p.getString("pray_lon", "") ?: ""
        if (lat.isEmpty() || lon.isEmpty()) return "Konum kayıtlı değil"
        // internet yoksa zincir kopmasın: 1 saat sonra tekrar dene (başarılı olursa üzerine yazılır)
        setAt(ctx, System.currentTimeMillis() + 3600000L, pi(ctx, 7100, "pray_refresh", "", ""))
        val conn = URL("https://api.aladhan.com/v1/timings?latitude=$lat&longitude=$lon&method=13").openConnection() as HttpURLConnection
        conn.setRequestProperty("User-Agent", "MEMAssistant/1.0")
        conn.connectTimeout = 10000
        conn.readTimeout = 15000
        val code = conn.responseCode
        if (code !in 200..299) return "HTTP $code"
        val txt = conn.inputStream.bufferedReader().use { it.readText() }
        val t = JSONObject(txt).getJSONObject("data").getJSONObject("timings")
        val times = keys.map { t.getString(it).take(5) }
        p.edit()
            .putString("pray_today", JSONArray(times).toString())
            .putString("pray_date", SimpleDateFormat("yyyyMMdd", Locale.US).format(Date()))
            .apply()
        scheduleToday(ctx, times)
        val cal = Calendar.getInstance()
        cal.add(Calendar.DAY_OF_MONTH, 1)
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 10)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        setAt(ctx, cal.timeInMillis, pi(ctx, 7100, "pray_refresh", "", ""))
        return "ok"
    }

    private fun selected(ctx: Context): String = prefs(ctx).getString("pray_sel", "02345") ?: "02345"

    private fun scheduleToday(ctx: Context, times: List<String>) {
        val sel = selected(ctx)
        val off = prefs(ctx).getInt("pray_off", 0)
        val now = System.currentTimeMillis()
        for (i in 0..5) {
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.cancel(pi(ctx, 7000 + i, "prayer", "", ""))
            if (!sel.contains(i.toString())) continue
            val parts = times[i].split(":")
            val h = parts.getOrNull(0)?.toIntOrNull() ?: continue
            val m = parts.getOrNull(1)?.toIntOrNull() ?: continue
            val cal = Calendar.getInstance()
            cal.set(Calendar.HOUR_OF_DAY, h)
            cal.set(Calendar.MINUTE, m)
            cal.set(Calendar.SECOND, 0)
            cal.set(Calendar.MILLISECOND, 0)
            cal.add(Calendar.MINUTE, -off)
            if (cal.timeInMillis <= now) continue
            val title = if (off > 0) names[i] + " vaktine $off dakika kaldı" else names[i] + " vakti girdi"
            setAt(ctx, cal.timeInMillis, pi(ctx, 7000 + i, "prayer", title, times[i]))
        }
    }

    fun todayText(ctx: Context): String {
        return try {
            val a = JSONArray(prefs(ctx).getString("pray_today", "[]") ?: "[]")
            if (a.length() < 6) "Henüz alınmadı"
            else names.indices.joinToString(" · ") { names[it] + " " + a.getString(it) }
        } catch (e: Exception) {
            "Henüz alınmadı"
        }
    }

    fun next(ctx: Context): String? {
        return try {
            val a = JSONArray(prefs(ctx).getString("pray_today", "[]") ?: "[]")
            if (a.length() < 6) return null
            val sel = selected(ctx)
            val now = Calendar.getInstance()
            val cur = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
            for (i in 0..5) {
                if (!sel.contains(i.toString())) continue
                val p = a.getString(i).split(":")
                val mins = (p[0].toIntOrNull() ?: 0) * 60 + (p[1].toIntOrNull() ?: 0)
                if (mins > cur) return "Sıradaki: " + names[i] + " " + a.getString(i)
            }
            "Bugünkü vakitler bitti; yarınki vakitler gece otomatik alınır."
        } catch (e: Exception) {
            null
        }
    }

    fun notify(ctx: Context, title: String, time: String) {
        try {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("mem_prayer", "Karrivan namaz vakti", NotificationManager.IMPORTANCE_HIGH))
            val open = PendingIntent.getActivity(ctx, 12, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val nt = Notification.Builder(ctx, "mem_prayer")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("🕌 $title")
                .setContentText(if (time.isEmpty()) "" else "Vakit: $time")
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            nm.notify(7200 + (title.hashCode() and 0xFF), nt)
        } catch (e: Exception) {}
    }
}
