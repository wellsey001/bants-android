package com.wellsey.bants.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wellsey.bants.data.Bants
import com.wellsey.bants.data.BantsServer
import com.wellsey.bants.data.ServerTag
import com.wellsey.bants.data.Servers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Server tags, like Discord: a server sets a short tag (up to 4 letters) with a badge and colour,
// and its members can wear it next to their name everywhere.

object Tags {
    val colours = listOf(0x5B4BFFL, 0xFF4D8DL, 0x00A88FL, 0xFF8A00L, 0x2D8CFFL, 0x9B51E0L, 0xE5484DL, 0x3D9A50L, 0x111111L)
    fun fill(c: Long?) = Color(0xFF000000 or (c ?: 0x5B4BFFL))
    fun ink(c: Long?): Color {
        val v = c ?: 0x5B4BFFL
        val lum = (0.299 * ((v shr 16) and 255) + 0.587 * ((v shr 8) and 255) + 0.114 * (v and 255)) / 255
        return if (lum > 0.62) Color(0xFF111111) else Color.White
    }

    /** Wear a server's tag (or null to take it off), then refresh your profile. */
    suspend fun wear(serverId: Long?) {
        Bants.api.put<kotlinx.serialization.json.JsonObject>("/api/me/tag", buildJsonObject { if (serverId == null) put("serverId", JsonNull) else put("serverId", serverId) })
        Bants.refreshMe()
    }
}

/** The little pill after someone's name. Tap it to see whose tag it is. */
@Composable
fun TagPill(tag: ServerTag?, big: Boolean = false, tappable: Boolean = true, modifier: Modifier = Modifier) {
    if (tag == null || tag.text.isBlank()) return
    var open by remember { mutableStateOf(false) }
    val h: Dp = if (big) 28.dp else 18.dp
    Row(
        modifier.padding(start = if (big) 0.dp else 6.dp).height(h)
            .background(Tags.fill(tag.colour), RoundedCornerShape(if (big) 9.dp else 6.dp))
            .border(1.5.dp, Color.Black.copy(alpha = 0.25f), RoundedCornerShape(if (big) 9.dp else 6.dp))
            .then(if (tappable) Modifier.clickable { open = true } else Modifier)
            .padding(start = if (big) 7.dp else 4.dp, end = if (big) 10.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val lookup = tag.badgeEmoji?.let { mapOf(it.id to it) } ?: emptyMap()
        EmojiGlyph(tag.badge, size = if (big) 16.dp else 12.dp, fontSize = if (big) 15.sp else 10.sp, lookup = lookup)
        Spacer(Modifier.width(3.dp))
        Text(tag.text, color = Tags.ink(tag.colour), fontWeight = FontWeight.ExtraBold, fontSize = if (big) 15.sp else 11.sp, letterSpacing = 0.3.sp)
    }
    if (open) TagAboutDialog(tag) { open = false }
}

@Composable
private fun TagAboutDialog(tag: ServerTag, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val servers by Servers.servers.collectAsState()
    val me by Bants.me.collectAsState()
    val inIt = servers.containsKey(tag.serverId)
    val wearing = me?.tagServerId == tag.serverId
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Server tag") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                TagPill(tag, big = true, tappable = false)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Avatar(tag.serverName, tag.serverIcon, size = 40.dp)
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(tag.serverName, fontWeight = FontWeight.Bold)
                        Text(if (inIt) "You're in this server" else "A server on Bants", fontSize = 13.sp, color = LocalBants.current.muted)
                    }
                }
            }
        },
        confirmButton = {
            if (inIt) TextButton(onClick = {
                scope.launch { runCatching { Tags.wear(if (wearing) null else tag.serverId) }.onSuccess { toast(context, if (wearing) "Tag taken off" else "You're wearing the tag") }.onFailure { toast(context, it.message) } }
                onDismiss()
            }) { Text(if (wearing) "Take it off" else "Wear this tag") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** Profile: pick which of your servers' tags to wear. */
@Composable
fun TagChooser() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val servers by Servers.servers.collectAsState()
    val me by Bants.me.collectAsState()
    val b = LocalBants.current
    val withTags = servers.values.filter { it.tag != null }
    Text("Server tag", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = b.onCard)
    if (withTags.isEmpty()) {
        Text("None of your servers have a tag yet. A server's admins can set one up in its settings.", fontSize = 13.sp, color = b.muted)
        return
    }
    val pick = { id: Long? -> scope.launch { runCatching { Tags.wear(id) }.onFailure { toast(context, it.message) } }; Unit }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        ChunkyChip("None", me?.tagServerId == null) { pick(null) }
        withTags.forEach { s ->
            Row(
                Modifier.chunkyClickable(RoundedCornerShape(10.dp), b.card, if (me?.tagServerId == s.id) BantsYellow else b.outline, shadow = 0.dp, border = if (me?.tagServerId == s.id) 3.dp else 2.dp) { pick(s.id) }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) { TagPill(s.tag, tappable = false, modifier = Modifier.padding(start = 0.dp)) }
        }
    }
}

/** Server settings → Server tag. */
@Composable
fun TagEditor(s: BantsServer, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val b = LocalBants.current
    var text by remember { mutableStateOf(s.tag?.text ?: "") }
    var badge by remember { mutableStateOf(s.tag?.badge ?: "⭐") }
    var colour by remember { mutableStateOf(s.tag?.colour ?: 0x5B4BFFL) }
    var picking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val badgeEmoji = Regex("""^<a?:\w+:(\d+)>$""").find(badge)?.groupValues?.get(1)?.toLongOrNull()?.let { id -> s.emojis.firstOrNull { it.id == id } }
    val preview = ServerTag(s.id, s.name, s.icon, text.ifBlank { "TAG" }, badge, badgeEmoji, colour)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Server tag") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Up to 4 letters or numbers. Members can wear it next to their name everywhere on Bants, like Discord's server tags. Leave it empty to turn tags off.", fontSize = 13.sp, color = b.muted)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(text, { v -> text = v.filter { it.isLetterOrDigit() }.take(4) }, placeholder = { Text("LADS") }, singleLine = true, modifier = Modifier.width(130.dp))
                    Spacer(Modifier.width(10.dp))
                    Row(
                        Modifier.size(46.dp).border(2.dp, b.outline, RoundedCornerShape(10.dp)).clickable { picking = true },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
                    ) { EmojiGlyph(badge, size = 24.dp, fontSize = 20.sp, lookup = badgeEmoji?.let { mapOf(it.id to it) } ?: emptyMap()) }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Tags.colours.forEach { c ->
                        Spacer(Modifier.size(32.dp).background(Tags.fill(c), CircleShape).border(if (colour == c) 3.dp else 2.dp, if (colour == c) BantsYellow else b.outline, CircleShape).clickable { colour = c })
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("How it looks: ", fontSize = 13.sp, color = b.muted)
                    Text(Bants.me.value?.displayName ?: "You", fontWeight = FontWeight.Bold)
                    TagPill(preview, tappable = false)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    try {
                        val body = buildJsonObject {
                            if (text.isBlank()) put("tag", JsonNull) else { put("tag", text); put("tagBadge", badge); put("tagColour", colour) }
                        }
                        Servers.updateServer(s.id, body)
                        toast(context, if (text.isBlank()) "Server tag turned off" else "Server tag saved")
                        onDismiss()
                    } catch (e: Exception) { toast(context, e.message) }
                    busy = false
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
    if (picking) EmojiReactionSheet(onDismiss = { picking = false }, custom = s.emojis) { e ->
        val id = Regex("""^<a?:\w+:(\d+)>$""").find(e)?.groupValues?.get(1)?.toLongOrNull()
        if (id != null && s.emojis.none { it.id == id }) toast(context, "Use a normal emoji or one of this server's own") else badge = e
        picking = false
    }
}
