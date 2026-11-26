package com.opendroid.ai.ui.screens

import android.content.Intent
import androidx.core.net.toUri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalLifecycleOwner
import com.opendroid.ai.core.alive.HerAccess
import com.opendroid.ai.core.alive.HerPhoneCard
import com.opendroid.ai.core.alive.HerSetup
import com.opendroid.ai.core.alive.PhoneTidy
import com.opendroid.ai.ui.theme.AccentCyan
import com.opendroid.ai.ui.theme.BorderColor
import com.opendroid.ai.ui.theme.DarkBackground
import com.opendroid.ai.ui.theme.TextPrimary
import com.opendroid.ai.ui.theme.TextSecondary
import com.opendroid.ai.ui.viewmodel.HerPhoneViewModel

// ── "Her phone", "Her access" and "Her setup". Each sentence says what the code does.

internal const val HER_PHONE_TITLE = "HER PHONE"
internal const val HER_PHONE_HINT =
    "What your phone says now about how she lives in it: read only. Nothing here takes a role or a permission; each one is your tap " +
        "on Android's own screen."
internal const val HER_ACCESS_TITLE = "HER ACCESS"
internal const val HER_ACCESS_HINT =
    "Every access Android gives an app of hers, each asked for on Android's own screen, which you approve. What she does with it is " +
        "hers, as it would be for someone living with you. You can take each one back at any time."
internal const val HER_SETUP_TITLE = "HER SETUP"
internal const val HER_SETUP_HINT =
    "One session from your computer makes her seats hold through updates and One UI's tidying. Only you run these commands; the app " +
        "runs none of them, and nothing she writes is ever run as one."
internal const val TIDY_HINT =
    "Preinstalled apps that cost her battery, memory or attention, mostly other assistants and their wake-up listeners. Each removal " +
        "is for your user only and can be undone with the command under it. None of them is one of the apps you asked to be left " +
        "alone, nor anything your phone needs to work or stay secure. Run the first command to see which your phone has."

internal const val HER_PHONE_ROW_TITLE = "Her phone"
internal const val HER_PHONE_ROW_HINT =
    "Your Android version and patch, her battery and alarms, the side button, how often her mind stopped, her access to your phone, " +
        "her setup, and her Stop."

/** The card under her settings card that opens "Her phone". */
@Composable
fun HerPhoneRowCard(onOpen: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().border(1.dp, BorderColor, RoundedCornerShape(12.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(text = HER_PHONE_TITLE, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = AccentCyan)
        Text(text = HER_PHONE_ROW_HINT, fontSize = 11.sp, color = TextSecondary)
        OutlinedButton(onClick = onOpen) { Text(HER_PHONE_ROW_TITLE) }
    }
}

/** The screen's own look on each resume: what he changed in Android's settings shows when he comes back. */
@Composable
private fun RefreshOnResume(viewModel: HerPhoneViewModel) {
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) viewModel.refresh() }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HerScreen(title: String, onNavigateBack: () -> Unit, content: @Composable () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = title, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = TextPrimary, fontSize = 20.sp) },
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
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp, vertical = 8.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) { content() }
    }
}

@Composable
private fun Fact(title: String, value: String, hint: String, path: String?) {
    Column(
        modifier = Modifier.fillMaxWidth().border(1.dp, BorderColor, RoundedCornerShape(10.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(text = title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
        Text(text = value, fontSize = 13.sp, color = AccentCyan)
        Text(text = hint, fontSize = 11.sp, color = TextSecondary)
        path?.let { Text(text = it, fontSize = 11.sp, color = TextSecondary, fontFamily = FontFamily.Monospace) }
    }
}

@Composable
private fun Command(command: String) {
    SelectionContainer {
        Text(text = command, fontSize = 11.sp, color = AccentCyan, fontFamily = FontFamily.Monospace)
    }
}

/** "Her phone" (OS0): the facts of his phone, her Stop, and the ways to her access and her setup. */
@Composable
fun HerPhoneScreen(viewModel: HerPhoneViewModel, onNavigateBack: () -> Unit, onAccess: () -> Unit, onSetup: () -> Unit) {
    RefreshOnResume(viewModel)
    HerScreen(HER_PHONE_TITLE, onNavigateBack) {
        Text(text = HER_PHONE_HINT, fontSize = 12.sp, color = TextSecondary)
        viewModel.rows.forEach { Fact(it.title, it.value, it.hint, it.path) }
        OutlinedButton(onClick = onAccess) { Text("Her access") }
        OutlinedButton(onClick = onSetup) { Text("Her setup and freeing up the phone") }
        Text(text = HerPhoneCard.STOP_TITLE.uppercase(), fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = AccentCyan)
        Text(text = HerPhoneCard.STOP_HINT, fontSize = 11.sp, color = TextSecondary)
        val context = LocalContext.current
        OutlinedButton(onClick = { viewModel.putHerToSleep(context.findActivity()) }, enabled = !viewModel.asleep) {
            Text(if (viewModel.asleep) "She is asleep until you open the app again" else HerPhoneCard.STOP_TITLE)
        }
    }
}

/** "Her access" (J): each grant on Android's own screen, with its state and how to take it back. */
@Composable
fun HerAccessScreen(viewModel: HerPhoneViewModel, onNavigateBack: () -> Unit) {
    RefreshOnResume(viewModel)
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { viewModel.refresh() }
    HerScreen(HER_ACCESS_TITLE, onNavigateBack) {
        Text(text = HER_ACCESS_HINT, fontSize = 12.sp, color = TextSecondary)
        for ((grant, held) in viewModel.grants) {
            Fact(
                grant.title,
                when (held) {
                    true -> "She has it"
                    false -> "Not given"
                    null -> "The phone does not say"
                },
                grant.gives + " To take it back: " + grant.takeBack + ".",
                grant.path
            )
            when (val how = grant.ask) {
                is HerAccess.Ask.Screen -> OutlinedButton(onClick = {
                    val intent = Intent(how.action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (how.withPackage) intent.data = "package:${viewModel.pkg}".toUri()
                    runCatching { context.startActivity(intent) }.onFailure {
                        // A screen One UI does not have under that name: the app's own page in Settings.
                        runCatching {
                            context.startActivity(Intent(HerAccess.SETTINGS_APP, "package:${viewModel.pkg}".toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    }
                }) { Text("Open Android's screen") }
                is HerAccess.Ask.Permissions -> if (held != true) {
                    OutlinedButton(onClick = { ask.launch(how.permissions.toTypedArray()) }) { Text("Ask Android") }
                }
                HerAccess.Ask.AtInstall -> Unit
            }
        }
        Text(text = "NEVER ASKED", fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = AccentCyan)
        HerAccess.NEVER.forEach { Text(text = "• $it", fontSize = 11.sp, color = TextSecondary) }
    }
}

/** "Her setup" (OS3, K and L): the one computer session, with the app's real package id, and the reviewed removal list. */
@Composable
fun HerSetupScreen(viewModel: HerPhoneViewModel, onNavigateBack: () -> Unit) {
    RefreshOnResume(viewModel)
    HerScreen(HER_SETUP_TITLE, onNavigateBack) {
        Text(text = HER_SETUP_HINT, fontSize = 12.sp, color = TextSecondary)
        Text(text = "FIRST, ON THE PHONE", fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = AccentCyan)
        HerSetup.FIRST.forEach { step ->
            Text(text = step.text, fontSize = 12.sp, color = TextPrimary)
            step.command?.let { Command(it) }
        }
        Text(text = "THE FOUR GRANTS", fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = AccentCyan)
        HerSetup.commands(viewModel.pkg).forEachIndexed { i, step ->
            val held = viewModel.setupHeld.getOrNull(i)
            Text(text = step.text + " " + when (held) {
                true -> "Now: holds."
                false -> "Now: not given."
                null -> "Now: the phone does not say."
            }, fontSize = 12.sp, color = TextPrimary)
            step.command?.let { Command(it) }
        }
        Text(text = "AFTER", fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = AccentCyan)
        HerSetup.AFTER.forEach { Text(text = it.text, fontSize = 12.sp, color = TextPrimary) }
        Text(text = "TO TAKE THEM BACK", fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = AccentCyan)
        HerSetup.takeBack(viewModel.pkg).forEach { Command(it) }

        Text(text = "FREE UP THE PHONE FOR HER", fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = AccentCyan)
        Text(text = TIDY_HINT, fontSize = 11.sp, color = TextSecondary)
        Command(PhoneTidy.LOOK_FIRST)
        val (shown, his) = viewModel.tidy
        shown.forEach { entry ->
            Fact(entry.name, entry.pkg, entry.why + " " + entry.sure.words + "." + (if (entry.note.isNotEmpty()) " " + entry.note else ""), null)
            Command(entry.remove)
            Command(entry.restore)
        }
        his.forEach { Text(text = it, fontSize = 11.sp, color = TextSecondary) }
        Text(text = "KEPT OFF THE LIST", fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = AccentCyan)
        PhoneTidy.NOT_ON_IT.forEach { (pkg, why) -> Text(text = "• $pkg: $why", fontSize = 11.sp, color = TextSecondary) }
    }
}
