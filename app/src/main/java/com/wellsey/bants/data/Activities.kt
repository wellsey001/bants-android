package com.wellsey.bants.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * What people are up to (the Steam game they're playing, or Spotify), sent by the Windows and
 * Linux apps. The phone shows it; it doesn't send any of its own.
 */
object Activities {
    /** Live updates: userId → activity (null = stopped). */
    val live = MutableStateFlow<Map<Long, Activity?>>(emptyMap())

    fun of(userId: Long, fallback: Activity? = null): Activity? {
        val m = live.value
        return if (m.containsKey(userId)) m[userId] else fallback
    }

    fun set(userId: Long, a: Activity?) = live.update { it + (userId to a) }

    /** "🎮 Playing Rocket League" / "🎵 Listening to Do I Wanna Know?". */
    fun line(a: Activity?): String = when {
        a == null -> ""
        a.kind == "game" -> "🎮 Playing ${a.name}"
        a.details.isNotBlank() -> "🎵 Listening to ${a.details}"
        else -> "🎵 Listening to ${a.name}"
    }

    fun since(a: Activity): String {
        val mins = ((System.currentTimeMillis() - a.startedAt) / 60_000).coerceAtLeast(0)
        return when {
            a.startedAt <= 0 || mins < 1 -> "just started"
            mins < 60 -> "for $mins minute${if (mins == 1L) "" else "s"}"
            else -> "for ${mins / 60} hour${if (mins / 60 == 1L) "" else "s"}" + if (mins % 60 > 0) " ${mins % 60} min" else ""
        }
    }
}
