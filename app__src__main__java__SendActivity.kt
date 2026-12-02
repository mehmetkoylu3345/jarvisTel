package com.jarvis.app

import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle

class SendActivity : Activity() {

    companion object {
        private val done = HashSet<Int>()
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val n = intent.getStringExtra("n") ?: ""
        val t = intent.getStringExtra("t") ?: ""
        val id = intent.getIntExtra("id", 0)
        val first = synchronized(done) { done.add(id) }
        try {
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).cancel(id)
        } catch (e: Exception) {}
        if (first && n.isNotEmpty()) {
            JarvisService.arm()
            val i = Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$n?text=${Uri.encode(t)}"))
            for (p in listOf("com.whatsapp", "com.whatsapp.w4b")) {
                try {
                    packageManager.getPackageInfo(p, 0)
                    i.setPackage(p)
                    break
                } catch (e: Exception) {}
            }
            try { startActivity(i) } catch (e: Exception) {}
        }
        finish()
    }
}
