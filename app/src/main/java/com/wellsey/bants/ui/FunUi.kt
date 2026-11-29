package com.wellsey.bants.ui

import android.annotation.SuppressLint
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke as DrawStroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.wellsey.bants.data.Bants
import com.wellsey.bants.data.Fun
import com.wellsey.bants.data.Stroke
import com.wellsey.bants.data.TogetherState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

// ───────────── translate, voice notes as text, catch me up ─────────────

/** The translation under a message, when it's been asked for. */
@Composable
fun TranslationUnder(server: Boolean, messageId: Long) {
    val all by Fun.translations.collectAsState()
    val t = all[(if (server) "s" else "c") + messageId] ?: return
    if (!t.open) return
    val b = LocalBants.current
    Column(
        Modifier.padding(top = 4.dp).widthIn(max = 300.dp)
            .background(BantsPurple.copy(alpha = 0.12f), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 5.dp),
    ) {
        Text("🌐 Translated", fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, color = BantsPurple)
        Text(if (t.loading) "…" else t.text, fontSize = 14.sp, color = b.onCard)
    }
}

/** "📝 Show text" under a voice note, and the words once they're in. */
@Composable
fun VoiceNoteText(mediaId: String?) {
    val ai by Fun.ai.collectAsState()
    if (!ai.transcribe || mediaId.isNullOrBlank()) return
    val all by Fun.transcripts.collectAsState()
    val b = LocalBants.current
    when {
        !all.containsKey(mediaId) -> Text(
            "📝 Show text", color = BantsPurple, fontWeight = FontWeight.Bold, fontSize = 13.sp,
            modifier = Modifier.padding(top = 4.dp).pointerInput(mediaId) { detectTapGestures { Fun.transcribe(mediaId) } },
        )
        all[mediaId] == null -> Text("Listening…", color = b.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
        else -> Text(
            all[mediaId].orEmpty().ifBlank { "(no words heard)" }, fontStyle = FontStyle.Italic, fontSize = 13.5.sp, color = b.onCard,
            modifier = Modifier.padding(top = 4.dp).widthIn(max = 280.dp).background(b.muted.copy(alpha = 0.12f), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 5.dp),
        )
    }
}

/** ✨ in a chat or channel header: a short summary of what you missed. */
@Composable
fun CatchUpButton(server: Boolean, id: Long, where: String, fill: Color = LocalBants.current.card, tint: Color = LocalBants.current.onCard, size: androidx.compose.ui.unit.Dp = 44.dp) {
    val ai by Fun.ai.collectAsState()
    if (!ai.catchUp) return
    var open by remember { mutableStateOf(false) }
    ChunkyIconButton(Icons.Default.AutoAwesome, "Catch me up", { open = true }, fill = fill, tint = tint, size = size)
    if (open) CatchUpDialog(server, id, where) { open = false }
}

@Composable
private fun CatchUpDialog(server: Boolean, id: Long, where: String, onDismiss: () -> Unit) {
    var result by remember { mutableStateOf<com.wellsey.bants.data.CatchUp?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(id) {
        try { result = Fun.catchUp(server, id) } catch (e: Exception) { error = e.message ?: "Couldn't do that just now" }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("✨ Catch me up · $where") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val r = result
                when {
                    error != null -> Text(error!!, color = Color(0xFFE5484D))
                    r == null -> Text("Reading what you missed…")
                    r.summary.isBlank() -> Text("Nothing here yet.")
                    else -> {
                        Text(if (r.unread > 0) "${r.unread} message${if (r.unread == 1) "" else "s"} you hadn't read" else "You're up to date, so here's the latest", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        r.summary.lines().filter { it.isNotBlank() }.forEach { Text(it.trim(), fontSize = 15.sp) }
                        Text("Written by AI, so it might get things wrong.", fontSize = 12.sp, fontStyle = FontStyle.Italic)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

// ───────────── scheduled messages ─────────────

private val whenFormat get() = SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault())

/** ⏰ next to the message box. */
@Composable
fun ScheduleButton(conversationId: Long?, channelId: Long?, name: String, text: String, onScheduled: () -> Unit, size: androidx.compose.ui.unit.Dp = 44.dp, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    ChunkyIconButton(Icons.Default.Schedule, "Schedule a message", { open = true }, size = size, shadow = 2.dp, modifier = modifier)
    if (open) ScheduleDialog(conversationId, channelId, name, text, onDismiss = { open = false }) { open = false; onScheduled() }
}

@Composable
fun ScheduleDialog(conversationId: Long?, channelId: Long?, name: String, text: String, onDismiss: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var body by remember { mutableStateOf(text) }
    var at by remember { mutableLongStateOf(System.currentTimeMillis() + 3_600_000) }
    var busy by remember { mutableStateOf(false) }
    fun today(h: Int, plusDays: Int = 0): Long = Calendar.getInstance().apply {
        add(Calendar.DAY_OF_YEAR, plusDays); set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        if (plusDays == 0 && timeInMillis < System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
    }.timeInMillis
    fun monday(): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 9); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        do add(Calendar.DAY_OF_YEAR, 1) while (get(Calendar.DAY_OF_WEEK) != Calendar.MONDAY)
    }.timeInMillis
    fun pick() {
        val c = Calendar.getInstance().apply { timeInMillis = at }
        DatePickerDialog(context, { _, y, m, d ->
            TimePickerDialog(context, { _, h, min ->
                at = Calendar.getInstance().apply { set(y, m, d, h, min, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
            }, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), android.text.format.DateFormat.is24HourFormat(context)).show()
        }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).apply { datePicker.minDate = System.currentTimeMillis() - 1000 }.show()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Schedule a message") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Sends to $name at the time you pick, even if your phone's off.", fontSize = 13.sp)
                OutlinedTextField(body, { body = it.take(4000) }, placeholder = { Text("Your message") }, minLines = 2, maxLines = 5, modifier = Modifier.fillMaxWidth())
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ChunkyChip("In 1 hour", false) { at = System.currentTimeMillis() + 3_600_000 }
                    ChunkyChip("Tonight 8pm", false) { at = today(20) }
                    ChunkyChip("Tomorrow 9am", false) { at = today(9, 1) }
                    ChunkyChip("Monday 9am", false) { at = monday() }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("🕒 " + whenFormat.format(Date(at)), fontWeight = FontWeight.ExtraBold, modifier = Modifier.weight(1f))
                    TextButton(onClick = { pick() }) { Text("Pick a time") }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = body.isNotBlank() && !busy, onClick = {
                busy = true
                scope.launch {
                    try {
                        Fun.schedule(conversationId, channelId, body.trim(), at)
                        toast(context, "Scheduled for ${whenFormat.format(Date(at))}")
                        onDone()
                    } catch (e: Exception) { toast(context, e.message) }
                    busy = false
                }
            }) { Text("Schedule") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** "🕒 2 scheduled messages" above the message box; tap to see, send or cancel them. */
@Composable
fun ScheduledBanner(conversationId: Long?, channelId: Long?) {
    val all by Fun.scheduled.collectAsState()
    val mine = all.filter { if (conversationId != null) it.conversationId == conversationId else it.channelId == channelId }
    if (mine.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Text(
        "🕒 ${mine.size} scheduled message${if (mine.size == 1) "" else "s"}",
        color = BantsPurple, fontWeight = FontWeight.Bold, fontSize = 13.sp,
        modifier = Modifier.padding(start = 14.dp, top = 6.dp).pointerInput(Unit) { detectTapGestures { open = true } },
    )
    if (open) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text("Scheduled messages") },
            text = {
                Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (mine.isEmpty()) Text("Nothing scheduled here.")
                    mine.forEach { s ->
                        Column(Modifier.fillMaxWidth().chunky(RoundedCornerShape(12.dp), LocalBants.current.card, LocalBants.current.outline, shadow = 0.dp, border = 2.dp).padding(10.dp)) {
                            Text("🕒 " + whenFormat.format(Date(s.sendAt)), fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
                            Text(s.body, modifier = Modifier.padding(vertical = 4.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = { scope.launch { runCatching { Fun.sendNow(s.id) }.onFailure { toast(context, it.message) } } }) { Text("Send now") }
                                TextButton(onClick = { scope.launch { runCatching { Fun.cancel(s.id) }.onFailure { toast(context, it.message) } } }) { Text("Cancel it") }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text("Done") } },
        )
    }
}

// ───────────── activities in voice: watch together, Trivia, Draw & guess ─────────────

/** Paste a YouTube link to watch (or queue). */
@Composable
fun WatchLinkDialog(queue: Boolean, onDismiss: () -> Unit) {
    var url by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (queue) "Add to the queue" else "Watch together") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Paste a YouTube link. Everyone in the voice channel watches it in sync.", fontSize = 13.sp)
                OutlinedTextField(url, { url = it }, placeholder = { Text("https://youtu.be/…") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(enabled = url.isNotBlank(), onClick = {
                Fun.send(if (queue) "together.watch.queue" else "together.watch.start") { put("url", url.trim()) }
                onDismiss()
            }) { Text(if (queue) "Add" else "Play") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** The activity for the voice channel you're in: the video, or the game. */
@Composable
fun TogetherPanel(st: TogetherState, modifier: Modifier = Modifier) {
    Column(
        modifier.background(Color(0xFF1D1C24), RoundedCornerShape(14.dp)).border(2.dp, Color.Black, RoundedCornerShape(14.dp)).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when (st.kind) {
            "watch" -> WatchPanel(st)
            "trivia" -> TriviaPanel(st)
            "draw" -> DrawPanel(st)
        }
    }
}

@Composable
private fun PanelHead(title: String, round: String?, endsAt: Long?, extra: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
        round?.let { Text(it, color = Color(0xFFAAAAAA), fontWeight = FontWeight.Bold, fontSize = 13.sp) }
        endsAt?.let { Countdown(it) }
        Spacer(Modifier.weight(1f))
        Icon(Icons.Default.Close, "Stop the activity", tint = Color.White, modifier = Modifier.size(22.dp).pointerInput(Unit) { detectTapGestures { Fun.send("together.stop") } })
    }
    extra?.let { Text(it, color = Color.White, fontFamily = Bricolage, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp, letterSpacing = 2.sp) }
}

@Composable
private fun Countdown(endsAt: Long) {
    var now by remember { mutableLongStateOf(Fun.serverNow()) }
    LaunchedEffect(endsAt) { while (true) { now = Fun.serverNow(); delay(400) } }
    val left = ((endsAt - now) / 1000.0).let { kotlin.math.ceil(it).toInt() }.coerceAtLeast(0)
    Text("⏱ ${left}s", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp,
        modifier = Modifier.background(if (left <= 5) Color(0xFFE5484D) else Color(0xFF333333), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 2.dp))
}

@Composable
private fun Scores(st: TogetherState, modifier: Modifier = Modifier) {
    val rows = st.scores.entries.sortedByDescending { it.value }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        rows.forEachIndexed { i, (u, n) ->
            val me = u.toLongOrNull() == Bants.myId
            Row(
                Modifier.fillMaxWidth().background(Color(0xFF2A2933), RoundedCornerShape(8.dp))
                    .then(if (me) Modifier.border(2.dp, BantsPurple, RoundedCornerShape(8.dp)) else Modifier).padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(if (i == 0 && n > 0) "👑" else "${i + 1}.", color = Color(0xFFAAAAAA), fontSize = 13.sp, modifier = Modifier.width(24.dp))
                Text(Fun.nameOf(u.toLongOrNull() ?: 0), color = Color.White, fontSize = 13.sp, maxLines = 1, modifier = Modifier.weight(1f))
                Text("$n", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
            }
        }
    }
}

// Watch together: YouTube's own player in a web view, kept in step with the room.

private class PlayerBridge {
    var onReady: () -> Unit = {}
    var onEnded: () -> Unit = {}
    @JavascriptInterface fun ready() { Bants.scope.launch { onReady() } }
    @JavascriptInterface fun state(s: Int) { if (s == 0) Bants.scope.launch { onEnded() } }
}

private fun playerHtml(videoId: String, start: Int) = """
<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
<style>html,body,#p{margin:0;width:100%;height:100%;background:#000;overflow:hidden}</style></head>
<body><div id="p"></div><script src="https://www.youtube.com/iframe_api"></script><script>
var player, ready = false;
function onYouTubeIframeAPIReady() {
  player = new YT.Player('p', { width: '100%', height: '100%', videoId: '$videoId', host: 'https://www.youtube-nocookie.com',
    playerVars: { autoplay: 1, playsinline: 1, rel: 0, modestbranding: 1, start: $start },
    events: { onReady: function () { ready = true; Bants.ready(); }, onStateChange: function (e) { Bants.state(e.data); } } });
}
function load(id, pos) { if (ready) player.loadVideoById(id, pos); }
function sync(pos, playing) {
  if (!ready) return;
  var t = player.getCurrentTime(), s = player.getPlayerState();
  if (Math.abs(t - pos) > 2) player.seekTo(pos, true);
  if (playing && s !== 1 && s !== 3) player.playVideo();
  if (!playing && s === 1) player.pauseVideo();
}
</script></body></html>
""".trimIndent()

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun ColumnScopeWatch(st: TogetherState, modifier: Modifier) {
    val bridge = remember { PlayerBridge() }
    var web by remember { mutableStateOf<WebView?>(null) }
    var loadedId by remember { mutableStateOf<String?>(null) }
    var ended by remember { mutableStateOf(false) }
    fun sync() {
        val s = Fun.together.value ?: return
        if (s.kind != "watch") return
        web?.evaluateJavascript("sync(${Fun.expected(s)}, ${s.playing})", null)
    }
    bridge.onReady = { sync() }
    bridge.onEnded = {
        if (!ended && Fun.isLead()) { ended = true; Fun.send("together.watch.control") { put("next", true) } }
    }
    AndroidView(
        factory = { ctx ->
            WebView(ctx).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                webChromeClient = WebChromeClient()
                setBackgroundColor(android.graphics.Color.BLACK)
                addJavascriptInterface(bridge, "Bants")
                web = this
            }
        },
        modifier = modifier,
    )
    DisposableEffect(Unit) { onDispose { web?.destroy(); web = null } }
    // A new video: load it (in the same player if it's up, so it starts straight away).
    LaunchedEffect(st.videoId, web) {
        val w = web ?: return@LaunchedEffect
        val id = st.videoId ?: return@LaunchedEffect
        ended = false
        if (loadedId == null) w.loadDataWithBaseURL("https://bants.app/", playerHtml(id, Fun.expected(st).toInt()), "text/html", "utf-8", null)
        else w.evaluateJavascript("load('$id', ${Fun.expected(st)})", null)
        loadedId = id
    }
    LaunchedEffect(st) { sync() }
    LaunchedEffect(Unit) { while (true) { delay(3000); sync() } }
}

@Composable
private fun WatchPanel(st: TogetherState) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ColumnScopeWatch(st, Modifier.fillMaxWidth().weight(1f).background(Color.Black, RoundedCornerShape(10.dp)))
        var queueing by remember { mutableStateOf(false) }
        val pos = { Fun.together.value?.let { Fun.expected(it) } ?: 0.0 }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            ChunkyChip(if (st.playing) "⏸ Pause" else "▶️ Play", false) { Fun.send("together.watch.control") { put("playing", !st.playing); put("position", pos()) } }
            ChunkyChip("⏪ 10s", false) { Fun.send("together.watch.control") { put("position", (pos() - 10).coerceAtLeast(0.0)) } }
            ChunkyChip("⏩ 10s", false) { Fun.send("together.watch.control") { put("position", pos() + 10) } }
            ChunkyChip(if (st.queue.isEmpty()) "⏭ Stop" else "⏭ Next (${st.queue.size})", false) { Fun.send("together.watch.control") { put("next", true) } }
            ChunkyChip("➕ Queue", false) { queueing = true }
            ChunkyChip("✕", false) { Fun.send("together.stop") }
        }
        Text("Started by ${if (st.by == Bants.myId) "you" else st.byName.ifBlank { "someone" }}", color = Color(0xFFCCCCCC), fontSize = 12.sp)
        if (queueing) WatchLinkDialog(true) { queueing = false }
    }
}

// Trivia

@Composable
private fun TriviaPanel(st: TogetherState) {
    val answers by Fun.answers.collectAsState()
    var picked by remember(st.round) { mutableStateOf<Int?>(null) }
    val mine = answers[Bants.myId.toString()] ?: picked
    val reveal = st.revealIndex
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PanelHead("❓ Trivia", if (st.finished) "Final scores" else "Question ${st.round} of ${st.rounds}", if (!st.finished && reveal == null && st.endsAt > 0) st.endsAt else null)
        if (st.finished) {
            val top = st.scores.entries.maxByOrNull { it.value }
            Text(
                if (top != null && top.value > 0) "🏆 ${Fun.nameOf(top.key.toLong())} ${if (top.key.toLong() == Bants.myId) "win" else "wins"}!" else "Nobody scored. Rough one!",
                color = Color.White, fontFamily = Bricolage, fontWeight = FontWeight.ExtraBold, fontSize = 22.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
            )
            ChunkyButton("Play again", { Fun.send("together.trivia.start") { put("rounds", st.rounds) } }, modifier = Modifier.fillMaxWidth())
        } else {
            Text(st.question.orEmpty(), color = Color.White, fontFamily = Bricolage, fontWeight = FontWeight.ExtraBold, fontSize = 19.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            st.options.forEachIndexed { i, o ->
                val fill = when {
                    reveal == i -> Color(0xFF30A46C)
                    reveal != null && mine == i -> Color(0xFFE5484D)
                    mine == i -> BantsYellow
                    else -> Color.White
                }
                val who = if (reveal != null) answers.filter { it.value == i }.keys.joinToString(", ") { Fun.nameOf(it.toLong()) } else ""
                Row(
                    Modifier.fillMaxWidth().chunkyClickable(RoundedCornerShape(12.dp), fill, Color.Black, shadow = 3.dp, enabled = mine == null && reveal == null) {
                        picked = i
                        Fun.send("together.trivia.answer") { put("choice", i) }
                    }.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(26.dp).background(Color(0xFF111111), RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
                        Text("ABCD"[i].toString(), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(o, color = if (reveal == i || (reveal != null && mine == i)) Color.White else BantsInk, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    if (who.isNotEmpty()) Text(who, fontSize = 11.sp, color = Color.White)
                }
            }
            Text(
                if (reveal != null) (if (mine == reveal) "✅ Nice one!" else if (mine == null) "⌛ Too slow!" else "❌ Not this time.")
                else "${st.answered.size} answered" + if (mine != null) " · waiting for the others…" else "",
                color = Color(0xFFCCCCCC), fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
            )
            if (reveal != null) ChunkyButton(if (st.round >= st.rounds) "See the scores" else "Next question", { Fun.send("together.trivia.next") }, fill = Color.White, content = BantsInk, modifier = Modifier.fillMaxWidth())
        }
        Scores(st)
    }
}

// Draw & guess

private val drawColours = listOf("#111111", "#E5484D", "#F76B15", "#FFC53D", "#30A46C", "#0090FF", "#8E4EC6", "#FFFFFF")
private fun hex(s: String) = runCatching { Color(android.graphics.Color.parseColor(s)) }.getOrDefault(Color.Black)

private fun DrawScope.drawStroke(s: Stroke) {
    val pts = s.points.mapNotNull { p -> if (p.size == 2) Offset(p[0].toFloat() * size.width, p[1].toFloat() * size.height) else null }
    if (pts.isEmpty()) return
    val w = (s.size * size.width / 800.0).toFloat().coerceAtLeast(1f)
    if (pts.size == 1) { drawCircle(hex(s.colour), w / 2, pts[0]); return }
    val path = Path().apply { moveTo(pts[0].x, pts[0].y); pts.drop(1).forEach { lineTo(it.x, it.y) } }
    drawPath(path, hex(s.colour), style = DrawStroke(width = w, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

@Composable
private fun DrawPanel(st: TogetherState) {
    val me = Bants.myId
    val word by Fun.myWord.collectAsState()
    val strokes by Fun.strokes.collectAsState()
    val feed by Fun.feed.collectAsState()
    val drawing = st.drawer == me && !st.revealed && !st.finished
    var colour by remember { mutableStateOf("#111111") }
    var brush by remember { mutableStateOf(6.0) }
    val current = remember { mutableStateListOf<List<Double>>() }
    var sent by remember { mutableStateOf(0) }
    var guess by remember { mutableStateOf("") }

    fun flush(end: Boolean) {
        val pts = current.toList().drop((sent - 1).coerceAtLeast(0))
        if (pts.size > (if (end) 0 else 1)) {
            val piece = Stroke(pts.take(400), colour, brush)
            Fun.strokes.value = Fun.strokes.value + piece
            Fun.send("together.draw.stroke") {
                put("points", JsonArray(piece.points.map { p -> JsonArray(p.map { JsonPrimitive(it) }) }))
                put("colour", colour); put("size", brush)
            }
            sent = current.size
        }
        if (end) { current.clear(); sent = 0 }
    }
    // While you draw, the others see it a little piece at a time.
    LaunchedEffect(drawing) { while (drawing) { delay(150); if (current.isNotEmpty()) flush(false) } }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        PanelHead(
            "✏️ Draw & guess", if (st.finished) "Final scores" else "Round ${st.round} of ${st.rounds}",
            if (!st.finished && !st.revealed && st.endsAt > 0) st.endsAt else null,
            when {
                st.finished -> null
                st.revealWord != null -> "It was: ${st.revealWord}"
                drawing && word != null -> "Draw: $word"
                else -> st.hint
            },
        )
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            Canvas(
                Modifier.aspectRatio(4f / 3f).background(Color.White, RoundedCornerShape(10.dp))
                    .pointerInput(drawing) {
                        if (!drawing) return@pointerInput
                        fun at(o: Offset) = listOf((o.x / size.width).toDouble().coerceIn(0.0, 1.0), (o.y / size.height).toDouble().coerceIn(0.0, 1.0))
                        detectDragGestures(
                            onDragStart = { o -> current.clear(); sent = 0; current.add(at(o)) },
                            onDragEnd = { flush(true) },
                            onDragCancel = { flush(true) },
                        ) { change, _ -> current.add(at(change.position)) }
                    },
            ) {
                strokes.forEach { drawStroke(it) }
                if (current.isNotEmpty()) drawStroke(Stroke(current.toList(), colour, brush))
            }
        }
        when {
            drawing -> Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                drawColours.forEach { c ->
                    Box(Modifier.size(28.dp).background(hex(c), CircleShape).border(if (c == colour) 3.dp else 2.dp, if (c == colour) BantsYellow else Color.Black, CircleShape)
                        .pointerInput(c) { detectTapGestures { colour = c } })
                }
                listOf(3.0, 6.0, 14.0, 28.0).forEach { s ->
                    Box(Modifier.size(32.dp).background(Color.White, RoundedCornerShape(8.dp)).border(if (s == brush) 3.dp else 2.dp, if (s == brush) BantsYellow else Color.Black, RoundedCornerShape(8.dp))
                        .pointerInput(s) { detectTapGestures { brush = s } }, contentAlignment = Alignment.Center) {
                        Box(Modifier.size((s / 1.4).coerceAtLeast(4.0).dp).background(Color.Black, CircleShape))
                    }
                }
                ChunkyChip("Clear", false) { Fun.strokes.value = emptyList(); Fun.send("together.draw.clear") }
            }
            st.finished -> ChunkyButton("Play again", { Fun.send("together.draw.start") }, modifier = Modifier.fillMaxWidth())
            st.revealed -> Text("Next round in a moment…", color = Color(0xFFCCCCCC), fontSize = 13.sp)
            st.drawer != me -> {
                val got = me in st.guessed
                OutlinedTextField(
                    guess, { guess = it.take(60) },
                    enabled = !got,
                    placeholder = { Text(if (got) "You got it! 🎉" else "${Fun.nameOf(st.drawer)} is drawing. Your guess?") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { if (guess.isNotBlank()) { Fun.send("together.draw.guess") { put("text", guess.trim()) }; guess = "" } }),
                    shape = FieldShape, colors = chunkyFieldColors(), modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        Row(Modifier.fillMaxWidth().heightIn(max = 110.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Scores(st, Modifier.weight(1f).verticalScroll(rememberScrollState()))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                feed.takeLast(12).forEach { g ->
                    Text(
                        when {
                            g.correct -> "✅ ${Fun.nameOf(g.userId)} guessed it!"
                            g.close -> "🔥 \"${g.text}\" is close!"
                            else -> "${Fun.nameOf(g.userId)}: ${g.text}"
                        },
                        color = when { g.correct -> Color(0xFF4CC38A); g.close -> Color(0xFFFFC53D); else -> Color.White },
                        fontSize = 12.5.sp, fontWeight = if (g.correct) FontWeight.ExtraBold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}

/** The extra rows for the voice screen's ⋯ menu. */
@Composable
fun ActivityMenuItems(onPick: (String) -> Unit) {
    val st by Fun.together.collectAsState()
    HorizontalDivider()
    androidx.compose.material3.DropdownMenuItem(text = { Text("📺 Watch together") }, onClick = { onPick("watch") })
    if (st?.kind == "watch") androidx.compose.material3.DropdownMenuItem(text = { Text("➕ Add a video to the queue") }, onClick = { onPick("queue") })
    androidx.compose.material3.DropdownMenuItem(text = { Text("❓ Trivia") }, onClick = { onPick("trivia") })
    androidx.compose.material3.DropdownMenuItem(text = { Text("✏️ Draw & guess") }, onClick = { onPick("draw") })
    if (st != null) androidx.compose.material3.DropdownMenuItem(text = { Text("⏹ Stop the activity") }, onClick = { onPick("stop") })
}
