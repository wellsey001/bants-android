package com.wellsey.bants.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wellsey.bants.data.CustomEmoji

/** One emoji on a message and who added it. */
data class ReactionGroup(val emoji: String, val userIds: List<Long>, val superIds: List<Long>)

/** Who someone is, for the list. */
data class Reactor(val name: String, val realName: String, val avatar: String?)

/**
 * "Who reacted?": a tab for each emoji on the message and the people behind it (super reactions
 * first, with a ✨). Opened by long-pressing a reaction, or "View reactions" in the message menu.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReactorsSheet(
    reactions: List<ReactionGroup>,
    start: String?,
    lookup: Map<Long, CustomEmoji>?,
    person: (Long) -> Reactor,
    onDismiss: () -> Unit,
) {
    if (reactions.isEmpty()) return onDismiss()
    val b = LocalBants.current
    var current by remember { mutableStateOf(reactions.firstOrNull { it.emoji == start }?.emoji ?: reactions.first().emoji) }
    val r = reactions.firstOrNull { it.emoji == current } ?: reactions.first()
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = b.card) {
        Column(Modifier.padding(horizontal = 16.dp).navigationBarsPadding()) {
            Text("Reactions", fontFamily = Bricolage, fontWeight = FontWeight.ExtraBold, fontSize = 20.sp, color = b.onCard)
            Spacer(Modifier.padding(top = 8.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                reactions.forEach { g ->
                    val on = g.emoji == current
                    Row(
                        Modifier.chunkyClickable(RoundedCornerShape(50), if (on) BantsPurple else b.card, b.outline, shadow = 0.dp, border = 2.dp) { current = g.emoji }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        EmojiGlyph(g.emoji, size = 20.dp, fontSize = 16.sp, lookup = lookup)
                        Spacer(Modifier.width(5.dp))
                        Text("${g.userIds.size}", fontWeight = FontWeight.ExtraBold, color = if (on) androidx.compose.ui.graphics.Color.White else b.onCard)
                    }
                }
            }
            Text(
                "${r.userIds.size} ${if (r.userIds.size == 1) "person" else "people"}",
                color = b.muted, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
            )
            val supers = r.superIds.toSet()
            val ids = r.userIds.sortedByDescending { it in supers }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                items(ids) { id ->
                    val p = person(id)
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(p.realName, p.avatar, size = 38.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(p.name, fontWeight = FontWeight.Bold, color = b.onCard, modifier = Modifier.weight(1f))
                        if (id in supers) Text("✨", fontSize = 18.sp)
                    }
                }
            }
            Spacer(Modifier.padding(bottom = 12.dp))
        }
    }
}
