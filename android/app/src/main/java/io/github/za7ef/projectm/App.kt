// Copyright © 2026 za7ef
package io.github.za7ef.projectm

import android.app.Application
import io.github.za7ef.projectm.core.Core
import io.github.za7ef.projectm.core.MessagingService

class App : Application() {
    lateinit var core: Core
        private set

    override fun onCreate() {
        super.onCreate()
        io.github.za7ef.projectm.core.DeviceProfile.warmUp(this)   // 1.8: silent background capability check
        instance = this
        io.github.za7ef.projectm.core.L.load(this)   // 1.9: app language before any text
        io.github.za7ef.projectm.ui.Appearance.load(this)   // 1.8.2: «المظهر» before the first frame
        core = Core(this)
        MessagingService.createChannels(this)
        io.github.za7ef.projectm.core.CallService.createChannels(this)
        core.calls.serviceControl = { on -> if (on) io.github.za7ef.projectm.core.CallService.start(this) else io.github.za7ef.projectm.core.CallService.stop(this) }
        core.calls.ringNotifier = { peer -> io.github.za7ef.projectm.core.CallService.ringNotification(this, peer?.let { core.displayName(it) }) }
        if (core.signedIn.value) MessagingService.start(this)
    }

    companion object {
        lateinit var instance: App
            private set
        val core: Core get() = instance.core
    }
}
