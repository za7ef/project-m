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
        instance = this
        core = Core(this)
        MessagingService.createChannels(this)
        if (core.signedIn.value) MessagingService.start(this)
    }

    companion object {
        lateinit var instance: App
            private set
        val core: Core get() = instance.core
    }
}
