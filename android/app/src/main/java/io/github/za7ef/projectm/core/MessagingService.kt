// Copyright © 2026 za7ef
// Keeps the encrypted WebSocket open while the app is closed (no Firebase / Google services), and shows a
// local notification for each new message. Android requires a visible, low-priority notification for this
// kind of service; the user can hide that one channel from system settings.
package io.github.za7ef.projectm.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import io.github.za7ef.projectm.App
import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MessagingService : Service() {
    companion object {
        const val CH_SERVICE = "pm.service"
        const val CH_MESSAGES = "pm.messages"
        const val EXTRA_CHAT = "chat"
        private const val ID_SERVICE = 1

        fun createChannels(c: Context) {
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH_SERVICE, "الاتصال بالخادم", NotificationManager.IMPORTANCE_MIN).apply {
                description = "إشعار ثابت يُبقي الاتصال مفتوحًا لاستلام الرسائل. يمكن إخفاؤه من هنا."
                setShowBadge(false)
            })
            nm.createNotificationChannel(NotificationChannel(CH_MESSAGES, "الرسائل", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "الرسائل الجديدة وطلبات الإضافة."
            })
        }

        fun start(c: Context) {
            runCatching { c.startForegroundService(Intent(c, MessagingService::class.java)) }
        }

        fun stop(c: Context) { c.stopService(Intent(c, MessagingService::class.java)) }

        fun openChatIntent(c: Context, chat: String?): PendingIntent {
            val i = Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (chat != null) i.putExtra(EXTRA_CHAT, chat)
            return PendingIntent.getActivity(c, chat?.hashCode() ?: 0, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
    }

    private val core get() = App.core
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    private val svc = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val n = serviceNotification(false)
        if (Build.VERSION.SDK_INT >= 34) startForeground(ID_SERVICE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
        else startForeground(ID_SERVICE, n)

        core.notifier = { chat, title, text -> notifyMessage(chat, title, text) }
        core.connect()
        svc.launch {
            core.connected.collectLatest { on ->
                getSystemService(NotificationManager::class.java).notify(ID_SERVICE, serviceNotification(on))
            }
        }
        svc.launch {
            core.signedIn.collectLatest { if (!it) stopSelf() }
        }
        val cm = getSystemService(ConnectivityManager::class.java)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { core.networkAvailable() }
        }
        cm.registerDefaultNetworkCallback(cb)
        netCallback = cb
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!core.signedIn.value) { stopSelf(); return START_NOT_STICKY }
        core.connect()
        return START_STICKY
    }

    override fun onDestroy() {
        netCallback?.let { runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } }
        core.notifier = null
        svc.cancel()
        super.onDestroy()
    }

    private fun serviceNotification(connected: Boolean): Notification =
        Notification.Builder(this, CH_SERVICE)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("Project M")
            .setContentText(if (connected) "متصل لاستلام الرسائل" else "جارٍ الاتصال…")
            .setOngoing(true)
            .setContentIntent(openChatIntent(this, null))
            .build()

    private fun notifyMessage(chat: String, title: String, text: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val n = Notification.Builder(this, CH_MESSAGES)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(text.take(200))
            .setStyle(Notification.BigTextStyle().bigText(text.take(1000)))
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setContentIntent(openChatIntent(this, if (chat == "contacts") null else chat))
            .build()
        getSystemService(NotificationManager::class.java).notify(chat.hashCode() and 0x7FFFFFFF or 0x100, n)
    }
}
