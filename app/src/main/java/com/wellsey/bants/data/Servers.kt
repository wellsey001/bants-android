package com.wellsey.bants.data

import android.content.Context
import com.wellsey.bants.Sounds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.serializer
import java.util.UUID

/** Which half of the app you're looking at. The switch on the home screen flips this. */
enum class HomeMode { Chats, Servers }

/**
 * State and actions for servers (Discord-style communities). Works like [Bants] does for chats:
 * screens read the StateFlows and call the functions, and live events from the WebSocket are merged in.
 */
object Servers {
    private lateinit var prefs: android.content.SharedPreferences
    private val api get() = Bants.api
    private val scope get() = Bants.scope

    /** True once the server says it supports servers (older bants-server versions don't). */
    val available = MutableStateFlow(false)
    val mode = MutableStateFlow(HomeMode.Chats)

    val servers = MutableStateFlow<Map<Long, BantsServer>>(emptyMap())
    val messages = MutableStateFlow<Map<Long, List<ChannelMessage>>>(emptyMap())
    val hasMore = MutableStateFlow<Map<Long, Boolean>>(emptyMap())
    val members = MutableStateFlow<Map<Long, List<ServerMember>>>(emptyMap())
    /** Threads we've seen, by their own id. */
    val threads = MutableStateFlow<Map<Long, ServerChannel>>(emptyMap())
    /** channelId -> (userId -> when their typing indicator runs out) */
    val typing = MutableStateFlow<Map<Long, Map<Long, Long>>>(emptyMap())

    /** Set from the call screen's chat button: the app opens this channel. */
    val openChannelRequest = MutableStateFlow<Long?>(null)

    /** The channel on screen right now, so its messages are marked read as they arrive. */
    @Volatile var activeChannel: Long? = null

    private var lastTypingSent = 0L

    fun init(context: Context) {
        prefs = context.getSharedPreferences("bants_servers", Context.MODE_PRIVATE)
        mode.value = if (prefs.getString("mode", null) == "servers") HomeMode.Servers else HomeMode.Chats
        hidden.value = prefs.getBoolean("hidden", false)
        supported.value = prefs.getBoolean("available", false)
        available.value = supported.value && !hidden.value
        scope.launch { Bants.realtime.events.collect { handle(it) } }
        scope.launch {
            Bants.loggedIn.collect { on ->
                if (on) runCatching { refresh() } else clear()
            }
        }
        // Typing indicators fade out on their own.
        scope.launch {
            while (true) {
                delay(2_000)
                val now = System.currentTimeMillis()
                if (typing.value.values.any { m -> m.values.any { it < now } }) {
                    typing.update { all -> all.mapValues { (_, m) -> m.filterValues { it >= now } }.filterValues { it.isNotEmpty() } }
                }
            }
        }
    }

    /** "Just chats, please": Servers switched off on this phone. */
    val hidden = MutableStateFlow(false)
    /** Whether this Bants server has Servers at all (whatever you've chosen). */
    val supported = MutableStateFlow(false)

    fun setHidden(off: Boolean) {
        hidden.value = off
        prefs.edit().putBoolean("hidden", off).apply()
        available.value = supported.value && !off
        if (off) {
            setMode(HomeMode.Chats)
            clear()
        } else scope.launch { runCatching { refresh() } }
    }

    fun setMode(m: HomeMode) {
        mode.value = m
        prefs.edit().putString("mode", if (m == HomeMode.Servers) "servers" else "chats").apply()
    }

    private fun clear() {
        servers.value = emptyMap()
        messages.value = emptyMap()
        hasMore.value = emptyMap()
        members.value = emptyMap()
        threads.value = emptyMap()
        typing.value = emptyMap()
    }

    // ───────────── loading ─────────────

    suspend fun refresh() {
        val info = api.get<ServerInfo>("/api/server")
        supported.value = info.servers
        available.value = info.servers && !hidden.value
        prefs.edit().putBoolean("available", info.servers).apply()
        if (!available.value) {
            if (mode.value == HomeMode.Servers) setMode(HomeMode.Chats)
            return
        }
        val list = api.get<List<BantsServer>>("/api/servers")
        servers.value = list.associateBy { it.id }
    }

    suspend fun refreshServer(id: Long) = upsert(api.get<BantsServer>("/api/servers/$id"))

    private fun upsert(s: BantsServer) = servers.update { it + (s.id to s) }

    /** Your servers in your own order. */
    fun ordered(all: Map<Long, BantsServer>): List<BantsServer> =
        all.values.sortedWith(compareBy<BantsServer> { it.me?.position ?: 0 }.thenBy { it.id })

    fun channel(id: Long): ServerChannel? =
        servers.value.values.firstNotNullOfOrNull { s -> s.channels.firstOrNull { it.id == id } } ?: threads.value[id]

    fun serverOf(channel: ServerChannel): BantsServer? = servers.value[channel.serverId]

    suspend fun loadMessages(channelId: Long) {
        val list = api.get<List<ChannelMessage>>("/api/channels/$channelId/messages?limit=50")
        messages.update { all ->
            val pending = all[channelId].orEmpty().filter { it.pending || it.failed }
            all + (channelId to merge(list, pending))
        }
        hasMore.update { it + (channelId to (list.size >= 50)) }
    }

    suspend fun loadOlder(channelId: Long) {
        val first = messages.value[channelId].orEmpty().firstOrNull { !it.pending && !it.failed } ?: return
        val list = api.get<List<ChannelMessage>>("/api/channels/$channelId/messages?limit=50&before=${first.id}")
        putMessages(channelId, list)
        hasMore.update { it + (channelId to (list.size >= 50)) }
    }

    suspend fun loadMembers(serverId: Long) {
        val list = api.get<List<ServerMember>>("/api/servers/$serverId/members")
        members.update { it + (serverId to list) }
    }

    suspend fun loadThreads(channelId: Long, archived: Boolean = false): List<ServerChannel> {
        val list = api.get<List<ServerChannel>>("/api/channels/$channelId/threads?archived=$archived")
        threads.update { all -> all + list.associateBy { it.id } }
        return list
    }

    private fun merge(existing: List<ChannelMessage>, incoming: List<ChannelMessage>): List<ChannelMessage> {
        val byId = LinkedHashMap<Long, ChannelMessage>()
        val clientIds = incoming.mapNotNull { m -> m.clientId.takeIf { !m.pending && !m.failed } }.toSet()
        for (m in existing) if (!(m.pending || m.failed) || m.clientId !in clientIds) byId[m.id] = m
        for (m in incoming) {
            if (m.pending || m.failed) { byId[m.id] = m; continue }
            // A real message replaces its pending copy.
            byId.entries.removeAll { (_, old) -> (old.pending || old.failed) && old.clientId != null && old.clientId == m.clientId }
            byId[m.id] = m
        }
        val (local, real) = byId.values.partition { it.pending || it.failed }
        return real.sortedBy { it.id } + local.sortedBy { it.createdAt }
    }

    private fun putMessages(channelId: Long, incoming: List<ChannelMessage>) {
        messages.update { all -> all + (channelId to merge(all[channelId].orEmpty(), incoming)) }
    }

    private fun updateChannel(channelId: Long, change: (ServerChannel) -> ServerChannel) {
        threads.update { all -> all[channelId]?.let { all + (channelId to change(it)) } ?: all }
        servers.update { all ->
            val s = all.values.firstOrNull { sv -> sv.channels.any { it.id == channelId } } ?: return@update all
            val channels = s.channels.map { if (it.id == channelId) change(it) else it }
            all + (s.id to s.copy(
                channels = channels,
                unread = channels.any { it.unread },
                mentionCount = channels.sumOf { it.mentionCount },
            ))
        }
    }

    // ───────────── sending ─────────────

    /** Turns "@username" into a proper mention for anyone in the server. */
    private fun withMentions(serverId: Long, text: String): String {
        val people = members.value[serverId].orEmpty().associateBy { it.user.username.lowercase() }
        return Regex("(^|\\s)@([A-Za-z0-9_.]{3,24})").replace(text) { m ->
            val who = people[m.groupValues[2].lowercase()]
            if (who != null) "${m.groupValues[1]}<@${who.user.id}>" else m.value
        }
    }

    fun send(channelId: Long, text: String, replyTo: Long? = null) {
        val ch = channel(channelId) ?: return
        val body = Emojis.expand(withMentions(ch.serverId, text.trim()), ch.serverId)
        if (body.isEmpty()) return
        val me = Bants.me.value ?: return
        val clientId = UUID.randomUUID().toString()
        val local = ChannelMessage(
            id = -System.nanoTime(),
            channelId = channelId,
            serverId = ch.serverId,
            clientId = clientId,
            author = ChannelAuthor(me.id, me.username, me.displayName, me.avatar, servers.value[ch.serverId]?.me?.nickname),
            body = body,
            replyTo = replyTo,
            createdAt = System.currentTimeMillis(),
            pending = true,
        )
        putMessages(channelId, listOf(local))
        scope.launch { deliver(local) }
    }

    private suspend fun deliver(m: ChannelMessage) {
        try {
            val sent = api.post<ChannelMessage>("/api/channels/${m.channelId}/messages", buildJsonObject {
                put("body", m.body)
                put("clientId", m.clientId)
                m.replyTo?.let { put("replyTo", it) }
            })
            putMessages(m.channelId, listOf(sent))
            if (Bants.inForeground) Sounds.play(Sounds.Kind.Sent, Bants.session.soundsOn)
        } catch (e: ApiException) {
            messages.update { all ->
                all + (m.channelId to all[m.channelId].orEmpty().map { if (it.id == m.id) it.copy(pending = false, failed = true) else it })
            }
            Bants.notices.tryEmit(e.message ?: "Couldn't send that")
        }
    }

    /** A GIF from the picker, with an optional message and reply. */
    suspend fun sendGif(channelId: Long, gif: Gif, text: String, replyTo: Long?) {
        val ch = channel(channelId) ?: return
        val sent = api.post<ChannelMessage>("/api/channels/$channelId/gif", buildJsonObject {
            put("url", gif.url)
            put("body", Emojis.expand(withMentions(ch.serverId, text.trim()), ch.serverId))
            put("clientId", UUID.randomUUID().toString())
            replyTo?.let { put("replyTo", it) }
        })
        putMessages(channelId, listOf(sent))
        if (Bants.inForeground) Sounds.play(Sounds.Kind.Sent, Bants.session.soundsOn)
    }

    fun retry(m: ChannelMessage) {
        val again = m.copy(pending = true, failed = false)
        putMessages(m.channelId, listOf(again))
        scope.launch { deliver(again) }
    }

    fun discard(m: ChannelMessage) {
        messages.update { all -> all + (m.channelId to all[m.channelId].orEmpty().filter { it.id != m.id }) }
    }

    fun sendTyping(channelId: Long) {
        val now = System.currentTimeMillis()
        if (now - lastTypingSent < 5_000) return
        lastTypingSent = now
        Bants.realtime.send(buildJsonObject {
            put("type", "channel.typing")
            put("channelId", channelId)
        })
    }

    fun markRead(channelId: Long) {
        val ch = channel(channelId) ?: return
        if (!ch.unread && ch.mentionCount == 0) return
        updateChannel(channelId) { it.copy(unread = false, mentionCount = 0) }
        val viaSocket = Bants.realtime.send(buildJsonObject {
            put("type", "channel.read")
            put("channelId", channelId)
        })
        if (!viaSocket) scope.launch { runCatching { api.post<JsonObject>("/api/channels/$channelId/read") } }
    }

    suspend fun markServerRead(serverId: Long) = upsert(api.post<BantsServer>("/api/servers/$serverId/read"))

    suspend fun edit(m: ChannelMessage, body: String) {
        val updated = api.patch<ChannelMessage>("/api/channel-messages/${m.id}", buildJsonObject { put("body", Emojis.expand(withMentions(m.serverId ?: 0, body.trim()), m.serverId)) })
        putMessages(m.channelId, listOf(updated))
    }

    suspend fun delete(m: ChannelMessage) {
        api.delete<JsonObject>("/api/channel-messages/${m.id}")
        removeMessage(m.channelId, m.id)
    }

    private fun removeMessage(channelId: Long, id: Long) {
        messages.update { all -> all[channelId]?.let { list -> all + (channelId to list.filter { it.id != id }) } ?: all }
    }

    /** Super reactions are the big ones that burst. One on a reaction you've already added upgrades it. */
    val bursts = kotlinx.coroutines.flow.MutableSharedFlow<Pair<Long, String>>(extraBufferCapacity = 8)

    suspend fun toggleReaction(m: ChannelMessage, emoji: String, isSuper: Boolean = false) {
        val r = m.reactions.firstOrNull { it.emoji == emoji }
        val mine = r?.userIds?.contains(Bants.myId) == true
        val remove = mine && !(isSuper && Bants.myId !in r!!.superIds)
        val path = "/api/channel-messages/${m.id}/reactions/${java.net.URLEncoder.encode(emoji, "UTF-8").replace("+", "%20")}"
        if (remove) api.delete<JsonObject>(path) else api.raw("PUT", path + if (isSuper) "?super=1" else "", api.body(JsonObject(emptyMap())))
        applyReaction(m.channelId, m.id, Bants.myId, emoji, !remove, isSuper)
        if (!remove && isSuper) bursts.tryEmit(m.id to emoji)
        val mine2 = !remove
        if (!mine2) return
        if (!mine) {
            if (Emojis.parse(emoji) != null) Emojis.used(emoji)
            else Bants.session.recentReactions = (listOf(emoji) + Bants.session.recentReactions.filter { it != emoji })
        }
    }

    private fun applyReaction(channelId: Long, messageId: Long, userId: Long, emoji: String, added: Boolean, isSuper: Boolean = false) {
        messages.update { all ->
            val list = all[channelId] ?: return@update all
            all + (channelId to list.map { m ->
                if (m.id != messageId) return@map m
                val others = m.reactions.filter { it.emoji != emoji }
                val current = m.reactions.firstOrNull { it.emoji == emoji }?.userIds.orEmpty()
                val users = if (added) (current + userId).distinct() else current - userId
                val oldSupers = m.reactions.firstOrNull { it.emoji == emoji }?.superIds.orEmpty()
                val supers = if (!added) oldSupers - userId else if (isSuper) (oldSupers + userId).distinct() else oldSupers
                val reactions = if (users.isEmpty()) others else {
                    val idx = m.reactions.indexOfFirst { it.emoji == emoji }
                    val r = ChannelReaction(emoji, users, supers)
                    if (idx >= 0) m.reactions.map { if (it.emoji == emoji) r else it } else others + r
                }
                m.copy(reactions = reactions)
            })
        }
    }

    suspend fun setPinned(m: ChannelMessage, pinned: Boolean) {
        val path = "/api/channel-messages/${m.id}/pin"
        if (pinned) api.raw("PUT", path, api.body(JsonObject(emptyMap()))) else api.delete<JsonObject>(path)
    }

    suspend fun pins(channelId: Long): List<ChannelMessage> = api.get("/api/channels/$channelId/pins")

    // ───────────── servers ─────────────

    suspend fun create(name: String): BantsServer {
        val s = api.post<BantsServer>("/api/servers", buildJsonObject { put("name", name.trim()) })
        upsert(s)
        return s
    }

    /** Accepts a bare code or a whole invite link. */
    fun inviteCode(input: String): String = input.trim().trimEnd('/').substringAfterLast('/').substringAfterLast('=')

    suspend fun previewInvite(input: String): InvitePreview = api.get("/api/invites/${inviteCode(input)}")

    suspend fun join(input: String): BantsServer {
        val s = api.post<BantsServer>("/api/invites/${inviteCode(input)}")
        upsert(s)
        return s
    }

    suspend fun createInvite(serverId: Long, maxUses: Int = 0, hours: Int = 168): CreatedInvite =
        api.post("/api/servers/$serverId/invites", buildJsonObject {
            put("maxUses", maxUses)
            put("expiresInHours", hours)
        })

    fun inviteLink(code: String) = "${Bants.session.serverUrl}/invite/$code"

    suspend fun update(serverId: Long, name: String, description: String) =
        upsert(api.patch<BantsServer>("/api/servers/$serverId", buildJsonObject {
            put("name", name.trim())
            put("description", description.trim())
        }))

    /** Icon, banner and invite background (GIFs keep moving), and the server's own invite link. */
    suspend fun updateLooks(serverId: Long, icon: String?, banner: String?, inviteBackground: String?, vanity: String) =
        upsert(api.patch<BantsServer>("/api/servers/$serverId", buildJsonObject {
            if (icon == null) put("icon", JsonNull) else put("icon", icon)
            if (banner == null) put("banner", JsonNull) else put("banner", banner)
            if (inviteBackground == null) put("inviteBackground", JsonNull) else put("inviteBackground", inviteBackground)
            val v = vanity.trim().lowercase()
            if (v.isEmpty()) put("vanity", JsonNull) else put("vanity", v)
        }))

    suspend fun setMuted(serverId: Long, muted: Boolean) =
        upsert(api.patch<BantsServer>("/api/servers/$serverId/me", buildJsonObject { put("muted", muted) }))

    suspend fun leave(serverId: Long) {
        api.post<JsonObject>("/api/servers/$serverId/leave")
        forget(serverId)
    }

    suspend fun deleteServer(serverId: Long) {
        api.delete<JsonObject>("/api/servers/$serverId")
        forget(serverId)
    }

    private fun forget(serverId: Long) {
        val ids = servers.value[serverId]?.channels?.map { it.id }.orEmpty().toSet()
        servers.update { it - serverId }
        messages.update { it - ids }
        members.update { it - serverId }
        threads.update { all -> all.filterValues { it.serverId != serverId } }
    }

    // ───────────── channels ─────────────

    suspend fun createChannel(serverId: Long, name: String, type: String, parentId: Long?, private: Boolean): ServerChannel {
        val c = api.post<ServerChannel>("/api/servers/$serverId/channels", buildJsonObject {
            put("name", name.trim())
            put("type", type)
            if (parentId != null) put("parentId", parentId)
            put("private", private)
        })
        runCatching { refreshServer(serverId) }
        return c
    }

    suspend fun editChannel(channelId: Long, name: String, topic: String, slowmode: Int, bitrate: Int? = null) {
        val c = api.patch<ServerChannel>("/api/channels/$channelId", buildJsonObject {
            put("name", name.trim())
            put("topic", topic.trim())
            put("slowmode", slowmode)
            bitrate?.let { put("bitrate", it) }
        })
        runCatching { refreshServer(c.serverId) }
    }

    suspend fun deleteChannel(channelId: Long) {
        val serverId = channel(channelId)?.serverId
        api.delete<JsonObject>("/api/channels/$channelId")
        messages.update { it - channelId }
        threads.update { it - channelId }
        if (serverId != null) runCatching { refreshServer(serverId) }
    }

    suspend fun startThread(channelId: Long, name: String, messageId: Long?): ServerChannel {
        val t = api.post<ServerChannel>("/api/channels/$channelId/threads", buildJsonObject {
            put("name", name.trim())
            if (messageId != null) put("messageId", messageId)
        })
        threads.update { it + (t.id to t) }
        return t
    }

    suspend fun setThreadState(threadId: Long, archived: Boolean? = null, locked: Boolean? = null) {
        val t = api.patch<ServerChannel>("/api/channels/$threadId", buildJsonObject {
            archived?.let { put("archived", it) }
            locked?.let { put("locked", it) }
        })
        threads.update { it + (t.id to t) }
    }

    // ───────────── members and roles ─────────────

    private fun putMember(serverId: Long, m: ServerMember) {
        members.update { all ->
            val list = all[serverId] ?: return@update all
            all + (serverId to (list.filter { it.user.id != m.user.id } + m).sortedBy { it.joinedAt })
        }
    }

    suspend fun setRoles(serverId: Long, userId: Long, roleIds: List<Long>) {
        putMember(serverId, api.patch("/api/servers/$serverId/members/$userId", buildJsonObject {
            putJsonArray("roleIds") { roleIds.forEach { add(JsonPrimitive(it)) } }
        }))
    }

    suspend fun setNickname(serverId: Long, userId: Long, nickname: String?) {
        putMember(serverId, api.patch("/api/servers/$serverId/members/$userId", buildJsonObject {
            if (nickname.isNullOrBlank()) put("nickname", JsonNull) else put("nickname", nickname.trim())
        }))
    }

    /** minutes = 0 ends a timeout. */
    suspend fun timeout(serverId: Long, userId: Long, minutes: Int) {
        putMember(serverId, api.patch("/api/servers/$serverId/members/$userId", buildJsonObject {
            if (minutes <= 0) put("timeoutUntil", JsonNull) else put("timeoutUntil", System.currentTimeMillis() + minutes * 60_000L)
        }))
    }

    suspend fun kick(serverId: Long, userId: Long) {
        api.delete<JsonObject>("/api/servers/$serverId/members/$userId")
        members.update { all -> all[serverId]?.let { all + (serverId to it.filter { m -> m.user.id != userId }) } ?: all }
    }

    suspend fun ban(serverId: Long, userId: Long, reason: String, wipeHours: Int) {
        api.post<JsonObject>("/api/servers/$serverId/bans/$userId", buildJsonObject {
            put("reason", reason)
            put("deleteMessageHours", wipeHours)
        })
        members.update { all -> all[serverId]?.let { all + (serverId to it.filter { m -> m.user.id != userId }) } ?: all }
    }

    suspend fun createRole(serverId: Long, name: String): ServerRole {
        val r = api.post<ServerRole>("/api/servers/$serverId/roles", buildJsonObject { put("name", name) })
        runCatching { refreshServer(serverId) }
        return r
    }

    suspend fun updateRole(serverId: Long, roleId: Long, name: String?, colour: Long?, permissions: Long, hoist: Boolean, mentionable: Boolean, iconEmoji: String? = null, iconMedia: String? = null) {
        api.patch<ServerRole>("/api/roles/$roleId", buildJsonObject {
            if (iconMedia != null) { put("iconMedia", iconMedia); put("iconEmoji", JsonNull) }
            else { put("iconMedia", JsonNull); if (iconEmoji.isNullOrBlank()) put("iconEmoji", JsonNull) else put("iconEmoji", iconEmoji.trim()) }
            if (name != null) put("name", name.trim())
            if (colour == null) put("colour", JsonNull) else put("colour", colour)
            put("permissions", permissions)
            put("hoist", hoist)
            put("mentionable", mentionable)
        })
        runCatching { refreshServer(serverId) }
    }

    /** Categories in the member list: hoisted roles in the order they show, top to bottom. */
    fun categories(s: BantsServer): List<ServerRole> =
        s.roles.filter { it.hoist && !it.isDefault }.sortedWith(compareBy<ServerRole> { it.listOrder ?: Int.MAX_VALUE }.thenByDescending { it.position })

    /** Make a new category: a role shown separately, with no extra permissions. */
    suspend fun createCategory(serverId: Long, name: String): ServerRole =
        api.post("/api/servers/$serverId/roles", buildJsonObject { put("name", name); put("hoist", true); put("permissions", 0) })

    suspend fun renameRole(roleId: Long, name: String) {
        api.patch<ServerRole>("/api/roles/$roleId", buildJsonObject { put("name", name) })
    }

    suspend fun saveMemberList(serverId: Long, order: List<Long>, emojis: Map<Long, String?>, fixed: MemberListConfig) {
        fun section(x: ListSection) = buildJsonObject { put("label", x.label.trim()); if (x.emoji == null) put("emoji", JsonNull) else put("emoji", x.emoji) }
        api.put<JsonObject>("/api/servers/$serverId/member-list", buildJsonObject {
            put("order", kotlinx.serialization.json.JsonArray(order.map { kotlinx.serialization.json.JsonPrimitive(it) }))
            put("emojis", buildJsonObject { emojis.forEach { (id, e) -> if (e == null) put(id.toString(), JsonNull) else put(id.toString(), e) } })
            put("owner", section(fixed.owner))
            put("online", section(fixed.online))
            put("offline", section(fixed.offline))
        })
        runCatching { refreshServer(serverId) }
    }

    suspend fun deleteRole(serverId: Long, roleId: Long) {
        api.delete<JsonObject>("/api/roles/$roleId")
        runCatching { refreshServer(serverId) }
    }

    // ───────────── profiles ─────────────

    suspend fun profile(serverId: Long, userId: Long): ProfileCardData =
        api.get("/api/servers/$serverId/members/$userId/profile")

    /** Your profile in one server. Pass null/empty to fall back to your main profile. */
    /** Change server settings (only the fields given). */
    suspend fun updateServer(serverId: Long, body: JsonObject) {
        upsert(api.patch<BantsServer>("/api/servers/$serverId", body))
    }

    suspend fun updateServerProfile(serverId: Long, nickname: String?, includeNickname: Boolean, avatar: String?, banner: String?, bio: String, pronouns: String) {
        upsert(api.patch<BantsServer>("/api/servers/$serverId/me", buildJsonObject {
            if (includeNickname) { if (nickname.isNullOrBlank()) put("nickname", JsonNull) else put("nickname", nickname.trim()) }
            if (avatar == null) put("avatar", JsonNull) else put("avatar", avatar)
            if (banner == null) put("banner", JsonNull) else put("banner", banner)
            put("bio", bio.trim())
            put("pronouns", pronouns.trim())
        }))
        runCatching { loadMembers(serverId) }
    }

    // ───────────── polls, events, forums, rules, server emojis, webhooks ─────────────

    val events = MutableStateFlow<Map<Long, List<ServerEvent>>>(emptyMap())

    suspend fun createPoll(channelId: Long, question: String, options: List<String>, multi: Boolean, hours: Int) {
        val m = api.post<ChannelMessage>("/api/channels/$channelId/polls", buildJsonObject {
            put("question", question.trim())
            put("options", kotlinx.serialization.json.JsonArray(options.map { kotlinx.serialization.json.JsonPrimitive(it.trim()) }))
            put("multi", multi)
            put("hours", hours)
        })
        putMessages(channelId, listOf(m))
    }

    suspend fun vote(m: ChannelMessage, options: List<Int>) {
        val u = api.post<ChannelMessage>("/api/channel-messages/${m.id}/vote", buildJsonObject {
            put("options", kotlinx.serialization.json.JsonArray(options.map { kotlinx.serialization.json.JsonPrimitive(it) }))
        })
        putMessages(m.channelId, listOf(u))
    }

    suspend fun loadEvents(serverId: Long): List<ServerEvent> {
        val list = api.get<List<ServerEvent>>("/api/servers/$serverId/events")
        events.update { it + (serverId to list) }
        return list
    }

    suspend fun saveEvent(serverId: Long, existing: ServerEvent?, title: String, startsAt: Long, endsAt: Long?, channelId: Long?, location: String, description: String) {
        val body = buildJsonObject {
            put("title", title.trim())
            put("startsAt", startsAt)
            if (endsAt == null) put("endsAt", JsonNull) else put("endsAt", endsAt)
            if (channelId == null) put("channelId", JsonNull) else put("channelId", channelId)
            put("location", location)
            put("description", description)
        }
        if (existing == null) api.post<ServerEvent>("/api/servers/$serverId/events", body) else api.patch<ServerEvent>("/api/events/${existing.id}", body)
        loadEvents(serverId)
    }

    suspend fun deleteEvent(e: ServerEvent) {
        api.delete<JsonObject>("/api/events/${e.id}")
        events.update { all -> all + (e.serverId to all[e.serverId].orEmpty().filter { it.id != e.id }) }
    }

    suspend fun rsvp(e: ServerEvent, status: String?) {
        val u = api.raw("PUT", "/api/events/${e.id}/rsvp", api.body(buildJsonObject { if (status == null) put("status", JsonNull) else put("status", status) }))
        val ev = api.json.decodeFromString(ServerEvent.serializer(), u)
        events.update { all -> all + (e.serverId to all[e.serverId].orEmpty().map { if (it.id == ev.id) ev else it }) }
    }

    /** A forum post: a title and the first message. Returns the new post (a thread). */
    suspend fun createPost(forumId: Long, title: String, body: String, attachment: String?): ServerChannel {
        val ch = channel(forumId)
        val t = api.post<ServerChannel>("/api/channels/$forumId/threads", buildJsonObject {
            put("name", title.trim())
            put("body", Emojis.expand(withMentions(ch?.serverId ?: 0, body.trim()), ch?.serverId))
            if (attachment != null) put("attachments", kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive(attachment))))
        })
        threads.update { it + (t.id to t) }
        return t
    }

    suspend fun sendSticker(channelId: Long, media: String, replyTo: Long?) {
        val m = api.post<ChannelMessage>("/api/channels/$channelId/sticker", buildJsonObject {
            put("media", media)
            replyTo?.let { put("replyTo", it) }
        })
        putMessages(channelId, listOf(m))
    }

    suspend fun acceptRules(serverId: Long) {
        api.post<JsonObject>("/api/servers/$serverId/accept-rules")
        refreshServer(serverId)
    }

    suspend fun saveRules(serverId: Long, rules: String, welcome: String, require: Boolean) {
        api.raw("PUT", "/api/servers/$serverId/rules", api.body(buildJsonObject {
            put("rules", rules)
            put("welcome", welcome)
            put("requireRules", require)
        }))
        refreshServer(serverId)
    }

    suspend fun addServerEmoji(context: android.content.Context, serverId: Long, uri: android.net.Uri) {
        val (mediaId, name) = Emojis.prepareAndUpload(context, uri)
        api.post<CustomEmoji>("/api/servers/$serverId/emojis", buildJsonObject {
            put("name", name)
            put("media", mediaId)
        })
    }

    suspend fun renameServerEmoji(e: CustomEmoji, name: String) { api.patch<CustomEmoji>("/api/server-emojis/${e.id}", buildJsonObject { put("name", name.trim()) }) }
    suspend fun deleteServerEmoji(e: CustomEmoji) { api.delete<JsonObject>("/api/server-emojis/${e.id}") }

    suspend fun webhooks(channelId: Long): List<Webhook> = api.get("/api/channels/$channelId/webhooks")
    suspend fun createWebhook(channelId: Long, name: String): Webhook = api.post("/api/channels/$channelId/webhooks", buildJsonObject { put("name", name.ifBlank { "Webhook" }) })
    suspend fun deleteWebhook(h: Webhook) { api.delete<JsonObject>("/api/webhooks/${h.id}") }
    suspend fun newWebhookUrl(h: Webhook): Webhook = api.patch("/api/webhooks/${h.id}", buildJsonObject { put("newToken", true) })

    /** Your notifications for one channel: "all", "mentions", "none", or null for the server's default. */
    suspend fun setNotify(channelId: Long, level: String?) {
        api.raw("PUT", "/api/channels/$channelId/notify", api.body(buildJsonObject { if (level == null) put("level", JsonNull) else put("level", level) }))
        updateChannel(channelId) { it.copy(notify = level) }
    }

    @kotlinx.serialization.Serializable
    data class NotifyInfo(val message: ChannelMessage, val channel: NotifyChannel, val server: NotifyServer, val mentioned: Boolean = false)
    @kotlinx.serialization.Serializable
    data class NotifyChannel(val id: Long, val name: String, val type: String = "text", val parentName: String? = null)
    @kotlinx.serialization.Serializable
    data class NotifyServer(val id: Long, val name: String, val icon: String? = null)

    /** For a push: fetch the message and where it is from our own server. */
    suspend fun fetchForNotification(messageId: Long): NotifyInfo? = runCatching { api.get<NotifyInfo>("/api/channel-messages/$messageId") }.getOrNull()

    suspend fun searchAll(text: String): List<ChannelMessage> = api.get("/api/servers-search?q=${android.net.Uri.encode(text.trim())}")
    suspend fun search(serverId: Long, text: String): List<ChannelMessage> = api.get("/api/servers/$serverId/search?q=${android.net.Uri.encode(text.trim())}")

    /** Sends a recorded voice message into a channel. */
    suspend fun sendVoice(channelId: Long, file: java.io.File) {
        val id = Bants.uploadBytes(file.readBytes(), "audio/mp4", "voice-message.m4a")
        val m = api.post<ChannelMessage>("/api/channels/$channelId/messages", buildJsonObject {
            put("attachments", kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive(id))))
            put("clientId", UUID.randomUUID().toString())
        })
        putMessages(channelId, listOf(m))
        file.delete()
    }

    /** Someone's most senior role that has an icon (shown after their name). */
    fun roleIcon(serverId: Long, userId: Long): ServerRole? {
        val s = servers.value[serverId] ?: return null
        val roleIds = members.value[serverId]?.firstOrNull { it.user.id == userId }?.roleIds ?: return null
        return s.roles.filter { it.id in roleIds && (it.iconEmoji != null || it.iconMedia != null) }.maxByOrNull { it.position }
    }

    /** The colour of someone's most senior coloured role, for their name. */
    fun nameColour(serverId: Long, userId: Long): Long? {
        val s = servers.value[serverId] ?: return null
        val roleIds = members.value[serverId]?.firstOrNull { it.user.id == userId }?.roleIds ?: return null
        return s.roles.filter { it.id in roleIds && it.colour != null }.maxByOrNull { it.position }?.colour
    }

    // ───────────── live events ─────────────

    private fun handle(ev: JsonObject) {
        val type = ev.str("type") ?: return
        // Servers switched off: ignore everything about them (no unread dots, no notifications).
        if (hidden.value) return
        try {
            when (type) {
                "ready" -> scope.launch {
                    runCatching { refresh() }
                    activeChannel?.let { id -> runCatching { loadMessages(id) } }
                }
                "server.add", "server.update" -> upsert(decode(ev["server"]))
                "server.emojis" -> {
                    val sid = ev.long("serverId")
                    val list = decode<List<CustomEmoji>>(ev["emojis"])
                    servers.update { all -> all[sid]?.let { all + (sid to it.copy(emojis = list)) } ?: all }
                }
                "server.event" -> {
                    val sid = ev.long("serverId")
                    val e = decode<ServerEvent>(ev["event"])
                    val me = Bants.myId
                    events.update { all ->
                        val old = all[sid].orEmpty().firstOrNull { it.id == e.id }
                        val mine = e.myRsvp ?: old?.myRsvp ?: when (me) { in e.going -> "going"; in e.interested -> "interested"; else -> null }
                        all + (sid to (all[sid].orEmpty().filter { it.id != e.id } + e.copy(myRsvp = mine)).sortedBy { it.startsAt })
                    }
                }
                "server.event.delete" -> {
                    val sid = ev.long("serverId")
                    val id = ev.long("eventId")
                    events.update { all -> all + (sid to all[sid].orEmpty().filter { it.id != id }) }
                }
                "server.event.reminder" -> Bants.notices.tryEmit("${ev.str("title")} · ${ev.str("body")}")
                "server.remove" -> forget(ev.long("serverId"))
                "server.member.add" -> {
                    val sid = ev.long("serverId")
                    val m = decode<ServerMember>(ev["member"])
                    servers.update { all -> all[sid]?.let { all + (sid to it.copy(memberCount = it.memberCount + 1)) } ?: all }
                    members.update { all -> all[sid]?.let { list -> all + (sid to (list.filter { it.user.id != m.user.id } + m)) } ?: all }
                }
                "server.member.update" -> putMember(ev.long("serverId"), decode(ev["member"]))
                "server.member.remove" -> {
                    val sid = ev.long("serverId")
                    val uid = ev.long("userId")
                    servers.update { all -> all[sid]?.let { all + (sid to it.copy(memberCount = (it.memberCount - 1).coerceAtLeast(0))) } ?: all }
                    members.update { all -> all[sid]?.let { list -> all + (sid to list.filter { it.user.id != uid }) } ?: all }
                }
                "user.updated" -> {
                    // Someone changed their main profile: refresh it in every member list.
                    val o = ev["user"] as? JsonObject ?: return
                    val id = o["id"]?.jsonPrimitive?.longOrNull ?: return
                    members.update { all ->
                        all.mapValues { (_, list) ->
                            list.map { m ->
                                if (m.user.id != id) m else m.copy(user = m.user.copy(
                                    displayName = o["displayName"]?.jsonPrimitive?.contentOrNull ?: m.user.displayName,
                                    avatar = if (o.containsKey("avatar")) o["avatar"]?.jsonPrimitive?.contentOrNull else m.user.avatar,
                                    about = o["about"]?.jsonPrimitive?.contentOrNull ?: m.user.about,
                                    banner = if (o.containsKey("banner")) o["banner"]?.jsonPrimitive?.contentOrNull else m.user.banner,
                                    accentColour = if (o.containsKey("accentColour")) o["accentColour"]?.jsonPrimitive?.longOrNull else m.user.accentColour,
                                    pronouns = o["pronouns"]?.jsonPrimitive?.contentOrNull ?: m.user.pronouns,
                                    customStatus = o["customStatus"]?.jsonPrimitive?.contentOrNull ?: m.user.customStatus,
                                    statusEmoji = o["statusEmoji"]?.jsonPrimitive?.contentOrNull ?: m.user.statusEmoji,
                                ))
                            }
                        }
                    }
                }
                "server.presence" -> {
                    val uid = ev.long("userId")
                    val online = ev.bool("online") ?: false
                    members.update { all -> all.mapValues { (_, list) -> list.map { if (it.user.id == uid) it.copy(online = online) else it } } }
                }
                "channel.message" -> {
                    val m = decode<ChannelMessage>(ev["message"])
                    putMessages(m.channelId, listOf(m))
                    m.author?.let { a -> typing.update { all -> all[m.channelId]?.let { t -> all + (m.channelId to (t - a.id)) } ?: all } }
                    val mine = m.author?.id == Bants.myId
                    val viewing = Bants.inForeground && activeChannel == m.channelId
                    val mentioned = ev.bool("mentioned") == true
                    if (mine || viewing) {
                        updateChannel(m.channelId) { it.copy(lastMessageId = m.id) }
                        if (viewing && !mine) markReadQuietly(m.channelId)
                    } else {
                        updateChannel(m.channelId) {
                            it.copy(lastMessageId = m.id, unread = true, mentionCount = it.mentionCount + if (mentioned) 1 else 0)
                        }
                        val muted = servers.value[m.serverId ?: 0]?.me?.muted == true
                        if (mentioned && Bants.inForeground && !muted) Sounds.play(Sounds.Kind.Mention, Bants.session.soundsOn)
                    }
                }
                "channel.message.update" -> {
                    val m = decode<ChannelMessage>(ev["message"])
                    if (messages.value.containsKey(m.channelId)) putMessages(m.channelId, listOf(m))
                }
                "channel.message.delete" -> removeMessage(ev.long("channelId"), ev.long("messageId"))
                "channel.reaction" -> {
                    val uid = ev.long("userId")
                    if (uid != Bants.myId) {
                        val emoji = ev.str("emoji") ?: return
                        val sup = ev.bool("super") == true
                        applyReaction(ev.long("channelId"), ev.long("messageId"), uid, emoji, ev.bool("added") ?: true, sup)
                        if (sup && ev.bool("added") != false) bursts.tryEmit(ev.long("messageId") to emoji)
                    }
                }
                "channel.typing" -> {
                    val cid = ev.long("channelId")
                    val uid = ev.long("userId")
                    typing.update { all -> all + (cid to (all[cid].orEmpty() + (uid to System.currentTimeMillis() + 8_000))) }
                }
                "channel.read" -> {
                    val cid = ev.long("channelId")
                    val upto = ev.long("lastRead")
                    com.wellsey.bants.Notifications.cancelChannel(Bants.appContext, cid)
                    updateChannel(cid) { if (upto >= it.lastMessageId) it.copy(unread = false, mentionCount = 0) else it }
                }
                "channel.thread.create", "channel.thread.update" -> {
                    val t = decode<ServerChannel>(ev["thread"])
                    threads.update { it + (t.id to t) }
                }
                "voice.state" -> {
                    val cid = ev.long("channelId")
                    val list = (ev["members"] as? JsonArray)?.map { decode<VoiceMember>(it) }.orEmpty()
                    updateChannel(cid) { it.copy(voiceMembers = list) }
                }
                "channel.thread.delete" -> {
                    val id = ev.long("threadId")
                    threads.update { it - id }
                    messages.update { it - id }
                }
            }
        } catch (e: Exception) {
            // Ignore events we can't understand rather than crashing.
        }
    }

    /** The socket already told the server via channel.read; just keep the local badge clear. */
    private fun markReadQuietly(channelId: Long) {
        Bants.realtime.send(buildJsonObject {
            put("type", "channel.read")
            put("channelId", channelId)
        })
    }

    private inline fun <reified T> decode(el: JsonElement?): T =
        api.json.decodeFromJsonElement(serializer<T>(), el ?: JsonNull)

    private fun JsonObject.str(key: String) = this[key]?.jsonPrimitive?.contentOrNull
    private fun JsonObject.long(key: String) = this[key]?.jsonPrimitive?.longOrNull ?: 0L
    private fun JsonObject.bool(key: String) = this[key]?.jsonPrimitive?.booleanOrNull
}
