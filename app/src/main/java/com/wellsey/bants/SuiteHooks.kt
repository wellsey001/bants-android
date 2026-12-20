package com.wellsey.bants

import android.content.Context
import android.content.Intent
import com.wellsey.bants.data.Bants
import com.wellsey.bants.ui.Looks
import com.wellsey.bants.data.Conversation
import com.wellsey.bants.data.title

/** What this app adds to its link with Knock-Off. Suite.java checks who's asking. */
object SuiteHooks : SuiteBase() {
    /** Chats live on your server, so only settings and your sign-in are worth saving. */
    override fun skip() = arrayOf("files/store/", "files/outbox/")

    private fun chatName(c: Conversation) = c.title(Bants.me.value?.id ?: -1L)

    override fun searches() = true

    override fun search(ctx: Context, text: String): List<Suite.Hit> {
        // With the app lock on, chats don't show up anywhere else
        if (!Bants.loggedIn.value || AppLock.enabled) return emptyList()
        val chats = Bants.conversations.value
        fun open(id: Long) = Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_CONVERSATION, id)
        val people = chats.values.filter { chatName(it).contains(text, ignoreCase = true) }.take(6).map { Suite.Hit(chatName(it), "Chat", 0, open(it.id)) }
        val said = Bants.messages.value.values.flatten()
            .filter { !it.deleted && it.expiresAt == null && it.body.contains(text, ignoreCase = true) && it.conversationId in chats }
            .sortedByDescending { it.createdAt }.take(14)
            .map { Suite.Hit(it.body.take(160), chatName(chats.getValue(it.conversationId)), it.createdAt, open(it.conversationId)) }
        return people + said
    }

    override fun look(ctx: Context, mode: Int, accent: Int) = Looks.init(ctx)
}
