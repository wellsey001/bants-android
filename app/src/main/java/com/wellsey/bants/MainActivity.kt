package com.wellsey.bants

import androidx.compose.foundation.layout.fillMaxSize
import android.content.Intent
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.wellsey.bants.ui.BantsRoot
import com.wellsey.bants.ui.BantsTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : FragmentActivity() {
    /** Set when a notification is tapped, so the app opens that chat. */
    private val openConversation = MutableStateFlow<Long?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Opening.play(this, savedInstanceState, R.raw.opening, 0xFFFFD23F.toInt())
        handleIntent(intent)
        // With the lock on, don't show chats in the recent-apps preview.
        if (AppLock.enabled && android.os.Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        setContent {
        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()) {
            BantsTheme {
com.wellsey.bants.SeasonalTheme {
                val locked by AppLock.locked.collectAsState()
                if (locked) {
                    com.wellsey.bants.ui.LockScreen(onUnlock = { AppLock.prompt(this@MainActivity) })
                    androidx.compose.runtime.LaunchedEffect(Unit) { AppLock.prompt(this@MainActivity) }
                } else {
                    BantsRoot(openConversation)
                }
            }
}
        
            com.wellsey.bants.SeasonalLayer()
        }
    }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val id = intent?.getLongExtra(EXTRA_CONVERSATION, -1L) ?: -1L
        if (id > 0) openConversation.value = id
        // A server notification: open that channel.
        val channel = intent?.getLongExtra(EXTRA_CHANNEL, -1L) ?: -1L
        if (channel > 0) com.wellsey.bants.data.Servers.openChannelRequest.value = channel
    }

    companion object {
        const val EXTRA_CONVERSATION = "conversationId"
        const val EXTRA_CHANNEL = "channelId"
    }
}
