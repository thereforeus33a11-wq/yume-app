package com.opendroid.ai.ui.screens

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.opendroid.ai.core.llm.OnDeviceModelRegistry
import com.opendroid.ai.core.llm.ProviderCatalog
import com.opendroid.ai.core.llm.RouteClassifier
import com.opendroid.ai.core.llm.RoutePrivacy
import com.opendroid.ai.core.llm.allows
import com.opendroid.ai.core.llm.providers.OpenAiCompatExtras
import com.opendroid.ai.core.llm.providers.VeniceE2ee
import com.opendroid.ai.core.voice.PreferredRecognizer
import com.opendroid.ai.core.voice.WakeWordMatcher
import com.opendroid.ai.core.voice.speaksThroughElevenLabs
import com.opendroid.ai.core.life.eyes.EyesModels
import com.opendroid.ai.core.life.eyes.HerEyes
import com.opendroid.ai.data.models.CameraBounds
import com.opendroid.ai.data.models.CameraWhich
import com.opendroid.ai.data.models.CloudTimeout
import com.opendroid.ai.data.models.EyesBounds
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.OwnLifeBounds
import com.opendroid.ai.data.models.OwnTimeBounds
import com.opendroid.ai.data.models.PersonaLibraryBudget
import com.opendroid.ai.data.models.PersonaRein
import com.opendroid.ai.data.models.RoutePolicy
import com.opendroid.ai.data.models.SpeechTuning
import com.opendroid.ai.data.models.personaOwnTimeKey
import com.opendroid.ai.data.models.resolvedCloudTimeoutSeconds
import com.opendroid.ai.ui.theme.AccentCyan
import com.opendroid.ai.ui.theme.AccentRed
import com.opendroid.ai.ui.theme.BorderColor
import com.opendroid.ai.ui.theme.CardBackground
import com.opendroid.ai.ui.theme.TextPrimary
import com.opendroid.ai.ui.theme.TextSecondary
import com.opendroid.ai.ui.viewmodel.PersonaPicturesViewModel
import com.opendroid.ai.ui.viewmodel.PictureModelsViewModel
import com.opendroid.ai.ui.viewmodel.OwnLifeViewModel
import com.opendroid.ai.ui.viewmodel.PersonaPresenceViewModel
import com.opendroid.ai.ui.viewmodel.SettingsViewModel

/** Providers whose requests take the extra options and the longer timeout. */
internal val HOSTED_OPTION_PROVIDERS = setOf("Custom OpenAI Compatible", "OpenRouter")

private const val SAME_AS_MAIN = "Same as main provider"

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = AccentCyan,
    unfocusedBorderColor = BorderColor,
    focusedTextColor = TextPrimary,
    unfocusedTextColor = TextPrimary
)

@Composable
private fun SettingSwitchRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
            Text(text = description, fontSize = 12.sp, color = TextSecondary)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = TextPrimary,
                checkedTrackColor = TextPrimary.copy(alpha = 0.5f)
            )
        )
    }
}

/** A setting with a few named choices: shows the chosen one and opens a menu of all of them. */
@Composable
private fun <T> SettingChoiceRow(
    label: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = options.firstOrNull { it.first == selected }?.second ?: selected.toString(),
            onValueChange = {},
            readOnly = true,
            label = { Text(label, fontSize = 12.sp) },
            singleLine = true,
            trailingIcon = {
                Icon(
                    imageVector = Icons.Default.ArrowDropDown,
                    contentDescription = "Choose: $label",
                    tint = TextPrimary,
                    modifier = Modifier.clickable { open = true }
                )
            },
            colors = fieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (value, name) ->
                DropdownMenuItem(
                    text = { Text(name) },
                    onClick = {
                        onSelect(value)
                        open = false
                    }
                )
            }
        }
    }
}

/** Over her rein: free unless he chooses to be asked. */
internal const val REIN_LABEL = "What she starts herself (free unless you choose to be asked first)"

internal val REIN_CHOICES: List<Pair<PersonaRein, String>> = listOf(
    PersonaRein.ASK to "Ask me, like for my own commands",
    PersonaRein.PHONE to "Free on the phone, ask before words leave it",
    PersonaRein.EVERYTHING to "Free rein: anything, without asking"
)

// ── Her own time. Each sentence below says what the code does; a test holds them against it.

internal const val OWN_TIME_TITLE = "Her own time"

/** What the switch is and what it costs. */
internal const val OWN_TIME_HINT =
    "Off, she is awake only while you are with her, talking or writing to her. With this on she has time of her own, with nobody having written. " +
        "While the app holds her (its notification is up) her mind is one stream that goes on beating by itself: " +
        "about every 45 seconds while you are near, and while you are away at the gap she picks herself, from " +
        "1 minute to 1 hour (5 to 10 minutes when she names none). Nothing is asked of her in such a beat: she can " +
        "think, write to you, keep a note, use the phone or let it pass. What she thinks is kept on this phone for " +
        "her alone and is shown nowhere, not to you either. Each beat is one model call, on her own-time key where " +
        "you gave her one, and \"Her own time, most a day\" under HER MIND, ONE STREAM is what they may cost. " +
        "A command she starts from one costs further calls: one to plan it, and there can be more while the plan " +
        "runs. Only while the app cannot hold her (its service is not running) " +
        "the app wakes her the old way instead, at times she names herself, one model call each. " +
        "The first one comes 20 minutes after you switch this on, or after your first message reaches her in a chat " +
        "you have not written in yet."

/** Her sleep, which is part of her own time: what it is, what it costs and what it keeps. */
internal const val OWN_TIME_SLEEP_HINT =
    "She sleeps when she chooses and as long as she chooses, up to 16 hours. While she sleeps no moments, " +
        "notifications or lines of hers come; your message wakes her. A sleep of 3 hours or more, at most once in " +
        "12 hours unless the last sleep pass did not come about, has one sleep pass: one call on your key to the model " +
        "her replies come from, under the same privacy settings, with her notebook, her feelings and, where her route " +
        "allows, her private thoughts, and nothing of the chat. A sleep pass that did not come about is made up in her " +
        "next sleep of 35 minutes or more, until it has failed in 3 sleeps in a row; then only in one of 3 hours or more. " +
        "Chat her notebook has not read yet is read by it first, which can be one more call. Notes she lets go, and the " +
        "old text of notes she writes over, are kept in an archive on the phone, out of her prompts; her sleep pass is " +
        "shown a few of the notes she let go, under the same privacy settings, so that she can bring one back. Emptying " +
        "her notebook deletes the archive too, and her feelings."

/** What the notification about a line from her own time shows, either way the switch stands. */
internal const val OWN_TIME_WORDS_HINT =
    "Off: the notification only says she wrote, so her line is not on the lock screen and not handed to other " +
        "apps that read notifications. On: her line is shown. The same goes for her doing: line in the app's " +
        "notification: off, it is not shown there at all. When she wrote a command for the phone in the same " +
        "moment, the phone puts a line of its own after hers: that a command came with it, or that it was not " +
        "run. What came of it is in the chat."

/** A count of minutes the way a person says it. */
internal fun minutesLabel(minutes: Int): String = when {
    minutes == 60 -> "1 hour"
    minutes > 60 && minutes % 60 == 0 -> "${minutes / 60} hours"
    minutes == 1 -> "1 minute"
    else -> "$minutes minutes"
}

/** The offered gaps, with [chosen] added when it is not among them, so a saved value is always shown as it is. */
internal fun ownTimeGapChoices(chosen: Int): List<Pair<Int, String>> =
    (OwnTimeBounds.MIN_GAP_STEPS + chosen.coerceAtLeast(1)).distinct().sorted().map { it to minutesLabel(it) }

/** The offered counts for a day, with [chosen] added when it is not among them. */
internal fun ownTimeCountChoices(chosen: Int): List<Pair<Int, String>> =
    (OwnTimeBounds.MAX_PER_DAY_STEPS + chosen.coerceAtLeast(0)).distinct().sorted()
        .map { it to if (it == 0) "None: she has no time of her own" else "$it" }

/** How the two rows of the old way are named: they bound nothing while her mind runs as one stream. */
internal const val OWN_TIME_OLD_GAP_LABEL = "Old way only: least time between two of her moments"
internal const val OWN_TIME_OLD_COUNT_LABEL = "Old way only: most moments of hers in 24 hours"

/** What bounds her own time: her stream's own bounds, and what the two rows of the old way do to a time she names. */
internal fun ownTimeBoundsLine(maxPerDay: Int): String =
    if (maxPerDay <= 0) {
        "With no moment allowed in a day she has no time of her own at all, whatever the switch says: her stream " +
            "does not beat while you are near or away, and the app does not wake her the old way either."
    } else {
        "While her mind runs as one stream, neither of these two bounds her: her own gap of 1 minute to 1 hour and " +
            "\"Her own time, most a day\" (under HER MIND, ONE STREAM) do, and a backstop looks in on her about " +
            "every half hour. The two hold for the old way of waking her, while the app's service is not running. " +
            "A time she names that is sooner than the least gap is moved to it, and once the day's moments are " +
            "used up the next one waits until the oldest is 24 hours old. She is told both numbers, and told " +
            "when a time of hers was moved. A sleeping phone can wake her later than the time she named, never earlier."
    }

/** What becomes of a line she writes to him, and of a command, in a moment of her own. */
internal fun ownTimeActsLine(actionsEnabled: Boolean, rein: PersonaRein): String {
    val line = "A line she writes to you from her own time lands in the chat, with a notification unless her chat is in " +
        "front of you. While you are away it is never spoken. While you are near (the screen on and unlocked, the phone " +
        "standing open, or earbuds in with her listening) she may say it aloud instead, where \"She may speak up aloud " +
        "on her own\" under HER MIND, ONE STREAM lets her. "
    val quiet = " Nothing of it is read aloud while it runs by itself. Such a command costs model calls of its " +
        "own, and the count of her moments does not count them."
    return line + when {
        !actionsEnabled ->
            "She can start nothing on the phone from there: her own actions are switched off. A command she " +
                "writes is kept in the chat as not run."
        rein == PersonaRein.ASK ->
            "On \"Ask me\" what she starts from there goes through your approval setting, as from a reply: what it " +
                "would show you waits in the chat as a card for your yes, with a notification that says only that " +
                "a command from her waits for your yes. One such card waits at a time: while it does, a new command of hers from " +
                "there is not run, and the chat says so." + quiet
        rein == PersonaRein.PHONE ->
            "On \"Free on the phone\" what stays on the phone runs from there too. Whatever your approval " +
                "setting would show you waits in the chat as a card, with a notification that says only that a " +
                "command from her waits for your yes." + quiet
        else ->
            "With free rein what she starts from there runs at once, as she wrote it, whatever its words. Where they " +
                "came from outside the two of you (they repeat your screen, a notification or one of the app's lines), the chat " +
                "keeps you a note of it. " + NOT_HERS_HINT + quiet
    }
}

/** The one choice that lets a company read what is said; other texts name it by this label. */
internal const val ROUTE_POLICY_ANY_LABEL = "Any model, plain hosted too"

internal val ROUTE_POLICY_CHOICES: List<Pair<RoutePolicy, String>> = listOf(
    RoutePolicy.OWN_HARDWARE to "Only this phone or my own network",
    RoutePolicy.ENCRYPTED to "That, or end to end encrypted",
    RoutePolicy.ANY to ROUTE_POLICY_ANY_LABEL
)

/** Opens the screen with her pictures, and says how many pictures of herself she has. */
@Composable
private fun PersonaPicturesRow(onOpen: () -> Unit) {
    // The count comes from the picture store itself, so it is right again as soon as
    // he comes back from that screen.
    val pictures: PersonaPicturesViewModel = hiltViewModel()
    val selfPictures by pictures.selfPictures.collectAsState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpen() },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = "Her pictures: ${selfPictures.size}",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary
            )
            Text(text = "How she looks, and what made her", fontSize = 12.sp, color = TextSecondary)
        }
        Text(text = "OPEN", fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = AccentCyan)
    }
}

/**
 * What the chosen rein does, worded from the code that decides it: a plan she starts
 * runs when his own approval setting lets it, and otherwise only when her rein does.
 * "Free on the phone" covers plans made only of actions whose whole effect stays on the
 * phone, and not a plan whose words may be someone else's; free rein covers everything
 * she starts. A test holds these sentences against that code.
 */
internal fun reinHint(rein: PersonaRein): String = when (rein) {
    PersonaRein.ASK ->
        "Each thing she starts goes through the same approval setting as your own commands: what that setting " +
            "lets run for you runs for her, and the rest is shown to you first. " + MACRO_WORDS_HINT
    PersonaRein.PHONE ->
        "What stays on the phone runs at once: opening an app, pausing, skipping and the volume, an alarm or a " +
            "timer, the light, Wi-Fi and Bluetooth, brightness, a note. What carries words off the phone goes " +
            "through your approval setting: a message, a call, a post, a search, and playing a song by name " +
            "too, because the name goes to a music service's search. Her command stands in the chat word for " +
            "word, and the card that asks you shows the words that would leave the phone. When she wrote the " +
            "command in a reply where she was shown your screen, " +
            "or when it repeats words from a notification or from one of the app's own lines, her rein does not " +
            "count and your approval setting decides alone, whatever the plan does. " + MACRO_WORDS_HINT + " " +
            CHANGED_PLAN_HINT
    PersonaRein.EVERYTHING ->
        "Everything she starts runs at once, as she wrote it, including messages, calls, posts and searches: what " +
            "she writes there leaves the phone. That holds whosever its words may be: when she wrote the command in " +
            "a reply where she was shown your screen, or when it repeats words from a notification or from one of the " +
            "app's own lines, it runs all the same, and the chat keeps you a note that its words came from outside the two of you. " +
            "A saved macro that sends words runs too. " + NOT_HERS_HINT + " Android's own locks on payments and your " +
            "accounts stay. To be asked first, choose another rein."
}

/**
 * What her free rein does not cover, because she did not write it (PersonaActions.stepsHerCommandDidNotName,
 * PlanModification.requiresApprovalForOwnPlan): what only the planning tool wrote. It does not run, and nothing waits for
 * him either.
 */
internal const val NOT_HERS_HINT =
    "What only the planning tool wrote is not hers, so it does not run and does not wait for you either: a step it " +
        "pointed at a number or an address that she did not write and that stands in a notification or one of the " +
        "app's lines, and a change it makes to her plan while it runs once a step has brought back other people's " +
        "words. The chat notes it and she is told; she can write it as her own command."

/** That no line in her voice is fixed, and what the phone says itself instead. */
internal const val FIXED_LINES_NOTE =
    "No line in her voice or in her manner is fixed. Where the app has to tell you something itself (a plan to approve, " +
        "why a command was not run, which contact, what came of a command), it says and writes it in the phone's voice, " +
        "in plain words, as the app. Her wake phrase answers nothing either: the phone opens its microphone at once, " +
        "with no sound, and what you say after her name goes to her as talk."

/**
 * On the reins he chose to be asked on, a saved macro whose steps send words is put to him on
 * the card, whatever his approval setting (PersonaActions.decideStart).
 */
internal const val MACRO_WORDS_HINT =
    "A saved macro whose steps send words comes to you on the card first on this rein, whatever your " +
        "approval setting, with every word it would send: those words were saved earlier."

/**
 * What becomes of a plan of hers that the planning tool changes while it runs on "Free on the
 * phone" (PlanModification.requiresApprovalForOwnPlan): the change is judged by her rein again,
 * and the rein does not cover one written after a step has reached off the phone.
 */
internal const val CHANGED_PLAN_HINT =
    "A plan that is changed while it runs is judged by the same rule again. Once one of its steps has reached " +
        "off the phone, a change goes through your approval setting alone: what came back may be someone else's words."

/** Providers whose host moderates what its models write, whatever the app sends. */
internal val MODERATING_HOSTS = setOf("Google Gemini", "OpenAI", "Anthropic Claude", "Mistral AI", "Cohere", "Copilot API")

/** The provider that writes her replies with these settings: the one chosen for them, else the main one. */
internal fun personaReplyProvider(config: LLMConfig): String {
    val chosen = ProviderCatalog.canonicalName(config.personaChatProvider)
    return if (chosen.isNotBlank() && ProviderCatalog.isKnown(chosen)) chosen else ProviderCatalog.canonicalName(config.activeProvider)
}

/** What is said under the provider field when her replies would be written on a host that moderates; null otherwise. */
internal fun moderationNotice(config: LLMConfig): String? {
    val provider = personaReplyProvider(config)
    if (provider !in MODERATING_HOSTS) return null
    return "$provider moderates what its models write. It can refuse a reply of hers, cut it off or tone it " +
        "down, and no setting in this app changes that. Choose another provider for her replies if you do not want it."
}

/**
 * How long a system prompt the models that run inside the app are handed whole: two
 * thirds of the largest context any of them has (PromptBudget.systemPromptFits).
 */
internal val ON_DEVICE_PROMPT_ROOM: Int = OnDeviceModelRegistry.allModels.maxOf { it.contextWindow } * 2 / 3

/**
 * Said under the provider field when her replies would be written by a model that runs
 * inside the app and her card does not fit one. A prompt of hers is never cut to fit, so
 * every message to her would be refused on the phone; this says so before he downloads
 * a model for it. [cardTokens] is her card by the estimate the providers use. Null when
 * her replies go elsewhere, or when the card fits.
 */
internal fun onDeviceReplyNotice(config: LLMConfig, cardTokens: Int): String? {
    if (!ProviderCatalog.isOnDevice(personaReplyProvider(config)) || cardTokens <= ON_DEVICE_PROMPT_ROOM) return null
    return "The models that run inside the app take a prompt of about $ON_DEVICE_PROMPT_ROOM tokens at most, and her " +
        "card alone is about $cardTokens. It is never cut to fit, so with this provider every message to her " +
        "comes back \"Not sent: her card and notes do not fit this model\". For her replies choose a model on " +
        "your own network, or an e2ee- model. The main provider can still be a model on this phone."
}

/** The providers that put the extra options typed for her replies into their requests; no other reads them. */
internal val EXTRA_OPTION_PROVIDERS = setOf("Custom OpenAI Compatible", "OpenRouter", "Ollama")

/**
 * What becomes of the extra request options typed for her replies, for the provider and
 * the route her replies take as things are set. A test holds each sentence against the
 * providers.
 */
internal fun replyOptionsNote(config: LLMConfig): String {
    val provider = personaReplyProvider(config)
    return when {
        provider !in EXTRA_OPTION_PROVIDERS ->
            "$provider takes no extra options from this app: what is typed in that field is not sent. " +
                "Only Custom OpenAI Compatible, OpenRouter and Ollama use it."
        RouteClassifier.personaRoute(config) == RoutePrivacy.ENCRYPTED ->
            "Her replies are end to end encrypted, and on that route only numbers and switches from that field " +
                "are sent: temperature, top_p and the other sampling numbers, the token limit (raised to " +
                "${VeniceE2ee.MIN_OUTPUT_TOKENS} where it is lower), reasoning_effort. " +
                "Anything else, a stop sequence for one, is left out, because the options travel unencrypted."
        else ->
            "The options in that field are sent with her replies to $provider, temperature and the token limit " +
                "included; her notebook pass and her sleep pass keep their own for those two. The " +
                "keys the app sets itself (model, messages, stream) cannot be changed there."
    }
}

/**
 * Said under the switch for images when it is on and changes nothing: no image reaches
 * the model that writes her replies as things are set (PersonaEngine.imagesReachChatModel).
 * Null when the switch is off, and when it is on and she is shown images.
 */
/**
 * What every note about "read my screen" adds: with this app's own chat in front, no
 * screenshot is taken and the screen reader reads nothing (OWN_SCREEN_NOT_READ). The
 * screen then is this chat, which her replies already have as text.
 */
/**
 * What the switch for her pictures says: where her picture and her words go, that the
 * host can read them, what is kept out, and what it costs. Said as the code does it
 * (PersonaSelfPictures.allowed, PersonaPictureActions).
 */
internal const val OWN_VOICE_TITLE = "Her own voice"

/** What the switch for her own voice says: what it is, where it runs, what happens without it. */
internal const val OWN_VOICE_TEXT =
    "Her lines are spoken in her own voice, made on this phone from her words. Nothing of it is sent anywhere, " +
        "whatever \"Where a model may run\" is set to. The voice only turns her words into sound; it never chooses any. " +
        "The phone's own voice never speaks for her: switched off, or if it cannot load, she is silent, and the reason is shown under this switch."

/** Under the slider of her own voice's speed. */
internal const val VOICE_PACK_TITLE = "Expressive voice pack"
internal const val VOICE_PACK_TEXT =
    "Supertonic 3, about 145 MB, downloaded only when you tap: Japanese and English, with laughs and sighs, in a style " +
        "set toward her. Her own voice speaks whenever the pack is off, missing or fails."

internal const val OWN_VOICE_SPEED_NOTE =
    "1.0 is how her voice learned to speak; lower is slower. The phone voice's pitch and speed, under ElevenLabs, " +
        "are for what the app itself says, and for a line of hers only where her own voice cannot say it."

internal const val MAKES_PICTURES_SWITCH_TEXT =
    "Off unless you switch it on. A command of hers, or yours, can then make a new picture of her on Venice's Private tier, on your Venice key: " +
        "a new scene is drawn new in her look by the model you choose below (1 cent a picture on the default anime model) and then, unless you switch that off, " +
        "matched to two of her originals or masters (about 4 cents more); a small change to one picture she names is an edit of that picture (about 4 cents), and only of an original or a master, never of a picture a model made. " +
        "Every request says she is an adult woman of 19 with a grown face and an adult body; a new picture's request also tells the model to leave out anything childlike, teen or school (Venice's edits cannot carry that). " +
        "Every picture that comes back is age-checked by a Venice Private-tier vision model, and by her own model where it can see, before it is shown or kept: " +
        "one read as a child or a teen, or one the check cannot read, is thrown away unseen and only counted. " +
        "These models are hosted, not end to end encrypted: Venice can read what it is sent, and says it keeps none of it. " +
        "This is the one exception to \"Where a model may run\" when that is set to encrypted only; on \"only my own hardware\" no picture is made. " +
        "Your name is taken out of her words, and words that hold a number, an address or what her notes say about you are not sent at all. " +
        "The picture comes back to her pictures on this phone and shows in the chat. " +
        "It is shown to you for a yes first, unless your approval setting is YOLO or you gave her free rein."

/** Under the match switch: what it sends and what it costs. */
internal const val PICTURE_MATCH_TEXT =
    "Each new picture is sent once more with two of her originals or masters, never a picture a model made, so it is her face, hair, metal and outfit. About 4 cents more a picture; off, or with none, it is drawn from words alone."

internal const val PROMPT_CACHE_TITLE = "Venice keeps her own-time prompts cached longer"

/** Under it: which calls the switch changes, what it costs and what Venice then holds (his decision 7). */
internal const val PROMPT_CACHE_HINT =
    "Off unless you switch it on. Every call of hers to Venice that is not end to end encrypted is sent with a cache key " +
        "that changes every day and says nothing about you, so Venice can reuse what it already read of her prompt; Venice keeps that a few minutes. " +
        "On, her moments of her own and the steps of her outings, when they carry no picture and no sound, ask Venice to keep it longer, " +
        "up to about a day, so her next moment after a quiet spell costs less and starts sooner. " +
        "Venice then holds the whole prompt of each of those calls for that long: her card, the app's rules, her notebook, and whatever of you is in it: " +
        "what she remembers of you, your recent talk with her, what your phone did in the last day, what her ears overheard and, on an outing, the page she is on. " +
        "Her replies to you, any call with a picture or a sound in it, and her end to end encrypted model are never asked."

internal const val TRY_PICTURE_MODELS_TITLE = "Try picture models"
internal const val MAKE_REFERENCE_SHEETS_TITLE = "Make her reference sheets"

/** Under it: what a tap there makes, in a line. */
internal const val MAKE_REFERENCE_SHEETS_HINT =
    "Front, back and side, in a plain fitted base layer and in her outfit, made from her originals and masters. Age-checked, and derived until you approve each."
internal const val TRY_BRAIN_TITLE = "Try her brain"

/** Under it: what a try is, in a line. */
internal const val TRY_BRAIN_HINT =
    "Her real reply prompt to two to four models side by side, each on its own route, with time and price. Nothing of it is kept, and one tap makes a model hers."

internal const val TRY_PICTURE_MODELS_HINT =
    "One test picture of her per model you tick, side by side with what each cost. Not sexual, age-checked like any picture of her, and not kept."

/** The choices for the model of her new pictures, with prices. */
internal fun pictureModelChoices(): List<Pair<String, String>> = PictureModelsViewModel.newPictureChoices()

/** The choices for the model of small changes to her pictures, with prices. */
internal fun pictureEditModelChoices(): List<Pair<String, String>> = PictureModelsViewModel.changeChoices()

internal const val OWN_CHAT_NOT_READ =
    " With this chat in front nothing is read: the app does not read or capture its own screen."

/** Where the PERSONA card points for whether her model is sent pictures: the one switch of it. */
internal const val SEES_POINTER =
    "Whether her model is sent pictures (your screen, a picture you send, a picture of her) is set under " +
        "HER OWN SENSES: \"${SensesWording.SEES_TITLE}\"."

/** Under "Her model sees pictures" in HER OWN SENSES, while it is on and no picture reaches her as things are set. */
internal fun screenshotSwitchNote(config: LLMConfig): String? {
    if (!config.personaChatSeesImages || PersonaPresenceViewModel.imagesReachHerModel(config)) return null
    val why = when {
        RouteClassifier.personaRoute(config) == RoutePrivacy.ENCRYPTED -> "her replies are end to end encrypted, and that route carries text only"
        // Known not to see: the probe of her model found it blind, or Venice lists it as taking no pictures.
        com.opendroid.ai.core.life.eyes.SightProbe.brainBlind(config) ->
            "the model that writes her replies is known not to see (the probe of it under HER OWN SENSES, or Venice's list)"
        else -> "${personaReplyProvider(config)}, which writes her replies, is handed text only"
    }
    return "On, and it changes nothing as things are set: $why. She is not shown your screen or a picture of " +
        "her, and \"read my screen\" is answered by the app's own screen reader, when another app is in front." +
        OWN_CHAT_NOT_READ
}

/**
 * What the ElevenLabs key and voice are used for as things are set, worked out from the
 * rule that decides it line by line ([speaksThroughElevenLabs]). [hers] is whether she is
 * the one who talks: only then is there a line of hers to speak. [herOwnVoice] is whether
 * her own voice is on and in this build: her lines are then spoken by it on the phone
 * before any other voice is asked (TextToSpeechEngine), and only a line it cannot read
 * (another script) goes on to ElevenLabs or the phone's own voice.
 */
internal fun elevenLabsUse(config: LLMConfig, hers: Boolean, herOwnVoice: Boolean = false): String {
    val everything = speaksThroughElevenLabs(config, personaLine = false)
    val herLines = hers && speaksThroughElevenLabs(config, personaLine = true)
    if (hers && herOwnVoice) return elevenLabsBesideHerVoice(config, everything, herLines)
    val ownVoice = "Not in use: the phone's own voice says everything."
    return when {
        config.elevenLabsApiKey.isEmpty() ->
            "No key is set: the phone's own voice says everything, and nothing is sent to ElevenLabs."
        everything ->
            "In use for everything the phone says. Each line is sent to ElevenLabs as text, notifications " +
                "that are read out, results and approval prompts included."
        herLines ->
            "In use for her own lines only, which are sent to ElevenLabs as text. What the phone itself says " +
                "(notifications that are read out, results, approval prompts) is said by the phone's own " +
                "voice, because \"keep my details on this phone\" is on."
        config.routePolicy != RoutePolicy.ANY ->
            "$ownVoice Every line an ElevenLabs voice speaks is sent to ElevenLabs, so the key is used only " +
                "when \"Where a model may run\" under Privacy is \"$ROUTE_POLICY_ANY_LABEL\"."
        hers ->
            "$ownVoice While \"keep my details on this phone\" is on, ElevenLabs speaks only her own lines, and " +
                "only when her replies come from a plain hosted model. They come from a private route, where " +
                "she is given your details, so what she says stays on the phone as well."
        else ->
            "$ownVoice While \"keep my details on this phone\" is on, what the phone says can carry your " +
                "details and is not sent to ElevenLabs."
    }
}

/** [elevenLabsUse] while her own voice speaks her lines on the phone: nothing of hers goes, but a line it cannot read. */
private fun elevenLabsBesideHerVoice(config: LLMConfig, everything: Boolean, herLines: Boolean): String {
    val hersStay = "Her own voice says her lines on this phone, and they are not sent."
    return when {
        config.elevenLabsApiKey.isEmpty() ->
            "No key is set: her own voice says her lines on this phone, the phone's own voice says the rest, and " +
                "nothing is sent to ElevenLabs."
        everything ->
            "In use for what the phone itself says (notifications that are read out, results, approval prompts), " +
                "each sent to ElevenLabs as text. $hersStay Only a line her voice cannot read (another script) " +
                "goes to ElevenLabs."
        herLines ->
            "Not in use for her lines: $hersStay Only a line her voice cannot read (another script) is sent to " +
                "ElevenLabs as text. What the phone itself says is said by the phone's own voice, because \"keep my " +
                "details on this phone\" is on."
        else ->
            "Not in use: her own voice says her lines on this phone and the phone's own voice says the rest. Every " +
                "line an ElevenLabs voice speaks is sent to ElevenLabs" +
                if (config.routePolicy != RoutePolicy.ANY) {
                    ", so the key is used only when \"Where a model may run\" under Privacy is \"$ROUTE_POLICY_ANY_LABEL\"."
                } else {
                    ", and while \"keep my details on this phone\" is on, nothing the phone says goes there."
                }
    }
}

/** The line under the ElevenLabs fields: what they are used for as things are set. */
@Composable
fun ElevenLabsUseLine(config: LLMConfig, presence: PersonaPresenceViewModel = hiltViewModel()) {
    // Whether she is the one who talks: nothing is said until that is known.
    val hers = presence.active.collectAsState().value ?: return
    val context = LocalContext.current
    val bundled = remember(context) { com.opendroid.ai.core.voice.own.OwnVoice.isBundled(context) }
    Text(
        text = elevenLabsUse(config, hers, herOwnVoice = config.personaOwnVoice && bundled),
        fontSize = 10.sp,
        color = if (speaksThroughElevenLabs(config, personaLine = hers)) AccentCyan else TextSecondary
    )
}

/** Persona on/off, which provider writes her replies, her own time and wake phrases. */
@Composable
fun PersonaSettingsCard(
    config: LLMConfig,
    viewModel: SettingsViewModel,
    providers: List<String>,
    onOpenPictures: () -> Unit = {},
    onTryPictureModels: () -> Unit = {},
    onTryBrain: () -> Unit = {},
    onMakeReferenceSheets: () -> Unit = {},
    presence: PersonaPresenceViewModel = hiltViewModel()
) {
    var providerMenuOpen by remember { mutableStateOf(false) }
    // Whether she is the one who talks, and what there is to say about her card.
    val personaActive by presence.active.collectAsState()
    val card by presence.card.collectAsState()
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, BorderColor, RoundedCornerShape(12.dp)),
        colors = CardDefaults.cardColors(containerColor = CardBackground)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(
                text = "PERSONA",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = AccentCyan
            )
            // Until the card has been looked for, nothing below is shown: a build without
            // one must not open with her switch and her settings.
            val cardState = card ?: return@Column
            if (!cardState.present) {
                // A build without a card runs as the stock app: none of the settings below would do anything, so they are not offered.
                Text(
                    text = "This build has no character card, so the app runs as stock OpenDroid and there is nothing to set here.",
                    fontSize = 12.sp,
                    color = TextSecondary
                )
                WakePhrasesField(config, viewModel, personaActive = false)
                return@Column
            }
            SettingSwitchRow(
                title = "Yume",
                description = "She lives in this phone and talks with you as herself. What the phone itself does and says (a plan to approve, what came of a command) is the phone's, in its own voice, kept word for word.",
                checked = config.personaEnabled,
                onCheckedChange = viewModel::updatePersonaEnabled
            )
            // That no line in her voice is fixed.
            Text(text = FIXED_LINES_NOTE, fontSize = 10.sp, color = TextSecondary)

            // Her card is read-only (1.0.22): it can be read in the Mind tab and nobody rewrites it. She changes only by living.
            Text(text = CARD_READ_ONLY_NOTE, fontSize = 10.sp, color = TextSecondary)

            PersonaPicturesRow(onOpenPictures)

            // A context size for small models, not a steer on her: the refusal card sends him here.
            SettingChoiceRow(
                label = "How much of her files goes into a reply",
                options = PersonaLibraryBudget.STEPS,
                selected = config.personaLibraryChars,
                onSelect = viewModel::updatePersonaLibraryChars
            )
            Text(
                text = "All of her files are stored in the app. The card is in every reply; the pages that fit what you two are talking about are picked on this phone and added, up to this much.",
                fontSize = 10.sp,
                color = TextSecondary
            )

            Box(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = config.personaChatProvider.ifBlank { SAME_AS_MAIN },
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("Provider for her replies", fontSize = 12.sp) },
                    singleLine = true,
                    trailingIcon = {
                        Icon(
                            imageVector = Icons.Default.ArrowDropDown,
                            contentDescription = "Choose the provider for her replies",
                            tint = TextPrimary,
                            modifier = Modifier.clickable { providerMenuOpen = true }
                        )
                    },
                    colors = fieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                DropdownMenu(expanded = providerMenuOpen, onDismissRequest = { providerMenuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(SAME_AS_MAIN) },
                        onClick = {
                            viewModel.updatePersonaChatProvider("")
                            providerMenuOpen = false
                        }
                    )
                    providers.forEach { name ->
                        DropdownMenuItem(
                            text = { Text(name) },
                            onClick = {
                                viewModel.updatePersonaChatProvider(name)
                                providerMenuOpen = false
                            }
                        )
                    }
                }
            }
            moderationNotice(config)?.let { notice ->
                Text(text = notice, fontSize = 11.sp, color = AccentCyan)
            }
            onDeviceReplyNotice(config, cardState.cardTokens)?.let { notice ->
                Text(text = notice, fontSize = 11.sp, color = AccentCyan)
            }
            Text(
                text = "The main provider plans device actions. A different one here writes only her chat replies, with that provider's own key and model: select it above once to set those, then switch back.",
                fontSize = 10.sp,
                color = TextSecondary
            )

            OutlinedTextField(
                value = config.personaChatModel,
                onValueChange = viewModel::updatePersonaChatModel,
                label = { Text("Model for her replies (optional)", fontSize = 12.sp) },
                singleLine = true,
                colors = fieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = config.personaChatExtraBody,
                onValueChange = viewModel::updatePersonaChatExtraBody,
                label = { Text("Extra request options for her replies (JSON, optional)", fontSize = 12.sp) },
                isError = !OpenAiCompatExtras.isValidExtraBody(config.personaChatExtraBody),
                minLines = 1,
                maxLines = 4,
                colors = fieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = "Leave both empty to use one model for everything. Fill in a model id to have a second model, on the same provider and key, write only her replies; its options are laid over the provider's for those replies. $E2EE_MODEL_HINT",
                fontSize = 10.sp,
                color = TextSecondary
            )
            // Shown once something is typed: what of it is really sent.
            if (config.personaChatExtraBody.isNotBlank()) {
                Text(text = replyOptionsNote(config), fontSize = 10.sp, color = AccentCyan)
            }
            // His decision 7: off until he chooses it.
            SettingSwitchRow(
                title = PROMPT_CACHE_TITLE,
                description = PROMPT_CACHE_HINT,
                checked = config.personaPromptCacheExtended,
                onCheckedChange = viewModel::updatePersonaPromptCacheExtended
            )
            // His tap only: her reply prompt to the models he picks, side by side.
            ActionRow(title = TRY_BRAIN_TITLE, description = TRY_BRAIN_HINT, action = "TRY", onOpen = onTryBrain)

            // Whether her model is sent pictures has one switch, under HER OWN SENSES.
            Text(text = SEES_POINTER, fontSize = 10.sp, color = TextSecondary)
            SettingSwitchRow(
                title = "Let her use the phone herself",
                description = "A reply of hers can end in a command of her own: open an app, play something, set an alarm, change a setting, write to someone, look something up. It is her act, started by her.",
                checked = config.personaActionsEnabled,
                onCheckedChange = viewModel::updatePersonaActions
            )
            SettingSwitchRow(
                title = "She can make pictures of herself",
                description = MAKES_PICTURES_SWITCH_TEXT,
                checked = config.personaMakesPictures,
                onCheckedChange = viewModel::updatePersonaMakesPictures
            )
            if (config.personaMakesPictures) {
                SettingChoiceRow(
                    label = "Model for her new pictures",
                    options = pictureModelChoices(),
                    selected = PictureModelsViewModel.newPictureModelOf(config),
                    onSelect = viewModel::updatePersonaPictureModel
                )
                SettingChoiceRow(
                    label = "Model for small changes to a picture",
                    options = pictureEditModelChoices(),
                    selected = PictureModelsViewModel.changeModelOf(config),
                    onSelect = viewModel::updatePersonaPictureEditModel
                )
                SettingSwitchRow(
                    title = "Match new pictures to hers",
                    description = PICTURE_MATCH_TEXT,
                    checked = config.personaPictureMatch,
                    onCheckedChange = viewModel::updatePersonaPictureMatch
                )
                ActionRow(title = TRY_PICTURE_MODELS_TITLE, description = TRY_PICTURE_MODELS_HINT, action = "TRY", onOpen = onTryPictureModels)
                ActionRow(title = MAKE_REFERENCE_SHEETS_TITLE, description = MAKE_REFERENCE_SHEETS_HINT, action = "MAKE", onOpen = onMakeReferenceSheets)
            }
            SettingSwitchRow(
                title = OWN_VOICE_TITLE,
                description = OWN_VOICE_TEXT,
                checked = config.personaOwnVoice,
                onCheckedChange = viewModel::updatePersonaOwnVoice
            )
            val voiceProblem by com.opendroid.ai.core.voice.own.VoiceHealth.problem.collectAsState()
            val silent = if (!config.personaOwnVoice) com.opendroid.ai.core.voice.own.VoiceHealth.SWITCHED_OFF else voiceProblem
            silent?.let { Text(text = "Silent now: $it.", fontSize = 11.sp, color = AccentCyan) }
            if (config.personaOwnVoice) {
                SpeechSlider(
                    label = "Her voice speed",
                    value = SpeechTuning.herVoiceSpeed(config),
                    onChange = viewModel::updatePersonaOwnVoiceSpeed
                )
                Text(text = OWN_VOICE_SPEED_NOTE, fontSize = 10.sp, color = TextSecondary)
                VoicePackRows(config, viewModel)
            }
            if (config.personaActionsEnabled) {
                SettingChoiceRow(
                    label = REIN_LABEL,
                    options = REIN_CHOICES,
                    selected = config.personaRein,
                    onSelect = viewModel::updatePersonaRein
                )
                Text(
                    text = reinHint(config.personaRein),
                    fontSize = 10.sp,
                    color = if (config.personaRein == PersonaRein.EVERYTHING) AccentCyan else TextSecondary
                )
            }
            SettingSwitchRow(
                title = OWN_TIME_TITLE,
                description = OWN_TIME_HINT,
                checked = config.personaCheckInsEnabled,
                onCheckedChange = viewModel::updatePersonaCheckIns
            )
            if (config.personaCheckInsEnabled) {
                Text(
                    text = ownTimeActsLine(config.personaActionsEnabled, config.personaRein),
                    fontSize = 10.sp,
                    color = TextSecondary
                )
                Text(text = OWN_TIME_SLEEP_HINT, fontSize = 10.sp, color = TextSecondary)
                SettingSwitchRow(
                    title = "Show her words in the notification",
                    description = OWN_TIME_WORDS_HINT,
                    checked = config.checkInShowsText,
                    onCheckedChange = viewModel::updateCheckInShowsText
                )
            }

            // Which phrases an empty field stands for depends on who talks: shown once that is known.
            personaActive?.let { WakePhrasesField(config, viewModel, personaActive = it) }
        }
    }
}

// ── Her own life (OWN_LIFE_PLAN). Each sentence below says what the code does; a test holds them against it.

internal const val OWN_LIFE_TITLE = "Her own life"

/** What the switch is, what it lets her do, what ends an outing and what of it reaches him. */
internal const val OWN_LIFE_HINT =
    "With this on, a moment of her own can send her off on an outing of her own: she reads Wikipedia, a page " +
        "by its link, or the news from her feeds, in her own space, and goes on your phone, in your apps, where you lend her your screen (below). An outing runs by " +
        "itself in the app's service, one model call to the model her replies come from for each step, until she " +
        "is done, its minutes or steps run out, you press Stop (on the notification or her Yume tile in quick " +
        "settings), she lies down to sleep, or the calls on her own run low. When you write or talk to her while she is out, " +
        "it reaches her as it comes and her outing goes on: whether she comes back is hers. Only one line to you per outing reaches " +
        "the chat. She also keeps a list of things she wonders about. A search or a link that would carry your " +
        "name, other details of yours or, where the app may read your contacts, a contact's name or number is not sent. Nothing of this runs unless her own time is on."

/** Under the switch while her own time is off: the switch alone does nothing. */
internal const val OWN_LIFE_NEEDS_OWN_TIME = "Her own time is off, so nothing of her own life runs until it is on."

/** What his number of calls on her own counts and what it holds back. */
internal const val OWN_LIFE_CALLS_HINT =
    "Every model call she makes on her own counts: her moments, her outings, the commands she starts from her " +
        "own time and the pictures her eyes look at. Her sleep pass and her notebook are counted and priced but not held against it. Her replies to " +
        "you and your own commands never count. An outing starts only while 20 are left and takes a step only " +
        "while 10 are left; with none left, her next moment waits until a call drops out of the 24 hours. The " +
        "card screen shows the count and an estimated price."

/** What asking first does, either way. */
internal const val LEND_TITLE = "Lend her your screen"

/** What lending her the screen is: his own apps, what she does there, when it may start, what ends it and what is kept. */
internal val LEND_HINT =
    "With this on, a moment of hers, or a line of hers while you talk, may take your screen for one of your apps (TikTok, YouTube, " +
        "Instagram, X, any app on your phone): it opens on your unlocked screen and she scrolls, taps, opens posts and comments, " +
        "searches, watches and types, moving like a person. It is your app and your account, so what she does there is done as you: " +
        "her searches and the videos and posts she opens show in that app's history and can change what it recommends to you. " +
        "A permission, an install, your screen lock and wiping or uninstalling something stay yours. It starts only " +
        "while your phone is unlocked and not in a call, and ends when you press Stop, lock the phone, or a call comes: " +
        "your screen goes back to what you had. Your finger on the screen and your words to her do not end it. The sound is off while she is on it. " +
        "Her log and the phone's record show what she opened and searched. It needs the Yume accessibility service to be on (see Her hands, above)."

internal const val OUTINGS_ASK_TITLE = "Ask me before each outing"
internal val OUTINGS_ASK_HINT =
    "Off: an outing starts right after the moment she wrote it in. On: you get a notification first, with Let " +
        "her and Not now, one per outing and none per step; her words are not in it. Unanswered after " +
        "${com.opendroid.ai.core.life.OutingHost.ASK_WAITS_MILLIS / 60_000} minutes, it does not start. Either " +
        "way she is told at her next moment when an outing of hers did not start."

internal const val READS_TITLE = "She reads"
internal const val READS_HINT =
    "Wikipedia, a page by its https link, and the headlines of her feeds, with a glance at her feeds before each " +
        "of her moments that costs no model call. Off: she does not read Wikipedia, pages or her feeds; camera looks and " +
        "time on your screen keep their own switches. Pages are " +
        "fetched by the app over https only, with no cookies and with nothing about you in the request. A page she " +
        "opens honours its site's robots.txt; Wikipedia's own interface and her feeds are read the way a feed " +
        "reader reads them. What she reads goes into her prompt to the model her replies come from."

internal const val SEARCH_TITLE = "Venice web search"

/** What Venice web search is for her, what goes out and what it costs. */
internal const val SEARCH_HINT =
    "Off: a search of hers goes to Wikipedia only. On: it goes to Venice web search as well (Brave, which keeps " +
        "no record of it), for about \$0.01 a search on your Venice key or her own-time key. Only her search words " +
        "go, after the same check for anything about you; it is not end-to-end encrypted, so Venice sees the words. " +
        "The results are a list she can open like any link."

/** Over her feeds. */
internal const val FEEDS_HINT =
    "Her feeds are the same on every phone, so nothing about you goes out with them. Take away any; she can " +
        "follow a site's own feed herself on an outing (12 at most), and you can add YouTube channels: she sees " +
        "their new videos as headlines."

/** Her own-time key: what it is used for, where it goes, and what stands behind it. */
internal const val OWN_TIME_KEY_LABEL = "Her own-time key (Venice, optional)"
internal const val OWN_TIME_KEY_HINT =
    "A Venice key of its own for her calls on her own that go to Venice: her moments, her outings, the commands " +
        "she starts from her own time, her eyes, and the pictures of herself she makes in her own time. It is sent " +
        "to api.venice.ai only, never with your own calls, and kept encrypted on the phone like your keys. Empty: " +
        "your Venice key is used. Make it an inference key with a daily spending limit on Venice: that limit is the " +
        "hard stop on what her own life can cost there."

internal const val EYES_TITLE = "Her eyes"

/**
 * What her eyes are, what goes out, what it costs and what kid protection does with them, as
 * pictures go now: to her own model where it sees them ([brainSees], HerSight.brainSees), else
 * to the describer.
 */
internal fun eyesHint(brainSees: Boolean): String = if (brainSees) {
    "On an outing she can look at a picture in front of her: a page's lead picture, a search result's or a " +
        "headline's picture. As things are set her own model sees it: that one picture, scaled down and without its " +
        "metadata, goes to her model on Venice's Private tier inside her prompt, with her card, her notes and what she " +
        "knows of you, and it is not end-to-end encrypted. Her model first looks only for ages; a picture with a child " +
        "or a teen in it is withheld from her, and she is told only that it was a kid's. That check is one call on her " +
        "own, counted against your number. The picture is never stored on the phone."
} else {
    "On an outing she can have a picture in front of her described: a page's lead picture, a search result's or a " +
        "headline's picture. That one picture, scaled down and without its metadata, goes with one fixed instruction " +
        "and nothing else to a vision model on Venice's Private tier, not end-to-end encrypted, which writes words about it for her. Her chat " +
        "model gets only the words. Each picture is one call on her own, counted against your number. The picture is " +
        "never stored on the phone. A picture the describer sees a child or a teen in marks what it belongs to as a " +
        "kid's, and she is not shown the describer's words about it."
}

/** The consent sheet, shown the first time her eyes are switched on, and again once her own model sees. */
internal const val EYES_CONSENT_TITLE = "Pictures go to Venice unencrypted"

/** What the consent sheet says, for where pictures go now ([eyesHint]). */
internal fun eyesConsentText(brainSees: Boolean): String = if (brainSees) {
    "Her own model sees each picture she looks at: it goes to Venice, to her model on Venice's Private tier. This " +
        "is not end-to-end encrypted: Venice's servers can see the picture while her model looks at it. On the " +
        "Private tier Venice says it keeps neither the picture nor the words. The picture goes inside her prompt, " +
        "with all that her replies on that model carry: her card, her notes and what she knows of you. Before she " +
        "sees it her model checks it for ages, and a picture with a child or a teen in it is withheld from her. The " +
        "calls go on your Venice key, or on her own-time key if you set one."
} else {
    "Her eyes send each picture she looks at to Venice, to a vision model on Venice's Private tier. This is not " +
        "end-to-end encrypted: Venice's servers can see the picture while the model describes it. On the Private " +
        "tier Venice says it keeps neither the picture nor the words. With the picture goes one fixed instruction, " +
        "and nothing else: not her card, not her notes, nothing about you. Her chat stays on her encrypted model, " +
        "which gets only the describer's words. The calls go on your Venice key, or on her own-time key if you set one."
}

/** Under her eyes' switch, while it is on with a consent given for the describer alone and her own model now sees. */
internal const val EYES_CONSENT_AGAIN =
    "Her own model sees pictures now, which you have not said yes to: her eyes are shut until you read where they go and say yes again."

/** Under the model choice while her own model sees: the describer is not used then. */
internal const val EYES_MODEL_UNUSED =
    "As things are set her own model sees the pictures, so this model is not used. It is used only while her own model does not see."

/** What he is told under the model choice. */
internal const val EYES_MODEL_HINT =
    "Only Private-tier vision models: when you choose one, Venice's list of models is asked whether it is one, and " +
        "without an answer this build's own list decides. Models whose ids start with claude-, openai- or gemini- are " +
        "of Venice's Anonymized tier and never her eyes."

internal const val CAMERA_TITLE = "Camera looks"

/** What a camera look is, when it runs, what ends it, what goes out and what is kept, as pictures go now ([eyesHint]). */
internal fun cameraHint(brainSees: Boolean): String =
    "With this on, a moment of her own can have one look through the phone's camera. Only while your screen is on " +
        "and unlocked, so you see Android's camera light; not during a call, not while you are writing or talking to her, and not " +
        "with the battery under 20%. When you write or talk to her, a call comes in or the screen goes off, the look is called " +
        "off. The one frame stays in the phone's memory, goes to her eyes as above and is dropped: it is never stored. " +
        "A frame too dark to see anything is not sent. " +
        (if (brainSees) {
            "She sees it herself at once, in a moment of looking, once her model has checked it for ages: one more call " +
                "on her own. A frame with a child or a teen in it is withheld from her. "
        } else {
            "She gets the describer's words at once, in a moment of looking: one more call on her own. A frame with a " +
                "child or a teen in it is not described to her. "
        }) +
        "Folded, the phone's only working camera faces you, so it is used only with front and back. After the phone " +
        "restarts, the camera waits until you tap Eyes and ears on the app's notification."

/** The choices of cameras for her looks. */
internal val CAMERA_WHICH_CHOICES: List<Pair<CameraWhich, String>> = listOf(
    CameraWhich.BACK_ONLY to "Back only (it faces away from you)",
    CameraWhich.FRONT_AND_BACK to "Front and back (the front faces you)"
)

internal const val CAMERA_TELL_TITLE = "Tell me each time"
internal const val CAMERA_TELL_HINT =
    "A silent notification each time the camera is used for a look, naming the camera (\"The camera was used for a look (back camera)\"), gone " +
        "after a minute. Nothing of what was seen is in it."

/** The choices for camera looks in any 24 hours, with [chosen] added when it is not among them. */
internal fun cameraPerDayChoices(chosen: Int): List<Pair<Int, String>> =
    (CameraBounds.PER_DAY_STEPS + chosen.coerceAtLeast(0)).distinct().sorted().map { it to if (it == 1) "1 look" else "$it looks" }

/** The choices for her eyes' model: his three, and the saved one where it is none of them. */
internal fun eyesModelChoices(chosen: String): List<Pair<String, String>> =
    (EyesModels.CHOICES + chosen.trim().lowercase()).filter { it.isNotBlank() }.distinct()
        .map { it to if (it == EyesModels.DEFAULT) "$it (default)" else it }

/** The choices for pictures in any 24 hours, with [chosen] added when it is not among them. */
internal fun eyesPerDayChoices(chosen: Int): List<Pair<Int, String>> =
    (EyesBounds.PER_DAY_STEPS + chosen.coerceAtLeast(0)).distinct().sorted().map { it to "$it pictures" }

/** The choices for pictures on one outing, with [chosen] added when it is not among them. */
internal fun eyesPerOutingChoices(chosen: Int): List<Pair<Int, String>> =
    (EyesBounds.PER_OUTING_STEPS + chosen.coerceAtLeast(0)).distinct().sorted().map { it to "$it pictures" }

/** The choices for his number of calls, with [chosen] added when it is not among them. */
internal fun ownCallsChoices(chosen: Int): List<Pair<Int, String>> =
    (OwnLifeBounds.CALLS_PER_DAY_STEPS + chosen.coerceAtLeast(1)).distinct().sorted().map { it to "$it" }

/** The choices for an outing's length, with [chosen] added when it is not among them. */
internal fun outingMinutesChoices(chosen: Int): List<Pair<Int, String>> =
    (OwnLifeBounds.OUTING_MINUTES_STEPS + chosen.coerceAtLeast(1)).distinct().sorted().map { it to minutesLabel(it) }

/** The choices for an outing's steps, with [chosen] added when it is not among them. */
internal fun outingStepsChoices(chosen: Int): List<Pair<Int, String>> =
    (OwnLifeBounds.OUTING_STEPS_STEPS + chosen.coerceAtLeast(1)).distinct().sorted().map { it to "$it steps" }

/**
 * The card "HER OWN LIFE": his switch for her own life, his number of calls on her own,
 * the length and steps of an outing, whether he is asked first, her reading, and her
 * feeds. Shown only where she has a card.
 */
@Composable
fun HerOwnLifeCard(
    config: LLMConfig,
    viewModel: SettingsViewModel,
    presence: PersonaPresenceViewModel = hiltViewModel(),
    feeds: OwnLifeViewModel = hiltViewModel()
) {
    val card by presence.card.collectAsState()
    // Until the card has been looked for nothing is shown, and a build without one has no life of hers to set.
    val cardState = card ?: return
    if (!cardState.present) return
    LaunchedEffect(Unit) { feeds.loadFollowed() }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, BorderColor, RoundedCornerShape(12.dp)),
        colors = CardDefaults.cardColors(containerColor = CardBackground)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(
                text = "HER OWN LIFE",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = AccentCyan
            )
            SettingSwitchRow(
                title = OWN_LIFE_TITLE,
                description = OWN_LIFE_HINT,
                checked = config.personaOwnLife,
                onCheckedChange = viewModel::updatePersonaOwnLife
            )
            if (!config.personaOwnLife) return@Column
            if (!config.personaCheckInsEnabled || config.personaOwnTimeMaxPerDay <= 0) {
                Text(text = OWN_LIFE_NEEDS_OWN_TIME, fontSize = 11.sp, color = AccentCyan)
                if (!config.personaCheckInsEnabled) {
                    TextButton(onClick = { viewModel.updatePersonaCheckIns(true) }) { Text(OWN_TIME_SWITCH_ON_BUTTON) }
                }
            }
            HerHandsStatus(config)
            SettingChoiceRow(
                label = "Model calls on her own in any 24 hours",
                options = ownCallsChoices(config.personaOwnCallsPerDay),
                selected = config.personaOwnCallsPerDay.coerceAtLeast(1),
                onSelect = viewModel::updatePersonaOwnCallsPerDay
            )
            Text(text = OWN_LIFE_CALLS_HINT, fontSize = 10.sp, color = TextSecondary)
            OutlinedTextField(
                value = config.personaOwnTimeKey,
                onValueChange = viewModel::updatePersonaOwnTimeKey,
                label = { Text(OWN_TIME_KEY_LABEL, fontSize = 12.sp) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                colors = fieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Text(text = OWN_TIME_KEY_HINT, fontSize = 10.sp, color = TextSecondary)
            SettingChoiceRow(
                label = "Longest outing",
                options = outingMinutesChoices(config.personaOutingMaxMinutes),
                selected = config.personaOutingMaxMinutes.coerceAtLeast(1),
                onSelect = viewModel::updatePersonaOutingMaxMinutes
            )
            SettingChoiceRow(
                label = "Most steps of one outing",
                options = outingStepsChoices(config.personaOutingMaxSteps),
                selected = config.personaOutingMaxSteps.coerceAtLeast(1),
                onSelect = viewModel::updatePersonaOutingMaxSteps
            )
            // 1.0.17: no "ask me first" switch: what she starts does not wait for his yes. His Stop ends it.
            SettingSwitchRow(
                title = LEND_TITLE,
                description = LEND_HINT,
                checked = config.personaLendScreen,
                onCheckedChange = viewModel::updatePersonaLendScreen
            )
            SettingSwitchRow(
                title = READS_TITLE,
                description = READS_HINT,
                checked = config.personaReads,
                onCheckedChange = viewModel::updatePersonaReads
            )
            if (config.personaReads) {
                SettingSwitchRow(
                    title = SEARCH_TITLE,
                    description = SEARCH_HINT,
                    checked = config.personaSearch == com.opendroid.ai.data.models.PersonaSearch.VENICE,
                    onCheckedChange = viewModel::updatePersonaVeniceSearch
                )
                HerFeedsList(config, viewModel, feeds)
            }
            HerEyesSettings(config, viewModel, feeds)
            HerEarsSettings(config, viewModel)
        }
    }
}

/**
 * Her eyes: the switch, with the consent sheet the first time it is switched on; why the
 * app stopped them, where it did; and while they are on, the model (checked when it is
 * chosen), the pictures a day and the pictures an outing.
 */
@Composable
private fun HerEyesSettings(config: LLMConfig, viewModel: SettingsViewModel, life: OwnLifeViewModel) {
    var asking by remember { mutableStateOf(false) }
    val brainSees = HerEyes.brainSees(config)
    SettingSwitchRow(
        title = EYES_TITLE,
        description = eyesHint(brainSees),
        checked = config.personaEyes,
        onCheckedChange = { on -> if (on && !HerEyes.consentCovers(config, brainSees)) asking = true else viewModel.updatePersonaEyes(on) }
    )
    if (config.personaEyesStoppedWhy.isNotBlank()) {
        Text(text = config.personaEyesStoppedWhy, fontSize = 11.sp, color = AccentCyan)
    }
    if (config.personaEyes && !HerEyes.consentCovers(config, brainSees)) {
        Text(text = EYES_CONSENT_AGAIN, fontSize = 11.sp, color = AccentCyan)
        TextButton(onClick = { asking = true }) { Text("Read where they go") }
    }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(EYES_CONSENT_TITLE) },
            text = { Text(eyesConsentText(brainSees)) },
            confirmButton = {
                TextButton(onClick = {
                    asking = false
                    viewModel.acceptPersonaEyesConsent()
                }) { Text("Switch them on") }
            },
            dismissButton = { TextButton(onClick = { asking = false }) { Text("Not now") } }
        )
    }
    if (!config.personaEyes) return
    SettingChoiceRow(
        label = "Model her eyes use",
        options = eyesModelChoices(config.personaEyesModel),
        selected = HerEyes.modelOf(config),
        onSelect = { id -> life.chooseEyesModel(config, id, viewModel::updatePersonaEyesModel) }
    )
    Text(
        text = life.eyesStatus.ifEmpty { EYES_MODEL_HINT },
        fontSize = 10.sp,
        color = if (life.eyesStatus.isEmpty()) TextSecondary else AccentCyan
    )
    if (brainSees) Text(text = EYES_MODEL_UNUSED, fontSize = 10.sp, color = AccentCyan)
    SettingChoiceRow(
        label = "Pictures described in any 24 hours",
        options = eyesPerDayChoices(config.personaEyesPerDay),
        selected = config.personaEyesPerDay.coerceAtLeast(0),
        onSelect = viewModel::updatePersonaEyesPerDay
    )
    SettingChoiceRow(
        label = "Pictures on one outing",
        options = eyesPerOutingChoices(config.personaEyesPerOuting),
        selected = config.personaEyesPerOuting.coerceAtLeast(0),
        onSelect = viewModel::updatePersonaEyesPerOuting
    )
    HerCameraSettings(config, viewModel, brainSees)
}

/**
 * Her camera looks, while her eyes are on: the switch, and while it is on which cameras, the
 * looks a day and whether he is told each time.
 */
@Composable
private fun HerCameraSettings(config: LLMConfig, viewModel: SettingsViewModel, brainSees: Boolean) {
    SettingSwitchRow(
        title = CAMERA_TITLE,
        description = cameraHint(brainSees),
        checked = config.personaCameraLooks,
        onCheckedChange = viewModel::updatePersonaCameraLooks
    )
    if (!config.personaCameraLooks) return
    SettingChoiceRow(
        label = "Which cameras",
        options = CAMERA_WHICH_CHOICES,
        selected = config.personaCameraWhich,
        onSelect = viewModel::updatePersonaCameraWhich
    )
    SettingChoiceRow(
        label = "Camera looks in any 24 hours",
        options = cameraPerDayChoices(config.personaCameraPerDay),
        selected = config.personaCameraPerDay.coerceAtLeast(0),
        onSelect = viewModel::updatePersonaCameraPerDay
    )
    SettingSwitchRow(
        title = CAMERA_TELL_TITLE,
        description = CAMERA_TELL_HINT,
        checked = config.personaCameraTellMe,
        onCheckedChange = viewModel::updatePersonaCameraTellMe
    )
}

internal const val EARS_TITLE = "Her ears"

/** What her ears are, when they are open, what becomes of what she hears, and what is kept. */
internal const val EARS_HINT =
    "With this on, the phone's microphone is open for her while she is awake, and Android shows its microphone dot. " +
        "Speech is turned into words on this phone only, by models you download once; the sound never leaves the phone. " +
        "What is said to her (her name, within 30 s after she spoke, or while her chat is open) is a message to her, as " +
        "if you had used the microphone button, and she is told how it sounded. Talking over her stops her. Once your " +
        "voice is enrolled she also overhears your voice when it is not said to her: kept in memory only and told to her " +
        "once, in her next reply or moment. Other voices are only counted. Nothing she hears is stored, and her log keeps " +
        "counts only. Her ears close when she sleeps, and pause during a call, under 20% battery or when the phone is too " +
        "hot. After the phone restarts they wait until you tap Eyes and ears on the app's notification."

internal const val EARS_CHARGING_TITLE = "Only while charging"
internal const val EARS_CHARGING_HINT = "Listening all day costs battery. With this on her ears are open only while the phone charges."

internal const val EARS_OTHERS_TITLE = "Others may talk to her"
internal const val EARS_OTHERS_HINT =
    "Off: another voice than yours is only counted, even when it says her name, and its words are not written down. " +
        "On: what another voice says to her reaches her as talk, marked as not yours. It is never a command for the " +
        "phone and never your answer to a question or a plan. Its words are in her mind for the moment only: they " +
        "are not kept in the chat. This needs your voice enrolled; before that every voice is taken for yours."

internal const val EARS_EARBUD_MIC_TITLE = "Hear me through my earbuds' microphone"
internal const val EARS_EARBUD_MIC_HINT =
    "For Bluetooth earbuds. Off (best for her voice): the phone's own microphone hears you, so keep the phone near you; " +
        "her voice is in your ears, so you can still talk over each other. On: the earbuds' microphone hears you wherever " +
        "the phone is, but Bluetooth then switches to its phone-call link while her ears are open, which makes her voice " +
        "in your ears sound like a phone call (narrow and flat) and pauses or flattens your music. Wired earphones need " +
        "neither: their microphone just works."

internal const val EARS_ENROL_TITLE = "Your voice"
internal const val EARS_ENROLLED = "Enrolled. Your voice is told from others by a voiceprint sealed on this phone; nothing you read was kept."
internal const val EARS_NOT_ENROLLED =
    "Not enrolled. Until it is, every voice that talks to her is taken for yours, and she overhears nothing. You read " +
        "three sentences (about 20 s); only the voiceprint made of them is kept, sealed on this phone."

/** The recognisers her ears can use. */
internal val EARS_MODEL_CHOICES: List<Pair<String, String>> =
    com.opendroid.ai.core.life.ears.EarsModels.Recognizer.entries.map { it.name to it.label }

/** Where the download of her ears' models stands, in a line. */
internal fun earsModelLine(status: com.opendroid.ai.core.life.ears.EarsModelStore.Status?): String {
    if (status == null) return "Looking at the models on the phone."
    val mb = { bytes: Long -> (bytes + 500_000) / 1_000_000 }
    return when {
        status.ready -> "The models are on the phone. Speech is turned into words here, and nowhere else."
        status.downloading -> "Downloading: ${mb(status.doneBytes)} of ${mb(status.totalBytes)} MB."
        status.waiting -> "Waiting for an unmetered Wi-Fi (or for free space) to download ${mb(status.totalBytes)} MB. Tap below to use mobile data instead."
        status.failed != null -> "The download stopped: ${status.failed}"
        else -> "Not on the phone yet: ${mb(status.totalBytes)} MB, over Wi-Fi only, from the speech models' own release page."
    }
}

/**
 * Her ears, while her own life is on: the switch, and while it is on the recogniser and its
 * models, charging only, his voice, and whether others may talk to her.
 */
@Composable
private fun HerEarsSettings(
    config: LLMConfig,
    viewModel: SettingsViewModel,
    ears: com.opendroid.ai.ui.viewmodel.EarsViewModel = hiltViewModel()
) {
    SettingSwitchRow(
        title = EARS_TITLE,
        description = EARS_HINT,
        checked = config.personaOpenMic,
        onCheckedChange = viewModel::updatePersonaOpenMic
    )
    if (!config.personaOpenMic) return
    val recognizer = com.opendroid.ai.core.life.ears.EarsModels.Recognizer.of(config.personaEarsModel)
    LaunchedEffect(recognizer) {
        ears.watch(recognizer)
        ears.loadEnrolled()
    }
    SettingChoiceRow(
        label = "How her ears turn speech into words",
        options = EARS_MODEL_CHOICES,
        selected = recognizer.name,
        onSelect = viewModel::updatePersonaEarsModel
    )
    val status = ears.modelStatus
    FeedRow(
        name = "Models for her ears",
        note = earsModelLine(status),
        action = when {
            status?.ready == true -> "DELETE"
            status?.downloading == true || status?.waiting == true -> "CANCEL"
            else -> "DOWNLOAD"
        },
        onAction = {
            when {
                status?.ready == true -> ears.deleteModels()
                status?.downloading == true || status?.waiting == true -> ears.cancelDownload()
                else -> ears.download(recognizer)
            }
        }
    )
    if (status?.waiting == true) {
        Text(
            text = "USE MOBILE DATA INSTEAD",
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            color = AccentCyan,
            modifier = Modifier.clickable { ears.downloadAnyNetwork(recognizer) }
        )
    }
    SettingSwitchRow(
        title = EARS_CHARGING_TITLE,
        description = EARS_CHARGING_HINT,
        checked = config.personaOpenMicOnlyCharging,
        onCheckedChange = viewModel::updatePersonaOpenMicOnlyCharging
    )
    SceneConsentRow(config, viewModel)
    TelemetryRow(config, viewModel)
    val enrolled = ears.enrolled
    FeedRow(
        name = EARS_ENROL_TITLE,
        note = if (enrolled == true) EARS_ENROLLED else EARS_NOT_ENROLLED,
        action = if (enrolled == true) "ENROL AGAIN" else "ENROL",
        onAction = ears::startEnrolment
    )
    if (enrolled == true) {
        Text(
            text = "FORGET MY VOICE",
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            color = AccentCyan,
            modifier = Modifier.clickable(onClick = ears::forgetVoice)
        )
    }
    SettingSwitchRow(
        title = EARS_OTHERS_TITLE,
        description = EARS_OTHERS_HINT,
        checked = config.personaEarsOthersMayTalk,
        onCheckedChange = viewModel::updatePersonaEarsOthersMayTalk
    )
    SettingSwitchRow(
        title = EARS_EARBUD_MIC_TITLE,
        description = EARS_EARBUD_MIC_HINT,
        checked = config.personaEarsEarbudMic,
        onCheckedChange = viewModel::updatePersonaEarsEarbudMic
    )
    if (ears.notice.isNotEmpty()) Text(text = ears.notice, fontSize = 11.sp, color = AccentCyan)
    ears.enrolling?.let { e ->
        AlertDialog(
            onDismissRequest = { if (!e.listening) ears.cancelEnrolment() },
            title = { Text("Your voice: sentence ${e.step} of ${e.of}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(text = "\"${e.sentence}\"", fontSize = 16.sp, color = TextPrimary)
                    Text(text = e.note, fontSize = 12.sp, color = TextSecondary)
                }
            },
            confirmButton = {
                TextButton(onClick = ears::readNow, enabled = !e.listening) { Text(if (e.listening) "Listening" else "READ IT") }
            },
            dismissButton = { TextButton(onClick = ears::cancelEnrolment, enabled = !e.listening) { Text("Stop") } }
        )
    }
}

/** Her feeds: the defaults, which he can take away and give back, the YouTube channels he added, and the feeds she follows. */
@Composable
private fun HerFeedsList(config: LLMConfig, viewModel: SettingsViewModel, feeds: OwnLifeViewModel) {
    var address by remember { mutableStateOf("") }
    Text(text = "Her feeds", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
    Text(text = FEEDS_HINT, fontSize = 10.sp, color = TextSecondary)
    com.opendroid.ai.core.life.reading.Feeds.DEFAULTS.forEach { feed ->
        val removed = feed.id in config.personaReadFeedsRemoved
        FeedRow(
            name = feed.name,
            note = if (removed) "taken away" else "hers",
            action = if (removed) "GIVE BACK" else "REMOVE",
            onAction = { viewModel.updatePersonaReadFeedRemoved(feed.id, removed = !removed) }
        )
    }
    config.personaReadYouTube.forEach { (id, name) ->
        FeedRow(name = name, note = "YouTube, added by you", action = "REMOVE", onAction = { viewModel.removePersonaYouTubeChannel(id) })
    }
    feeds.followed.forEach { feed ->
        FeedRow(name = feed.name, note = "she follows it", action = "REMOVE", onAction = { feeds.unfollow(feed) })
    }
    OutlinedTextField(
        value = address,
        onValueChange = { address = it },
        label = { Text("Add a YouTube channel (its address)", fontSize = 12.sp) },
        placeholder = { Text("youtube.com/@channel", fontSize = 12.sp, color = TextSecondary) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        colors = fieldColors(),
        modifier = Modifier.fillMaxWidth()
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = feeds.feedStatus.ifEmpty { "The channel's page is fetched once to find its id." },
            fontSize = 10.sp,
            color = if (feeds.feedStatus.isEmpty()) TextSecondary else AccentCyan,
            modifier = Modifier.weight(1f).padding(end = 12.dp)
        )
        Text(
            text = if (feeds.finding) "FINDING…" else "ADD",
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            color = if (address.isBlank() || feeds.finding) TextSecondary else AccentCyan,
            modifier = Modifier.clickable(enabled = address.isNotBlank() && !feeds.finding) {
                feeds.addChannel(address) { found ->
                    viewModel.addPersonaYouTubeChannel(found.id, found.name).also { added -> if (added) address = "" }
                }
            }
        )
    }
}

@Composable
private fun FeedRow(name: String, note: String, action: String, onAction: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = name, fontSize = 13.sp, color = TextPrimary)
            Text(text = note, fontSize = 10.sp, color = TextSecondary)
        }
        Text(
            text = action,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            color = AccentCyan,
            modifier = Modifier.clickable(onClick = onAction)
        )
    }
}

/** A row with a title, a line under it and one action word that opens what it names. */
@Composable
private fun ActionRow(description: String, action: String, onOpen: () -> Unit, title: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpen() },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
            Text(text = description, fontSize = 12.sp, color = TextSecondary)
        }
        Text(text = action, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = AccentCyan)
    }
}

/**
 * The wake phrases, and which ones are listened for when the field is empty. Her own
 * phrases are among them only when she is the one who talks, which is what the voice
 * service goes by.
 */
@Composable
private fun WakePhrasesField(config: LLMConfig, viewModel: SettingsViewModel, personaActive: Boolean) {
    OutlinedTextField(
        value = config.wakePhrases,
        onValueChange = viewModel::updateWakePhrases,
        label = { Text("Your own wake phrases (comma separated)", fontSize = 12.sp) },
        singleLine = true,
        colors = fieldColors(),
        modifier = Modifier.fillMaxWidth()
    )
    Text(
        text = "Always heard: " + WakeWordMatcher.resolve("", personaActive).take(4).joinToString(", ") +
            " and similar. Phrases you enter are added to these, not put in their place. " +
            "One of yours needs two words, or one word of at least " +
            "${WakeWordMatcher.MIN_SINGLE_WORD_LETTERS} letters. " +
            "Wake phrases are only heard while the floating button is turned off.",
        fontSize = 10.sp,
        color = TextSecondary
    )
}

/**
 * The texts of the privacy card that speak of her. With [hers] false (the app runs as
 * stock: no card, or the switch off) they speak of the app alone, since there is then
 * no card, no notebook and no reply route of hers to speak of.
 */
internal object PrivacyWording {
    /** Said under the routes while he trusts Venice's Private tier for her ([LLMConfig.trustVenicePrivate]). */
    const val PRIVATE_TIER_TRUSTED =
        "You trust Venice's Private tier for her (HER OWN SENSES): a model of that tier at Venice counts as a private " +
            "route, so it may run and nothing about you is held back from it. It is not end to end encrypted: Venice " +
            "reads what it is sent to answer it, and says it keeps nothing."

    fun mainRouteLabel(hers: Boolean): String = if (hers) "Your commands and plans" else "Commands, plans and replies"

    fun plainHostedAllowed(hers: Boolean): String =
        "A plain hosted model is allowed. Whoever hosts it can read what it is sent: the conversation" +
            (if (hers) ", her card" else "") + " and, unless the switch below is on, your details."

    /** Under "Only this phone or my own network". It speaks of models, which is what that choice decides. */
    const val OWN_HARDWARE_ONLY =
        "No model at a company is used: a model that is not on this phone or on your own network is refused " +
            "before anything is sent to it."

    /**
     * Under "That, or end to end encrypted": what the phone checks about the key it
     * encrypts to and what it takes on the host's word, as VeniceE2ee.modelKeyFromAttestation
     * has it. A test holds these sentences against that code.
     */
    const val ENCRYPTED_ONLY =
        "A model at a company is used only end to end encrypted (a model id starting with e2ee-): the prompt is " +
            "encrypted on this phone to a key that Venice presents as the key of a sealed enclave running the " +
            "model. The phone checks that the proof of that is fresh, names this model, carries this key and " +
            "does not come from an enclave in debug mode. It does not check the hardware maker's signature on " +
            "the proof, so that the key belongs to a real enclave rests on Venice's word: a Venice that set out " +
            "to cheat could read the prompt. The only route that needs no such trust, and where nothing leaves " +
            "at all, is your own hardware. A plain hosted model is refused before anything is sent."

    /**
     * What private mode keeps back, and from whom. The last sentence is the one thing it
     * does on every route: his position is not handed to the geocoding service
     * (DeviceStateProvider.lookupAllowedBy).
     */
    fun privateModeHint(hers: Boolean): String = if (hers) {
        "Your date of birth, where you are, the text of your notifications, what the phone read out to you, what she has noted about you and her own thoughts are left out of anything sent to a model that can be read by its host. " +
            "Noted about you means every note of hers that can be about you: her notes about you and about the two of you, her threads and opinions other than her street stories, any other note that speaks of you, and what she saw on your screen. " +
            "On a private route (this phone, your own network, the end to end encrypted one, or Venice's Private tier while you trust it for her) she sees all of it. $POSITION_STAYS she gets it as coordinates rounded to about a kilometre."
    } else {
        "Your date of birth, where you are, the text of your notifications and what the phone read out to you are left out of anything sent to a model that can be read by its host. On a private route (this phone, your own network, the end to end encrypted one, or Venice's Private tier while you trust it for her) the model gets all of it. $POSITION_STAYS the model gets it as coordinates rounded to about a kilometre."
    }

    private const val POSITION_STAYS =
        "While this is on, your position is also not sent to the phone's geocoding service to be turned into a " +
            "place name: on a private route"

    /**
     * What private mode does not keep back: a screen he asks to have read. The app's
     * screen reader (VisionEngine) sends the screenshot, or the text on the screen, to
     * the main model and reads no setting, and a model of hers that is shown screenshots
     * gets the screenshot with his message whatever her route holds back
     * (PersonaEngine.imagesReachChatModel). Said at the switch, because the hint above
     * it speaks of "anything sent" to a readable host, and what is on a screen can be
     * the text of a notification.
     */
    fun screenOnRequest(hers: Boolean): String =
        "This switch does not keep back a screen you ask to have read: \"read my screen\" sends the screenshot, " +
            "or the text on the screen, to the main model" +
            (if (hers) ", or the screenshot to her model when that is shown screenshots" else "") +
            ", also when that is a plain hosted model." + OWN_CHAT_NOT_READ

    fun storedOnThisPhone(hers: Boolean): String =
        (if (hers) {
            "Everything she knows is stored on this phone only: the chat, her notebook, her own thoughts, her files."
        } else {
            "The chat and what the app has stored about you are on this phone only."
        }) + " Backups to the cloud are switched off for this app. An ElevenLabs voice sends each line it speaks to ElevenLabs, so it is used only when plain hosted models are allowed, and while the switch above is on " +
            (if (hers) "only for her own lines, and only when those come from a plain hosted model" else "not at all") +
            "; everything else is said by the phone's own voice."

    /**
     * Where what he says is turned into text, from what the phone offers ([onDevice]:
     * Android's on-device recogniser is there; [anyRecogniser]: a speech service is
     * installed at all) and from whether the online recogniser may be used
     * ([cloudAllowed], PreferredRecognizer.cloudAllowed). Worded from the order of
     * choices in PreferredRecognizer; a test holds it against that code.
     */
    fun voiceInput(onDevice: Boolean, anyRecogniser: Boolean, cloudAllowed: Boolean): String {
        if (!anyRecogniser) {
            return if (onDevice) {
                "Voice input: speech is turned into text by Android's on-device recogniser, on this phone. " +
                    "It is the only recogniser here: where it does not have your language there is no voice input."
            } else {
                "Voice input: this phone has no speech recogniser, so there is no voice input and no wake phrase."
            }
        }
        val first = if (onDevice) {
            "Voice input: this phone has Android's on-device recogniser, which turns speech into text on the " +
                "phone, and it is used first. Where it does not have your language, the phone's speech service " +
                "is asked to work offline instead."
        } else {
            "Voice input: this phone has no on-device recogniser of Android's (Android 12 and later can have " +
                "one), so the phone's speech service is asked to work offline."
        }
        val request = " That is a request the speech service can ignore: whether it keeps to it is up to its maker."
        val last = if (cloudAllowed) {
            " When the service answers that it cannot work offline, it is asked again without the request, and " +
                "what you say can then go to its maker's servers. In wake-word mode that is the sound of the room."
        } else {
            " When the service answers that it cannot work offline, voice input stops and says so. It is asked " +
                "without the request only when \"$ROUTE_POLICY_ANY_LABEL\" is chosen above."
        }
        return first + request + last
    }
}

/**
 * What an e2ee- model id means, without claiming more than the phone checks: the full
 * account of what is checked and what is trusted is on the privacy card.
 */
internal const val E2EE_MODEL_HINT =
    "A model id that starts with e2ee- is spoken to end to end encrypted: the prompt is encrypted on this phone " +
        "to the key presented for the sealed enclave that runs the model. What the phone checks about that key, " +
        "and what it takes on the host's word, is said under Privacy."

/** Where a model may run, what each configured route is, and what is held back on a readable one. */
@Composable
fun PrivacyCard(
    config: LLMConfig,
    viewModel: SettingsViewModel,
    presence: PersonaPresenceViewModel = hiltViewModel()
) {
    val mainRoute = RouteClassifier.mainRoute(config)
    val herRoute = RouteClassifier.personaRoute(config)
    // Whether she is the one who talks: null until that is known.
    val hers: Boolean? = presence.active.collectAsState().value
    // What this phone has to turn speech into text with, asked of the phone itself.
    val context = LocalContext.current
    val onDeviceSpeech = remember { PreferredRecognizer.isOnDeviceAvailable(context) }
    val anySpeech = remember { android.speech.SpeechRecognizer.isRecognitionAvailable(context) }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, BorderColor, RoundedCornerShape(12.dp)),
        colors = CardDefaults.cardColors(containerColor = CardBackground)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "PRIVACY",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = AccentCyan
            )
            SettingChoiceRow(
                label = "Where a model may run",
                options = ROUTE_POLICY_CHOICES,
                selected = config.routePolicy,
                onSelect = viewModel::updateRoutePolicy
            )
            // The rest is worded for her or for the stock app. Until it is known which,
            // none of it is shown: a build that runs as stock must not open with a line
            // about her replies and her notebook.
            if (hers == null) return@Column
            RouteLine(PrivacyWording.mainRouteLabel(hers), mainRoute, config.routePolicy.allows(mainRoute))
            if (hers) RouteLine("Her replies and her notebook", herRoute, config.routePolicy.allows(herRoute))
            // What a label above takes on trust, where it does.
            (mainRoute.smallPrint ?: herRoute.smallPrint.takeIf { hers })?.let { smallPrint ->
                Text(text = smallPrint, fontSize = 10.sp, color = TextSecondary)
            }
            Text(
                text = when (config.routePolicy) {
                    RoutePolicy.OWN_HARDWARE -> PrivacyWording.OWN_HARDWARE_ONLY
                    RoutePolicy.ENCRYPTED -> PrivacyWording.ENCRYPTED_ONLY
                    RoutePolicy.ANY -> PrivacyWording.plainHostedAllowed(hers)
                },
                fontSize = 10.sp,
                color = if (config.routePolicy == RoutePolicy.ANY) AccentCyan else TextSecondary
            )
            // His trust in Venice's Private tier widens what counts as private: said where the routes are.
            if (config.trustVenicePrivate && config.routePolicy != RoutePolicy.OWN_HARDWARE) {
                Text(text = PrivacyWording.PRIVATE_TIER_TRUSTED, fontSize = 10.sp, color = AccentCyan)
            }
            // Speech is not a model request, so the choice above says nothing about it by itself.
            Text(
                text = PrivacyWording.voiceInput(onDeviceSpeech, anySpeech, PreferredRecognizer.cloudAllowed(config)),
                fontSize = 10.sp,
                color = if (PreferredRecognizer.cloudAllowed(config)) AccentCyan else TextSecondary
            )
            SettingSwitchRow(
                title = "On a plain hosted model, keep my details on this phone",
                description = PrivacyWording.privateModeHint(hers),
                checked = config.privateMode,
                onCheckedChange = viewModel::updatePrivateMode
            )
            Text(
                text = PrivacyWording.screenOnRequest(hers),
                fontSize = 10.sp,
                color = TextSecondary
            )
            Text(
                text = PrivacyWording.storedOnThisPhone(hers),
                fontSize = 10.sp,
                color = TextSecondary
            )
            // No switch for other programs to drive the app: the MCP server is off in this build.
        }
    }
}

@Composable
private fun RouteLine(what: String, route: RoutePrivacy, allowed: Boolean) {
    Text(
        text = "$what: ${route.label}" + if (allowed) "" else " — refused by the setting above",
        fontSize = 12.sp,
        fontFamily = FontFamily.Monospace,
        color = if (allowed && route.isPrivate) TextPrimary else AccentCyan
    )
}

/**
 * What the provider's stored options do, and which of them are not sent: the app sets
 * the temperature and the token limit for each call itself (OpenAiCompatExtras), and
 * with an e2ee- model ([encrypted]) only numbers and switches go out.
 */
internal fun hostedOptionsHint(provider: String, encrypted: Boolean): String =
    "Optional. A JSON object added to every request to $provider, for options the endpoint documents, for " +
        "example {\"reasoning_effort\": \"none\"}. Ignored unless it is valid JSON. temperature and the token limit " +
        "(max_tokens, max_completion_tokens) are ignored here, because the app sets them for each call." +
        if (encrypted) {
            " With an e2ee- model only numbers and switches from here are sent; anything else is left out."
        } else {
            ""
        }

/** Timeout and extra request-body options for the active hosted OpenAI-compatible provider. */
@Composable
fun HostedProviderOptionsCard(config: LLMConfig, viewModel: SettingsViewModel) {
    val provider = config.activeProvider
    val savedTimeout = config.resolvedCloudTimeoutSeconds()
    var timeoutText by remember { mutableStateOf(savedTimeout.toString()) }
    LaunchedEffect(savedTimeout) {
        val typed = timeoutText.toIntOrNull()?.let(CloudTimeout::clamp)
        if (typed != savedTimeout) timeoutText = savedTimeout.toString()
    }
    val extraBody = config.extraBodyParams[provider].orEmpty()

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, BorderColor, RoundedCornerShape(12.dp)),
        colors = CardDefaults.cardColors(containerColor = CardBackground)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "HOSTED MODEL OPTIONS",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = TextPrimary
            )
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedTextField(
                value = timeoutText,
                onValueChange = { input ->
                    val digits = input.filter(Char::isDigit).take(3)
                    timeoutText = digits
                    digits.toIntOrNull()?.let(viewModel::updateCloudTimeout)
                },
                label = { Text("Response Timeout (seconds)", fontSize = 12.sp) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                colors = fieldColors(),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { focus ->
                        if (!focus.isFocused) timeoutText = savedTimeout.toString()
                    }
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "How long to wait for a reply (${CloudTimeout.MIN_SECONDS}–${CloudTimeout.MAX_SECONDS}s). Applies to Custom OpenAI Compatible and OpenRouter.",
                fontSize = 10.sp,
                color = TextSecondary
            )
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedTextField(
                value = extraBody,
                onValueChange = { viewModel.updateExtraBodyParams(provider, it) },
                label = { Text("Extra request options (JSON)", fontSize = 12.sp) },
                isError = !OpenAiCompatExtras.isValidExtraBody(extraBody),
                minLines = 2,
                maxLines = 6,
                colors = fieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = hostedOptionsHint(provider, RouteClassifier.mainRoute(config) == RoutePrivacy.ENCRYPTED),
                fontSize = 10.sp,
                color = TextSecondary
            )
        }
    }
}

/**
 * Pitch and rate for the phone's own voice, and the ElevenLabs model. The phone's own voice
 * says what the app itself says, and a line of hers only where her own voice is off or
 * cannot say it; her own voice has its own speed under her switch.
 */
@Composable
fun SpeechTuningFields(config: LLMConfig, viewModel: SettingsViewModel) {
    OutlinedTextField(
        value = config.elevenLabsModelId,
        onValueChange = viewModel::updateElevenLabsModelId,
        label = { Text("ElevenLabs Model ID (optional)", fontSize = 12.sp) },
        singleLine = true,
        colors = fieldColors(),
        modifier = Modifier.fillMaxWidth()
    )
    SpeechSlider(
        label = "Phone voice pitch",
        value = config.ttsPitch,
        onChange = { viewModel.updateSpeechTuning(it, config.ttsSpeechRate) }
    )
    SpeechSlider(
        label = "Phone voice speed",
        value = config.ttsSpeechRate,
        onChange = { viewModel.updateSpeechTuning(config.ttsPitch, it) }
    )
    Text(
        text = PHONE_VOICE_NOTE,
        fontSize = 10.sp,
        color = TextSecondary
    )
}

/** Under the phone voice's sliders. */
internal const val PHONE_VOICE_NOTE =
    "Pitch and speed apply to the phone's own voice: what the app itself says (notifications that are read out, " +
        "results, approval prompts), and her lines only where her own voice is off or cannot say one. Her own voice " +
        "has its own speed under Persona. 1.0 is the engine default; lower is deeper and slower."

@Composable
private fun SpeechSlider(label: String, value: Float, onChange: (Float) -> Unit) {
    val shown = SpeechTuning.clamp(value)
    Column {
        Text(
            text = "$label: ${"%.2f".format(java.util.Locale.US, shown)}",
            fontSize = 12.sp,
            color = TextPrimary
        )
        Slider(
            value = shown,
            onValueChange = onChange,
            valueRange = SpeechTuning.MIN..SpeechTuning.MAX,
            colors = SliderDefaults.colors(thumbColor = AccentCyan, activeTrackColor = AccentCyan)
        )
    }
}

internal const val STREAM_TALK_BUDGET_LABEL = "Talk with her, most a day"
internal const val STREAM_TALK_BUDGET_HINT =
    "While you talk, her mind takes a beat each time a new piece of your voice reaches her (about every 2 seconds) and whenever something settles, one after another, on your key. This is what that may cost in any 24 hours, " +
        "kept apart from her own-time count. Once it is spent she still hears every word, but thinks every 3-4 seconds instead."
internal const val STREAM_OWN_BUDGET_LABEL = "Her own time, most a day"
internal const val STREAM_OWN_BUDGET_HINT =
    "Her beats while you are near or away, on her own-time key where you gave her one. Once this is spent she slows down and " +
        "does not stop: she thinks about once an hour (every 10 minutes while the phone is open near you) until the day's spend " +
        "eases, and she is told. Her key's own limit at Venice still holds as the hard stop."
internal const val STREAM_MOBILE_TITLE = "Slower on mobile data"
internal const val STREAM_MOBILE_HINT =
    "On mobile data her beats come every 3 seconds at most, and where she hears your voice as sound it goes to her only as small " +
        "Ogg Opus clips: about 100-200 MB an hour of talk then. That needs the ears probe (Measure her brain) to have found that her " +
        "brain hears Ogg Opus; without it she gets the phone's transcript on mobile data, with its notes on how you sounded, which is " +
        "far less. Off: full pace on mobile data too, and your voice as sound in whichever form her brain takes. On Wi-Fi she is " +
        "always at full pace."
internal const val STREAM_SPEAKS_TITLE = "She may speak up aloud on her own"
internal const val STREAM_SPEAKS_HINT =
    "When you have not just spoken to her (you were quiet, or talking to someone else): only while the screen is on and unlocked, the " +
        "phone stands open, or earbuds are in with her listening; never during your calls, your music or videos, or Do Not Disturb. " +
        "Otherwise what she says goes to the chat."
internal const val STREAM_SPEAKS_CAP_LABEL = "Most times an hour she speaks up on her own"
internal const val STREAM_HEARD_TITLE = "What she heard of you is her memory"
internal const val STREAM_HEARD_HINT =
    "Your side of the chat is what you said to her, one row for each stretch of your talk. While she gets only the phone's transcript " +
        "of your voice, a row is that transcript. Where she hears your voice herself, as sound, her heard: lines are her own " +
        "words for what you said. On: your rows are written from them, kept sealed like her notes, with the same hold-backs. Off: " +
        "they live only in her mind for the moment and are gone at the next fold, and your rows stay the phone's transcript. " +
        "What you say that is not to her, other voices and the sound itself are never kept either way."
/** What her voice does when he talks over her: hers alone, said here so that he knows it is not his to set. */
internal const val STREAM_TALKED_OVER_NOTE =
    "When you talk over her, what her voice does is hers: it goes on until she stops it, gives way or holds the floor, as she " +
        "writes in her stream. Nothing here sets it for her, and a short \"yeah\" of yours does not cut her off."

private fun usdChoices(steps: List<Double>, current: Double): List<Pair<Double, String>> =
    (steps + current).filter { it > 0.0 }.distinct().sorted().map { it to String.format(java.util.Locale.US, "$%.2f", it) }

/**
 * His choices for her mind as one stream of beats (CONTINUOUS_PLAN §5): decisions 3, 5, 6, 8 and 9,
 * each set to the plan's recommendation until he changes it.
 */
@Composable
fun HerStreamCard(config: LLMConfig, viewModel: SettingsViewModel, presence: PersonaPresenceViewModel = hiltViewModel()) {
    val card by presence.card.collectAsState()
    val cardState = card ?: return
    if (!cardState.present) return
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, BorderColor, RoundedCornerShape(12.dp)),
        colors = CardDefaults.cardColors(containerColor = CardBackground)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(
                text = "HER MIND, ONE STREAM",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = AccentCyan
            )
            SettingChoiceRow(
                label = STREAM_TALK_BUDGET_LABEL,
                options = usdChoices(com.opendroid.ai.core.mind.Governor.TALK_USD_STEPS, config.mindTalkUsdPerDay),
                selected = config.mindTalkUsdPerDay,
                onSelect = viewModel::updateMindTalkUsdPerDay
            )
            Text(text = STREAM_TALK_BUDGET_HINT, fontSize = 10.sp, color = TextSecondary)
            SettingChoiceRow(
                label = STREAM_OWN_BUDGET_LABEL,
                options = usdChoices(com.opendroid.ai.core.mind.Governor.OWN_USD_STEPS, config.mindOwnUsdPerDay),
                selected = config.mindOwnUsdPerDay,
                onSelect = viewModel::updateMindOwnUsdPerDay
            )
            Text(text = STREAM_OWN_BUDGET_HINT, fontSize = 10.sp, color = TextSecondary)
            SettingSwitchRow(
                title = STREAM_MOBILE_TITLE,
                description = STREAM_MOBILE_HINT,
                checked = config.mindSlowOnMobileData,
                onCheckedChange = viewModel::updateMindSlowOnMobileData
            )
            SettingSwitchRow(
                title = STREAM_SPEAKS_TITLE,
                description = STREAM_SPEAKS_HINT,
                checked = config.mindSpeaksOnOwn,
                onCheckedChange = viewModel::updateMindSpeaksOnOwn
            )
            if (config.mindSpeaksOnOwn) {
                SettingChoiceRow(
                    label = STREAM_SPEAKS_CAP_LABEL,
                    options = (com.opendroid.ai.core.mind.MindSettings.SPEAKS_PER_HOUR_STEPS + config.mindSpeaksOnOwnPerHour.coerceAtLeast(1))
                        .distinct().sorted().map { it to "$it" },
                    selected = config.mindSpeaksOnOwnPerHour.coerceAtLeast(1),
                    onSelect = viewModel::updateMindSpeaksOnOwnPerHour
                )
            }
            SettingSwitchRow(
                title = STREAM_HEARD_TITLE,
                description = STREAM_HEARD_HINT,
                checked = config.mindKeepsHeard,
                onCheckedChange = viewModel::updateMindKeepsHeard
            )
            Text(text = STREAM_TALKED_OVER_NOTE, fontSize = 10.sp, color = TextSecondary)
        }
    }
}



/** 1.0.19: her hands on his screen, as the phone has them now: what is on, what is off and where to switch it on. */
internal const val HANDS_TITLE = "Her hands on your screen"
internal const val OWN_TIME_SWITCH_ON_BUTTON = "Switch her own time on"
internal const val HANDS_CONNECTED = "Connected: the Yume accessibility service is on and running, so she can scroll, tap and type in your apps."
internal const val HANDS_NOT_RUNNING =
    "Switched on in Android, but not running yet. Switch Yume off and on again in Accessibility (this happens after an update)."
internal const val HANDS_OFF =
    "Off: Android's Yume accessibility service is not on, so she cannot scroll, tap or type in your apps. Switch it on in Android " +
        "Settings, Accessibility, Installed apps, Yume. Where the switch is greyed out: App info, the three dots, Allow restricted settings."
internal const val HANDS_LEND_OFF = "\"Lend her your screen\" is off below, so your apps are not offered to her."

@Composable
internal fun HerHandsStatus(config: LLMConfig) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) refresh++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val running = refresh >= 0 && com.opendroid.ai.accessibility.OpenDroidAccessibilityService.getInstance() != null
    val enabled = running || (refresh >= 0 && isAccessibilityServiceEnabled(context))
    Text(text = HANDS_TITLE, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
    Text(
        text = when {
            running -> HANDS_CONNECTED
            enabled -> HANDS_NOT_RUNNING
            else -> HANDS_OFF
        },
        fontSize = 11.sp,
        color = if (running) TextSecondary else AccentCyan
    )
    if (running && !config.personaLendScreen) Text(text = HANDS_LEND_OFF, fontSize = 11.sp, color = AccentCyan)
    if (!running) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = {
                context.startActivity(
                    android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }) { Text("Open Accessibility") }
            TextButton(onClick = {
                context.startActivity(
                    android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                        .setData(android.net.Uri.fromParts("package", context.packageName, null))
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }) { Text("Open App info") }
        }
    }
}


// ── Her sense of the room, and the tuning log (1.0.21). Each sentence says what the code does.

internal const val SCENE_TITLE = "Let her hear the room"
internal const val SCENE_HINT =
    "While her ears are open, she also senses the sound around her once a second: how loud it is, whether there is a voice or music or quiet, " +
        "and how keyed up your voice sounds. That is done on this phone and kept as a few numbers, never as sound. Words still come only " +
        "from her ears' speech recognition. Most of it passes her by; she notices only some. Off until you agree."
internal const val SCENE_CONSENT =
    "Her microphone is already used by her ears while they are open (the notification and the mic indicator show it). " +
        "This lets her also keep a sense of the room from that same stream: loudness, voice, music, quiet, and how tense your voice is. " +
        "No sound is stored or sent. You can turn it off here at any time."
internal const val TELEMETRY_TITLE = "Keep a tuning log on this phone"
internal const val TELEMETRY_HINT =
    "Numbers only (timings of her taps, how outings ended, what her senses scored and what she noticed, how strong her drives were), " +
        "never screen text, never what anyone said. It stays in a file on this phone; nothing is sent. Off until you turn it on."

@Composable
private fun SceneConsentRow(config: LLMConfig, viewModel: SettingsViewModel) {
    var asking by remember { mutableStateOf(false) }
    SettingSwitchRow(
        title = SCENE_TITLE,
        description = SCENE_HINT,
        checked = config.personaHearScene,
        onCheckedChange = { on -> if (on) asking = true else viewModel.updatePersonaHearScene(false) }
    )
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(SCENE_TITLE) },
            text = { Text(SCENE_CONSENT) },
            confirmButton = { TextButton(onClick = { asking = false; viewModel.updatePersonaHearScene(true) }) { Text("AGREE") } },
            dismissButton = { TextButton(onClick = { asking = false }) { Text("NO") } }
        )
    }
}

/** The tuning log's switch, and Export (share sheet) and Clear for what it holds. */
@Composable
fun TelemetryRow(config: LLMConfig, viewModel: SettingsViewModel) {
    val context = LocalContext.current
    SettingSwitchRow(
        title = TELEMETRY_TITLE,
        description = TELEMETRY_HINT,
        checked = config.personaTelemetry,
        onCheckedChange = viewModel::updatePersonaTelemetry
    )
    val log = com.opendroid.ai.core.life.inner.InnerLife.current?.telemetry
    if (log != null) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(
                text = "EXPORT",
                fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = AccentCyan,
                modifier = Modifier.clickable {
                    val file = log.exportFile() ?: return@clickable
                    val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".innerlog", file)
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(android.content.Intent.EXTRA_STREAM, uri)
                        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(android.content.Intent.createChooser(send, "Export the tuning log").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            )
            Text(
                text = "CLEAR",
                fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = AccentRed,
                modifier = Modifier.clickable { log.clear() }
            )
        }
    }
}

/** Said under her switch: the card is hers to live out, not his to rewrite. */
internal const val CARD_READ_ONLY_NOTE =
    "Her character card is read-only. You can read it in the Mind tab; nobody edits it. She changes only through what she lives: " +
        "what she remembers, what she is into, how she talks, and how her disposition drifts."

/** Her optional voice pack: get it, follow it coming down, stop or delete it, and switch her lines to it. */
@Composable
private fun VoicePackRows(config: LLMConfig, viewModel: SettingsViewModel, pack: com.opendroid.ai.ui.viewmodel.VoicePackViewModel = hiltViewModel()) {
    val st = pack.status
    when {
        st == null -> Unit
        st.ready -> {
            SettingSwitchRow(
                title = VOICE_PACK_TITLE,
                description = VOICE_PACK_TEXT,
                checked = config.personaVoicePack,
                onCheckedChange = viewModel::updatePersonaVoicePack
            )
            ActionRow(title = "Delete the voice pack", description = "Frees about 145 MB; her own voice speaks.", action = "DELETE", onOpen = pack::delete)
        }
        st.downloading || st.waiting -> {
            val mb = st.doneBytes / (1024 * 1024)
            val of = st.totalBytes / (1024 * 1024)
            ActionRow(
                title = VOICE_PACK_TITLE,
                description = if (st.downloading) "Downloading: $mb of $of MB." else "Waiting for Wi-Fi (or tap for mobile data below).",
                action = "STOP",
                onOpen = pack::cancel
            )
            if (st.waiting) ActionRow(title = "Use mobile data", description = "About $of MB over mobile data.", action = "GET", onOpen = pack::downloadAnyNetwork)
        }
        else -> {
            ActionRow(title = VOICE_PACK_TITLE, description = VOICE_PACK_TEXT, action = "GET", onOpen = pack::download)
            st.failed?.let { Text(text = "Not installed: $it.", fontSize = 11.sp, color = AccentCyan) }
        }
    }
    if (pack.notice.isNotEmpty()) Text(text = pack.notice, fontSize = 11.sp, color = TextSecondary)
}
