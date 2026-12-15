package com.jarvis.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private val TR = Locale("tr", "TR")

private fun startOfPeriod(period: String, def: String): Long {
    val c = Calendar.getInstance()
    c.set(Calendar.HOUR_OF_DAY, 0)
    c.set(Calendar.MINUTE, 0)
    c.set(Calendar.SECOND, 0)
    c.set(Calendar.MILLISECOND, 0)
    val p = period.lowercase(TR).ifEmpty { def }
    return when {
        p.contains("bugün") -> c.timeInMillis
        p.contains("hafta") -> {
            c.add(Calendar.DAY_OF_MONTH, -6)
            c.timeInMillis
        }
        p.contains("yıl") -> {
            c.set(Calendar.DAY_OF_YEAR, 1)
            c.timeInMillis
        }
        p.contains("hepsi") || p.contains("tüm") -> 0L
        else -> {
            c.set(Calendar.DAY_OF_MONTH, 1)
            c.timeInMillis
        }
    }
}

object Expenses {
    class Item(val t: Long, val a: Double, val c: String, val n: String)

    private fun prefs(c: Context) = c.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    fun load(ctx: Context): MutableList<Item> {
        val out = mutableListOf<Item>()
        try {
            val a = JSONArray(prefs(ctx).getString("expenses", "[]") ?: "[]")
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out.add(Item(o.getLong("t"), o.getDouble("a"), o.optString("c", "genel"), o.optString("n")))
            }
        } catch (e: Exception) {}
        return out
    }

    private fun save(ctx: Context, l: List<Item>) {
        val a = JSONArray()
        for (x in l.takeLast(3000)) a.put(JSONObject().put("t", x.t).put("a", x.a).put("c", x.c).put("n", x.n))
        prefs(ctx).edit().putString("expenses", a.toString()).apply()
    }

    fun money(v: Double): String = String.format(TR, "%,.2f", v) + " TL"

    fun add(ctx: Context, amount: Double, cat: String, note: String) {
        val l = load(ctx)
        l.add(Item(System.currentTimeMillis(), amount, cat.trim().lowercase(TR).ifEmpty { "genel" }, note.trim().take(100)))
        save(ctx, l)
    }

    fun removeLast(ctx: Context): Item? {
        val l = load(ctx)
        if (l.isEmpty()) return null
        val x = l.removeAt(l.size - 1)
        save(ctx, l)
        return x
    }

    fun summary(ctx: Context, query: String): String {
        val all = load(ctx)
        if (all.isEmpty()) return "Harcama kaydı yok."
        val q = query.trim().lowercase(TR)
        val cat = all.map { it.c }.toSet().firstOrNull { it != "genel" && q.contains(it) }
        val from = startOfPeriod(q, "ay")
        val list = all.filter { it.t >= from && (cat == null || it.c == cat) }
        if (list.isEmpty()) return "Bu dönemde kayıt yok."
        val total = list.sumOf { it.a }
        val byCat = list.groupBy { it.c }.map { Pair(it.key, it.value.sumOf { x -> x.a }) }.sortedByDescending { it.second }
        val f = SimpleDateFormat("d MMM", TR)
        val sb = StringBuilder()
        sb.append("Dönem: ").append(if (q.isEmpty()) "bu ay" else q)
        if (cat != null) sb.append(" · kategori: ").append(cat)
        sb.append("\n")
        sb.append("Toplam: ").append(money(total)).append(" (").append(list.size).append(" kayıt)\n")
        sb.append("Kategoriler: ").append(byCat.joinToString(", ") { it.first + " " + money(it.second) }).append("\n")
        sb.append("Son kayıtlar:\n")
        for (x in list.takeLast(8).reversed()) {
            sb.append("- ").append(f.format(Date(x.t))).append(" ").append(x.c).append(" ").append(money(x.a))
            if (x.n.isNotEmpty()) sb.append(" (").append(x.n).append(")")
            sb.append("\n")
        }
        return sb.toString()
    }

    fun csv(ctx: Context): String {
        val f = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val sb = StringBuilder("tarih;kategori;tutar;not\n")
        for (x in load(ctx)) {
            sb.append(f.format(Date(x.t))).append(";").append(x.c).append(";").append(x.a).append(";").append(x.n.replace(";", ",")).append("\n")
        }
        return sb.toString()
    }
}

object Diary {
    class Entry(val t: Long, val text: String)

    private fun prefs(c: Context) = c.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    fun load(ctx: Context): MutableList<Entry> {
        val out = mutableListOf<Entry>()
        try {
            val a = JSONArray(prefs(ctx).getString("diary", "[]") ?: "[]")
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out.add(Entry(o.getLong("t"), o.getString("x")))
            }
        } catch (e: Exception) {}
        return out
    }

    private fun save(ctx: Context, l: List<Entry>) {
        val a = JSONArray()
        for (x in l.takeLast(1000)) a.put(JSONObject().put("t", x.t).put("x", x.text))
        prefs(ctx).edit().putString("diary", a.toString()).apply()
    }

    fun add(ctx: Context, text: String) {
        val l = load(ctx)
        l.add(Entry(System.currentTimeMillis(), text.trim().take(5000)))
        save(ctx, l)
    }

    fun removeTimes(ctx: Context, times: Set<Long>) {
        val l = load(ctx)
        save(ctx, l.filter { it.t !in times })
    }

    fun read(ctx: Context, query: String): String {
        val all = load(ctx)
        if (all.isEmpty()) return "Günlükte kayıt yok."
        val from = startOfPeriod(query.trim().lowercase(TR), "hafta")
        val list = all.filter { it.t >= from }
        if (list.isEmpty()) return "Bu dönemde günlük kaydı yok."
        val f = SimpleDateFormat("d MMM HH:mm", TR)
        val sb = StringBuilder("Günlük kayıtları:\n")
        for (x in list) sb.append("[").append(f.format(Date(x.t))).append("] ").append(x.text).append("\n\n")
        return sb.toString().take(6000)
    }

    fun export(ctx: Context): String {
        val f = SimpleDateFormat("d MMM yyyy HH:mm", TR)
        val sb = StringBuilder()
        for (x in load(ctx)) sb.append(f.format(Date(x.t))).append("\n").append(x.text).append("\n\n")
        return sb.toString()
    }
}
