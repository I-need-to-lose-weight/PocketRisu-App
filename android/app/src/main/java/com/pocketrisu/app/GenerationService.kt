package com.pocketrisu.app

import android.app.Notification
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/**
 * Runs only while a generation is in flight. Being a foreground service keeps
 * the process — and with it the WebView's page and its streaming request —
 * alive after the user switches to another app. Its notification is the
 * generation's own live notification.
 */
class GenerationService : Service() {
    private var lastStartId: Int = 0
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_JOB) {
            val jobId = intent.getStringExtra(EXTRA_JOB_ID)
            if (!jobId.isNullOrEmpty()) GenerationTracker.requestStop(jobId)
            return START_NOT_STICKY
        }
        lastStartId = startId
        val fg = GenerationTracker.attach(this)
        if (fg == null) {
            // The generation ended before the service came up. startForeground is
            // still owed for startForegroundService().
            goForeground(PLACEHOLDER_ID, placeholder())
            finish()
        } else {
            acquireWakeLock()
            goForeground(fg.first, fg.second)
        }
        return START_NOT_STICKY
    }

    /** The job behind the foreground notification ended; another one carries on. */
    fun switchTo(id: Int, notification: Notification) {
        goForeground(id, notification)
    }

    fun finish() {
        releaseWakeLock()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf(lastStartId)
    }

    override fun onDestroy() {
        releaseWakeLock()
        GenerationTracker.detach(this)
        super.onDestroy()
    }

    private fun acquireWakeLock() {
        val wl = wakeLock ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PocketRisu:Generation")
            .apply { setReferenceCounted(false) }
            .also { wakeLock = it }
        if (!wl.isHeld) wl.acquire(WAKE_LOCK_TIMEOUT_MS)
    }

    private fun releaseWakeLock() {
        val wl = wakeLock ?: return
        if (wl.isHeld) {
            try { wl.release() } catch (_: Exception) {}
        }
    }

    private fun goForeground(id: Int, notification: Notification) {
        ServiceCompat.startForeground(this, id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
    }

    private fun placeholder(): Notification =
        NotificationCompat.Builder(this, PocketRisuApp.CHANNEL_LIVE)
            .setSmallIcon(R.drawable.ic_stat_cube)
            .setContentTitle("PocketRisu")
            .setSilent(true)
            .build()

    companion object {
        const val ACTION_STOP_JOB = "com.pocketrisu.app.STOP_JOB"
        const val EXTRA_JOB_ID = "job_id"
        private const val PLACEHOLDER_ID = 999
        private const val WAKE_LOCK_TIMEOUT_MS = 30 * 60 * 1000L
    }
}
