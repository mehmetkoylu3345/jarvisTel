package com.jarvis.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.location.LocationManager
import android.net.Uri
import android.provider.AlarmClock
import org.json.JSONArray
import org.json.JSONObject

// Park yeri, odak modu ve fişten masraf.
object FocusPark {
    const val RECEIPT = 7421
    private val focus = Regex("^(?:odak(?: modu)?\\s*(\\d+)?|(\\d+)\\s*(saat|dakika|dk) .*(?:çalışacağım|odaklanacağım))$")

    fun handle(act: Activity, q: String, say: (String) -> Unit): Boolean {
        val t = q.lowercase(java.util.Locale("tr")).trim().trimEnd('.', '!', '?')
        val p = act.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        val f = focus.find(t)
        try {
            when {
                t.endsWith("park ettim") -> {
                    val lm = act.getSystemService(Context.LOCATION_SERVICE) as LocationManager
                    val loc = lm.getProviders(true).mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
                    if (loc == null) say("Konum alınamadı. Konumu açıp haritalarda bir kez yerine baktıktan sonra tekrar dene.")
                    else {
                        p.edit().putString("park", "${loc.latitude},${loc.longitude}").apply()
                        val age = (System.currentTimeMillis() - loc.time) / 60000
                        say("🅿️ Park yeri kaydedildi." + if (age > 5) " Dikkat: konum $age dakika öncesine ait." else "")
                    }
                }
                t == "arabam nerede" || t == "arabayı nereye park ettim" -> {
                    val at = p.getString("park", "").orEmpty()
                    if (at.isEmpty()) say("Kayıtlı park yeri yok.")
                    else act.startActivity(Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://www.google.com/maps/dir/?api=1&destination=$at&travelmode=walking")))
                }
                f != null -> {
                    val n = f.groupValues[1].ifEmpty { f.groupValues[2] }.toIntOrNull() ?: 25
                    val min = (if (f.groupValues[3] == "saat") n * 60 else n).coerceIn(1, 1440)
                    act.startActivity(Intent(AlarmClock.ACTION_SET_TIMER)
                        .putExtra(AlarmClock.EXTRA_LENGTH, min * 60)
                        .putExtra(AlarmClock.EXTRA_MESSAGE, "Odak modu")
                        .putExtra(AlarmClock.EXTRA_SKIP_UI, true))
                    say("🎯 $min dakikalık odak başladı. Telefonu bırak, işine bak.")
                }
                t == "fiş ekle" || t == "fişten masraf ekle" -> {
                    if (!p.getBoolean("opt_expense", false)) say("Önce ayarlardan masraf defterini aç.")
                    else act.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), RECEIPT)
                }
                else -> return false
            }
        } catch (e: Exception) {
            say("⚠️ Yapılamadı: ${e.message}")
        }
        return true
    }

    fun receipt(act: Activity, uri: Uri, key: String, say: (String) -> Unit) {
        say("🧾 Fiş okunuyor…")
        Thread {
            try {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                act.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, o) }
                val opt = BitmapFactory.Options().apply { inSampleSize = maxOf(1, maxOf(o.outWidth, o.outHeight) / 1600) }
                val bmp = act.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, opt) }!!
                val out = java.io.ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 80, out)
                val img = "data:image/jpeg;base64," + java.util.Base64.getEncoder().encodeToString(out.toByteArray())
                val content = JSONArray()
                    .put(JSONObject().put("type", "text").put("text",
                        "Bu fişin ödenen genel toplamını ve dükkân adını yalnızca JSON olarak ver: {\"total\": sayı, \"shop\": \"ad\"}. Okuyamıyorsan total 0 olsun."))
                    .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", img)))
                val body = JSONObject().put("model", "qwen/qwen3.8-27b")
                    .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
                val c = java.net.URL("https://api.groq.com/openai/v1/chat/completions").openConnection() as java.net.HttpURLConnection
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Authorization", "Bearer $key")
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
                if (c.responseCode != 200) throw Exception("Görsel model hata verdi (${c.responseCode}).")
                val text = JSONObject(c.inputStream.bufferedReader().readText()).getJSONArray("choices")
                    .getJSONObject(0).getJSONObject("message").getString("content")
                val j = JSONObject(Regex("\\{[^{}]*\"total\"[^{}]*\\}").findAll(text).last().value)
                val total = j.optDouble("total", 0.0)
                val shop = j.optString("shop", "fiş")
                if (total <= 0) throw Exception("Toplam tutar okunamadı.")
                act.runOnUiThread {
                    AlertDialog.Builder(act).setTitle("Masraf eklensin mi?").setMessage("$shop: ${Expenses.money(total)}")
                        .setPositiveButton("Ekle") { _, _ ->
                            Expenses.add(act, total, "fiş", shop)
                            say("💸 ${Expenses.money(total)} kaydedildi.")
                        }.setNegativeButton("Vazgeç", null).show()
                }
            } catch (e: Exception) {
                act.runOnUiThread { say("⚠️ Fiş okunamadı: ${e.message}") }
            }
        }.start()
    }
}
