package com.wellsey.bants.data

import com.wellsey.bants.calls.CallManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.serializer

/** What the server's AI can do (all off unless its owner has set one up). */
@Serializable
data class AiFeatures(val translate: Boolean = false, val catchUp: Boolean = false, val transcribe: Boolean = false)

@Serializable
data class CatchUp(val summary: String = "", val count: Int = 0, val unread: Int = 0)

@Serializable
data class Scheduled(
    val id: Long,
    val conversationId: Long? = null,
    val channelId: Long? = null,
    val body: String = "",
    val sendAt: Long = 0,
    val createdAt: Long = 0,
    val where: String = "",
)

@Serializable
data class QueuedVideo(val videoId: String, val by: Long = 0, val byName: String = "")

@Serializable
data class Stroke(val points: List<List<Double>> = emptyList(), val colour: String = "#111111", val size: Double = 4.0)

/** The room's activity, exactly as the server sends it (see bants-server together.js). */
@Serializable
data class TogetherState(
    val kind: String = "",
    val serverNow: Long = 0,
    val by: Long = 0,
    val byName: String = "",
    // watch together
    val videoId: String? = null,
    val playing: Boolean = false,
    val position: Double = 0.0,
    val at: Long = 0,
    val queue: List<QueuedVideo> = emptyList(),
    // games
    val round: Int = 0,
    val rounds: Int = 0,
    val endsAt: Long = 0,
    val scores: Map<String, Int> = emptyMap(),
    val names: Map<String, String> = emptyMap(),
    val finished: Boolean = false,
    /** Trivia: the right answer's number. Draw & guess: the word. Null until it's shown. */
    val reveal: JsonElement? = null,
    // trivia
    val question: String? = null,
    val options: List<String> = emptyList(),
    val answered: List<Long> = emptyList(),
    // draw & guess
    val drawer: Long = 0,
    val hint: String = "",
    val guessed: List<Long> = emptyList(),
    val strokes: List<Stroke> = emptyList(),
) {
    val revealIndex: Int? get() = (reveal as? JsonPrimitive)?.intOrNull
    val revealWord: String? get() = (reveal as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    val revealed: Boolean get() = reveal != null && reveal !is JsonNull
}

data class Guess(val userId: Long, val text: String?, val correct: Boolean, val close: Boolean)
data class Translation(val text: String = "", val loading: Boolean = false, val open: Boolean = true)

/**
 * The extras: translate, catch me up, voice notes as text, scheduled messages, and activities in
 * voice channels (watch together, Trivia, Draw & guess).
 */
object Fun {
    private val api get() = Bants.api

    val ai = MutableStateFlow(AiFeatures())

    // ───────────── AI ─────────────

    /** "c12" (a chat message) / "s34" (a server message) → its translation. */
    val translations = MutableStateFlow<Map<String, Translation>>(emptyMap())
    /** Voice note media id → its words (null while it's being worked out). */
    val transcripts = MutableStateFlow<Map<String, String?>>(emptyMap())

    private fun lang() = java.util.Locale.getDefault().language.ifBlank { "en" }

    fun translate(server: Boolean, messageId: Long) {
        val key = (if (server) "s" else "c") + messageId
        val have = translations.value[key]
        if (have != null && !have.loading) {
            translations.update { it + (key to have.copy(open = !have.open)) }
            return
        }
        translations.update { it + (key to Translation(loading = true)) }
        Bants.scope.launch {
            try {
                val path = if (server) "/api/channel-messages/$messageId/translate" else "/api/messages/$messageId/translate"
                val r = api.post<JsonObject>(path, buildJsonObject { put("to", lang()) })
                translations.update { it + (key to Translation(r["text"]?.jsonPrimitive?.contentOrNull.orEmpty())) }
            } catch (e: Exception) {
                translations.update { it - key }
                Bants.notices.tryEmit(e.message ?: "Couldn't translate that")
            }
        }
    }

    fun transcribe(mediaId: String) {
        if (transcripts.value.containsKey(mediaId)) return
        transcripts.update { it + (mediaId to null) }
        Bants.scope.launch {
            try {
                val r = api.post<JsonObject>("/api/media/$mediaId/transcribe")
                transcripts.update { it + (mediaId to r["text"]?.jsonPrimitive?.contentOrNull.orEmpty()) }
            } catch (e: Exception) {
                transcripts.update { it - mediaId }
                Bants.notices.tryEmit(e.message ?: "Couldn't turn that into text")
            }
        }
    }

    suspend fun catchUp(server: Boolean, id: Long): CatchUp =
        api.post(if (server) "/api/channels/$id/catch-up" else "/api/conversations/$id/catch-up")

    // ───────────── scheduled messages ─────────────

    val scheduled = MutableStateFlow<List<Scheduled>>(emptyList())

    fun loadScheduled() {
        Bants.scope.launch { runCatching { scheduled.value = api.get<List<Scheduled>>("/api/me/scheduled") } }
    }

    suspend fun schedule(conversationId: Long?, channelId: Long?, body: String, sendAt: Long) {
        val path = if (conversationId != null) "/api/conversations/$conversationId/scheduled" else "/api/channels/$channelId/scheduled"
        val s = api.post<Scheduled>(path, buildJsonObject { put("body", body); put("sendAt", sendAt) })
        scheduled.update { list -> (list.filter { it.id != s.id } + s).sortedBy { it.sendAt } }
    }

    suspend fun sendNow(id: Long) { api.post<JsonObject>("/api/scheduled/$id/send") }
    suspend fun cancel(id: Long) {
        api.delete<JsonObject>("/api/scheduled/$id")
        scheduled.update { list -> list.filter { it.id != id } }
    }

    // ───────────── activities in voice ─────────────

    val together = MutableStateFlow<TogetherState?>(null)
    var togetherChannel: Long? = null
        private set
    /** Server clock − ours, in ms. */
    @Volatile var offset = 0L
    val myWord = MutableStateFlow<String?>(null)
    val answers = MutableStateFlow<Map<String, Int>>(emptyMap())
    val feed = MutableStateFlow<List<Guess>>(emptyList())
    val strokes = MutableStateFlow<List<Stroke>>(emptyList())

    fun serverNow() = System.currentTimeMillis() + offset

    /** Where the video should be right now (seconds), by the room's clock. */
    fun expected(st: TogetherState) = st.position + if (st.playing) (serverNow() - st.at).coerceAtLeast(0) / 1000.0 else 0.0

    fun send(type: String, extra: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}) {
        Bants.realtime.send(buildJsonObject {
            put("type", type)
            put("clientId", "together")
            extra()
        })
    }

    private fun apply(state: TogetherState?) {
        val old = together.value
        if (state != null && state.serverNow > 0) offset = state.serverNow - System.currentTimeMillis()
        if (state == null || state.kind != old?.kind || state.round != old.round) {
            answers.value = emptyMap()
            feed.value = emptyList()
        }
        if (state?.kind == "draw") {
            if (state.drawer != Bants.myId) myWord.value = null
            strokes.value = state.strokes
        }
        together.value = state
    }

    private inline fun <reified T> decode(el: JsonElement?): T = api.json.decodeFromJsonElement(serializer<T>(), el ?: JsonNull)

    /** Called with every live event; looks after the ones that are ours. */
    fun onEvent(type: String, ev: JsonObject) {
        fun long(k: String) = ev[k]?.jsonPrimitive?.longOrNull ?: 0L
        when (type) {
            "ready" -> loadScheduled()
            "scheduled.changed" -> {
                val s = decode<Scheduled>(ev["scheduled"])
                scheduled.update { list -> (list.filter { it.id != s.id } + s).sortedBy { it.sendAt } }
            }
            "scheduled.removed" -> {
                val id = long("id")
                scheduled.update { list -> list.filter { it.id != id } }
                ev["failed"]?.jsonPrimitive?.contentOrNull?.let { Bants.notices.tryEmit("A scheduled message couldn't be sent: $it") }
            }
            "call.joined" -> {
                val voice = CallManager.state.value?.voiceChannelId ?: return
                togetherChannel = voice
                apply(ev["together"]?.takeIf { it !is JsonNull }?.let { decode<TogetherState>(it) })
            }
            "together.state" -> {
                val cid = long("channelId")
                if (cid != CallManager.state.value?.voiceChannelId) return
                togetherChannel = cid
                apply(ev["state"]?.takeIf { it !is JsonNull }?.let { decode<TogetherState>(it) })
            }
            "together.trivia.answers" -> answers.value = (ev["answers"] as? JsonObject)?.mapValues { it.value.jsonPrimitive.intOrNull ?: -1 }.orEmpty()
            "together.draw.word" -> myWord.value = ev["word"]?.jsonPrimitive?.contentOrNull
            "together.draw.stroke" -> strokes.update { it + decode<Stroke>(ev["stroke"]) }
            "together.draw.clear" -> strokes.value = emptyList()
            "together.draw.guess" -> feed.update {
                (it + Guess(long("userId"), ev["text"]?.jsonPrimitive?.contentOrNull, ev["correct"]?.jsonPrimitive?.contentOrNull == "true", ev["close"]?.jsonPrimitive?.contentOrNull == "true")).takeLast(60)
            }
            "error" -> if (ev["clientId"]?.jsonPrimitive?.contentOrNull == "together") Bants.notices.tryEmit(ev["error"]?.jsonPrimitive?.contentOrNull ?: "That didn't work")
        }
    }

    /** The activity for the voice channel you're in, or null. */
    fun activeFor(channelId: Long?): TogetherState? =
        together.value?.takeIf { channelId != null && togetherChannel == channelId && CallManager.state.value?.voiceChannelId == channelId }

    fun nameOf(id: Long): String {
        if (id == Bants.myId) return "You"
        val st = together.value
        return st?.names?.get(id.toString())
            ?: CallManager.state.value?.participants?.firstOrNull { it.id == id }?.name
            ?: st?.byName?.takeIf { st.by == id }
            ?: "Someone"
    }

    /** Whose phone moves the room on when a video ends: the starter, or the first person left. */
    fun isLead(): Boolean {
        val st = together.value ?: return false
        val here = listOf(Bants.myId) + CallManager.state.value?.participants?.map { it.id }.orEmpty()
        val lead = if (st.by in here) st.by else here.min()
        return lead == Bants.myId
    }

    fun youtubeIdOk(url: String) = Regex("""(youtu\.be/|v=|shorts/|embed/|live/)[\w-]{11}""").containsMatchIn(url) || Regex("""^[\w-]{11}$""").matches(url.trim())
}
