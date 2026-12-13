// Copyright © 2026 za7ef
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.za7ef.projectm.ui

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.za7ef.projectm.App
import io.github.za7ef.projectm.core.MessagingService

class MainActivity : ComponentActivity() {
    /** chat to open, from a notification tap */
    private val pendingChat = mutableStateOf<String?>(null)

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        pendingChat.value = intent?.getStringExtra(MessagingService.EXTRA_CHAT)
        setContent {
            PMTheme {
                val core = App.core
                val signedIn by core.signedIn.collectAsStateWithLifecycle()
                LaunchedEffect(signedIn) {
                    if (signedIn) {
                        MessagingService.start(this@MainActivity)
                        if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
                if (signedIn) androidx.compose.foundation.layout.Box {
                    MainScreen(core, pendingChat)
                    CallOverlay(core)
                } else AuthScreen(core)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(MessagingService.EXTRA_CHAT)?.let { pendingChat.value = it }
    }
}
