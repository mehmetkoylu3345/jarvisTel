package com.jarvis.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

object CarMode {
    @Volatile var active = false

    fun start(ctx: Context) {
        active = true
        val prefs = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        try {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("mem_car", "Karrivan araba modu", NotificationManager.IMPORTANCE_LOW))
            val i = Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("car", true)
            val pi = PendingIntent.getActivity(ctx, 9, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val nt = Notification.Builder(ctx, "mem_car")
                .setSmallIcon(android.R.drawable.ic_menu_directions)
                .setContentTitle("🚗 Karrivan araba modu açık")
                .setContentText(
                    if (prefs.getBoolean("car_read", true)) "Gelen mesajları sesli okuyorum. Konuşmak için dokun."
                    else "Konuşmak için dokun."
                )
                .setContentIntent(pi)
                .setOngoing(true)
                .build()
            nm.notify(3, nt)
            if (prefs.getBoolean("car_open", false)) {
                val app = ctx.applicationContext
                JarvisService.unlockThen(app) {
                    try { app.startActivity(i) } catch (e: Exception) {}
                }
            }
        } catch (e: Exception) {}
    }

    fun stop(ctx: Context) {
        active = false
        try {
            ctx.getSystemService(NotificationManager::class.java).cancel(3)
        } catch (e: Exception) {}
    }
}

class CarReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(c: Context, i: Intent) {
        val prefs = c.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("car_on", false)) return
        val dev = i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
        if (dev.address != prefs.getString("car_addr", "")) return
        when (i.action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> CarMode.start(c)
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> CarMode.stop(c)
        }
    }
}
