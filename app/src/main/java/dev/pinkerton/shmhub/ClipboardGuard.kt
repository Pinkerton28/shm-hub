package dev.pinkerton.shmhub

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import java.security.MessageDigest

internal object ClipboardGuard {
    private val handler = Handler(Looper.getMainLooper())
    private var pendingTask: Runnable? = null

    private fun digestOf(text: String): ByteArray {
        val bytes = text.toByteArray(Charsets.UTF_8)
        return try {
            MessageDigest.getInstance("SHA-256").digest(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    fun copySensitive(context: Context, label: String, value: String, autoClearMs: Long = 60_000L) {
        val appContext = context.applicationContext
        val clipboard = appContext.getSystemService(ClipboardManager::class.java)
        val clip = ClipData.newPlainText(label, value)
        clip.description.extras = PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
        clipboard.setPrimaryClip(clip)
        if (autoClearMs <= 0L) return
        val targetDigest = digestOf(value)
        synchronized(this) {
            pendingTask?.let(handler::removeCallbacks)
            val task = Runnable {
                val current = clipboard.primaryClip
                    ?.takeIf { it.itemCount > 0 }
                    ?.getItemAt(0)
                    ?.text
                    ?.toString()
                if (current != null && MessageDigest.isEqual(digestOf(current), targetDigest)) {
                    if (Build.VERSION.SDK_INT >= 28) clipboard.clearPrimaryClip()
                    else clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
                }
                synchronized(this@ClipboardGuard) {
                    pendingTask = null
                }
            }
            pendingTask = task
            handler.postDelayed(task, autoClearMs)
        }
    }
}
