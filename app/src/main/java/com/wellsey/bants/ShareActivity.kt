package com.wellsey.bants

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.wellsey.bants.data.Bants
import com.wellsey.bants.data.avatarMedia
import com.wellsey.bants.data.isGroup
import com.wellsey.bants.data.title
import com.wellsey.bants.ui.Avatar
import com.wellsey.bants.ui.BantsTheme
import com.wellsey.bants.ui.Bricolage
import com.wellsey.bants.ui.ChunkyButton
import com.wellsey.bants.ui.LockScreen
import com.wellsey.bants.ui.toast
import kotlinx.coroutines.launch

/** "Share to Bants" from any app: pick some chats, add a message if you like, and send. */
class ShareActivity : FragmentActivity() {
    private var files: List<Uri> = emptyList()
    private var text = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        read(intent)
        if (files.isEmpty() && text.isBlank()) {
            toast(this, "There's nothing there that Bants can send")
            finish()
            return
        }
        setContent {
            BantsTheme {
                val locked by AppLock.locked.collectAsState()
                val loggedIn by Bants.loggedIn.collectAsState()
                when {
                    locked -> {
                        LockScreen(onUnlock = { AppLock.prompt(this) })
                        LaunchedEffect(Unit) { AppLock.prompt(this@ShareActivity) }
                    }
                    !loggedIn -> LaunchedEffect(Unit) {
                        toast(this@ShareActivity, "Log in to Bants first")
                        startActivity(Intent(this@ShareActivity, MainActivity::class.java))
                        finish()
                    }
                    else -> Pick()
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun read(i: Intent) {
        val shared = when (i.action) {
            Intent.ACTION_SEND -> listOfNotNull(i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE -> i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            else -> emptyList()
        }
        // Only files the other app has really handed over. Never Bants' own, which a sneaky app could ask it to send out.
        files = shared.filter { it.scheme == "content" && it.authority?.substringAfterLast('@')?.startsWith(packageName) != true }.take(30)
        val subject = i.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()
        val body = i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
        text = if (subject.isNotBlank() && subject !in body && files.isEmpty()) "$subject\n$body".trim() else body
    }

    @Composable
    private fun Pick() {
        val me by Bants.me.collectAsState()
        val myId = me?.id ?: -1L
        val conversations by Bants.conversations.collectAsState()
        val chats = conversations.values.filter { !it.archived }.sortedByDescending { it.updatedAt }
        val picked = remember { mutableStateListOf<Long>() }
        var message by rememberSaveable { mutableStateOf(text) }
        var busy by remember { mutableStateOf(false) }
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().navigationBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Send to…", fontFamily = Bricolage, fontWeight = FontWeight.ExtraBold, fontSize = 24.sp, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
                TextButton(onClick = { finish() }) { Text("Cancel") }
            }
            if (files.isNotEmpty()) Text(
                if (files.size == 1) "1 file" else "${files.size} files", Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LazyColumn(Modifier.weight(1f)) {
                items(chats, key = { it.id }) { c ->
                    val on = c.id in picked
                    Row(
                        Modifier.fillMaxWidth().toggleable(on, enabled = !busy, role = Role.Checkbox) { if (it) picked.add(c.id) else picked.remove(c.id) }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(c.title(myId), c.avatarMedia(myId), size = 42.dp, group = c.isGroup)
                        Spacer(Modifier.width(12.dp))
                        Text(c.title(myId), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Checkbox(on, onCheckedChange = null)
                    }
                }
            }
            OutlinedTextField(
                message, { message = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                label = { Text(if (files.isEmpty()) "Message" else "Add a message") }, maxLines = 5, enabled = !busy,
            )
            ChunkyButton(
                if (picked.isEmpty()) "Pick some chats" else if (picked.size == 1) "Send" else "Send to ${picked.size}",
                onClick = {
                    busy = true
                    lifecycleScope.launch {
                        var problem: String? = null
                        for (id in picked.toList()) {
                            for (f in files) runCatching { Bants.sendShared(id, f) }.onFailure { problem = it.message ?: "Couldn't attach that" }
                            if (message.isNotBlank()) Bants.sendText(id, message)
                        }
                        toast(this@ShareActivity, problem ?: "Sending")
                        finish()
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(16.dp), enabled = picked.isNotEmpty() && (files.isNotEmpty() || message.isNotBlank()), busy = busy,
            )
        }
    }
}
