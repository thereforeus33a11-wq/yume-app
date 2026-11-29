package com.opendroid.ai.ui.screens

import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import com.opendroid.ai.core.alive.HerHealth
import com.opendroid.ai.core.alive.HerSelfCheck
import com.opendroid.ai.core.alive.PhoneHealth
import com.opendroid.ai.core.service.HerPower
import com.opendroid.ai.core.llm.HostedDisclosure
import com.opendroid.ai.core.llm.ProviderCatalog
import com.opendroid.ai.core.llm.RouteClassifier
import com.opendroid.ai.core.llm.RoutePrivacy
import com.opendroid.ai.core.llm.apiKeyFor
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.replyProviderName
import com.opendroid.ai.ui.theme.AccentCyan
import com.opendroid.ai.ui.theme.BorderColor
import com.opendroid.ai.ui.theme.CardBackground
import com.opendroid.ai.ui.theme.DarkBackground
import com.opendroid.ai.ui.theme.TextPrimary
import com.opendroid.ai.ui.theme.TextSecondary
import com.opendroid.ai.ui.viewmodel.SettingsViewModel
import kotlinx.coroutines.delay

private val Amber = Color(0xFFFFB74D)

/** Her self-check in the Mind tab (1.0.28), with the settings read from the app's own store. */
@Composable
fun HerHealthSection(viewModel: SettingsViewModel = hiltViewModel()) {
    val config by viewModel.llmConfig.collectAsState()
    HerHealthPanel(config, onAcceptHosted = { viewModel.acceptHostedDisclosure() })
}

/**
 * "HOW I AM DOING" (1.0.28): what stops her, in her first person, read live from the phone and
 * from [HerHealth], with the one tap that fixes each where there is one. Shown in the Mind tab and
 * in Settings, so that no failure of hers is silent.
 */
@Composable
fun HerHealthPanel(
    config: LLMConfig,
    onAcceptHosted: () -> Unit,
    presence: com.opendroid.ai.ui.viewmodel.PersonaPresenceViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    // Whether she is the one who talks, from the one place every screen asks (the switch and her card).
    val active by presence.active.collectAsState()
    val entries by HerHealth.entries.collectAsState()
    val lines by produceState(initialValue = emptyList<HerSelfCheck.Line>(), config, entries, active) {
        while (true) {
            value = HerSelfCheck.lines(selfCheckFacts(context, config, entries, active != false))
            delay(3_000)
        }
    }
    var keepAwake by remember { mutableStateOf(false) }
    // The exemption row shows only while Android still optimises her battery (HerPower), and nothing once it is given.
    val exempt by produceState(initialValue = HerPower.isExempt(context)) {
        while (true) {
            value = HerPower.isExempt(context)
            delay(1_000)
        }
    }
    var notice by remember { mutableStateOf(false) }
    val problems = lines.count { it.problem }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, if (problems > 0) Amber else BorderColor, RoundedCornerShape(12.dp))
            .background(CardBackground, RoundedCornerShape(12.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            if (problems > 0) "HOW I AM DOING: $problems THING(S) STOP ME" else "HOW I AM DOING",
            fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
            color = if (problems > 0) Amber else AccentCyan
        )
        lines.forEach { line ->
            Text((if (line.problem) "! " else "· ") + line.text, fontSize = 12.sp, color = if (line.problem) Amber else TextPrimary)
            when (line.fix) {
                HerSelfCheck.Fix.BATTERY -> if (!exempt) {
                    TextButton(onClick = { HerPower.exemptionRequest(context)?.let { runCatching { context.startActivity(it) } } }) {
                        Text("画面を消しても動けるようにして · Let me run with the screen off", fontSize = 12.sp)
                    }
                }
                HerSelfCheck.Fix.HOSTED_NOTICE -> TextButton(onClick = { notice = true }) { Text("Read the notice", fontSize = 12.sp) }
                HerSelfCheck.Fix.HANDS -> TextButton(onClick = { open(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text("Accessibility settings", fontSize = 12.sp) }
                HerSelfCheck.Fix.OPEN_APP_INFO -> TextButton(onClick = { open(context, appInfo(context)) }) { Text("Open my app info", fontSize = 12.sp) }
                HerSelfCheck.Fix.BRAIN_SETTINGS -> Text("Settings > the model and its key, at the top of Settings.", fontSize = 10.sp, color = TextSecondary)
                null -> Unit
            }
        }
        if (exempt || lines.none { it.fix == HerSelfCheck.Fix.BATTERY }) {
            TextButton(onClick = { keepAwake = true }) { Text("Battery and sleeping apps", fontSize = 12.sp) }
        }
    }
    if (keepAwake) KeepMeAwakeScreen(onClose = { keepAwake = false })
    if (notice) {
        val where = HostedDisclosure.destination(config)
        AlertDialog(
            onDismissRequest = { notice = false },
            title = { Text(HostedDisclosure.title(where)) },
            text = { Text(HostedDisclosure.text(where)) },
            confirmButton = { TextButton(onClick = { onAcceptHosted(); notice = false }) { Text("Use it") } },
            dismissButton = { TextButton(onClick = { notice = false }) { Text("Not now") } }
        )
    }
}

/**
 * The one-tap screen (1.0.28): asks Android, with its own standard dialog, to leave her out of
 * battery optimisation, so that she keeps running with the screen off or the phone folded. On a
 * Samsung it also points to Never sleeping apps, which only he can set.
 */
@Composable
fun KeepMeAwakeScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val exempt by produceState(initialValue = PhoneHealth.unrestricted(context)) {
        while (true) {
            value = PhoneHealth.unrestricted(context)
            delay(1_000)
        }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(DarkBackground)) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text("LET ME RUN WITH THE SCREEN OFF", fontSize = 13.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = AccentCyan)
                Text(
                    if (exempt == true) "Android already leaves me out of battery optimisation. Thank you."
                    else "Android is optimising my battery. With the screen off or the phone folded it can stop me and hold my alarms, so I cannot think, answer you or write. One tap asks Android to let me run.",
                    fontSize = 14.sp, color = if (exempt == true) TextPrimary else Amber
                )
                if (exempt != true) {
                    Button(
                        onClick = { HerPower.exemptionRequest(context)?.let { runCatching { context.startActivity(it) } } },
                        modifier = Modifier.fillMaxWidth().height(56.dp)
                    ) { Text("Allow me to run in the background") }
                }
                Text(
                    "On a Samsung phone also: Settings > Battery > Background usage limits > Never sleeping apps, and add me. " +
                        "Samsung's Device care and cleaners can stop me in a way that looks like you stopped me.",
                    fontSize = 12.sp, color = TextSecondary
                )
                OutlinedButton(onClick = { open(context, appInfo(context)) }, modifier = Modifier.fillMaxWidth()) { Text("Open my app info (Battery: Unrestricted)") }
                TextButton(onClick = onClose) { Text("Close") }
            }
        }
    }
}

/** What the check reads of the phone and his settings now. */
fun selfCheckFacts(context: Context, config: LLMConfig, entries: Map<HerHealth.Part, HerHealth.Entry>, active: Boolean): HerSelfCheck.Facts {
    val provider = config.replyProviderName()
    val route = try { RouteClassifier.personaRoute(config) } catch (e: Exception) { RoutePrivacy.HOSTED }
    val needsKey = route != RoutePrivacy.ON_DEVICE && route != RoutePrivacy.OWN_NETWORK && ProviderCatalog.canonicalName(provider) != "Ollama"
    val keyMissing = needsKey && try { config.apiKeyFor(provider, RouteClassifier.endpointOf(config, provider)).isBlank() } catch (e: Exception) { false }
    val bucket = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) context.getSystemService(UsageStatsManager::class.java)?.appStandbyBucket else null
    } catch (e: Exception) {
        null
    }
    return HerSelfCheck.Facts(
        now = System.currentTimeMillis(),
        personaOn = active,
        serviceRunning = com.opendroid.ai.core.service.OpenDroidService.running,
        mindRunning = com.opendroid.ai.core.service.OpenDroidService.mindRunning,
        asleepByStop = try { com.opendroid.ai.core.alive.HerStart.book(context).asleep() } catch (e: Exception) { false },
        batteryExempt = PhoneHealth.unrestricted(context),
        runsInBackground = PhoneHealth.runsInBackground(context),
        exactAlarms = PhoneHealth.exactAlarms(context),
        standbyBucket = bucket,
        routeRefused = HostedDisclosure.needed(config),
        routeWhere = HostedDisclosure.destination(config),
        keyMissing = keyMissing,
        handsOn = com.opendroid.ai.accessibility.OpenDroidAccessibilityService.getInstance() != null,
        ownTimeOn = config.personaCheckInsEnabled && config.personaOwnTimeMaxPerDay > 0,
        entries = entries
    )
}

private fun appInfo(context: Context): Intent =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply { data = Uri.fromParts("package", context.packageName, null) }

private fun open(context: Context, intent: Intent) {
    try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) {
        try {
            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
        }
    }
}

/**
 * "WAITING FOR YOU" (1.0.28): what she would have done in public on his phone, held as drafts. Approve marks it
 * approved and puts her words on his clipboard for him to use himself; nothing is ever done in an app from here.
 */
@Composable
fun HerDraftsPanel() {
    val context = LocalContext.current
    val all by com.opendroid.ai.core.life.HerDrafts.drafts.collectAsState()
    val waiting = all.filter { it.status == com.opendroid.ai.core.life.HerDrafts.Status.WAITING }
    if (waiting.isEmpty()) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, AccentCyan, RoundedCornerShape(12.dp))
            .background(CardBackground, RoundedCornerShape(12.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text("WAITING FOR YOU: ${waiting.size} DRAFT(S)", fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = AccentCyan)
        Text(
            "I wanted to do these on your phone, but they would act in public as you, so I did not. Nothing here is ever done by me or the phone; Approve only copies my words for you to use yourself.",
            fontSize = 10.sp, color = TextSecondary
        )
        waiting.take(10).forEach { d ->
            Text(
                "${d.app}: ${d.what}" + (if (d.about.isNotBlank()) ", on \"${d.about}\"" else "") +
                    (if (d.words.isNotBlank()) "\nmy words: \"${d.words}\"" else "") + "  (${HerSelfCheck.ago(System.currentTimeMillis() - d.at)})",
                fontSize = 12.sp, color = TextPrimary
            )
            androidx.compose.foundation.layout.Row {
                TextButton(onClick = {
                    if (d.words.isNotBlank()) {
                        (context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager)
                            ?.setPrimaryClip(android.content.ClipData.newPlainText("Yume's words", d.words))
                    }
                    com.opendroid.ai.core.life.HerDrafts.approve(d.id)
                }) { Text("Approve", fontSize = 12.sp) }
                TextButton(onClick = { com.opendroid.ai.core.life.HerDrafts.throwAway(d.id) }) { Text("Throw away", fontSize = 12.sp) }
            }
        }
    }
}
