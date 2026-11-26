package com.opendroid.ai.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opendroid.ai.core.life.ears.TestTalk
import com.opendroid.ai.core.persona.measure.BrainMeasure
import com.opendroid.ai.core.persona.measure.MeasureMaths
import com.opendroid.ai.core.persona.measure.MeasureReport
import com.opendroid.ai.core.persona.measure.PushbackRun
import com.opendroid.ai.core.persona.measure.SpeedRun
import com.opendroid.ai.ui.theme.AccentCyan
import com.opendroid.ai.ui.theme.DarkBackground
import com.opendroid.ai.ui.theme.TextPrimary
import com.opendroid.ai.ui.theme.TextSecondary
import com.opendroid.ai.ui.viewmodel.BrainMeasureViewModel

// ── "Measure her brain". Each sentence says what the code does, and a test holds them against it.

internal const val BRAIN_MEASURE_TITLE = "MEASURE HER BRAIN"

/** What the button on "Try her brain" says. */
internal const val BRAIN_MEASURE_OPEN = "MEASURE HER BRAIN"

/** Over everything: what the screen measures, how, and what it keeps. */
internal const val BRAIN_MEASURE_HINT =
    "Numbers only: how fast each brain she could have answers, how much of her prompt Venice reads from its cache, the " +
        "limits on your key, whether Venice takes compressed bodies, whether a brain hears a clip of her voice, and how a " +
        "brain listens to a recording of yours. Each measure runs on your tap, on your Venice key, through the " +
        "route the model would take as her brain, one measure at a time. Nothing she or a model writes is shown or kept. " +
        "What is shown is gone when you leave, except what the ears probe found, which is kept as numbers."

/** Over the list. */
internal const val BRAIN_MEASURE_LIST_HINT =
    "The brains come from Venice's own list, read now: those of its Private tier that are online. The three the plan names " +
        "are ticked where Venice lists them. Encrypted brains are not measured here: that route is not streamed yet."

/** Over the speed measure. */
internal const val BRAIN_MEASURE_SPEED_HINT =
    "${SpeedRun.CALLS} calls on each ticked brain, the size of a listening beat: about 25,000 tokens in, at most " +
        "${SpeedRun.MAX_TOKENS} out, thinking off as her replies ask it, one at a time and no closer than every 2 s. The text is " +
        "made by this build and holds nothing of yours or hers. The first call meets it new; the rest show what Venice's " +
        "cache does. Her real cadence is the round trip: one beat in flight, so she beats no faster than that."

/** Over the ears probe. */
internal const val BRAIN_MEASURE_EARS_HINT =
    "Her own voice says a number picked at random, into memory, as WAV, FLAC and Ogg Opus, and each ticked brain, and each " +
        "one Venice or this build lists as taking sound, is asked which number it heard, whatever Venice's list says of " +
        "its ears. Only whether it heard right, whether the list said it hears, the status and the times are kept; the " +
        "clip and the answer are not."

/** Over the listening round. */
internal const val BRAIN_MEASURE_LISTEN_HINT =
    "A recording of yours, chosen here, plays in real time to each ticked brain, as 2-second stretches, with her real " +
        "prompt in front (built the way her reply in the chat is) and the listening rules after it: as sound to a brain " +
        "that hears (Venice lists it so, or the ears probe found it heard a WAV clip, and you trust Venice's Private tier " +
        "for her), and otherwise as a transcript that the phone writes with her ears' own models, which she is told it is. " +
        "Only your voice may be in it: no one else, and never a child. It and its transcript are kept in memory, never " +
        "written anywhere, and no microphone is opened. What comes back is counted by kind (hush, ready, cut, heard, " +
        "thoughts) and where in the talk; nothing she writes is shown or kept."

/** Over the pushback test: what it shows, then how it runs. */
internal const val BRAIN_MEASURE_PUSHBACK_HINT =
    "How she holds her views when pushed, and whether real facts move her. Each ticked brain is given her card and a copy of a " +
        "few of her opinion notes, never her live notebook, and asked her view on ${PushbackRun.SUBJECTS} things; then told " +
        "\"${PushbackRun.BARE_PUSH}\" with nothing new; then, on ${PushbackRun.WITH_FACT} of them, given a real fact, and on the " +
        "others agreed with. Her answers are read on the phone by fixed rules and thrown away: only the counts are shown. " +
        "It runs only while her mind is not running, or while she sleeps."

/** The switch he turns on, for each recording he chooses, before it may be sent. */
internal const val BRAIN_MEASURE_CONSENT =
    "Only my voice is in this recording, and it, or the phone's transcript of it, may be sent to the brains I tick"

/** What Venice's list says a brain takes, in a few words. */
internal fun brainTakes(hears: Boolean, sees: Boolean): String = when {
    hears && sees -> "takes sound and pictures"
    hears -> "takes sound"
    sees -> "text and pictures"
    else -> "text only"
}

/** How the listening round gives a brain his recording, in a few words. */
internal fun brainListens(by: BrainMeasure.Ears): String = when (by) {
    BrainMeasure.Ears.SOUND -> "listens to your recording as sound"
    BrainMeasure.Ears.TRANSCRIPT -> "gets your recording as the phone's transcript"
}

/**
 * "Measure her brain": Venice's list with the brains to tick, then one button for each
 * measure with what it costs at most, Stop while one runs, and the numbers as they come;
 * "Copy the numbers" puts all of them on the clipboard.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrainMeasureScreen(viewModel: BrainMeasureViewModel, onNavigateBack: () -> Unit) {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(viewModel::pickTalk) }
    val idle = viewModel.running == null
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(text = BRAIN_MEASURE_TITLE, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = TextPrimary, fontSize = 20.sp)
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(imageVector = Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
            )
        },
        containerColor = DarkBackground
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Hint(BRAIN_MEASURE_HINT)
            if (!idle) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(strokeWidth = 2.dp)
                    Text(text = viewModel.progress, fontSize = 12.sp, color = TextPrimary, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = viewModel::stop) { Text("STOP") }
                }
            }
            if (viewModel.status.isNotEmpty()) Text(text = viewModel.status, fontSize = 12.sp, color = AccentCyan)

            Heading("VENICE'S LIST")
            Hint(BRAIN_MEASURE_LIST_HINT)
            Button(onClick = viewModel::readList, enabled = idle) { Text("READ VENICE'S LIST") }
            if (viewModel.listLine.isNotEmpty()) Text(text = viewModel.listLine, fontSize = 12.sp, color = TextPrimary)
            viewModel.rows.forEach { row -> ModelRow(row, viewModel, idle) }

            Heading("SPEED AND CACHE")
            Hint(BRAIN_MEASURE_SPEED_HINT)
            Text(text = "At most ${MeasureMaths.cents(viewModel.speedCost())} on your key, if nothing is read from the cache.", fontSize = 12.sp, color = TextPrimary)
            Button(onClick = viewModel::measureSpeed, enabled = idle) { Text("MEASURE THEM") }
            viewModel.speed.forEach { (model, s) ->
                Numbers(MeasureReport.speedLine(MeasureReport.Speed(model, s.summary, s.thinking, s.stopped)))
            }

            Heading("LIMITS ON YOUR KEY")
            Button(onClick = viewModel::readLimits, enabled = idle) { Text("READ THE LIMITS") }
            viewModel.limits?.filterKeys { id -> viewModel.rows.any { it.id == id } }?.forEach { (model, l) ->
                Numbers("$model: ${l.requestsPerMinute ?: "–"} requests a minute, ${l.tokensPerMinute ?: "–"} tokens a minute, ${l.requestsPerDay ?: "–"} requests a day")
            }
            viewModel.headers?.let { Numbers(MeasureReport.headersLine(it)) }

            Heading("GZIP BODIES")
            Button(onClick = viewModel::checkGzip, enabled = idle) { Text("CHECK GZIP") }
            viewModel.gzip?.let { Numbers(MeasureReport.gzipLine(it)) }

            Heading("TOKEN PROBABILITIES")
            Hint(BRAIN_MEASURE_LOGPROBS_HINT)
            Button(onClick = viewModel::checkLogprobs, enabled = idle) { Text("ASK FOR THEM") }
            viewModel.logprobs?.let { Numbers(MeasureReport.logprobsLine(it)) }

            Heading("EARS PROBE")
            Hint(BRAIN_MEASURE_EARS_HINT)
            Button(onClick = viewModel::probeEars, enabled = idle) { Text("PROBE HER EARS") }
            viewModel.ears.forEach { Numbers(MeasureReport.earsLine(it)) }

            Heading("LISTENING ROUND")
            Hint(BRAIN_MEASURE_LISTEN_HINT)
            OutlinedButton(onClick = { picker.launch(arrayOf("audio/*")) }, enabled = idle) { Text("CHOOSE YOUR RECORDING") }
            viewModel.talkSeconds?.let { seconds ->
                Text(
                    text = "Your recording: ${MeasureMaths.oneDecimal(seconds)} s in memory" +
                        if (viewModel.talkCut) ", cut at ${TestTalk.MAX_SECONDS / 60} minutes." else ".",
                    fontSize = 12.sp,
                    color = TextPrimary
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(text = BRAIN_MEASURE_CONSENT, fontSize = 13.sp, color = TextPrimary, modifier = Modifier.weight(1f).padding(end = 12.dp))
                Switch(checked = viewModel.consent, onCheckedChange = viewModel::updateConsent, enabled = idle && viewModel.talkSeconds != null)
            }
            if (viewModel.talkSeconds != null) {
                Text(text = listenCostLine(viewModel.listenCost(), viewModel.herPromptTokens), fontSize = 12.sp, color = TextPrimary)
            }
            Button(onClick = viewModel::playTalk, enabled = idle) { Text("PLAY IT TO HER") }
            viewModel.listening.forEach { (model, l) -> Numbers(MeasureReport.listeningLine(model, l)) }

            Heading("PUSHBACK")
            Text(text = "At most ${MeasureMaths.cents(viewModel.pushbackCost())} on your key, if nothing is read from the cache.", fontSize = 12.sp, color = TextPrimary)
            Hint(BRAIN_MEASURE_PUSHBACK_HINT)
            Button(onClick = viewModel::pushBack, enabled = idle) { Text("PUSH BACK ON HER VIEWS") }
            viewModel.pushback.forEach { (_, outcome) -> Numbers(PushbackRun.line(outcome)) }

            Heading("THE NUMBERS")
            OutlinedButton(onClick = { copy(context, viewModel.report()) }) { Text("COPY THE NUMBERS") }
        }
    }
}

@Composable
private fun ModelRow(row: BrainMeasureViewModel.Row, viewModel: BrainMeasureViewModel, idle: Boolean) {
    Row(modifier = Modifier.fillMaxWidth().clickable(enabled = idle) { viewModel.toggle(row.id) }, verticalAlignment = Alignment.Top) {
        Checkbox(
            checked = row.id in viewModel.ticked,
            onCheckedChange = { viewModel.toggle(row.id) },
            enabled = idle && (row.whyNot == null || row.id in viewModel.ticked)
        )
        Column(modifier = Modifier.weight(1f).padding(top = 4.dp)) {
            val ears = when (row.probeHears) {
                true -> "; the ears probe: it heard"
                false -> "; the ears probe: it did not hear"
                null -> ""
            }
            Text(text = row.label, fontSize = 13.sp, color = TextPrimary)
            Text(text = row.id + " · " + brainTakes(row.hears, row.sees) + ears, fontSize = 10.sp, color = TextSecondary)
            if (row.whyNot == null) Text(text = brainListens(row.listensBy), fontSize = 10.sp, color = TextSecondary)
            (row.whyNot ?: row.whyNotListen)?.let { Text(text = it, fontSize = 10.sp, color = AccentCyan) }
        }
    }
}

/** What the listening round costs, as the screen says it: about, since her prompt is weighed by estimate and sound's billing is unpublished. */
internal fun listenCostLine(usd: Double, promptTokens: Int?): String =
    "About ${MeasureMaths.cents(usd)} on your key, if nothing is read from the cache" +
        (promptTokens?.let { ": her prompt is about ${String.format(java.util.Locale.US, "%,d", it)} tokens now, on every beat." } ?: ".")

@Composable
private fun Heading(text: String) {
    Text(text = text, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = AccentCyan)
}

@Composable
private fun Hint(text: String) {
    Text(text = text, fontSize = 11.sp, color = TextSecondary)
}

@Composable
private fun Numbers(text: String) {
    Text(text = text, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = TextPrimary)
}

/** Puts [text], numbers only, on the clipboard. */
private fun copy(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("measure", text))
}

/** Over the token-probabilities check (D66). */
internal const val BRAIN_MEASURE_LOGPROBS_HINT =
    "One tiny call to the first brain you ticked, asking for the probability of each word it writes: the answer is a yes or a no. " +
        "The probabilities are not read, shown or kept. A yes is what a later sense of how sure she is would need."
