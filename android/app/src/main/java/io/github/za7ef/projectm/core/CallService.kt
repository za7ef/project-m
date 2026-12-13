// Copyright © 2026 za7ef
// Keeps a call alive with the screen off (foreground service, microphone) and, during screen share, holds the
// mediaProjection type Android requires. Also shows the incoming-call notification.
package io.github.za7ef.projectm.core

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import io.github.za7ef.projectm.App
import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.ui.MainActivity

class CallService : Service() {
    companion object {
        const val CH_CALLS = "pm.calls"
        const val CH_ACTIVE = "pm.call.active"
        const val EXTRA_CALL = "call"
        private const val ID_CALL = 2
        private const val ID_RING = 3
        private const val ACTION_SHARE = "share"

        fun createChannels(c: Context) {
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH_CALLS, "المكالمات الواردة", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "رنين المكالمات المشفّرة."; setSound(null, null)
            })
            nm.createNotificationChannel(NotificationChannel(CH_ACTIVE, "مكالمة جارية", NotificationManager.IMPORTANCE_LOW))
        }

        fun start(c: Context) { runCatching { c.startForegroundService(Intent(c, CallService::class.java)) } }
        fun stop(c: Context) { c.stopService(Intent(c, CallService::class.java)) }

        fun share(c: Context, resultCode: Int, data: Intent) {
            runCatching { c.startForegroundService(Intent(c, CallService::class.java).setAction(ACTION_SHARE).putExtra("code", resultCode).putExtra("data", data)) }
        }

        private fun openIntent(c: Context): PendingIntent {
            val i = Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(EXTRA_CALL, true)
            return PendingIntent.getActivity(c, 77, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }

        /** Heads-up / full-screen notification for a ringing call; null removes it. */
        fun ringNotification(c: Context, title: String?) {
            val nm = c.getSystemService(NotificationManager::class.java)
            if (title == null) { nm.cancel(ID_RING); return }
            val n = Notification.Builder(c, CH_CALLS)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(title)
                .setContentText(if (App.core.calls.state.value?.video == true) "مكالمة فيديو مشفّرة" else "مكالمة صوتية مشفّرة")
                .setCategory(Notification.CATEGORY_CALL)
                .setOngoing(true)
                .setContentIntent(openIntent(c))
                .setFullScreenIntent(openIntent(c), true)
                .build()
            runCatching { nm.notify(ID_RING, n) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun note(): Notification = Notification.Builder(this, CH_ACTIVE)
        .setSmallIcon(R.drawable.ic_notify)
        .setContentTitle("مكالمة جارية")
        .setContentText("اضغط للعودة إلى المكالمة")
        .setOngoing(true)
        .setContentIntent(openIntent(this))
        .build()

    private var projecting = false

    /** Microphone always; mediaProjection while sharing; camera (2.8) while the call camera is on and allowed. */
    private fun foreground(share: Boolean) {
        projecting = share
        val cam = App.core.calls.state.value?.let { it.cameraOn || it.video } == true &&
            checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (Build.VERSION.SDK_INT >= 30) {
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (share) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            if (cam) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            startForeground(ID_CALL, note(), type)
        } else if (share) startForeground(ID_CALL, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(ID_CALL, note())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_SHARE) {
            runCatching { foreground(true) }
            val code = intent.getIntExtra("code", 0)
            @Suppress("DEPRECATION")
            val data: Intent? = intent.getParcelableExtra("data")
            val p = data?.let { runCatching { getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, it) }.getOrNull() }
            if (p == null || !App.core.calls.startShare(p)) runCatching { foreground(false) }
        } else {
            // a refresh (camera on/off) keeps the mediaProjection type while a share is running
            val share = projecting && App.core.calls.state.value?.sharing == true
            runCatching { foreground(share) }.onFailure { runCatching { foreground(false) }.onFailure { stopSelf() } }
        }
        return START_NOT_STICKY
    }
}
