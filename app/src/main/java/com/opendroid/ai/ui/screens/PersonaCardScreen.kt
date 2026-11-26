package com.opendroid.ai.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opendroid.ai.ui.theme.AccentCyan
import com.opendroid.ai.ui.theme.AccentRed
import com.opendroid.ai.ui.theme.BorderColor
import com.opendroid.ai.ui.theme.DarkBackground
import com.opendroid.ai.ui.theme.TextPrimary
import com.opendroid.ai.ui.theme.TextSecondary
import com.opendroid.ai.ui.viewmodel.CardEditNotice
import com.opendroid.ai.ui.viewmodel.PersonaViewModel

/** The kinds a line handed to her may have, as the hint under the field names them. */
internal const val NOTE_KINDS_HINT = "kind is user, rel, me, thread, opinion or fix."

// ── Her notebook and her private thoughts on this screen. Each sentence says what the
// code does, and a test holds them against it.

/** Asked before her notebook is copied out: what the copy is for, and that it lets him read what she kept. */
internal const val COPY_NOTEBOOK_CONFIRM =
    "This puts every note she keeps on the clipboard as plain text. It is there for moving her to another " +
        "phone. Once it is copied you can read what she kept for herself, and so can whatever you paste it " +
        "into and a keyboard that reads the clipboard. Her private thoughts are not part of it."

/** Under the notebook's buttons: her thoughts are not part of the notebook and cannot be moved. */
internal const val THOUGHTS_STAY_LINE =
    "Her private thoughts are not in her notebook and cannot be copied or moved: they stay on this phone and " +
        "are gone when the app is uninstalled."

/** Over what the screen says of her own time: that it is times and counts, and nothing of hers. */
internal const val OWN_TIME_STATUS_HINT =
    "When her last moment was and what it came to, when the next is due, and whether attempts failed: times and " +
        "counts only. Nothing of what she wrote or thought is shown or read for it."

/** Over what the screen says of her mind as one stream: what is counted, since when, and that it is numbers only. */
internal const val MIND_STATUS_HINT =
    "What her mind has counted since it last started: its beats, and what became of her voice and of the lines she " +
        "had ready while the two of you talked. Counts and times only: nothing you or she said is shown or read for it. " +
        "Each time her mind starts again it counts from nothing."

/** Over what the screen says of her own life: that it is counts, times and places, and nothing of hers. */
internal const val OWN_LIFE_STATUS_HINT =
    "Her calls on her own in the last 24 hours with an estimated price, what she is doing now, her outings and " +
        "how many things she wonders about: counts, times and places only. Nothing she wrote, read or thought is " +
        "shown. \"Her day\" lists what she did, entry by entry."

/** Over the button that empties them: what they are and that nothing shows them. */
internal const val THOUGHTS_HINT =
    "What she thinks in her own time, and the lines of a reply she keeps to herself, are stored on this phone " +
        "for her alone. The app shows them nowhere, here neither: this screen knows only how many there are " +
        "and since when."

/** Asked before her private thoughts are deleted: what goes, and that the app cannot show them first. */
internal const val EMPTY_THOUGHTS_CONFIRM =
    "Everything she has thought for herself is deleted from this phone and cannot be brought back. The app " +
        "cannot show you any of it first: her thoughts are shown nowhere. She will not have them in her next " +
        "reply or her next moment of her own."

/**
 * Asked before her notebook is emptied: what goes with it, her archive above all, which is
 * the one thing the app otherwise never deletes and which copying does not take along.
 * [archived] is how many rows the archive holds, null while that is being read.
 */
internal fun emptyNotebookConfirm(archived: Int?): String {
    val count = when (archived) {
        null -> ""
        0 -> ": none now"
        1 -> ": 1 now"
        else -> ": $archived now"
    }
    return "Every note she has written or was given is deleted from this phone and cannot be brought back. Her " +
        "archive goes too (the old text of notes she wrote over, and the notes she let go$count), and so does how " +
        "she feels. She will not know any of it in her next reply. Copying the notebook does not take the archive " +
        "along: copy it first if you want to keep her notes."
}

/**
 * Puts [text] on the clipboard, marked as sensitive, so that Android 13 and later keep
 * it out of the preview they show after a copy. Her notebook holds what she knows about
 * the owner.
 */
private fun copyToClipboard(context: Context, text: String) {
    val clip = ClipData.newPlainText("notebook", text)
    // The name of ClipDescription.EXTRA_IS_SENSITIVE, which older versions do not have.
    clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
}

/**
 * What is said about a saved edit of the card, in the words both screens use, or null
 * when there is nothing to say. A saved edit takes the place of the built-in card for
 * good, so when a new version of the app ships another built-in card the owner is
 * told, instead of running on the old text without knowing.
 */
internal fun cardEditNoticeText(notice: CardEditNotice?): String? = when (notice) {
    CardEditNotice.BUILT_IN_CHANGED ->
        "The built-in card has changed since your edit. She runs on your edit, so what is new in the built-in card is not in use."
    CardEditNotice.CANNOT_TELL ->
        "Your edit was saved before the app kept track of the built-in card, so it cannot tell whether the built-in card has changed since. She runs on your edit."
    CardEditNotice.NONE, null -> null
}

/** What is asked before a button throws text of his away: the question, what will happen, and the word that goes ahead. */
internal class DiscardQuestion(val title: String, val text: String, val confirm: String)

/**
 * What "Restore built-in" asks before it does anything. With a saved edit
 * ([usesSavedEdit]) it deletes that edit for good, which is the same act as "Use the new
 * one" under the notice and is asked in the same words. Without one it only takes back
 * what he has typed and not saved.
 */
internal fun restoreBuiltInQuestion(usesSavedEdit: Boolean): DiscardQuestion = if (usesSavedEdit) {
    DiscardQuestion(
        title = "Remove your edit?",
        text = "She will run on the built-in card. Your edited text is deleted and is not kept anywhere else.",
        confirm = "Remove my edit"
    )
} else {
    DiscardQuestion(
        title = "Discard what you typed?",
        text = "The editor goes back to the built-in card, which is the one she runs on. What you typed is not kept anywhere.",
        confirm = "Discard it"
    )
}

/** The notice of [cardEditNoticeText] with its two choices. Shows nothing when there is nothing to say. */
@Composable
internal fun CardEditNoticeRow(notice: CardEditNotice?, onUseBuiltIn: () -> Unit, onKeepMine: () -> Unit) {
    val text = cardEditNoticeText(notice) ?: return
    var confirmRemoval by remember { mutableStateOf(false) }
    Column {
        Text(text = text, fontSize = 12.sp, color = AccentCyan)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { confirmRemoval = true }) {
                Text(if (notice == CardEditNotice.BUILT_IN_CHANGED) "Use the new one" else "Use the built-in one", color = TextPrimary)
            }
            TextButton(onClick = onKeepMine) { Text("Keep mine", color = TextPrimary) }
        }
    }
    if (confirmRemoval) {
        DiscardDialog(restoreBuiltInQuestion(usesSavedEdit = true), onConfirm = onUseBuiltIn) { confirmRemoval = false }
    }
}

/** Asks [question] and calls [onConfirm] only on a yes. [onClose] takes the dialog away either way. */
@Composable
private fun DiscardDialog(question: DiscardQuestion, onConfirm: () -> Unit, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(question.title) },
        text = { Text(question.text) },
        confirmButton = {
            TextButton(onClick = {
                onClose()
                onConfirm()
            }) { Text(question.confirm) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } }
    )
}

/**
 * Where the owner reads and edits the character card that drives the persona's chat
 * replies, hands her notes, copies or empties her notebook, and can delete her private
 * thoughts, which this screen never shows.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PersonaCardScreen(viewModel: PersonaViewModel, onNavigateBack: () -> Unit, onOpenHerDay: () -> Unit = {}) {
    val context = LocalContext.current
    var askAboutUnsaved by remember { mutableStateOf(false) }
    var confirmEmpty by remember { mutableStateOf(false) }
    var confirmRestore by remember { mutableStateOf(false) }
    var confirmCopy by remember { mutableStateOf(false) }
    var confirmEmptyThoughts by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        viewModel.loadThoughtsCount()
        viewModel.loadOwnTimeStatus()
        viewModel.loadMindStatus()
        viewModel.loadOwnLifeStatus()
    }
    // Back, by gesture or by the arrow, does not throw away an edit without asking.
    val leave: () -> Unit = {
        if (viewModel.hasUnsavedChanges) {
            askAboutUnsaved = true
        } else {
            onNavigateBack()
        }
    }
    BackHandler(enabled = viewModel.hasUnsavedChanges) { askAboutUnsaved = true }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "CHARACTER CARD",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary,
                        fontSize = 20.sp
                    )
                },
                navigationIcon = {
                    IconButton(onClick = leave) {
                        Icon(imageVector = Icons.Default.ArrowBack, contentDescription = "Back", tint = TextPrimary)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
            )
        },
        containerColor = DarkBackground
    ) { padding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
        ) {
            // The card keeps half of the screen and never less than a field one can read
            // in. Everything else scrolls, so nothing is pushed off the screen by the keyboard.
            val editorHeight = maxOf(240.dp, maxHeight * 0.5f)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (viewModel.isLoading) {
                    CircularProgressIndicator(color = AccentCyan)
                    return@Column
                }
                LaunchedEffect(Unit) { viewModel.loadLibrarySummary() }
                Text(
                    text = "This text is who she is. It goes with every reply of hers, and pages of her other files join it when they fit what is being said. " +
                        "{{owner}} stands for your profile name. Changes apply from her next reply.",
                    fontSize = 11.sp,
                    color = TextSecondary
                )
                if (viewModel.librarySummary.isNotEmpty()) {
                    Text(text = viewModel.librarySummary, fontSize = 11.sp, color = TextSecondary)
                }
                CardEditNoticeRow(
                    notice = viewModel.editNotice,
                    onUseBuiltIn = viewModel::restoreBundled,
                    onKeepMine = viewModel::keepEdit
                )
                Text(
                    text = (if (viewModel.usesSavedEdit) "Using your saved edit" else "Using the built-in card") +
                        " · ${viewModel.cardText.length} characters" +
                        if (viewModel.hasUnsavedChanges) " · not saved" else "",
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = if (viewModel.hasUnsavedChanges) AccentCyan else TextSecondary
                )
                if (viewModel.cardError.isNotEmpty()) {
                    Text(text = viewModel.cardError, fontSize = 12.sp, color = AccentRed)
                }
                OutlinedTextField(
                    value = viewModel.cardText,
                    onValueChange = viewModel::onTextChange,
                    textStyle = TextStyle(fontSize = 13.sp, fontFamily = FontFamily.Monospace, color = TextPrimary),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = AccentCyan,
                        unfocusedBorderColor = BorderColor,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(editorHeight)
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = { viewModel.save() },
                        enabled = viewModel.hasUnsavedChanges,
                        colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = DarkBackground),
                        modifier = Modifier.weight(1f)
                    ) { Text("Save") }
                    // It stands next to Save and deletes his text: it asks first.
                    OutlinedButton(
                        onClick = { confirmRestore = true },
                        enabled = viewModel.usesSavedEdit || viewModel.hasUnsavedChanges,
                        modifier = Modifier.weight(1f)
                    ) { Text("Restore built-in", color = TextPrimary) }
                }

                Text(
                    text = "HER NOTEBOOK",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = AccentCyan,
                    modifier = Modifier.padding(top = 8.dp)
                )
                OutlinedTextField(
                    value = viewModel.notesDraft,
                    onValueChange = viewModel::onNotesDraftChange,
                    label = { Text("Give her notes (one per line: kind | key | note)", fontSize = 12.sp) },
                    placeholder = { Text("user | birthday | his birthday is in march", fontSize = 12.sp, color = TextSecondary) },
                    textStyle = TextStyle(fontSize = 13.sp, fontFamily = FontFamily.Monospace, color = TextPrimary),
                    minLines = 2,
                    maxLines = 5,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = AccentCyan,
                        unfocusedBorderColor = BorderColor,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = viewModel.notesStatus.ifEmpty {
                        "Goes straight into her notebook on this phone and nowhere else. $NOTE_KINDS_HINT Written as she would write it: \"i\" is her, \"he\" is you."
                    },
                    fontSize = 11.sp,
                    color = if (viewModel.notesStatus.isEmpty()) TextSecondary else AccentCyan
                )
                OutlinedButton(
                    onClick = viewModel::giveNotes,
                    enabled = viewModel.notesDraft.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Add to her notebook", color = TextPrimary) }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = { confirmCopy = true },
                        modifier = Modifier.weight(1f)
                    ) { Text("Copy her notebook", color = TextPrimary) }
                    OutlinedButton(
                        onClick = {
                            viewModel.loadArchiveCount()
                            confirmEmpty = true
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Empty her notebook", color = AccentRed) }
                }
                Text(
                    text = "Copy puts all her notes on the clipboard as kind | key | note lines, the form the field above takes. " +
                        "That is how her notebook is moved to another phone: copy here, paste there, add, and do it " +
                        "there before you first talk to her. The first line says the notebook has had its starting " +
                        "notes, so they are not written into it again. " +
                        "Whatever you paste into, and a keyboard that reads the clipboard, gets to read them.",
                    fontSize = 11.sp,
                    color = TextSecondary
                )
                Text(text = THOUGHTS_STAY_LINE, fontSize = 11.sp, color = TextSecondary)

                Text(
                    text = "HER OWN TIME",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = AccentCyan,
                    modifier = Modifier.padding(top = 8.dp)
                )
                Text(text = OWN_TIME_STATUS_HINT, fontSize = 11.sp, color = TextSecondary)
                // Times and counts only: nothing she wrote or thought is read for these lines.
                viewModel.ownTimeLines.forEach { line ->
                    Text(text = line, fontSize = 11.sp, color = TextSecondary)
                }

                Text(
                    text = "HER MIND, ONE STREAM",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = AccentCyan,
                    modifier = Modifier.padding(top = 8.dp)
                )
                Text(text = MIND_STATUS_HINT, fontSize = 11.sp, color = TextSecondary)
                // Counts and times only: a copy of her mind's numbers, and nothing said or heard, is read for these lines.
                viewModel.mindLines.forEach { line ->
                    Text(text = line, fontSize = 11.sp, color = TextSecondary)
                }

                Text(
                    text = "HER OWN LIFE",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = AccentCyan,
                    modifier = Modifier.padding(top = 8.dp)
                )
                Text(text = OWN_LIFE_STATUS_HINT, fontSize = 11.sp, color = TextSecondary)
                // Counts, times and places only: nothing she wrote, read or thought is read for these lines.
                viewModel.ownLifeLines.forEach { line ->
                    Text(text = line, fontSize = 11.sp, color = TextSecondary)
                }
                OutlinedButton(
                    onClick = onOpenHerDay,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Her day", color = TextPrimary) }

                Text(
                    text = "HER PRIVATE THOUGHTS",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = AccentCyan,
                    modifier = Modifier.padding(top = 8.dp)
                )
                Text(text = THOUGHTS_HINT, fontSize = 11.sp, color = TextSecondary)
                // How many and since when, and nothing else: none of what they say is read for this screen.
                Text(
                    text = viewModel.thoughtsStatus.ifEmpty { viewModel.thoughtsLine },
                    fontSize = 11.sp,
                    color = if (viewModel.thoughtsStatus.isEmpty()) TextSecondary else AccentCyan
                )
                OutlinedButton(
                    onClick = { confirmEmptyThoughts = true },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Empty her private thoughts", color = AccentRed) }
            }
        }
    }

    if (askAboutUnsaved) {
        AlertDialog(
            onDismissRequest = { askAboutUnsaved = false },
            title = { Text("Your changes are not saved") },
            text = { Text("Save them before you leave, or leave without them?") },
            confirmButton = {
                TextButton(onClick = {
                    askAboutUnsaved = false
                    // Leaves only once the text is stored; a failed save keeps the screen and says why.
                    viewModel.save(then = onNavigateBack)
                }) { Text("Save") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        askAboutUnsaved = false
                        onNavigateBack()
                    }) { Text("Discard") }
                    TextButton(onClick = { askAboutUnsaved = false }) { Text("Keep editing") }
                }
            }
        )
    }

    if (confirmRestore) {
        DiscardDialog(restoreBuiltInQuestion(viewModel.usesSavedEdit), onConfirm = viewModel::restoreBundled) {
            confirmRestore = false
        }
    }

    if (confirmCopy) {
        AlertDialog(
            onDismissRequest = { confirmCopy = false },
            title = { Text("Copy her notebook?") },
            text = { Text(COPY_NOTEBOOK_CONFIRM) },
            confirmButton = {
                TextButton(onClick = {
                    confirmCopy = false
                    viewModel.copyNotebook { text -> copyToClipboard(context, text) }
                }) { Text("Copy it") }
            },
            dismissButton = { TextButton(onClick = { confirmCopy = false }) { Text("Cancel") } }
        )
    }

    if (confirmEmptyThoughts) {
        AlertDialog(
            onDismissRequest = { confirmEmptyThoughts = false },
            title = { Text("Empty her private thoughts?") },
            text = { Text(EMPTY_THOUGHTS_CONFIRM) },
            confirmButton = {
                TextButton(onClick = {
                    confirmEmptyThoughts = false
                    viewModel.emptyThoughts()
                }) { Text("Empty them", color = AccentRed) }
            },
            dismissButton = { TextButton(onClick = { confirmEmptyThoughts = false }) { Text("Cancel") } }
        )
    }

    if (confirmEmpty) {
        AlertDialog(
            onDismissRequest = { confirmEmpty = false },
            title = { Text("Empty her notebook?") },
            text = { Text(emptyNotebookConfirm(viewModel.archivedCount)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmEmpty = false
                    viewModel.emptyNotebook()
                }) { Text("Empty it", color = AccentRed) }
            },
            dismissButton = { TextButton(onClick = { confirmEmpty = false }) { Text("Cancel") } }
        )
    }
}
