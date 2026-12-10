package com.jarvis.app

import android.app.Application
import android.content.Context
import android.os.Build
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object CrashLog {
    private const val KEY = "crash_log"

    private fun prefs(c: Context) = c.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    fun record(ctx: Context, where: String, t: Throwable, fatal: Boolean) {
        try {
            val sw = StringWriter()
            t.printStackTrace(PrintWriter(sw))
            val ver = try {
                ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
            } catch (e: Exception) {
                "?"
            }
            val head = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()) +
                (if (fatal) "  ÇÖKME" else "  hata") + "  ·  " + where +
                "\nMEM $ver  ·  Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})  ·  ${Build.MANUFACTURER} ${Build.MODEL}"
            val body = sw.toString().lines().take(40).joinToString("\n")
            val old = prefs(ctx).getString(KEY, "") ?: ""
            var all = head + "\n" + body + "\n\n————————————\n\n" + old
            if (all.length > 20000) all = all.take(20000)
            val ed = prefs(ctx).edit().putString(KEY, all)
            if (fatal) ed.putBoolean("crash_unseen", true)
            ed.commit()
        } catch (e: Exception) {
        }
    }

    fun get(ctx: Context): String = prefs(ctx).getString(KEY, "") ?: ""

    fun unseen(ctx: Context): Boolean = prefs(ctx).getBoolean("crash_unseen", false)

    fun markSeen(ctx: Context) {
        prefs(ctx).edit().putBoolean("crash_unseen", false).apply()
    }

    fun clear(ctx: Context) {
        prefs(ctx).edit().remove(KEY).putBoolean("crash_unseen", false).apply()
    }

    fun install(app: Application) {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { th, e ->
            record(app, "iş parçacığı: " + th.name, e, true)
            prev?.uncaughtException(th, e)
        }
    }
}

class MemApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
    }
}
