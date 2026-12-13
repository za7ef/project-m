// Copyright © 2026 za7ef
// Starts the messaging service after a reboot or an app update, so messages keep arriving without opening the app.
package io.github.za7ef.projectm.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.za7ef.projectm.App

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            if (App.core.signedIn.value) MessagingService.start(context)
        }
    }
}
