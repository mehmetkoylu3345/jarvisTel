package com.jarvis.app

import android.app.*
import android.content.*
import android.media.*
import android.os.*
import org.json.JSONObject
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

// Bilgisayardan "telefonumu bul" gelince alarm çalar.
class FindService : Service() {
    @Volatile private var alive = false
    private var ring: Ringtone? = null
    private var oldVolume = -1
    private val handler = Handler(Looper.getMainLooper())

    override fun onBind(i: Intent?) = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(
            NotificationChannel("mem_find", "Telefonumu bul", NotificationManager.IMPORTANCE_LOW))
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "mem_find") else Notification.Builder(this)
        val stop = PendingIntent.getService(this, 1, Intent(this, FindService::class.java).setAction("stop"),
            PendingIntent.FLAG_IMMUTABLE)
        val note = b.setSmallIcon(android.R.drawable.ic_menu_search).setContentTitle("Telefonumu bul açık")
            .setContentText("Alarm çalıyorsa susturmak için dokun").setContentIntent(stop).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(7400, note, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(7400, note)
        if (i?.action == "stop") silence()
        if (!alive) {
            alive = true
            Thread { listen() }.start()
        }
        return START_STICKY
    }

    private fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray())

    private fun listen() {
        var last = 0L
        while (alive) {
            try {
                val code = (PinVault.loadText(this, "pc_code") ?: "").uppercase(java.util.Locale.ROOT).filter { it.isLetterOrDigit() }
                if (code.isNotEmpty()) {
                    val relay = (getSharedPreferences("jarvis", MODE_PRIVATE).getString("pc_relay", "") ?: "")
                        .trim().trimEnd('/').ifEmpty { "https://ntfy.sh" }
                    val topic = "kfind" + sha("find$code").take(16).joinToString("") { "%02x".format(it) }
                    val conn = java.net.URL("$relay/$topic/json").openConnection()
                    conn.readTimeout = 120000
                    conn.getInputStream().bufferedReader().use { r ->
                        while (alive) {
                            val line = r.readLine() ?: break
                            val o = JSONObject(line)
                            if (o.optString("event") != "message") continue
                            // yalnızca eşleşme koduyla şifrelenmiş ve taze istek kabul edilir
                            try {
                                val raw = java.util.Base64.getDecoder().decode(o.getString("message"))
                                val c = Cipher.getInstance("AES/GCM/NoPadding")
                                c.init(Cipher.DECRYPT_MODE, SecretKeySpec(sha("findkey$code"), "AES"), GCMParameterSpec(128, raw, 0, 12))
                                val t = String(c.doFinal(raw, 12, raw.size - 12)).toLong()
                                if (t > last && Math.abs(System.currentTimeMillis() / 1000 - t) < 120) {
                                    last = t
                                    handler.post { alarm() }
                                }
                            } catch (e: Exception) {
                            }
                        }
                    }
                }
            } catch (e: Exception) {
            }
            if (alive) SystemClock.sleep(10000)
        }
    }

    private fun alarm() {
        silence()
        val am = getSystemService(AudioManager::class.java)
        oldVolume = am.getStreamVolume(AudioManager.STREAM_ALARM)
        am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        ring = RingtoneManager.getRingtone(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))?.apply {
            audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
            play()
        }
        handler.postDelayed({ silence() }, 30000)
    }

    private fun silence() {
        handler.removeCallbacksAndMessages(null)
        ring?.stop()
        ring = null
        if (oldVolume >= 0) getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_ALARM, oldVolume, 0)
        oldVolume = -1
    }

    override fun onDestroy() {
        alive = false
        silence()
        super.onDestroy()
    }

    companion object {
        fun sync(c: Context) {
            val on = c.getSharedPreferences("jarvis", Context.MODE_PRIVATE).getBoolean("find_phone", false)
            val i = Intent(c, FindService::class.java)
            try {
                if (!on) c.stopService(i)
                else if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
            } catch (e: Exception) {
                CrashLog.record(c, "telefonumu bul", e, false)
            }
        }
    }
}
