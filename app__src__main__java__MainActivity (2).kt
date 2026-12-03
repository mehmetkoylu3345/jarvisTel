package com.jarvis.app

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.Locale

class MainActivity : Activity(), TextToSpeech.OnInitListener {

    private lateinit var prefs: SharedPreferences
    private lateinit var logView: TextView
    private lateinit var scroll: ScrollView
    private lateinit var status: TextView
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    @Volatile private var busy = false
    private val history = mutableListOf<Pair<String, String>>()
    private val tr = Locale("tr", "TR")

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        prefs = getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        tts = TextToSpeech(this, this)
        buildUi()
        if (prefs.getString("key2", "").isNullOrEmpty()) {
            log("Jarvis", "Merhaba! Başlamak için önce 🔑 API düğmesinden anahtarını gir, sonra 🔓 İzinler ve ♿ Erişilebilirlik adımlarını yap.")
        } else {
            log("Jarvis", "Merhaba, sana nasıl yardımcı olabilirim?")
        }
    }

    override fun onInit(s: Int) {
        if (s == TextToSpeech.SUCCESS) {
            tts?.language = tr
            ttsReady = true
        }
    }

    override fun onDestroy() {
        recognizer?.destroy()
        tts?.shutdown()
        super.onDestroy()
    }

    private fun buildUi() {
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        val mp = ViewGroup.LayoutParams.MATCH_PARENT
        val wc = ViewGroup.LayoutParams.WRAP_CONTENT

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#060D18"))
            setPadding(px(14), px(10), px(14), px(10))
            fitsSystemWindows = true
        }
        val title = TextView(this).apply {
            text = "JARVIS"
            textSize = 22f
            letterSpacing = 0.3f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#35C2FF"))
        }
        status = TextView(this).apply {
            text = "Hazır"
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#8AA0BB"))
        }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun btn(t: String, f: () -> Unit): Button {
            val bt = Button(this)
            bt.text = t
            bt.isAllCaps = false
            bt.textSize = 12f
            bt.setOnClickListener { f() }
            bt.layoutParams = LinearLayout.LayoutParams(0, wc, 1f)
            return bt
        }
        bar.addView(btn("🔑 API") { askKey() })
        bar.addView(btn("♿ Erişilebilirlik") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) })
        bar.addView(btn("🔓 İzinler") { askPerms() })
        val bar2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bar2.addView(btn("🪟 Üstte göster izni") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        bar2.addView(btn("🔋 Pil kısıtı") {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        })

        logView = TextView(this).apply {
            textSize = 16f
            setTextColor(Color.parseColor("#E6F1FF"))
            setPadding(px(4), px(8), px(4), px(8))
        }
        scroll = ScrollView(this)
        scroll.addView(logView)
        scroll.layoutParams = LinearLayout.LayoutParams(mp, 0, 1f)

        val mic = Button(this)
        mic.text = "🎙️"
        mic.textSize = 36f
        mic.setOnClickListener { onMic() }

        val input = EditText(this)
        input.hint = "Ya da yaz…"
        input.setTextColor(Color.WHITE)
        input.setHintTextColor(Color.GRAY)
        input.inputType = InputType.TYPE_CLASS_TEXT
        input.imeOptions = EditorInfo.IME_ACTION_SEND
        input.isSingleLine = true
        input.layoutParams = LinearLayout.LayoutParams(0, wc, 1f)
        val send = Button(this)
        send.text = "Gönder"
        send.setOnClickListener {
            val t = input.text.toString()
            input.setText("")
            ask(t)
        }
        input.setOnEditorActionListener { _, _, _ -> send.performClick(); true }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(input)
        row.addView(send)

        root.addView(title)
        root.addView(status)
        root.addView(bar)
        root.addView(bar2)
        root.addView(scroll)
        root.addView(mic)
        root.addView(row)
        setContentView(root)
    }

    private fun log(who: String, t: String) {
        runOnUiThread {
            logView.append("$who: $t\n\n")
            scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    private fun setStatus(t: String) = runOnUiThread { status.text = t }

    private companion object {
        const val DEF_URL = "https://api.groq.com/openai/v1"
        const val DEF_MODEL = "llama-3.3-70b-versatile"
    }

    private fun askKey() {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(pad, pad / 2, pad, 0)
        fun mk(h: String, v: String): EditText {
            val e = EditText(this)
            e.hint = h
            e.setText(v)
            e.isSingleLine = true
            box.addView(e)
            return e
        }
        val url = mk("Adres", prefs.getString("url", DEF_URL) ?: DEF_URL)
        val model = mk("Model", prefs.getString("model2", DEF_MODEL) ?: DEF_MODEL)
        val key = mk("API anahtarı", prefs.getString("key2", "") ?: "")
        AlertDialog.Builder(this)
            .setTitle("Yapay zeka ayarları")
            .setMessage("Groq için adres ve model hazır, sadece anahtarı gir (console.groq.com/keys). Grok (xAI) için adresi https://api.x.ai/v1 yap, model adını ve anahtarını xAI konsolundan al.")
            .setView(box)
            .setPositiveButton("Kaydet") { _, _ ->
                prefs.edit()
                    .putString("url", url.text.toString().trim().trimEnd('/'))
                    .putString("model2", model.text.toString().trim())
                    .putString("key2", key.text.toString().trim())
                    .apply()
                log("Jarvis", "Ayarlar kaydedildi.")
            }
            .setNegativeButton("İptal", null)
            .show()
    }

    private fun askPerms() {
        requestPermissions(
            arrayOf(
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.READ_CONTACTS,
                Manifest.permission.CALL_PHONE,
                Manifest.permission.POST_NOTIFICATIONS
            ), 1
        )
    }

    private fun onMic() {
        if (listening) {
            recognizer?.stopListening()
            return
        }
        tts?.stop()
        listen()
    }

    private fun listen() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askPerms()
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            log("Hata", "Bu telefonda ses tanıma servisi bulunamadı. Yazarak kullanabilirsin.")
            return
        }
        recognizer?.destroy()
        val r = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) { listening = true; setStatus("Dinliyorum…") }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(e: Int) { listening = false; setStatus("Anlayamadım, tekrar dene") }
            override fun onPartialResults(p: Bundle?) {
                val t = p?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!t.isNullOrEmpty()) setStatus(t)
            }
            override fun onResults(p: Bundle?) {
                listening = false
                setStatus("Hazır")
                val t = p?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!t.isNullOrEmpty()) ask(t)
            }
            override fun onEvent(t: Int, p: Bundle?) {}
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "tr-TR")
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        r.startListening(i)
    }

    private fun speak(t: String) {
        if (ttsReady) tts?.speak(t, TextToSpeech.QUEUE_FLUSH, null, "j")
    }

    private fun sys(): String = """Sen Jarvis adında, Türkçe konuşan sesli bir telefon asistanısın. SADECE tek bir JSON nesnesi döndür, başka hiçbir şey yazma: {"say":"kısa Türkçe cevap, 1-3 cümle, markdown yok","action":null veya {"type":"whatsapp|call|sms|alarm|youtube|maps|web|app|site|video|media","contact":"kişi adı (rehberdeki gibi)","number":"kullanıcı numara söylediyse","text":"mesaj metni","schedule":false,"hour":0,"minute":0,"query":"arama metni veya açılacak uygulama adı","url":"açılacak site adresi","command":"play|pause|next|previous|volup|voldown","play":false}}. Kullanıcı mesaj gönderme, arama, alarm kurma, uygulama açma, video/harita/web arama isterse action doldur ve say alanında ne yaptığını kısaca söyle. Kullanıcı mesajın belirli bir saatte gönderilmesini isterse (örn. saat 08.33te) type whatsapp, schedule true, hour ve minute (24 saatlik) alanlarını doldur; 10 dakika sonra gibi göreli sürelerde şu anki saate göre hesapla. Kullanıcı bir siteyi açmak isterse type site ve url (örn. trendyol.com) doldur. Kullanıcı bir video, şarkı veya klip açıp oynatmak isterse type video ve query doldur (YouTube’da ilk sonuç doğrudan oynatılır); sadece arama sonuçlarını görmek isterse type youtube kullan. Çalan müziği veya videoyu durdurma, devam ettirme, sonraki/önceki şarkı, ses açma/kısma istenirse type media ve command doldur. Bir uygulamayı açıp müzik çalmasını da isterse type app ve play true yap. Normal sohbette action null olsun. Mesaj metnini kullanıcının dediği gibi, doğal ve düzgün yaz. Şu an: ${java.util.Date()}."""

    private fun ask(q: String) {
        if (q.isBlank() || busy) return
        if (prefs.getString("key2", "").isNullOrEmpty()) {
            log("Jarvis", "Önce 🔑 API düğmesinden API anahtarını gir.")
            return
        }
        busy = true
        log("Sen", q)
        setStatus("Düşünüyorum…")
        history.add("user" to q)
        Thread {
            try {
                val (say, action) = parse(chat())
                history.add("assistant" to say)
                runOnUiThread {
                    log("Jarvis", say)
                    speak(say)
                    if (action != null) runAction(action)
                    busy = false
                    setStatus("Hazır")
                }
            } catch (e: Exception) {
                if (history.isNotEmpty()) history.removeAt(history.size - 1)
                log("Hata", e.message ?: "cevap alınamadı")
                busy = false
                setStatus("Hazır")
            }
        }.start()
    }

    private fun chat(): String {
        val key = prefs.getString("key2", "") ?: ""
        val base = prefs.getString("url", DEF_URL) ?: DEF_URL
        val model = prefs.getString("model2", DEF_MODEL) ?: DEF_MODEL
        val msgs = JSONArray()
        msgs.put(JSONObject().put("role", "system").put("content", sys()))
        for ((role, text) in history.takeLast(12)) {
            msgs.put(JSONObject().put("role", role).put("content", text))
        }
        val body = JSONObject()
            .put("model", model)
            .put("messages", msgs)
            .put("temperature", 0.3)
        val conn = URL("$base/chat/completions").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("Authorization", "Bearer $key")
        conn.setRequestProperty("User-Agent", "Jarvis/1.0")
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        conn.doOutput = true
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val txt = stream.bufferedReader().use { it.readText() }
        if (code !in 200..299) {
            val msg = try {
                val e = JSONObject(txt).opt("error")
                if (e is JSONObject) e.optString("message") else e?.toString() ?: "HTTP $code"
            } catch (e: Exception) { "HTTP $code" }
            throw Exception(msg)
        }
        return JSONObject(txt).getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message").getString("content")
    }

    private fun parse(t: String): Pair<String, JSONObject?> {
        return try {
            val j = JSONObject(t.substring(t.indexOf('{'), t.lastIndexOf('}') + 1))
            Pair(j.optString("say", "Tamam."), j.optJSONObject("action"))
        } catch (e: Exception) {
            Pair(t, null)
        }
    }

    private fun num(s: String): String {
        var n = s.filter { it.isDigit() }
        n = when {
            n.startsWith("00") -> n.substring(2)
            n.startsWith("0") -> "90" + n.substring(1)
            n.length == 10 && n.startsWith("5") -> "90$n"
            else -> n
        }
        return n
    }

    private fun findNumber(name: String): String? {
        if (name.isBlank()) return null
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        val q = name.lowercase(tr)
        var best: String? = null
        val c = contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            ), null, null, null
        ) ?: return null
        c.use {
            while (it.moveToNext()) {
                val n = it.getString(0)?.lowercase(tr) ?: continue
                val p = it.getString(1) ?: continue
                if (n == q) return num(p)
                if (best == null && (n.contains(q) || q.contains(n))) best = num(p)
            }
        }
        return best
    }

    private fun waPkg(): String? {
        for (p in listOf("com.whatsapp", "com.whatsapp.w4b")) {
            try { packageManager.getPackageInfo(p, 0); return p } catch (e: Exception) {}
        }
        return null
    }

    private fun view(u: String) = startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)))

    private fun openApp(name: String) {
        val q = name.lowercase(tr)
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val m = packageManager.queryIntentActivities(i, 0).firstOrNull {
            val l = it.loadLabel(packageManager).toString().lowercase(tr)
            l == q || l.contains(q) || q.contains(l)
        }
        if (m == null) {
            log("Jarvis", "“$name” uygulamasını bulamadım.")
            return
        }
        packageManager.getLaunchIntentForPackage(m.activityInfo.packageName)?.let { startActivity(it) }
    }

    private fun scheduleSend(n: String, text: String, hour: Int, minute: Int) {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, hour)
        cal.set(Calendar.MINUTE, minute)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        var tomorrow = false
        if (cal.timeInMillis <= System.currentTimeMillis()) {
            cal.add(Calendar.DAY_OF_MONTH, 1)
            tomorrow = true
        }
        val id = (cal.timeInMillis / 60000).toInt() xor n.hashCode()
        val i = Intent(this, AlarmReceiver::class.java)
            .putExtra("n", n).putExtra("t", text).putExtra("id", id)
        val pi = PendingIntent.getBroadcast(this, id, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val show = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        var exact = true
        try {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(cal.timeInMillis, show), pi)
        } catch (e: SecurityException) {
            exact = false
            try {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
            } catch (e2: Exception) {
                log("Hata", e2.message ?: "alarm kurulamadı")
                return
            }
        }
        val hh = String.format("%02d:%02d", hour, minute)
        log("Jarvis", "⏰ Mesaj " + (if (tomorrow) "yarın " else "") + hh + " için planlandı." + (if (exact) "" else " (Tam saat izni yok, birkaç dakika sapabilir.)") + " O saatte telefonun kilidi açık olmalı.")
    }

    private fun mediaKey(code: Int) {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun playKeys() {
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        h.postDelayed({ mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY) }, 3500)
        h.postDelayed({ mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY) }, 7000)
    }

    private fun mediaCommand(c: String) {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        when (c) {
            "play" -> mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
            "pause" -> mediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
            "next" -> mediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
            "previous" -> mediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            "volup" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            "voldown" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
        }
    }

    private fun siteUrl(s: String): String {
        val t = s.trim().replace(" ", "")
        if (t.startsWith("http://") || t.startsWith("https://")) return t
        return if (t.contains('.')) "https://$t" else "https://www.google.com/search?q=" + Uri.encode(s)
    }

    private fun firstVideoId(q: String): String? {
        return try {
            val conn = URL("https://www.youtube.com/results?search_query=" + Uri.encode(q) + "&sp=EgIQAQ%253D%253D")
                .openConnection() as HttpURLConnection
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
            conn.setRequestProperty("Accept-Language", "tr-TR,tr;q=0.9")
            conn.connectTimeout = 10000
            conn.readTimeout = 15000
            val html = conn.inputStream.bufferedReader().use { it.readText() }
            val m = Regex("\"videoRenderer\":\\{\"videoId\":\"([A-Za-z0-9_-]{11})\"").find(html)
                ?: Regex("\"videoId\":\"([A-Za-z0-9_-]{11})\"").find(html)
            m?.groupValues?.get(1)
        } catch (e: Exception) {
            null
        }
    }

    private fun playVideo(q: String) {
        Thread {
            val id = firstVideoId(q)
            runOnUiThread {
                try {
                    if (id != null) view("https://www.youtube.com/watch?v=$id")
                    else view("https://www.youtube.com/results?search_query=" + Uri.encode(q))
                    if (id != null) playKeys()
                } catch (e: Exception) {
                    log("Hata", e.message ?: "video açılamadı")
                }
            }
        }.start()
    }

    private fun runAction(a: JSONObject) {
        val type = a.optString("type")
        val text = a.optString("text")
        val query = a.optString("query").ifEmpty { text }
        try {
            when (type) {
                "whatsapp", "call", "sms" -> {
                    var n = a.optString("number").let { if (it.isBlank()) "" else num(it) }
                    if (n.isEmpty()) n = findNumber(a.optString("contact")) ?: ""
                    if (n.isEmpty()) {
                        log("Jarvis", "“${a.optString("contact")}” rehberde bulunamadı. Rehber iznini verdin mi?")
                        return
                    }
                    when (type) {
                        "whatsapp" -> if (a.optBoolean("schedule")) {
                            scheduleSend(n, text, a.optInt("hour"), a.optInt("minute"))
                        } else {
                            JarvisService.arm()
                            val i = Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$n?text=${Uri.encode(text)}"))
                            waPkg()?.let { i.setPackage(it) }
                            startActivity(i)
                        }
                        "call" -> {
                            val granted = checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
                            val i = Intent(if (granted) Intent.ACTION_CALL else Intent.ACTION_DIAL)
                            i.data = Uri.parse("tel:+$n")
                            startActivity(i)
                        }
                        else -> startActivity(
                            Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:+$n")).putExtra("sms_body", text)
                        )
                    }
                }
                "alarm" -> startActivity(
                    Intent(AlarmClock.ACTION_SET_ALARM)
                        .putExtra(AlarmClock.EXTRA_HOUR, a.optInt("hour"))
                        .putExtra(AlarmClock.EXTRA_MINUTES, a.optInt("minute"))
                        .putExtra(AlarmClock.EXTRA_MESSAGE, "Jarvis")
                        .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                )
                "youtube" -> view("https://www.youtube.com/results?search_query=" + Uri.encode(query))
                "maps" -> view("geo:0,0?q=" + Uri.encode(query))
                "web" -> view("https://www.google.com/search?q=" + Uri.encode(query))
                "app" -> {
                    openApp(query)
                    if (a.optBoolean("play")) playKeys()
                }
                "media" -> mediaCommand(a.optString("command"))
                "site" -> view(siteUrl(a.optString("url").ifEmpty { query }))
                "video" -> playVideo(query)
            }
        } catch (e: Exception) {
            log("Hata", e.message ?: "işlem başlatılamadı")
        }
    }
}
