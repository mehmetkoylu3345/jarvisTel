package com.jarvis.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.speech.tts.TextToSpeech
import java.util.Calendar
import java.util.Locale

object BatteryAlert {
    private var receiver: BroadcastReceiver? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val pending = ArrayList<String>()
    private var lowSaid = false
    private var critSaid = false
    private var fullSaid = false

    fun ensure(ctx: Context) {
        val app = ctx.applicationContext
        val prefs = app.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("batt_on", false)) {
            stop(app)
            return
        }
        if (receiver != null) return
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                check(app, i)
            }
        }
        receiver = r
        try {
            app.registerReceiver(r, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (e: Exception) {
            receiver = null
        }
    }

    fun stop(ctx: Context) {
        val r = receiver ?: return
        try {
            ctx.applicationContext.unregisterReceiver(r)
        } catch (e: Exception) {}
        receiver = null
    }

    private fun check(ctx: Context, i: Intent) {
        val prefs = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("batt_on", false)) return
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (level < 0 || scale <= 0) return
        val pct = level * 100 / scale
        val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
        val low = prefs.getInt("batt_low", 20)
        if (charging || pct > low + 5) {
            lowSaid = false
            critSaid = false
        } else {
            if (pct <= low && !lowSaid) {
                lowSaid = true
                say(ctx, "Pil yüzde $pct. Şarj etmeyi unutma.")
            }
            if (pct <= 10 && !critSaid) {
                critSaid = true
                say(ctx, "Pil yüzde $pct, telefon kapanmak üzere. Lütfen şarja tak.")
            }
        }
        if (prefs.getBoolean("batt_full", true)) {
            if (charging && (pct >= 100 || st == BatteryManager.BATTERY_STATUS_FULL)) {
                if (!fullSaid) {
                    fullSaid = true
                    say(ctx, "Şarj doldu. Şarjı çıkarabilirsin.")
                }
            } else if (!charging || pct < 95) {
                fullSaid = false
            }
        }
    }

    private fun say(ctx: Context, t: String) {
        val prefs = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        if (prefs.getBoolean("batt_quiet", true)) {
            val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            if (h >= 23 || h < 7) return
        }
        speak(ctx, t)
    }

    fun speak(ctx: Context, t: String) {
        val app = ctx.applicationContext
        val prefs = app.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        WakeService.pauseFor(8000)
        if (tts == null) {
            tts = TextToSpeech(app) { st ->
                if (st == TextToSpeech.SUCCESS) {
                    tts?.language = Locale("tr", "TR")
                    tts?.setSpeechRate(prefs.getInt("tts_rate", 100) / 100f)
                    tts?.setPitch(prefs.getInt("tts_pitch", 100) / 100f)
                    ttsReady = true
                    for (x in pending) tts?.speak(x, TextToSpeech.QUEUE_ADD, null, "batt")
                    pending.clear()
                }
            }
        }
        if (ttsReady) tts?.speak(t, TextToSpeech.QUEUE_ADD, null, "batt") else pending.add(t)
    }
}
