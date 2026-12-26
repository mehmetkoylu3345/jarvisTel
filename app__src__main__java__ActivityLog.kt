package com.jarvis.app

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Yalnızca işlem türünü ve saatini tutar; mesaj içeriği veya kişi adı yazılmaz.
object ActivityLog {
    private fun prefs(c: Context) = c.getSharedPreferences("activity_log", Context.MODE_PRIVATE)

    fun get(c: Context): String = prefs(c).getString("log", "") ?: ""

    fun add(c: Context, type: String) {
        if (type.isBlank()) return
        val line = SimpleDateFormat("dd.MM HH:mm", Locale("tr")).format(Date()) + "  " + type
        val all = (listOf(line) + get(c).split("\n").filter { it.isNotBlank() }).take(200)
        prefs(c).edit().putString("log", all.joinToString("\n")).apply()
    }

    fun clear(c: Context) = prefs(c).edit().remove("log").apply()
}
