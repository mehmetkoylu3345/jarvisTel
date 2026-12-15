package com.jarvis.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

object HomeAssistant {
    @Volatile private var cache: JSONArray? = null
    @Volatile private var cacheAt = 0L

    class Dev(val id: String, val name: String, val state: String)

    private val controllable = setOf(
        "light", "switch", "fan", "cover", "scene", "script", "input_boolean", "climate", "media_player"
    )

    private fun prefs(c: Context) = c.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    fun configured(ctx: Context): Boolean =
        (prefs(ctx).getString("ha_url", "") ?: "").isNotBlank() && PinVault.hasText(ctx, "ha_token")

    private fun request(ctx: Context, method: String, path: String, body: String?): String {
        val base = (prefs(ctx).getString("ha_url", "") ?: "").trim().trimEnd('/')
        val token = PinVault.loadText(ctx, "ha_token") ?: throw Exception("Home Assistant anahtarı yok")
        val c = URL(base + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.setRequestProperty("Authorization", "Bearer $token")
        c.setRequestProperty("Content-Type", "application/json")
        c.connectTimeout = 8000
        c.readTimeout = 12000
        if (body != null) {
            c.doOutput = true
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = c.responseCode
        val st = if (code in 200..299) c.inputStream else c.errorStream
        val txt = st?.bufferedReader()?.use { it.readText() } ?: ""
        if (code !in 200..299) throw Exception("HTTP $code" + (if (code == 401) " (anahtar geçersiz)" else ""))
        return txt
    }

    fun states(ctx: Context, force: Boolean = false): JSONArray {
        val now = System.currentTimeMillis()
        val c = cache
        if (!force && c != null && now - cacheAt < 60000L) return c
        val a = JSONArray(request(ctx, "GET", "/api/states", null))
        cache = a
        cacheAt = now
        return a
    }

    private fun norm(s: String): String =
        s.lowercase(Locale("tr", "TR")).replace('ı', 'i').replace('ş', 's').replace('ğ', 'g')
            .replace('ü', 'u').replace('ö', 'o').replace('ç', 'c')

    fun find(ctx: Context, q: String, controllableOnly: Boolean): Dev? {
        val toks = norm(q).split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }
        if (toks.isEmpty()) return null
        var best: Dev? = null
        var bestScore = 0
        val a = states(ctx)
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            val id = o.getString("entity_id")
            val domain = id.substringBefore('.')
            if (controllableOnly && domain !in controllable) continue
            val name = o.optJSONObject("attributes")?.optString("friendly_name", id) ?: id
            val hay = norm("$name $id")
            var score = 0
            for (t in toks) {
                if (hay.contains(t.take(4))) score++
            }
            if (score > bestScore) {
                bestScore = score
                best = Dev(id, name, o.optString("state"))
            }
        }
        return if (bestScore * 2 >= toks.size) best else null
    }

    fun call(ctx: Context, dev: Dev, cmd: String): String {
        val domain = dev.id.substringBefore('.')
        val svc = when {
            domain == "scene" || domain == "script" -> "turn_on"
            domain == "cover" && cmd == "open" -> "open_cover"
            domain == "cover" && cmd == "close" -> "close_cover"
            cmd == "off" || cmd == "close" -> "turn_off"
            cmd == "toggle" -> "toggle"
            else -> "turn_on"
        }
        request(ctx, "POST", "/api/services/$domain/$svc", JSONObject().put("entity_id", dev.id).toString())
        cache = null
        val what = when (svc) {
            "turn_on" -> if (domain == "scene" || domain == "script") "çalıştırıldı" else "açıldı"
            "turn_off" -> "kapatıldı"
            "open_cover" -> "açılıyor"
            "close_cover" -> "kapanıyor"
            else -> "değiştirildi"
        }
        return "✅ ${dev.name} $what"
    }

    fun stateOf(ctx: Context, q: String): String {
        val a = states(ctx, true)
        if (q.isBlank()) {
            val on = ArrayList<String>()
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val id = o.getString("entity_id")
                val d = id.substringBefore('.')
                if ((d == "light" || d == "switch" || d == "fan") && o.optString("state") == "on") {
                    on.add(o.optJSONObject("attributes")?.optString("friendly_name", id) ?: id)
                }
            }
            return "Toplam ${a.length()} cihaz. Açık olanlar (ışık, priz, fan): " + (if (on.isEmpty()) "yok" else on.joinToString(", "))
        }
        val d = find(ctx, q, false) ?: return "Home Assistant’ta “$q” ile eşleşen bir cihaz bulamadım."
        var unit = ""
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            if (o.getString("entity_id") == d.id) {
                unit = o.optJSONObject("attributes")?.optString("unit_of_measurement", "") ?: ""
            }
        }
        return d.name + ": " + d.state + (if (unit.isNotEmpty()) " $unit" else "")
    }

    fun ping(ctx: Context): String {
        val a = states(ctx, true)
        return "✅ Bağlandı: ${a.length()} cihaz bulundu."
    }
}
