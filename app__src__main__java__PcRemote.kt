package com.jarvis.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Context
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Telefondan bilgisayarı (MEM-PC) yönetme.
 * Eşleştirme kodundan iki gizli kanal adı ve bir AES-256 anahtarı türetilir. Komutlar AES-GCM ile
 * şifrelenip ntfy tarzı bir aktarım sunucusundan (varsayılan https://ntfy.sh) geçer. Kod telefonda
 * PinVault ile şifreli saklanır. Bilgisayar tarafı yalnızca izinli komutları çalıştırır.
 */
object PcRemote {
    private const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
    private const val CODE_LEN = 25
    private const val DEFAULT_RELAY = "https://ntfy.sh"
    private val AAD_CMD = "mem1c".toByteArray(Charsets.US_ASCII)
    private val AAD_RES = "mem1r".toByteArray(Charsets.US_ASCII)
    private val rnd = SecureRandom()

    class Reply(val ok: Boolean, val text: String)
    class Keys(val topicC: String, val topicR: String, val key: ByteArray)

    const val FILE_REQUEST = 7420

    private fun pullFile(act: android.app.Activity) {
        fun say(t: String) = act.runOnUiThread { android.widget.Toast.makeText(act, t, android.widget.Toast.LENGTH_LONG).show() }
        say("Dosya isteniyor…")
        Thread {
            try {
                val key = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
                val r = send(act, "pull_file", JSONObject().put("key", java.util.Base64.getEncoder().encodeToString(key)), 90)
                if (!r.ok) throw Exception(r.text)
                val info = JSONObject(r.text)
                val url = info.getString("url")
                if (!url.startsWith(relay(act) + "/file/")) throw Exception("Dosya adresi kabul edilmedi.")
                val body = java.net.URL(url).openStream().use { it.readBytes() }
                val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
                c.init(javax.crypto.Cipher.DECRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"),
                    javax.crypto.spec.GCMParameterSpec(128, body, 0, 12))
                c.updateAAD("mem1f".toByteArray())
                val data = c.doFinal(body, 12, body.size - 12)
                val name = info.getString("name").substringAfterLast('/').substringAfterLast('\\')
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    val v = android.content.ContentValues()
                    v.put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name)
                    val uri = act.contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)!!
                    act.contentResolver.openOutputStream(uri)!!.use { it.write(data) }
                    say("📥 İndirilenler'e kaydedildi: $name")
                } else {
                    val f = java.io.File(act.getExternalFilesDir(null), name)
                    f.writeBytes(data)
                    say("📥 Kaydedildi: ${f.absolutePath}")
                }
            } catch (e: Exception) {
                say("⚠️ Alınamadı: ${e.message}")
            }
        }.start()
    }

    fun sendFile(act: android.app.Activity, uri: android.net.Uri) {
        fun say(t: String) = act.runOnUiThread { android.widget.Toast.makeText(act, t, android.widget.Toast.LENGTH_LONG).show() }
        say("Dosya gönderiliyor…")
        val lan = prefs(act).getBoolean("lan_transfer", false)
        val limit = if (lan) 30_000_000 else 2_000_000
        Thread {
            try {
                var name = "dosya"
                act.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) name = it.getString(0) ?: name }
                val data = act.contentResolver.openInputStream(uri)!!.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > limit) throw Exception("Dosya sınırdan büyük (${limit / 1_000_000} MB).")
                    }
                    out.toByteArray()
                }
                // her dosya için tek kullanımlık anahtar; anahtar yalnızca şifreli komutla gider
                val rnd = java.security.SecureRandom()
                val key = ByteArray(32).also { rnd.nextBytes(it) }
                val nonce = ByteArray(12).also { rnd.nextBytes(it) }
                val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
                c.init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"), javax.crypto.spec.GCMParameterSpec(128, nonce))
                c.updateAAD("mem1f".toByteArray())
                val body = nonce + c.doFinal(data)
                if (lan) {
                    val start = send(act, "lan_start", JSONObject().put("name", name)
                        .put("key", java.util.Base64.getEncoder().encodeToString(key)), 30)
                    if (!start.ok) throw Exception(start.text)
                    val info = JSONObject(start.text)
                    java.net.Socket().use { s ->
                        s.connect(java.net.InetSocketAddress(info.getString("ip"), info.getInt("port")), 7000)
                        s.soTimeout = 30000
                        s.getOutputStream().write(body)
                        s.shutdownOutput()
                        val reply = s.getInputStream().bufferedReader().readText()
                        say(if (reply.isNotEmpty()) "📤 $reply" else "⚠️ Bilgisayar dosyayı kabul etmedi.")
                    }
                    return@Thread
                }
                val topic = "kf" + ByteArray(16).also { rnd.nextBytes(it) }.joinToString("") { "%02x".format(it) }
                val conn = java.net.URL("${relay(act)}/$topic").openConnection() as java.net.HttpURLConnection
                conn.requestMethod = "PUT"
                conn.doOutput = true
                conn.setRequestProperty("Filename", "veri.bin")
                conn.outputStream.use { it.write(body) }
                if (conn.responseCode !in 200..299) throw Exception("Aktarım sunucusu kabul etmedi (${conn.responseCode}).")
                val url = JSONObject(conn.inputStream.bufferedReader().readText()).getJSONObject("attachment").getString("url")
                val r = send(act, "get_file", JSONObject().put("url", url).put("name", name)
                    .put("key", java.util.Base64.getEncoder().encodeToString(key)), 60)
                say((if (r.ok) "📤 " else "⚠️ ") + r.text)
            } catch (e: Exception) {
                say("⚠️ Gönderilemedi: ${e.message}")
            }
        }.start()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
    private fun dp(c: Context, v: Int): Int = (v * c.resources.displayMetrics.density).toInt()

    // ---------------------------------------------------------------- kod ve şifreleme
    fun normalize(raw: String): String = raw.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }

    fun valid(raw: String): Boolean {
        val c = normalize(raw)
        return c.length == CODE_LEN && c.all { ALPHABET.indexOf(it) >= 0 }
    }

    fun configured(ctx: Context): Boolean = PinVault.hasText(ctx, "pc_code")

    private fun relay(ctx: Context): String =
        (prefs(ctx).getString("pc_relay", "") ?: "").trim().trimEnd('/').ifEmpty { DEFAULT_RELAY }

    private fun hmac(key: ByteArray, label: String): ByteArray {
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(key, "HmacSHA256"))
        return m.doFinal(label.toByteArray(Charsets.US_ASCII))
    }

    private fun hex(b: ByteArray): String {
        val sb = StringBuilder()
        for (x in b) sb.append(String.format("%02x", x.toInt() and 0xff))
        return sb.toString()
    }

    fun deriveKeys(code: String): Keys {
        val ikm = normalize(code).toByteArray(Charsets.US_ASCII)
        return Keys(
            "mem-" + hex(hmac(ikm, "mem/topic/cmd")).substring(0, 32),
            "mem-" + hex(hmac(ikm, "mem/topic/res")).substring(0, 32),
            hmac(ikm, "mem/key/aes256")
        )
    }

    fun seal(key: ByteArray, json: String, aad: ByteArray): String {
        val nonce = ByteArray(12)
        rnd.nextBytes(nonce)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        c.updateAAD(aad)
        val ct = c.doFinal(json.toByteArray(Charsets.UTF_8))
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(nonce + ct)
    }

    fun unseal(key: ByteArray, text: String, aad: ByteArray): String {
        val raw = java.util.Base64.getUrlDecoder().decode(text.trim())
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, raw.copyOfRange(0, 12)))
        c.updateAAD(aad)
        return String(c.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8)
    }

    // ---------------------------------------------------------------- ağ
    private fun post(url: String, body: String) {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 8000
            c.readTimeout = 12000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "text/plain")
            c.outputStream.use { it.write(body.toByteArray(Charsets.US_ASCII)) }
            val code = c.responseCode
            if (code !in 200..299) throw Exception("Aktarım sunucusu HTTP $code döndürdü")
            c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }

    private fun waitReply(base: String, k: Keys, id: String, timeoutSec: Int, onProgress: ((String) -> Unit)? = null): Reply? {
        val c = URL("$base/${k.topicR}/json?since=30s").openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = if (onProgress != null) 70000 else timeoutSec * 1000
        try {
            if (c.responseCode != 200) throw Exception("Aktarım sunucusu HTTP ${c.responseCode} döndürdü")
            val end = System.currentTimeMillis() + timeoutSec * 1000L
            c.inputStream.bufferedReader().use { r ->
                while (System.currentTimeMillis() < end) {
                    val line = r.readLine() ?: break
                    if (line.isBlank()) continue
                    val ev = JSONObject(line)
                    if (ev.optString("event") != "message") continue
                    try {
                        val d = JSONObject(unseal(k.key, ev.optString("message"), AAD_RES))
                        if (d.optString("id") == id) {
                            if (d.optBoolean("final", true)) return Reply(d.optBoolean("ok"), d.optString("text"))
                            onProgress?.invoke(d.optString("text"))
                        }
                    } catch (e: Exception) {
                        // başka mesaj ya da çözülemeyen: atla
                    }
                }
            }
        } catch (e: SocketTimeoutException) {
            return null
        } finally {
            c.disconnect()
        }
        return null
    }

    /** Bloklar: ana iş parçacığında çağırma. */
    fun send(ctx: Context, cmd: String, args: JSONObject = JSONObject(), timeoutSec: Int = 20, onProgress: ((String) -> Unit)? = null): Reply {
        val code = PinVault.loadText(ctx, "pc_code") ?: return Reply(false, "Önce bilgisayarı eşleştir.")
        val k = deriveKeys(code)
        val base = relay(ctx)
        val idBytes = ByteArray(6)
        rnd.nextBytes(idBytes)
        val id = hex(idBytes)
        val msg = JSONObject().put("id", id).put("ts", System.currentTimeMillis() / 1000).put("cmd", cmd).put("args", args)
        return try {
            post("$base/${k.topicC}", seal(k.key, msg.toString(), AAD_CMD))
            waitReply(base, k, id, timeoutSec, onProgress)
                ?: Reply(false, "Bilgisayar yanıt vermedi. MEM-PC açık mı, internete bağlı mı ve Ayarlar’da telefon bağlantısı açık mı?")
        } catch (e: Exception) {
            Reply(false, "Bağlantı hatası: " + (e.message ?: e.javaClass.simpleName))
        }
    }

    // ---------------------------------------------------------------- ekranlar
    private fun exec(act: Activity, log: (String, String) -> Unit, cmd: String, args: JSONObject = JSONObject()) {
        log("Karrivan", "💻 Gönderiliyor…")
        Thread {
            val r = send(act, cmd, args)
            act.runOnUiThread { log(if (r.ok) "Karrivan" else "Hata", (if (r.ok) "💻 " else "⚠️ ") + r.text) }
        }.start()
    }

    /** Offhand (ekran ajanı) görevi: önce bilgisayarın açık olduğunu dener, sonra ilerlemeyi canlı gösterir. */
    private fun execAgent(act: Activity, log: (String, String) -> Unit, task: String) {
        log("Karrivan", "🤖 Offhand: görev bilgisayara gönderiliyor…")
        Thread {
            val p = send(act, "ping", JSONObject(), 15)
            if (!p.ok) {
                act.runOnUiThread { log("Hata", "⚠️ " + p.text) }
                return@Thread
            }
            val r = send(act, "agent", JSONObject().put("task", task), 300) { prog ->
                act.runOnUiThread { log("Karrivan", "🤖 $prog") }
            }
            act.runOnUiThread {
                log(if (r.ok) "Karrivan" else "Hata", (if (r.ok) "🤖 ✅ " else "🤖 ⚠️ ") + r.text)
                notifyDone(act, r.ok, r.text)
            }
        }.start()
    }

    private fun notifyDone(ctx: Context, ok: Boolean, text: String) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            if (android.os.Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(
                android.app.NotificationChannel("mem_pc", "Karrivan bilgisayar", android.app.NotificationManager.IMPORTANCE_HIGH))
            val b = if (android.os.Build.VERSION.SDK_INT >= 26) android.app.Notification.Builder(ctx, "mem_pc")
                else android.app.Notification.Builder(ctx)
            nm.notify(7300, b.setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(if (ok) "Bilgisayardaki görev bitti ✅" else "Görev tamamlanamadı ⚠️")
                .setContentText(text.take(120)).setAutoCancel(true).build())
        } catch (e: Exception) {
        }
    }

    private fun confirmExec(act: Activity, log: (String, String) -> Unit, question: String, cmd: String, args: JSONObject = JSONObject()) {
        AlertDialog.Builder(act)
            .setTitle("Emin misin?")
            .setMessage(question)
            .setPositiveButton("Evet") { _, _ -> exec(act, log, cmd, args) }
            .setNegativeButton("Hayır", null)
            .show()
    }

    private fun prompt(act: Activity, title: String, hint: String, onOk: (String) -> Unit) {
        val et = EditText(act)
        et.hint = hint
        et.isSingleLine = true
        val box = LinearLayout(act)
        box.setPadding(dp(act, 20), dp(act, 8), dp(act, 20), 0)
        box.addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        AlertDialog.Builder(act)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("Gönder") { _, _ ->
                val t = et.text.toString().trim()
                if (t.isNotEmpty()) onOk(t)
            }
            .setNegativeButton("İptal", null)
            .show()
    }

    private fun fixUrl(u: String): String {
        val t = u.trim()
        return if (t.contains("://")) t else "https://$t"
    }

    fun showDialog(act: Activity, log: (String, String) -> Unit) {
        if (!configured(act)) {
            showPairDialog(act, log)
            return
        }
        val items = ArrayList<Pair<String, () -> Unit>>()
        fun add(label: String, f: () -> Unit) {
            items.add(Pair(label, f))
        }
        add("📶  Bağlantıyı dene") { exec(act, log, "ping") }
        add("📊  Bilgisayar durumu (pil, RAM, disk)") { exec(act, log, "status") }
        add("🔒  Kilitle") { exec(act, log, "lock") }
        add("🔊  Sesi aç") { exec(act, log, "volume_up") }
        add("🔉  Sesi kıs") { exec(act, log, "volume_down") }
        add("🔇  Sessiz / sesi geri aç") { exec(act, log, "mute") }
        add("⏯  Oynat / duraklat") { exec(act, log, "play_pause") }
        add("⏭  Sonraki parça") { exec(act, log, "next") }
        add("⏮  Önceki parça") { exec(act, log, "prev") }
        add("🚀  Program aç…") {
            prompt(act, "Program aç", "ör. chrome, not defteri, spotify") { exec(act, log, "open_app", JSONObject().put("name", it)) }
        }
        add("✖️  Program kapat…") {
            prompt(act, "Program kapat", "ör. chrome, not defteri") { exec(act, log, "close_app", JSONObject().put("name", it)) }
        }
        add("🌐  Adres aç…") {
            prompt(act, "Bilgisayarda adres aç", "ör. youtube.com") { exec(act, log, "open_url", JSONObject().put("url", fixUrl(it))) }
        }
        add("💬  Bilgisayarda mesaj göster ve oku…") {
            prompt(act, "Bilgisayara mesaj", "ör. Yemek hazır") { exec(act, log, "say", JSONObject().put("text", it)) }
        }
        add("🔔  Bildirim özetini bilgisayara gönder") {
            Thread {
                val text = MemNotifService.allSummary().take(1500)
                val r = send(act, "notif_show", JSONObject().put("text", text))
                act.runOnUiThread { log("Karrivan", (if (r.ok) "🔔 " else "⚠️ ") + r.text) }
            }.start()
        }
        add("📤  Bilgisayara dosya gönder (Wi-Fi açıksa 30 MB, değilse 2 MB)") {
            val i = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(android.content.Intent.CATEGORY_OPENABLE).setType("*/*")
            act.startActivityForResult(i, FILE_REQUEST)
        }
        add("📥  Bilgisayardan dosya al") { pullFile(act) }
        add("📝  Listeleri eşitle") {
            Thread {
                val p = prefs(act)
                fun load() = try { JSONObject(p.getString("lists", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }
                val out = JSONObject()
                val all = load()
                for (name in all.keys()) {
                    val src = all.optJSONArray(name) ?: continue
                    val dst = org.json.JSONArray()
                    out.put(name, dst)
                    for (i in src.length() - 1 downTo 0) {
                        if (out.toString().length + src.getString(i).length > 1500) break
                        dst.put(src.getString(i))
                    }
                }
                val r = send(act, "list_sync", JSONObject().put("lists", out))
                val msg = try {
                    if (!r.ok) "⚠️ " + r.text else {
                        val got = JSONObject(r.text)
                        val mine = load()
                        var added = 0
                        for (name in got.keys()) {
                            val dst = mine.optJSONArray(name) ?: org.json.JSONArray()
                            val have = (0 until dst.length()).map { dst.getString(it) }.toSet()
                            val src = got.getJSONArray(name)
                            for (i in 0 until src.length()) if (src.getString(i) !in have) { dst.put(src.getString(i)); added++ }
                            mine.put(name, dst)
                        }
                        p.edit().putString("lists", mine.toString()).apply()
                        "📝 Listeler eşitlendi. Telefona $added yeni öğe geldi."
                    }
                } catch (e: Exception) { "⚠️ Bilgisayar uygulamasını güncelle." }
                act.runOnUiThread { log("Karrivan", msg) }
            }.start()
        }
        add("🧠  Hafızayı eşitle") {
            Thread {
                val p = prefs(act)
                fun load() = try {
                    val a = org.json.JSONArray(p.getString("memory", "[]") ?: "[]")
                    MutableList(a.length()) { a.getString(it) }
                } catch (e: Exception) { mutableListOf<String>() }
                val out = org.json.JSONArray()
                var size = 0
                for (x in load().asReversed()) {
                    size += x.length + 3
                    if (size > 1500) break
                    out.put(x)
                }
                val r = send(act, "mem_sync", JSONObject().put("items", out))
                val msg = try {
                    if (!r.ok) "⚠️ " + r.text else {
                        val got = org.json.JSONArray(r.text)
                        val mine = load()
                        var added = 0
                        for (i in 0 until got.length()) if (got.getString(i) !in mine) { mine.add(got.getString(i)); added++ }
                        p.edit().putString("memory", org.json.JSONArray(mine).toString()).apply()
                        "🧠 Hafıza eşitlendi. Telefona $added yeni bilgi geldi."
                    }
                } catch (e: Exception) { "⚠️ Bilgisayar uygulamasını güncelle." }
                act.runOnUiThread { log("Karrivan", msg) }
            }.start()
        }
        add("📥  Bilgisayar panosunu telefona al") {
            Thread {
                val r = send(act, "get_clip")
                act.runOnUiThread {
                    if (r.ok) {
                        val cm = act.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("PC", r.text))
                        log("Karrivan", "💻 Bilgisayarın panosu telefona kopyalandı.")
                    } else log("Hata", "⚠️ " + r.text)
                }
            }.start()
        }
        add("📋  Bilgisayar panosuna metin gönder…") {
            prompt(act, "Panoya gönder", "Kopyalanacak metin") { exec(act, log, "clip", JSONObject().put("text", it)) }
        }
        add("🔎  Bilgisayarda dosya ara…") {
            prompt(act, "Dosya ara", "ör. fatura") { exec(act, log, "find_file", JSONObject().put("text", it)) }
        }
        add("🤖  Offhand: bilgisayarda görev yaptır…") {
            prompt(act, "Ne yapayım?", "ör. Chrome’da yarınki hava durumuna bak") { execAgent(act, log, it) }
        }
        add("⏹  Offhand’u durdur") { exec(act, log, "agent_stop") }
        add("😴  Uyut") { confirmExec(act, log, "Bilgisayar uyku moduna alınsın mı?", "sleep") }
        add("🔄  Yeniden başlat") { confirmExec(act, log, "Bilgisayar yeniden başlatılsın mı?", "restart", JSONObject().put("delay", 30)) }
        add("⏻  Kapat") { confirmExec(act, log, "Bilgisayar kapatılsın mı?", "shutdown", JSONObject().put("delay", 30)) }
        add("🛑  Kapatmayı iptal et") { exec(act, log, "cancel_shutdown") }
        add("⚙️  Bağlantı ayarları…") { showPairDialog(act, log) }
        AlertDialog.Builder(act)
            .setTitle("💻 Bilgisayarım")
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }
            .setNegativeButton("Kapat", null)
            .show()
    }

    private fun wideBtn(act: Activity, label: String, onTap: () -> Unit): Button {
        val bt = Button(act)
        bt.text = label
        bt.isAllCaps = false
        bt.setOnClickListener { onTap() }
        return bt
    }

    private fun showPairDialog(act: Activity, log: (String, String) -> Unit) {
        val pad = dp(act, 16)
        val box = LinearLayout(act)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(pad, pad / 2, pad, 0)
        val sv = ScrollView(act)
        sv.addView(box)

        val note = TextView(act)
        note.text = "Bilgisayarda MEM-PC → Ayarlar → “Telefon bağlantısı” bölümünde 25 karakterlik bir kod var. " +
            "Önce orada “Telefondan yönetime izin ver” anahtarını aç, sonra kodu buraya yaz ya da yapıştır. " +
            "Kod şifreli bağlantı kurar ve telefonda şifreli saklanır; kimseyle paylaşma. " +
            "Bilgisayar tarafında yeni kod üretirsen buraya yenisini girmen gerekir."
        note.textSize = 12f
        note.setPadding(0, dp(act, 8), 0, dp(act, 8))
        box.addView(note)

        val codeEt = EditText(act)
        codeEt.hint = "XXXXX-XXXXX-XXXXX-XXXXX-XXXXX"
        codeEt.isSingleLine = true
        codeEt.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        box.addView(codeEt)

        val relayEt = EditText(act)
        relayEt.hint = "Aktarım sunucusu (boşsa $DEFAULT_RELAY)"
        relayEt.isSingleLine = true
        relayEt.setText(prefs(act).getString("pc_relay", "") ?: "")
        box.addView(relayEt)

        var dlg: AlertDialog? = null
        box.addView(wideBtn(act, "📋  Panodan yapıştır") {
            val cm = act.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val t = cm.primaryClip?.getItemAt(0)?.text?.toString() ?: ""
            if (t.isBlank()) Toast.makeText(act, "Panoda metin yok", Toast.LENGTH_SHORT).show() else codeEt.setText(t.trim())
        })
        box.addView(wideBtn(act, "✔  Bağla ve dene") {
            val raw = codeEt.text.toString()
            if (!valid(raw)) {
                Toast.makeText(act, "Kod 25 karakter olmalı (harf ve rakam)", Toast.LENGTH_LONG).show()
            } else {
                PinVault.saveText(act, "pc_code", normalize(raw))
                prefs(act).edit().putString("pc_relay", relayEt.text.toString().trim().trimEnd('/')).apply()
                dlg?.dismiss()
                log("Karrivan", "💻 Kod kaydedildi, bilgisayar deneniyor…")
                Thread {
                    val r = send(act, "ping")
                    act.runOnUiThread { log(if (r.ok) "Karrivan" else "Hata", (if (r.ok) "💻 Bağlandı: " else "⚠️ ") + r.text) }
                }.start()
            }
        })
        if (configured(act)) {
            box.addView(wideBtn(act, "🗑️  Bağlantıyı kaldır") {
                PinVault.clearText(act, "pc_code")
                dlg?.dismiss()
                log("Karrivan", "💻 Bilgisayar bağlantısı kaldırıldı.")
            })
        }
        val d = AlertDialog.Builder(act)
            .setTitle("💻 Bilgisayarı bağla")
            .setView(sv)
            .setNegativeButton("Kapat", null)
            .create()
        dlg = d
        d.show()
    }

    // ---------------------------------------------------------------- sesli komut (yapay zekâ eylemi)
    private val llmCmds = setOf(
        "lock", "sleep", "shutdown", "restart", "cancel_shutdown", "volume_up", "volume_down", "mute",
        "play_pause", "next", "prev", "status", "ping", "open_app", "close_app", "open_url", "say", "clip", "find_file",
        "agent", "agent_stop"
    )

    fun action(act: Activity, a: JSONObject, log: (String, String) -> Unit) {
        if (!configured(act)) {
            log("Karrivan", "💻 Önce ⚙ Ayarlar → BİLGİSAYAR → Bilgisayarım bölümünden bilgisayarı eşleştir.")
            return
        }
        val cmd = a.optString("command").trim().lowercase()
        if (cmd !in llmCmds) {
            log("Karrivan", "💻 Bu bilgisayar komutunu bilmiyorum: $cmd")
            return
        }
        val q = a.optString("query").trim()
        val text = a.optString("text").trim().ifEmpty { q }
        val args = JSONObject()
        when (cmd) {
            "open_app", "close_app" -> args.put("name", q.ifEmpty { text })
            "open_url" -> args.put("url", fixUrl(q.ifEmpty { a.optString("url").ifEmpty { text } }))
            "say", "clip" -> args.put("text", text)
            "find_file" -> args.put("text", q.ifEmpty { text })
            "agent" -> args.put("task", text)
            "shutdown", "restart" -> args.put("delay", 30)
        }
        act.runOnUiThread {
            when (cmd) {
                "shutdown" -> confirmExec(act, log, "Bilgisayar kapatılsın mı?", cmd, args)
                "restart" -> confirmExec(act, log, "Bilgisayar yeniden başlatılsın mı?", cmd, args)
                "sleep" -> confirmExec(act, log, "Bilgisayar uyku moduna alınsın mı?", cmd, args)
                "agent" -> if (text.isBlank()) log("Karrivan", "🤖 Bilgisayarda ne yapmamı istiyorsun?") else execAgent(act, log, text)
                else -> exec(act, log, cmd, args)
            }
        }
    }
}
