package com.opendroid.ai.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opendroid.ai.ui.theme.AccentCyan
import com.opendroid.ai.ui.theme.BorderColor
import com.opendroid.ai.ui.theme.DarkBackground
import com.opendroid.ai.ui.theme.TextPrimary
import com.opendroid.ai.ui.theme.TextSecondary
import com.opendroid.ai.ui.viewmodel.PersonaPicturesViewModel

/**
 * Where the owner keeps her pictures: the ones that show how she looks, each with its
 * caption, and the one background picture with the text that lies under her awareness.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PersonaPicturesScreen(viewModel: PersonaPicturesViewModel, onNavigateBack: () -> Unit) {
    val selfPictures by viewModel.selfPictures.collectAsState()
    val background by viewModel.background.collectAsState()
    val modelSeesPictures by viewModel.modelSeesPictures.collectAsState()
    val whyNoPicture by viewModel.whyNoPicture.collectAsState()
    val sheIsOn by viewModel.sheIsOn.collectAsState()
    val whereAPictureGoes by viewModel.whereAPictureGoes.collectAsState()
    val underEnabled by viewModel.underEnabled.collectAsState()
    val unlistedFiles by viewModel.unlistedFiles.collectAsState()

    // The system photo picker hands over the one picture he picks. It needs no storage permission.
    val imagesOnly = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
    val pickSelfPicture = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) viewModel.addSelfPicture(uri)
    }
    val pickBackgroundPicture = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) viewModel.setBackgroundPicture(uri)
    }

    // Back, by gesture or by the arrow, does not throw away what is on the screen and
    // stored nowhere without asking: his wording, a reading, a caption, her words.
    var askBeforeLeaving by remember { mutableStateOf(false) }
    val unsaved = viewModel.unsaved
    val leave: () -> Unit = { if (unsaved.nothing) onNavigateBack() else askBeforeLeaving = true }
    BackHandler(enabled = !unsaved.nothing) { askBeforeLeaving = true }
    // The picture he pressed Remove on, until he has said that he means it.
    var removing by remember { mutableStateOf<PersonaPicturesViewModel.Shown?>(null) }
    var removingIsBackground by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "HER PICTURES",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary,
                        fontSize = 20.sp
                    )
                },
                navigationIcon = {
                    IconButton(onClick = leave) {
                        Icon(imageVector = Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
            )
        },
        containerColor = DarkBackground
    ) { padding ->
        LaunchedEffect(Unit) { viewModel.loadUnderText() }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Note(
                    "Her pictures are kept on this phone only, in the app's own storage. They are not in the gallery, " +
                        "no other app can read them and they are not in any backup. A picture is copied in, scaled down, " +
                        "when you add it; your original stays where it was and is not touched."
                )
                if (whereAPictureGoes.isNotEmpty()) Note(whereAPictureGoes)
                if (unlistedFiles > 0) {
                    // Left by a list that could not be read or written in full. The app deletes
                    // a picture only when he removes it, so these wait for him.
                    Note(
                        "$unlistedFiles picture ${if (unlistedFiles == 1) "file" else "files"} in the app's storage " +
                            "${if (unlistedFiles == 1) "is" else "are"} not in the lists below: the list of her " +
                            "pictures does not name ${if (unlistedFiles == 1) "it" else "them"}, because it could not " +
                            "be read or written in full. Kept as ${if (unlistedFiles == 1) "it is" else "they are"}, " +
                            "never shown to her and sent nowhere. The app does not delete a picture by itself."
                    )
                    OutlinedButton(onClick = viewModel::deleteUnlistedFiles, modifier = Modifier.fillMaxWidth()) {
                        Text(if (unlistedFiles == 1) "Delete that file" else "Delete those files", color = TextPrimary)
                    }
                }

                SectionTitle("HOW SHE LOOKS")
                Note(
                    "Pictures of her. Where her model reads images she is shown one on her first reply in a chat and " +
                        "whenever you talk about how she looks, so that she knows herself by sight. In every other " +
                        "reply she is told in words what is on them. Those words are the captions: under each picture " +
                        "stands what is on it, the way she would say it."
                )
                Note(viewModel.sourcesNote)
                selfPictures.forEach { picture ->
                    SelfPictureCard(
                        picture = picture,
                        viewModel = viewModel,
                        canLook = modelSeesPictures && sheIsOn,
                        looking = viewModel.lookingAt == picture.id,
                        onRemove = {
                            removingIsBackground = false
                            removing = picture
                        }
                    )
                }
                // His pictures count against his room; the ones she made and the reference pictures have room of their own.
                val his = selfPictures.count { !it.made && !it.reference }
                val hers = selfPictures.count { it.made }
                val references = selfPictures.count { it.reference }
                OutlinedButton(
                    onClick = { pickSelfPicture.launch(imagesOnly) },
                    enabled = his < viewModel.maxSelfPictures && !viewModel.adding,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Add a picture", color = TextPrimary) }
                Note(
                    (if (his >= viewModel.maxSelfPictures) {
                        "You have added ${viewModel.maxSelfPictures} pictures of her, which is as many as fit. Remove one to add another."
                    } else {
                        "$his of ${viewModel.maxSelfPictures} added by you."
                    }) + (if (hers > 0) " $hers made by her (she keeps her newest ${viewModel.maxMadePictures})." else "") +
                        if (references > 0) " $references reference pictures (room for ${viewModel.maxReferences})." else ""
                )
                if (selfPictures.isNotEmpty() && !(modelSeesPictures && sheIsOn)) {
                    Note(
                        if (!sheIsOn) {
                            "\"Let her look\" is off: she is switched off in Settings, so there is nobody to look."
                        } else {
                            PersonaPicturesViewModel.buttonIsOffLine("Let her look", whyNoPicture)
                        }
                    )
                }

                SectionTitle("WHAT MADE HER")
                Note(PersonaPicturesViewModel.BACKGROUND_NOTE)
                background?.let { picture ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        PictureThumbnail(picture.id, viewModel, "The background picture")
                        OutlinedButton(onClick = {
                            removingIsBackground = true
                            removing = picture
                        }) { Text("Remove", color = TextPrimary) }
                    }
                }
                OutlinedButton(
                    onClick = { pickBackgroundPicture.launch(imagesOnly) },
                    enabled = !viewModel.adding,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (background == null) "Add the background picture" else "Replace the background picture", color = TextPrimary)
                }
                OutlinedButton(
                    onClick = viewModel::readBackgroundIntoText,
                    enabled = background != null && modelSeesPictures && !viewModel.readingBackground,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (viewModel.readingBackground) {
                        CircularProgressIndicator(color = AccentCyan, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                    } else {
                        Text("Read the picture into the text", color = TextPrimary)
                    }
                }
                Note(
                    when {
                        !modelSeesPictures ->
                            PersonaPicturesViewModel.buttonIsOffLine("Read the picture into the text", whyNoPicture)
                        background == null -> "Add the background picture first, or type the text yourself."
                        else ->
                            "Sends the background picture once to the model on her route, without her card and not in her " +
                                "voice, and puts what it writes down into the box below for you to check and save."
                    }
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = "Keep this under her awareness in every reply",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = TextPrimary
                        )
                        Text(
                            text = "Off: the text below is kept but left out of her prompt.",
                            fontSize = 12.sp,
                            color = TextSecondary
                        )
                    }
                    Switch(
                        checked = underEnabled,
                        onCheckedChange = viewModel::setUnderEnabled,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = TextPrimary,
                            checkedTrackColor = TextPrimary.copy(alpha = 0.5f)
                        )
                    )
                }
                Text(
                    text = when {
                        viewModel.underHasUnsavedChanges -> "Your wording · ${viewModel.underText.length} characters · not saved"
                        viewModel.underIsOwnWording -> "Your saved wording · ${viewModel.underText.length} characters"
                        viewModel.underText.isBlank() -> "Her files have no such text in this build, and you have saved none"
                        else -> "The text from her files · ${viewModel.underText.length} characters · press Edit to start from it"
                    },
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = if (viewModel.underHasUnsavedChanges) AccentCyan else TextSecondary
                )
                OutlinedTextField(
                    value = viewModel.underText,
                    onValueChange = viewModel::onUnderTextChange,
                    readOnly = !viewModel.underEditing,
                    textStyle = TextStyle(fontSize = 13.sp, fontFamily = FontFamily.Monospace, color = TextPrimary),
                    colors = fieldColors(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp, max = 420.dp)
                )
                Note("{{owner}} stands for your profile name. Changes apply from her next reply.")
                if (viewModel.underEditing) {
                    Button(
                        onClick = viewModel::saveUnderText,
                        enabled = viewModel.underHasUnsavedChanges,
                        colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = DarkBackground),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Save") }
                } else {
                    Button(
                        onClick = viewModel::startEditingUnderText,
                        colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = DarkBackground),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Edit") }
                }
                if (viewModel.canUndoReading) {
                    OutlinedButton(onClick = viewModel::undoReading, modifier = Modifier.fillMaxWidth()) {
                        Text("Undo the reading", color = TextPrimary)
                    }
                }
                OutlinedButton(
                    onClick = viewModel::backToTextFromHerFiles,
                    enabled = viewModel.underIsOwnWording || viewModel.underEditing,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Back to the text from her files", color = TextPrimary) }
            }
            // Outside the scrolling part, so it is in sight wherever he is on the screen:
            // what the last button did, or in plain words why it did nothing.
            if (viewModel.status.isNotEmpty()) {
                Text(
                    text = viewModel.status,
                    fontSize = 12.sp,
                    color = AccentCyan,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
        }
    }

    // The question is only up while there is something to ask about: a look that came
    // back with nothing while it was open leaves nothing to lose.
    LaunchedEffect(unsaved.nothing) { if (unsaved.nothing) askBeforeLeaving = false }
    if (askBeforeLeaving && !unsaved.nothing) {
        AlertDialog(
            onDismissRequest = { askBeforeLeaving = false },
            title = { Text("Not everything here is saved") },
            text = { Text(PersonaPicturesViewModel.leavingLine(unsaved)) },
            confirmButton = {
                if (unsaved.hisTyping) {
                    TextButton(onClick = {
                        askBeforeLeaving = false
                        // Leaves only once it is stored; a failed save keeps the screen and says why.
                        viewModel.saveTypedThen(onNavigateBack)
                    }) { Text("Save what I typed") }
                } else {
                    TextButton(onClick = {
                        askBeforeLeaving = false
                        onNavigateBack()
                    }) { Text("Leave") }
                }
            },
            dismissButton = {
                Row {
                    if (unsaved.hisTyping) {
                        TextButton(onClick = {
                            askBeforeLeaving = false
                            onNavigateBack()
                        }) { Text("Discard") }
                    }
                    TextButton(onClick = { askBeforeLeaving = false }) { Text("Stay") }
                }
            }
        )
    }

    removing?.let { picture ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(if (removingIsBackground) "Remove the background picture?" else "Remove this picture of her?") },
            text = {
                Text(
                    if (removingIsBackground) {
                        PersonaPicturesViewModel.REMOVE_BACKGROUND_QUESTION
                    } else {
                        PersonaPicturesViewModel.REMOVE_PICTURE_QUESTION
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    viewModel.remove(picture.id)
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Keep it") } }
        )
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = AccentCyan,
    unfocusedBorderColor = BorderColor,
    focusedTextColor = TextPrimary,
    unfocusedTextColor = TextPrimary
)

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        fontFamily = FontFamily.Monospace,
        color = AccentCyan,
        modifier = Modifier.padding(top = 10.dp)
    )
}

@Composable
private fun Note(text: String) {
    Text(text = text, fontSize = 11.sp, color = TextSecondary)
}

/** A stored picture, small. Decoded off the main thread; an empty box until it is there or when its file is gone. */
@Composable
private fun PictureThumbnail(id: String, viewModel: PersonaPicturesViewModel, description: String) {
    val image by produceState<ImageBitmap?>(initialValue = null, key1 = id) {
        value = viewModel.thumbnail(id)?.asImageBitmap()
    }
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier = Modifier
            .size(96.dp)
            .clip(shape)
            .border(1.dp, BorderColor, shape)
    ) {
        image?.let {
            Image(
                bitmap = it,
                contentDescription = description,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

/** One picture of her: the picture, its caption to edit, who wrote the caption, and what can be done with it. */
@Composable
private fun SelfPictureCard(
    picture: PersonaPicturesViewModel.Shown,
    viewModel: PersonaPicturesViewModel,
    canLook: Boolean,
    looking: Boolean,
    onRemove: () -> Unit
) {
    // The draft is kept by the view model while he types, so that leaving the screen can
    // ask about it. It starts over from the stored caption whenever that changes, which
    // is also how a caption she wrote shows up.
    val draft = viewModel.captionDraft(picture.id, picture.caption)
    // Asked of the caption as it would be stored: a space or an empty line at its end
    // is not kept, so it is nothing to save and does not make her words his.
    val changed = PersonaPicturesViewModel.captionChanged(draft, picture.caption)
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .border(1.dp, BorderColor, shape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PictureThumbnail(picture.id, viewModel, "A picture of her")
            OutlinedTextField(
                value = draft,
                onValueChange = { viewModel.onCaptionChange(picture.id, it) },
                label = { Text("What is on it, the way she would say it", fontSize = 12.sp) },
                textStyle = TextStyle(fontSize = 13.sp, color = TextPrimary),
                minLines = 2,
                maxLines = 5,
                colors = fieldColors(),
                modifier = Modifier.weight(1f)
            )
        }
        Text(
            text = when {
                changed -> "${draft.length} of ${viewModel.maxCaptionChars} characters · not saved"
                picture.caption.isBlank() -> "No caption yet"
                picture.captionIsHers -> "Written by her, when she looked at it"
                picture.captionIsTheApps -> "Named by the app"
                else -> "Written by you"
            },
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            color = if (changed) AccentCyan else TextSecondary
        )
        // What it is to her other pictures, and the one change he can make to that.
        if (picture.provenance.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = picture.provenance,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = TextSecondary,
                    modifier = Modifier.weight(1f)
                )
                picture.choice?.let { choice ->
                    OutlinedButton(
                        onClick = { viewModel.setProvenance(picture.id, choice.to) },
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) { Text(choice.label, color = TextPrimary, maxLines = 1, fontSize = 12.sp) }
                }
            }
        }
        // What she said when she looked, until he makes it the caption or leaves the caption as it is.
        viewModel.herLines[picture.id]?.let { said ->
            Text(text = "She said: $said", fontSize = 13.sp, color = TextPrimary)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { viewModel.keepHerLine(picture.id) },
                    colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = DarkBackground),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    modifier = Modifier.weight(1.3f)
                ) { Text("Keep what she said", maxLines = 1) }
                OutlinedButton(
                    onClick = { viewModel.dropHerLine(picture.id) },
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    modifier = Modifier.weight(1f)
                ) { Text("Leave the caption", color = TextPrimary, maxLines = 1) }
            }
        }
        // Three buttons side by side have to fit a narrow phone: they share the width and keep their padding small.
        val tight = PaddingValues(horizontal = 8.dp)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = { viewModel.saveCaption(picture.id, draft) },
                enabled = changed,
                colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = DarkBackground),
                contentPadding = tight,
                modifier = Modifier.weight(1f)
            ) { Text("Save", maxLines = 1) }
            OutlinedButton(
                onClick = { viewModel.letHerLook(picture.id) },
                enabled = canLook && viewModel.lookingAt == null,
                contentPadding = tight,
                modifier = Modifier.weight(1.4f)
            ) {
                if (looking) {
                    CircularProgressIndicator(color = AccentCyan, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                } else {
                    Text("Let her look", color = TextPrimary, maxLines = 1)
                }
            }
            OutlinedButton(
                onClick = onRemove,
                contentPadding = tight,
                modifier = Modifier.weight(1.1f)
            ) { Text("Remove", color = TextPrimary, maxLines = 1) }
        }
    }
}
