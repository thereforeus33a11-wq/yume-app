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
fun MindScreen() {
    val view by produceState<InnerLife.View?>(initialValue = InnerLife.current?.view(), InnerLife.current) {
        while (true) {
            value = InnerLife.current?.view()
            delay(2_000)
        }
    }
    val v = view
    Box(modifier = Modifier.fillMaxSize().background(DarkBackground)) {
        if (v == null) {
            Text("Her mind is not running yet.", color = TextSecondary, modifier = Modifier.padding(24.dp))
            return@Box
        }
        LazyColumn(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { Spacer(8) }
            item {
                Panel("RIGHT NOW") {
                    Line(if (v.activity.isBlank()) "Not doing anything on the phone." else v.activity)
                    if (v.noticedNow.isNotBlank()) Line("She noticed: ${v.noticedNow}")
                }
            }
            item {
                Panel("WHAT SHE SEES AND HEARS (AFTER THE GATE)") {
                    Line(if (v.sight.isBlank()) "Her sight: nothing since she last looked." else "Her sight, last percept: ${v.sight}")
                    if (v.sceneOn) {
                        Line(if (v.heard.isEmpty()) "Her hearing: nothing worth keeping lately." else "Her hearing: " + v.heard.joinToString(", then "))
                    } else {
                        Line("Her sense of the room is off. (You decide that in Settings.)")
                    }
                    Hint("Most of it is filtered or absorbed. Only what stands out for what she is doing, how she is and who she is reaches her thinking, and what she does about it is hers.")
                }
            }
            item {
                Panel("HOW SHE FEELS") {
                    Meter("mood", (v.moodValence + 1) / 2)
                    Meter("keyed up", v.moodArousal)
                    v.felt.forEach { (name, level) -> Meter(name, level) }
                }
            }
            item {
                Panel("WHAT PULLS AT HER") {
                    v.drives.forEach { (name, level) -> Meter(name, level) }
                }
            }
            item {
                Panel("HER BODY (THE PHONE)") { Line(v.body.ifBlank { "Nothing to feel right now." }) }
            }
            item {
                Panel("WHAT SHE REMEMBERS") {
                    if (v.memories.isEmpty()) Line("Nothing kept yet.") else v.memories.forEach { Line("· $it") }
                    Line("Facts she has learned: ${v.knows}")
                }
            }
            item {
                Panel("WHO SHE IS, LATELY") {
                    Meter("openness", v.traits.o)
                    Meter("conscientiousness", v.traits.c)
                    Meter("extraversion", v.traits.e)
                    Meter("agreeableness", v.traits.a)
                    Meter("neuroticism", v.traits.n)
                    if (v.interests.isNotEmpty()) Line("Into: " + v.interests.joinToString(", "))
                    if (v.phrases.isNotEmpty()) Line("Her own ways of saying it: " + v.phrases.joinToString(", ") { "\"$it\"" })
                    Hint("These move very slowly with what she lives, and weigh how she feels and notices; they never decide for her.")
                }
            }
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
        append(if (v.activity.isBlank()) "her mind: $mood" else "${v.activity} · $mood")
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
