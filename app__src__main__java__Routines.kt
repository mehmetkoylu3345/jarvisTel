package com.jarvis.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

class Routine(val id: Int, val cmd: String, val hour: Int, val minute: Int, val days: String, val on: Boolean)

object Routines {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    fun load(ctx: Context): MutableList<Routine> {
        val out = mutableListOf<Routine>()
        try {
            val a = JSONArray(prefs(ctx).getString("routines", "[]") ?: "[]")
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out.add(Routine(o.getInt("id"), o.getString("c"), o.getInt("h"), o.getInt("m"), o.optString("d", "1234567"), o.optBoolean("on", true)))
            }
        } catch (e: Exception) {}
        return out
    }

    fun save(ctx: Context, l: List<Routine>) {
        val a = JSONArray()
        for (r in l) {
            a.put(JSONObject().put("id", r.id).put("c", r.cmd).put("h", r.hour).put("m", r.minute).put("d", r.days).put("on", r.on))
        }
        prefs(ctx).edit().putString("routines", a.toString()).apply()
    }

    fun byId(ctx: Context, id: Int): Routine? = load(ctx).firstOrNull { it.id == id }

    fun nextTime(r: Routine): Long {
        val now = System.currentTimeMillis()
        for (add in 0..7) {
            val c = Calendar.getInstance()
            c.add(Calendar.DAY_OF_MONTH, add)
            c.set(Calendar.HOUR_OF_DAY, r.hour)
            c.set(Calendar.MINUTE, r.minute)
            c.set(Calendar.SECOND, 0)
            c.set(Calendar.MILLISECOND, 0)
            val dow = c.get(Calendar.DAY_OF_WEEK)
            val digit = if (dow == Calendar.SUNDAY) 7 else dow - 1
            if (c.timeInMillis > now && r.days.contains(digit.toString())) return c.timeInMillis
        }
        return now + 24L * 3600L * 1000L
    }

    private fun pi(ctx: Context, r: Routine): PendingIntent {
        val i = Intent(ctx, AlarmReceiver::class.java)
            .putExtra("k", "routine").putExtra("rid", r.id).putExtra("n", "").putExtra("t", "").putExtra("id", r.id)
        return PendingIntent.getBroadcast(ctx, 100000 + r.id, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun schedule(ctx: Context, r: Routine) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        if (!r.on) {
            am.cancel(pi(ctx, r))
            return
        }
        val t = nextTime(r)
        val show = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        try {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(t, show), pi(ctx, r))
        } catch (e: SecurityException) {
            try {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi(ctx, r))
            } catch (e2: Exception) {}
        }
    }

    fun cancel(ctx: Context, r: Routine) {
        (ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pi(ctx, r))
    }

    fun rescheduleAll(ctx: Context) {
        for (r in load(ctx)) schedule(ctx, r)
    }

    fun add(ctx: Context, cmd: String, hour: Int, minute: Int, days: String): Routine {
        val l = load(ctx)
        val id = (l.maxOfOrNull { it.id } ?: 0) + 1
        val d = days.filter { it in '1'..'7' }.ifEmpty { "1234567" }
        val r = Routine(id, cmd, hour, minute, d, true)
        l.add(r)
        save(ctx, l)
        schedule(ctx, r)
        return r
    }

    fun remove(ctx: Context, id: Int) {
        val l = load(ctx)
        val r = l.firstOrNull { it.id == id } ?: return
        cancel(ctx, r)
        l.remove(r)
        save(ctx, l)
    }

    fun toggle(ctx: Context, id: Int) {
        val l = load(ctx)
        val idx = l.indexOfFirst { it.id == id }
        if (idx < 0) return
        val o = l[idx]
        val n = Routine(o.id, o.cmd, o.hour, o.minute, o.days, !o.on)
        l[idx] = n
        save(ctx, l)
        schedule(ctx, n)
    }

    fun dayText(days: String): String {
        if (days == "1234567") return "her gün"
        val names = listOf("Pzt", "Sal", "Çar", "Per", "Cum", "Cmt", "Paz")
        return days.map { names[it - '1'] }.joinToString(" ")
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action == Intent.ACTION_BOOT_COMPLETED || i.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            Routines.rescheduleAll(c)
            Scheduled.rescheduleAll(c)
            BatteryAlert.ensure(c)
            FindService.sync(c)
            PrayerAlerts.refreshAsync(c)
        }
    }
}
