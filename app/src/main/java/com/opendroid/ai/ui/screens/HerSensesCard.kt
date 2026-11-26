package com.opendroid.ai.ui.screens

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.opendroid.ai.core.life.eyes.SightProbe
import com.opendroid.ai.core.life.eyes.SightProber
import com.opendroid.ai.core.llm.RoutePrivacy
import com.opendroid.ai.core.llm.VenicePrivateTier
import com.opendroid.ai.core.persona.HerBrain
import com.opendroid.ai.core.persona.PersonaEngine
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.ui.theme.AccentCyan
import com.opendroid.ai.ui.theme.BorderColor
import com.opendroid.ai.ui.theme.CardBackground
import com.opendroid.ai.ui.theme.TextPrimary
import com.opendroid.ai.ui.theme.TextSecondary
import com.opendroid.ai.ui.viewmodel.PersonaPresenceViewModel
import com.opendroid.ai.ui.viewmodel.SensesViewModel

/** The words of the card "HER OWN SENSES", for the screen and the tests that read them. */
object SensesWording {
    const val HEADING = "HER OWN SENSES"

    const val TRUST_TITLE = "Trust Venice's Private tier for her"
    val TRUST_HINT: String =
        "On: a model of Venice's Private tier counts as private for her. Nothing about you is held back from it, and your " +
            "privacy setting lets her replies and moments run on it. " + RoutePrivacy.PRIVATE_TIER.smallPrint.orEmpty()

    /** The one switch of whether her model is sent pictures. Settings has no other. */
    const val SEES_TITLE = "Her model sees pictures"
    const val SEES_HINT =
        "Pictures meant for her (one you send in the chat, your screen when you say \"read my screen\", a picture of " +
            "her, pictures on her outings, her camera looks, \"Let her look\") go to her own model, after the app checks " +
            "each for kids. Off, or on a route that carries text only, her model is sent no picture: one you send, her " +
            "outings' pictures and her camera looks go to a describer that is not her where her eyes are on, and she gets " +
            "its words; what is on a picture of her she is told in words, from its captions; \"read my screen\" is " +
            "answered by the app's own screen reader, which sends the screenshot, or the text on the screen, to the main " +
            "model; and \"Let her look\" sends nothing." + OWN_CHAT_NOT_READ

    const val HEARS_TITLE = "Her model hears your voice"
    const val HEARS_HINT =
        "With her ears open, what you say to her reaches her brain as sound beside the words the phone made out, so she " +
            "hears how you said it: in short clips as you talk, at most about half a minute of them in front of her at once. " +
            "What you say to someone else stays words. Only your voice, never another one. Nothing of it is kept."

    fun hearsNote(config: LLMConfig): String {
        val model = SightProbe.brainModel(config)
        return when {
            VenicePrivateTier.hears(model, config) -> "Venice lists $model as taking sound."
            VenicePrivateTier.caps(model, config) != null -> "Venice lists $model as taking no sound: she gets your words and how they sounded. xiaomi-mimo-v2-5 hears."
            else -> "Whether $model takes sound is not known to this build."
        }
    }

    const val CHECK_LIST = "Check Venice's list"
    const val PROBE_BRAIN = "Probe her eyes (one test picture)"
    const val PROBE_ENCRYPTED = "Probe a picture to an encrypted model"
    const val PROBE_NOTE =
        "Each probe sends one small test picture made by the app (a red square with a blue circle) and one fixed " +
            "question, nothing of yours or hers."
}

/**
 * The card "HER OWN SENSES": where her brain runs and whether it sees and hears, the one tap
 * that gives her her own eyes and the one that moves her back, his trust in Venice's Private
 * tier, and the probes. Shown only where she has a card.
 */
@Composable
fun HerSensesCard(
    config: LLMConfig,
    presence: PersonaPresenceViewModel = hiltViewModel(),
    senses: SensesViewModel = hiltViewModel()
) {
    val card by presence.card.collectAsState()
    val cardState = card ?: return
    if (!cardState.present) return
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, BorderColor, RoundedCornerShape(12.dp)),
        colors = CardDefaults.cardColors(containerColor = CardBackground)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(text = SensesWording.HEADING, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = AccentCyan)
            Text(text = HerBrain.routeLine(config), fontSize = 12.sp, color = TextPrimary)
            if (!HerBrain.moved(config)) {
                OutlinedButton(onClick = senses::moveBrain, enabled = HerBrain.whyNotMove(config) == null, modifier = Modifier.fillMaxWidth()) {
                    Text(HerBrain.MOVE_LABEL, color = TextPrimary, fontSize = 13.sp)
                }
                Text(text = HerBrain.whyNotMove(config) ?: HerBrain.MOVE_NOTE, fontSize = 10.sp, color = TextSecondary)
            }
            if (config.personaBrainBefore.isNotBlank()) {
                OutlinedButton(onClick = senses::moveBack, modifier = Modifier.fillMaxWidth()) {
                    Text(HerBrain.BACK_LABEL, color = TextPrimary, fontSize = 13.sp)
                }
            }
            SensesSwitch(SensesWording.TRUST_TITLE, SensesWording.TRUST_HINT, config.trustVenicePrivate, senses::trust)
            SensesSwitch(SensesWording.SEES_TITLE, SensesWording.SEES_HINT, config.personaChatSeesImages, senses::sees)
            Text(
                text = if (PersonaEngine.imagesReachChatModel(config)) "As things are set, pictures go to her own model." else
                    "As things are set, no picture reaches her own model: the describer looks where her eyes are on.",
                fontSize = 11.sp,
                color = AccentCyan
            )
            // On, and nothing reaches her as things are set: why.
            screenshotSwitchNote(config)?.let { note ->
                Text(text = note, fontSize = 11.sp, color = AccentCyan)
            }
            SensesSwitch(SensesWording.HEARS_TITLE, SensesWording.HEARS_HINT, config.personaChatHearsAudio, senses::hears)
            Text(text = SensesWording.hearsNote(config), fontSize = 10.sp, color = TextSecondary)
            OutlinedButton(onClick = senses::checkList, enabled = !senses.busy, modifier = Modifier.fillMaxWidth()) {
                Text(SensesWording.CHECK_LIST, color = TextPrimary, fontSize = 13.sp)
            }
            Text(text = VenicePrivateTier.liveLine(config, SightProbe.brainModel(config)), fontSize = 10.sp, color = TextSecondary)
            val brainProbe = SightProber.brainProbeMeansSomething(config)
            OutlinedButton(onClick = senses::probeBrain, enabled = !senses.busy && brainProbe, modifier = Modifier.fillMaxWidth()) {
                Text(SensesWording.PROBE_BRAIN, color = TextPrimary, fontSize = 13.sp)
            }
            if (!brainProbe) Text(text = SightProbe.NOTHING_TO_PROBE, fontSize = 10.sp, color = TextSecondary)
            OutlinedButton(onClick = senses::probeEncrypted, enabled = !senses.busy, modifier = Modifier.fillMaxWidth()) {
                Text(SensesWording.PROBE_ENCRYPTED, color = TextPrimary, fontSize = 13.sp)
            }
            Text(text = SensesWording.PROBE_NOTE, fontSize = 10.sp, color = TextSecondary)
            SensesViewModel.probeLines(config).forEach { Text(text = it, fontSize = 11.sp, color = TextPrimary) }
            if (senses.notice.isNotBlank()) Text(text = senses.notice, fontSize = 11.sp, color = AccentCyan)
        }
    }
}

@Composable
private fun SensesSwitch(title: String, description: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
            Text(text = description, fontSize = 12.sp, color = TextSecondary)
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedThumbColor = TextPrimary, checkedTrackColor = TextPrimary.copy(alpha = 0.5f))
        )
    }
}
