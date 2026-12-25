package com.jarvis.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.KeyguardManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.Locale

class WakeService : Service() {

    companion object {
        @Volatile var pausedUntil = 0L
        @Volatile var running = false
        @Volatile var lastHeard = ""
        @Volatile var state = "Kapalı"
        @Volatile var wakeCount = 0
        const val CH = "mem_wake"
        const val CH_ALERT = "mem_wake_alert"

        fun modelDir(ctx: Context): File = File(ctx.filesDir, "vosk-model-small-tr-0.3")
        fun modelReady(ctx: Context): Boolean = File(modelDir(ctx), ".ok").exists()

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, WakeService::class.java))
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, WakeService::class.java))
        }

        fun pauseFor(ms: Long) {
            pausedUntil = System.currentTimeMillis() + ms
        }

        private fun lev(a: String, b: String): Int {
            val d = IntArray(b.length + 1) { it }
            for (i in 1..a.length) {
                var prev = d[0]
                d[0] = i
                for (j in 1..b.length) {
                    val tmp = d[j]
                    d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + (if (a[i - 1] == b[j - 1]) 0 else 1))
                    prev = tmp
                }
            }
            return d[b.length]
        }

        private fun norm(s: String): String {
            val sb = StringBuilder()
            for (ch in s.lowercase(Locale("tr", "TR"))) {
                sb.append(
                    when (ch) {
                        'ç' -> 'c'
                        'ş' -> 's'
                        'ğ' -> 'g'
                        'ı' -> 'i'
                        'ö' -> 'o'
                        'ü' -> 'u'
                        'w' -> 'v'
                        'q' -> 'k'
                        else -> ch
                    }
                )
            }
            return sb.toString()
        }

        fun matches(text: String, nickRaw: String): Boolean {
            val words = norm(text).split(" ").filter { it.isNotBlank() }
            if (words.isEmpty()) return false
            for (variant in nickRaw.split(",")) {
                val n = norm(variant).filter { it.isLetterOrDigit() || it == ' ' }.trim()
                if (n.length < 3) continue
                val k = n.split(" ").filter { it.isNotBlank() }.size
                val tol = if (n.length < 6) 0 else 1
                // yalnızca ilk iki konumda ara ("hey asistan" gibi)
                for (i in 0..1) {
                    if (i + k > words.size) break
                    if (lev(words.subList(i, i + k).joinToString(" "), n) <= tol) return true
                }
            }
            return false
        }

        fun confident(json: JSONObject, min: Double): Boolean {
            val arr = json.optJSONArray("result") ?: return true
            val count = minOf(arr.length(), 2)
            if (count == 0) return true
            return (0 until count).maxOf { arr.getJSONObject(it).optDouble("conf", 1.0) } >= min
        }
    }

    @Volatile private var alive = false
    private var worker: Thread? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        try {
            startAsForeground()
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!alive) {
            alive = true
            running = true
            val t = Thread { loop() }
            worker = t
            t.start()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        alive = false
        running = false
        worker?.interrupt()
        super.onDestroy()
    }

    private var lastNotifText = ""

    private fun notif(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CH)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Karrivan seni dinliyor")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    private fun setState(t: String) {
        state = t
        if (t == lastNotifText) return
        lastNotifText = t
        try {
            getSystemService(NotificationManager::class.java).notify(1, notif(t))
        } catch (e: Exception) {}
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "Karrivan sesle uyandırma", NotificationManager.IMPORTANCE_LOW))
        val nt = notif("Başlıyor…")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, nt, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(1, nt)
        }
    }

    private fun blockReason(): String? {
        val prefs = getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        val b = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = b?.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) ?: 100
        val scale = b?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val st = b?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
        if (prefs.getBoolean("charge_only", true) && !charging) return "şarjda değilsin (ayarlardan değiştirebilirsin)"
        if (!charging && level * 100 / scale < 20) return "pil yüzde 20’nin altında"
        return null
    }

    private fun release(a: AudioRecord?): AudioRecord? {
        try { a?.stop() } catch (e: Exception) {}
        try { a?.release() } catch (e: Exception) {}
        return null
    }

    private fun loop() {
        val prefs = getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        var model: Model? = null
        var rec: Recognizer? = null
        var ar: AudioRecord? = null
        try {
            setState("Model yükleniyor…")
            LibVosk.setLogLevel(LogLevel.WARNINGS)
            val m = Model(modelDir(this).absolutePath)
            model = m
            val r = Recognizer(m, 16000.0f)
            rec = r
            r.setWords(true)
            val audio = getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
            val minBuf = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val buf = ShortArray(4000)
            while (alive) {
                val why = blockReason()
                if (why != null) {
                    setState("Beklemede: $why")
                    ar = release(ar)
                    Thread.sleep(2000)
                    continue
                }
                if (System.currentTimeMillis() < pausedUntil) {
                    setState("Duraklatıldı (konuşma sırasında)")
                    ar = release(ar)
                    Thread.sleep(500)
                    continue
                }
                // telefonda video/müzik çalarken dinleme: kendi sesinden uyanmasın
                if (audio.isMusicActive && !prefs.getBoolean("wake_in_media", false)) {
                    setState("Beklemede: medya çalıyor")
                    ar = release(ar)
                    Thread.sleep(1000)
                    continue
                }
                setState("Dinliyor")
                var cur = ar
                if (cur == null) {
                    val a = AudioRecord(
                        MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                        maxOf(minBuf, 16000)
                    )
                    if (a.state != AudioRecord.STATE_INITIALIZED) {
                        a.release()
                        Thread.sleep(2000)
                        continue
                    }
                    a.startRecording()
                    r.reset()
                    ar = a
                    cur = a
                }
                val n = cur.read(buf, 0, buf.size)
                if (n <= 0) {
                    Thread.sleep(50)
                    continue
                }
                val nick = prefs.getString("nick", "") ?: ""
                // yarım (partial) tahminlerle uyanma; yalnızca biten cümleye bak
                val done = r.acceptWaveForm(buf, n)
                val json = JSONObject(if (done) r.result else r.partialResult)
                val text = json.optString(if (done) "text" else "partial")
                if (text.isNotBlank()) lastHeard = text
                if (done && nick.isNotBlank() && matches(text, nick) && confident(json, if (prefs.getBoolean("wake_loose", false)) 0.6 else 0.85)) {
                    wake()
                    r.reset()
                }
            }
        } catch (e: InterruptedException) {
        } catch (e: Throwable) {
            lastHeard = "HATA: " + (e.message ?: e.javaClass.simpleName)
            CrashLog.record(this, "sesle uyandırma", e, false)
            state = "Hata"
        } finally {
            release(ar)
            try { rec?.close() } catch (e: Throwable) {}
            try { model?.close() } catch (e: Throwable) {}
            running = false
            if (state != "Hata") state = "Kapalı"
            stopSelf()
        }
    }

    private fun wake() {
        wakeCount++
        val prefs = getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        pausedUntil = System.currentTimeMillis() + (if (prefs.getBoolean("pin_unlock", false)) 45000 else 30000)
        val i = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("wake", true)
        val locked = getSystemService(KeyguardManager::class.java).isKeyguardLocked
        if (locked || !Settings.canDrawOverlays(this)) {
            try {
                val nm = getSystemService(NotificationManager::class.java)
                nm.createNotificationChannel(NotificationChannel(CH_ALERT, "Karrivan uyandı", NotificationManager.IMPORTANCE_HIGH))
                val pi = PendingIntent.getActivity(this, 7, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                val nt = Notification.Builder(this, CH_ALERT)
                    .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                    .setContentTitle("Karrivan seni duydu")
                    .setContentText("Konuşmak için dokun")
                    .setContentIntent(pi)
                    .setFullScreenIntent(pi, true)
                    .setAutoCancel(true)
                    .build()
                nm.notify(2, nt)
            } catch (e: Exception) {}
        }
        JarvisService.unlockThen(this) {
            try { startActivity(i) } catch (e: Exception) {}
        }
    }
}
