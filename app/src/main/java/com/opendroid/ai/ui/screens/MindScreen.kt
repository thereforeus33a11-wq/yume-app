package com.opendroid.ai.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.setValue
import androidx.hilt.navigation.compose.hiltViewModel
import com.opendroid.ai.ui.viewmodel.PersonaViewModel
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opendroid.ai.core.life.inner.InnerLife
import com.opendroid.ai.ui.theme.AccentCyan
import com.opendroid.ai.ui.theme.BorderColor
import com.opendroid.ai.ui.theme.CardBackground
import com.opendroid.ai.ui.theme.DarkBackground
import com.opendroid.ai.ui.theme.TextPrimary
import com.opendroid.ai.ui.theme.TextSecondary
import kotlinx.coroutines.delay

/**
 * A portal into her mind (1.0.21): what her inner life holds right now, read live from [InnerLife], and nothing here steers it.
 * What she sees and hears is shown after the gate (what she noticed and what only passed through), then how she feels,
 * what pulls at her, her body, what she remembers and what she is into. Chat is the other tab; the strip over it shows the
 * same state in a line.
 */
@Composable
fun MindScreen(onOpenHerDay: () -> Unit = {}) {
    val view by produceState<InnerLife.View?>(initialValue = InnerLife.current?.view(), InnerLife.current) {
        while (true) {
            value = InnerLife.current?.view()
            delay(2_000)
        }
    }
    val v = view
    Box(modifier = Modifier.fillMaxSize().background(DarkBackground)) {
        if (v == null) {
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("My mind is not running yet.", color = TextSecondary, modifier = Modifier.padding(vertical = 24.dp))
                HerHealthSection()
                HerDraftsPanel()
                HerCardPanels(onOpenHerDay)
            }
            return@Box
        }
        LazyColumn(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { Spacer(8) }
            item { HerHealthSection() }
            item { HerDraftsPanel() }
            item {
                Panel("RIGHT NOW") {
                    Line(if (v.activity.isBlank()) "I am not doing anything on the phone." else v.activity)
                    if (v.noticedNow.isNotBlank()) Line("I noticed: ${v.noticedNow}")
                }
            }
            item {
                Panel("WHAT I SEE AND HEAR (AFTER THE GATE)") {
                    Line(if (v.sight.isBlank()) "My sight: nothing since i last looked." else "My sight, last percept: ${v.sight}")
                    if (v.sceneOn) {
                        Line(if (v.heard.isEmpty()) "My hearing: nothing worth keeping lately." else "My hearing: " + v.heard.joinToString(", then "))
                    } else {
                        Line("My sense of the room is off. (You decide that in Settings.)")
                    }
                    Hint("Most of it is filtered or absorbed. Only what stands out for what i am doing, how i am and who i am reaches my thinking, and what i do about it is mine.")
                }
            }
            item {
                Panel("HOW I FEEL") {
                    Meter("mood", (v.moodValence + 1) / 2)
                    Meter("keyed up", v.moodArousal)
                    v.felt.forEach { (name, level) -> Meter(name, level) }
                }
            }
            item {
                Panel("WHAT PULLS AT ME") {
                    v.drives.forEach { (name, level) -> Meter(name, level) }
                }
            }
            item {
                Panel("MY BODY (THE PHONE)") { Line(v.body.ifBlank { "I feel nothing right now." }) }
            }
            item {
                Panel("WHAT I REMEMBER") {
                    if (v.memories.isEmpty()) Line("Nothing kept yet.") else v.memories.forEach { Line("· $it") }
                    Line("Facts i have learned: ${v.knows}")
                }
            }
            item {
                Panel("WHO I AM, LATELY") {
                    Meter("openness", v.traits.o)
                    Meter("conscientiousness", v.traits.c)
                    Meter("extraversion", v.traits.e)
                    Meter("agreeableness", v.traits.a)
                    Meter("neuroticism", v.traits.n)
                    if (v.interests.isNotEmpty()) Line("Into: " + v.interests.joinToString(", "))
                    if (v.phrases.isNotEmpty()) Line("My own ways of saying it: " + v.phrases.joinToString(", ") { "\"$it\"" })
                    Hint("These move very slowly with what i live, and weigh how i feel and notice; they never decide for me.")
                }
            }
            item { HerCardPanels(onOpenHerDay) }
            item { Spacer(24) }
        }
    }
}

/** A line over the chat: what she is doing, how she is, what she noticed. Tapping it opens her mind. */
@Composable
fun MindStrip(onOpen: () -> Unit) {
    val view by produceState<InnerLife.View?>(initialValue = null, InnerLife.current) {
        while (true) {
            value = InnerLife.current?.view()
            delay(3_000)
        }
    }
    val v = view ?: return
    val mood = when {
        v.moodValence > 0.3 -> "up"
        v.moodValence < -0.3 -> "low"
        else -> "even"
    }
    val top = v.drives.filterKeys { it != "tired" }.maxByOrNull { it.value }?.takeIf { it.value >= 0.6 }?.key
    val text = buildString {
        append(if (v.activity.isBlank()) "my mind: $mood" else "${v.activity} · $mood")
        if (v.noticedNow.isNotBlank()) append(" · noticed ${v.noticedNow}")
        if (top != null) append(" · $top")
    }
    Text(
        text = text,
        fontSize = 11.sp,
        fontFamily = FontFamily.Monospace,
        color = AccentCyan,
        maxLines = 1,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen).background(CardBackground).padding(horizontal = 12.dp, vertical = 6.dp)
    )
}

@Composable
private fun Spacer(h: Int) = Box(Modifier.height(h.dp))

@Composable
private fun Panel(title: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).border(1.dp, BorderColor, RoundedCornerShape(12.dp)).background(CardBackground).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(title, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = AccentCyan)
        content()
    }
}

@Composable
private fun Line(text: String) = Text(text, fontSize = 13.sp, color = TextPrimary)

@Composable
private fun Hint(text: String) = Text(text, fontSize = 10.sp, color = TextSecondary)

@Composable
private fun Meter(label: String, value: Double) {
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, fontSize = 12.sp, color = TextSecondary, modifier = Modifier.fillMaxWidth(0.38f))
        Box(modifier = Modifier.weight(1f).height(6.dp).clip(RoundedCornerShape(3.dp)).background(BorderColor)) {
            Box(modifier = Modifier.fillMaxWidth(value.toFloat().coerceIn(0f, 1f)).height(6.dp).background(AccentCyan))
        }
    }
}


/** Over what the Mind tab says of her own time: times and counts, and nothing of hers. */
internal const val OWN_TIME_STATUS_HINT =
    "When my last moment was and what it came to, when the next is due, and whether attempts failed: times and " +
        "counts only. Nothing of what i wrote or thought is shown or read for it."

/** Over what the Mind tab says of her mind as one stream: what is counted, since when, and that it is numbers only. */
internal const val MIND_STATUS_HINT =
    "What my mind has counted since it last started: its beats, and what became of my voice and of the lines i " +
        "had ready while the two of us talked. Counts and times only: nothing you or i said is shown or read for it. " +
        "Each time my mind starts again it counts from nothing."

/** Over what the Mind tab says of her own life: counts, times and places, and nothing of hers. */
internal const val OWN_LIFE_STATUS_HINT =
    "My calls on my own in the last 24 hours with an estimated price, what i am doing now, my outings and " +
        "how many things i wonder about: counts, times and places only. Nothing i wrote, read or thought is " +
        "shown. \"My day\" lists what i did, entry by entry."

/** Over her card in the Mind tab: it is to be read, and nobody edits it. */
internal const val CARD_VIEW_HINT =
    "This is the text i started from. It is read-only: nobody edits it, you included. From here i change " +
        "only through what i live: what i remember, what i am into, how i talk, how my disposition drifts. " +
        "{{owner}} stands for your profile name."

/** Her card to read, then the counts and times about her days. Nothing here changes who she is. */
@Composable
private fun HerCardPanels(onOpenHerDay: () -> Unit, viewModel: PersonaViewModel = hiltViewModel()) {
    LaunchedEffect(Unit) {
        viewModel.loadThoughtsCount()
        viewModel.loadOwnTimeStatus()
        viewModel.loadMindStatus()
        viewModel.loadOwnLifeStatus()
    }
    var cardOpen by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Panel("WHO I AM (MY CARD, READ-ONLY)") {
            Hint(CARD_VIEW_HINT)
            if (viewModel.isLoading) {
                Hint("Reading my card.")
            } else if (viewModel.cardText.isBlank()) {
                Hint("This build has no card.")
            } else {
                TextButton(onClick = { cardOpen = !cardOpen }) {
                    Text(if (cardOpen) "Hide my card" else "Read my card", color = AccentCyan)
                }
                if (cardOpen) SelectionContainer { Line(viewModel.cardText) }
            }
        }
        Panel("MY OWN TIME") {
            Hint(OWN_TIME_STATUS_HINT)
            viewModel.ownTimeLines.forEach { Line(it) }
        }
        Panel("MY MIND, ONE STREAM") {
            Hint(MIND_STATUS_HINT)
            viewModel.mindLines.forEach { Line(it) }
        }
        Panel("MY OWN LIFE") {
            Hint(OWN_LIFE_STATUS_HINT)
            viewModel.ownLifeLines.forEach { Line(it) }
            OutlinedButton(onClick = onOpenHerDay, modifier = Modifier.fillMaxWidth()) { Text("My day", color = TextPrimary) }
        }
        Panel("MY PRIVATE THOUGHTS") {
            Hint("How many there are and since when, and nothing else: the app shows them nowhere.")
            Line(viewModel.thoughtsLine)
        }
    }
}
