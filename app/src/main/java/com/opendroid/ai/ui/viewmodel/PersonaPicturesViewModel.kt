package com.opendroid.ai.ui.viewmodel

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opendroid.ai.core.agent.ChatErrorUiState
import com.opendroid.ai.core.agent.guidance
import com.opendroid.ai.core.agent.title
import com.opendroid.ai.core.llm.RouteClassifier
import com.opendroid.ai.core.llm.RoutePrivacy
import com.opendroid.ai.core.llm.allows
import com.opendroid.ai.core.persona.PersonaEngine
import com.opendroid.ai.core.persona.PersonaLibrary
import com.opendroid.ai.core.persona.PersonaPicture
import com.opendroid.ai.core.persona.PersonaPictureRules
import com.opendroid.ai.core.persona.PersonaPictures
import com.opendroid.ai.core.persona.PersonaStore
import com.opendroid.ai.core.persona.PictureReading
import com.opendroid.ai.core.persona.PictureSources
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.repository.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Backs the screen with her pictures: the pictures of herself with their captions, the
 * one background picture, and the text that lies under her awareness.
 *
 * Everything here stays on the phone except the two things the owner starts by hand:
 * "Let her look" and "Read the picture into the text" each send one picture to the model
 * on her route, through the same gate as every other request.
 */
@HiltViewModel
class PersonaPicturesViewModel @Inject constructor(
    private val pictures: PersonaPictures,
    private val store: PersonaStore,
    private val library: PersonaLibrary,
    private val engine: PersonaEngine,
    private val settingsRepository: SettingsRepository
) : ViewModel() {

    /**
     * One picture as the screen lists it: with what it is to her other pictures ([provenance],
     * [PictureSources.line]) and the one change he can make to that, where there is one ([choice]).
     */
    data class Shown(
        val id: String,
        val caption: String,
        val captionIsHers: Boolean,
        val made: Boolean = false,
        val provenance: String = "",
        val choice: PictureSources.Choice? = null,
        /** A picture that came with the app or a reference sheet: room of their own, not his. */
        val reference: Boolean = false,
        /** The app named it as it made it or put it in; neither he nor she wrote the caption. */
        val captionIsTheApps: Boolean = false
    )

    private fun shown(picture: PersonaPicture) = Shown(
        id = picture.id,
        caption = picture.caption,
        captionIsHers = picture.captionBy == PersonaPicture.CaptionBy.HER,
        made = picture.made,
        provenance = if (picture.kind == PersonaPicture.Kind.SELF) PictureSources.line(picture) else "",
        choice = PictureSources.choice(picture),
        reference = PersonaPictureRules.isReference(picture),
        captionIsTheApps = picture.captionBy == PersonaPicture.CaptionBy.APP
    )

    /** The pictures of herself, in the order they were added. */
    val selfPictures: StateFlow<List<Shown>> = pictures.pictures
        .map { all -> all.filter { it.kind == PersonaPicture.Kind.SELF }.map(::shown) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The one background picture, or null when there is none. */
    val background: StateFlow<Shown?> = pictures.pictures
        .map { all -> all.firstOrNull { it.kind == PersonaPicture.Kind.BACKGROUND }?.let(::shown) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val maxSelfPictures: Int = PersonaPictureRules.MAX_SELF

    /** Said once where her pictures are listed: which of them are ever a base for a new one ([PictureSources]). */
    val sourcesNote: String = PictureSources.RULE_NOTE

    /** How many reference pictures are kept: the ones that came with the app and the sheets. */
    val maxReferences: Int = PersonaPictureRules.MAX_REFERENCES

    /** How many pictures she made of herself are kept: they have room of their own and never take his. */
    val maxMadePictures: Int = PersonaPictureRules.MAX_MADE
    val maxCaptionChars: Int = PersonaPictureRules.MAX_CAPTION_CHARS

    /** Whether the model on her route can be sent a picture as things are set. Both buttons that send one hang on it. */
    val modelSeesPictures: StateFlow<Boolean> = settingsRepository.llmConfig
        .map { engine.chatSeesImages(it) }
        .stateIn(viewModelScope, WHILE_SHOWN, false)

    /**
     * Why her model is sent no picture as things are set, with what he can do about it,
     * or an empty text when it is sent them. Stands under the two buttons that are off then.
     */
    val whyNoPicture: StateFlow<String> = settingsRepository.llmConfig
        .map { whyNoPicture(it).orEmpty() }
        .stateIn(viewModelScope, WHILE_SHOWN, "")

    /** Whether she is switched on and has a card: without her there is nobody to look. */
    val sheIsOn: StateFlow<Boolean> = settingsRepository.llmConfig
        .map { engine.isActive(it) }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, WHILE_SHOWN, false)

    /** Where a picture goes when she is shown it, in plain words for the top of the screen. */
    val whereAPictureGoes: StateFlow<String> = settingsRepository.llmConfig
        .combine(engine.pictureRefusals) { config, _ -> whereAPictureGoes(config, engine.pictureRefused(config)) }
        .stateIn(viewModelScope, WHILE_SHOWN, "")

    /** How many picture files lie in the app's storage without being in the list. See [PersonaPictures.unlisted]. */
    val unlistedFiles: StateFlow<Int> = pictures.unlisted

    val underEnabled: StateFlow<Boolean> = settingsRepository.llmConfig
        .map { it.personaUnderEnabled }
        .stateIn(viewModelScope, WHILE_SHOWN, true)

    /** One plain line about the last thing that was done here, or why it could not be done. */
    var status by mutableStateOf("")
        private set

    /** The picture she is being shown right now, by its id. */
    var lookingAt by mutableStateOf<String?>(null)
        private set

    // What she said when she looked at a picture, by its id, until he keeps it or leaves it.
    private val herWords = mutableStateMapOf<String, String>()

    /**
     * What she said about a picture she was shown and that is not its caption: her words
     * wait here until he presses "Keep what she said". The caption he has is not touched
     * before that, so nothing he typed is lost to an answer that describes no picture.
     */
    val herLines: Map<String, String> get() = herWords
    var readingBackground by mutableStateOf(false)
        private set
    var adding by mutableStateOf(false)
        private set

    // Snapshot state, not a StateFlow, like the card editor: a long text field drops
    // characters when every keystroke makes an asynchronous round trip.
    /** The text in the box: his saved wording, a draft of his, or the text from her files. */
    var underText by mutableStateOf("")
        private set

    /** True when the saved text is the owner's own wording, false when the one from her files applies. */
    var underIsOwnWording by mutableStateOf(false)
        private set

    /** True when the box takes typing. The text from her files is a read-only preview until he presses Edit. */
    var underEditing by mutableStateOf(false)
        private set
    var underHasUnsavedChanges by mutableStateOf(false)
        private set

    /** What the box held before a reading of the picture took its place. Null when there is nothing to bring back. */
    private var boxBeforeReading: UnderBox? = null

    /** True while "Read the picture into the text" can be taken back. */
    var canUndoReading by mutableStateOf(false)
        private set

    private var underTextLoaded = false

    // The caption he is typing under a picture, by its id, until it is stored. Kept here
    // and not in the screen, so that leaving the screen can ask about it first.
    private val captionDrafts = mutableStateMapOf<String, String>()

    /** What leaving the screen now would lose. The screen asks before it lets go of any of it. */
    data class Unsaved(
        /** The box holds a wording or a reading that is not saved. */
        val underText: Boolean,
        /** How many captions he changed and did not save. */
        val captions: Int,
        /** Under how many pictures her words wait to be kept. */
        val herWords: Int,
        /** Her model is being asked about a picture right now. */
        val working: Boolean
    ) {
        val nothing: Boolean get() = !underText && captions == 0 && herWords == 0 && !working

        /** True when some of it is his own typing, which Save can store. */
        val hisTyping: Boolean get() = underText || captions > 0
    }

    /** What is on the screen and stored nowhere, as things stand. */
    val unsaved: Unsaved
        get() {
            val stored = selfPictures.value.associate { it.id to it.caption }
            return Unsaved(
                underText = underHasUnsavedChanges,
                captions = captionDrafts.count { (id, draft) -> stored[id]?.let { captionChanged(draft, it) } == true },
                // Only under a picture that is still there: words with no picture to stand
                // under can be neither kept nor dropped, and must not hold him here.
                herWords = herWords.keys.count { it in stored },
                working = lookingAt != null || readingBackground
            )
        }

    init {
        // The pictures only. The settings row that shows how many there are holds a view
        // model of this kind too, and has no use for the text or for her files.
        viewModelScope.launch { pictures.list() }
        // A draft starts over from the stored caption whenever that changes: his own
        // save, her words that he kept, a picture that is gone.
        viewModelScope.launch {
            var before = emptyMap<String, String>()
            pictures.pictures.collect { all ->
                val now = all.associate { it.id to it.caption }
                captionDrafts.keys.toList().filter { now[it] != before[it] }.forEach { captionDrafts.remove(it) }
                before = now
            }
        }
    }

    /** What the caption field of picture [id] shows: what he is typing, or else the [stored] caption. */
    fun captionDraft(id: String, stored: String): String = captionDrafts[id] ?: stored

    fun onCaptionChange(id: String, text: String) {
        captionDrafts[id] = text.take(maxCaptionChars)
    }

    /** Reads the text for the box, once. The screen asks for it when it opens. */
    fun loadUnderText() {
        if (underTextLoaded) return
        underTextLoaded = true
        viewModelScope.launch { showStoredUnderText() }
    }

    private suspend fun showStoredUnderText() {
        val saved = withContext(Dispatchers.IO) { store.savedUnderText() }
        val shownText = saved?.trim() ?: library.bundledUnderText()
        underText = shownText
        underIsOwnWording = saved != null
        underEditing = saved != null
        underHasUnsavedChanges = false
        forgetBoxBeforeReading()
    }

    private fun forgetBoxBeforeReading() {
        boxBeforeReading = null
        canUndoReading = false
    }

    fun addSelfPicture(uri: Uri) = add(uri, PersonaPicture.Kind.SELF)

    /** Sets the background picture. One that was there is replaced and deleted. */
    fun setBackgroundPicture(uri: Uri) = add(uri, PersonaPicture.Kind.BACKGROUND)

    private fun add(uri: Uri, kind: PersonaPicture.Kind) {
        viewModelScope.launch {
            adding = true
            status = when (pictures.add(uri, kind)) {
                is PersonaPictures.Added.Stored ->
                    if (kind == PersonaPicture.Kind.SELF) {
                        "Added. Write under it what is on it, or let her look."
                    } else {
                        BACKGROUND_ADDED_LINE
                    }
                PersonaPictures.Added.Full ->
                    "She has $maxSelfPictures pictures of herself, which is as many as fit. Remove one to add another."
                PersonaPictures.Added.Unreadable -> "That file could not be read as a picture. Nothing was added."
            }
            adding = false
        }
    }

    /**
     * Makes the one change [PictureSources.choice] offers for picture [id]: his approval of a
     * reference sheet as a master or taking it back, a picture he added marked as made by a
     * model or as an original again, a bundled one taken out of the bases or approved.
     */
    fun setProvenance(id: String, to: PersonaPicture.Provenance) {
        viewModelScope.launch {
            status = if (pictures.setProvenance(id, to)) {
                when (to) {
                    PersonaPicture.Provenance.MASTER -> "Approved: it is a master now, a base for her other pictures."
                    PersonaPicture.Provenance.ORIGINAL -> "Marked as an original: a base for her other pictures."
                    PersonaPicture.Provenance.DERIVED -> "Marked as made by a model: it is never a base for another picture."
                }
            } else {
                "That picture cannot be changed that way."
            }
        }
    }

    fun remove(id: String) {
        viewModelScope.launch {
            pictures.remove(id)
            herWords.remove(id)
            status = "Removed. The picture is deleted from the app's storage."
        }
    }

    /**
     * Saves a caption the owner typed. A text that is the caption already (he only added
     * a space or a line break) is not saved again, and the caption stays whose it was.
     */
    fun saveCaption(id: String, text: String) {
        viewModelScope.launch {
            val stored = pictures.list().firstOrNull { it.id == id }?.caption ?: return@launch
            if (!captionChanged(text, stored)) {
                captionDrafts.remove(id)
                status = "The caption is what it was. Nothing was changed."
                return@launch
            }
            pictures.setCaption(id, text, PersonaPicture.CaptionBy.OWNER)
            status = "Caption saved."
        }
    }

    /** Deletes the picture files that are in the app's storage but not in the list. */
    fun deleteUnlistedFiles() {
        viewModelScope.launch {
            pictures.removeUnlisted()
            status = if (pictures.unlisted.value == 0) {
                "Deleted. What is listed here is every picture the app keeps."
            } else {
                "${pictures.unlisted.value} of those files could not be deleted."
            }
        }
    }

    /**
     * Shows her picture [id] and puts what she says is on it under the picture
     * ([herLines]). It is not the caption yet: he keeps it with [keepHerLine] or leaves
     * the caption as it is with [dropHerLine]. Anything that is not a stock refusal comes
     * back as her words, also a model's "no image was provided", and that must not take
     * the place of a caption he typed. When nothing usable comes back the line at the top
     * says why. A picture that was removed while she looked gets no words: they would
     * wait under a picture that is not on the screen, where he can neither keep nor drop
     * them.
     */
    fun letHerLook(id: String) {
        if (lookingAt != null) return
        viewModelScope.launch {
            lookingAt = id
            try {
                val image = pictures.base64(id)
                if (image == null) {
                    status = "That picture is not in the app's storage any more."
                    return@launch
                }
                val reading = engine.describeOwnPicture(image)
                // A look takes a while, and Remove can be pressed meanwhile. Then there is
                // no picture left for her words to stand under, and no caption to speak of.
                val caption = pictures.list().firstOrNull { it.id == id }?.caption
                status = when (reading) {
                    is PictureReading.Read -> when {
                        caption == null -> {
                            herWords.remove(id)
                            REMOVED_WHILE_SHE_LOOKED_LINE
                        }
                        captionChanged(reading.text, caption) -> {
                            herWords[id] = reading.text
                            lookedLine(hadCaption = caption.isNotBlank(), cutOff = reading.cutOff)
                        }
                        else -> {
                            herWords.remove(id)
                            "She looked, and said what the caption says already. Nothing was changed."
                        }
                    }
                    is PictureReading.Failed -> failureLine(
                        reading,
                        if (caption == null) REMOVED_MEANWHILE else "The caption is unchanged.",
                        whyNoPictureNow()
                    )
                }
            } finally {
                lookingAt = null
            }
        }
    }

    /** Makes what she said about picture [id] its caption, marked as hers. */
    fun keepHerLine(id: String) {
        val said = herWords[id] ?: return
        viewModelScope.launch {
            pictures.setCaption(id, said, PersonaPicture.CaptionBy.HER)
            herWords.remove(id)
            status = "Saved. The caption is what she said."
        }
    }

    /** Lets go of what she said about picture [id]. The caption stays as it is. */
    fun dropHerLine(id: String) {
        if (herWords.remove(id) != null) status = "Left as it was. The caption is unchanged."
    }

    /** Why her model is sent no picture, as the settings stand at this moment and not as the screen last showed them. */
    private suspend fun whyNoPictureNow(): String? = whyNoPicture(settingsRepository.llmConfig.first())

    /**
     * Has the model on her route write down what the background picture says and puts
     * that into the box, for the owner to check, edit and save. Nothing is saved by this,
     * and what the box held before is kept for one step back ([undoReading]): he may
     * have typed a wording of his own into it and not saved it yet.
     */
    fun readBackgroundIntoText() {
        val picture = background.value ?: return
        if (readingBackground) return
        viewModelScope.launch {
            readingBackground = true
            try {
                val image = pictures.base64(picture.id)
                if (image == null) {
                    status = "The background picture is not in the app's storage any more."
                    return@launch
                }
                status = when (val reading = engine.readBackgroundPicture(image)) {
                    is PictureReading.Read -> {
                        val before = UnderBox(underText, underEditing, underHasUnsavedChanges)
                        boxBeforeReading = before
                        canUndoReading = true
                        underText = reading.text
                        underEditing = true
                        underHasUnsavedChanges = true
                        readLine(replacedUnsavedTyping = before.unsaved, cutOff = reading.cutOff)
                    }
                    is PictureReading.Failed -> failureLine(reading, "The text below is unchanged.", whyNoPictureNow())
                }
            } finally {
                readingBackground = false
            }
        }
    }

    /** Puts back what the box held before the picture was read into it: his typing, saved or not, as it was. */
    fun undoReading() {
        val before = boxBeforeReading ?: return
        underText = before.text
        underEditing = before.editing
        underHasUnsavedChanges = before.unsaved
        forgetBoxBeforeReading()
        status = "The box holds what it held before the picture was read."
    }

    /** Lets the owner type into the box, starting from the text that is in it. */
    fun startEditingUnderText() {
        underEditing = true
    }

    fun onUnderTextChange(text: String) {
        if (!underEditing) return
        underText = text
        underHasUnsavedChanges = true
    }

    /**
     * Saves the text in the box as the owner's own wording. She runs on it from her next
     * reply. A write that fails leaves the box as it is and says so: storage that is
     * full is no reason to lose what he typed, or to take the app down with it.
     */
    fun saveUnderText() {
        val text = underText
        viewModelScope.launch {
            if (!storeUnderText(text)) return@launch
            status = savedLine(
                ownWording = underIsOwnWording,
                herFilesHaveText = underText.isNotBlank(),
                inHerPrompt = underIsInHerPrompt()
            )
        }
    }

    /** Writes [text] as his wording and shows what is stored. False when it could not be written, which the status line then says. */
    private suspend fun storeUnderText(text: String): Boolean {
        try {
            withContext(Dispatchers.IO) { store.saveUnderText(text) }
        } catch (e: IOException) {
            status = NOT_SAVED_LINE
            return false
        }
        showStoredUnderText()
        return true
    }

    /**
     * Saves what he has typed and not saved, the captions he changed and the text in the
     * box, and then runs [then]. For leaving the screen: when the text cannot be written
     * [then] does not run, so the screen stays and says why.
     */
    fun saveTypedThen(then: () -> Unit) {
        viewModelScope.launch {
            for ((id, draft) in captionDrafts.toMap()) {
                val stored = pictures.list().firstOrNull { it.id == id }?.caption ?: continue
                if (captionChanged(draft, stored)) pictures.setCaption(id, draft, PersonaPicture.CaptionBy.OWNER)
            }
            if (underHasUnsavedChanges && !storeUnderText(underText)) return@launch
            then()
        }
    }

    /** Whether the switch is on as stored, not as the screen last showed it. */
    private suspend fun underIsInHerPrompt(): Boolean = settingsRepository.llmConfig.first().personaUnderEnabled

    /** Drops the owner's wording, saved or not, and goes back to the text from her own files. */
    fun backToTextFromHerFiles() {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { store.saveUnderText("") }
            } catch (e: IOException) {
                status = NOT_REMOVED_LINE
                return@launch
            }
            showStoredUnderText()
            // A file that could not be deleted is still his saved wording, and still applies.
            status = if (underIsOwnWording) {
                NOT_REMOVED_LINE
            } else {
                removedLine(herFilesHaveText = underText.isNotBlank(), inHerPrompt = underIsInHerPrompt())
            }
        }
    }

    fun setUnderEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.updateConfig { it.copy(personaUnderEnabled = enabled) } }
    }

    /** A small version of picture [id] for the list, or null when its file is gone. */
    suspend fun thumbnail(id: String): Bitmap? = pictures.thumbnail(id)

    /** The box with the text under her awareness as it stands: what is in it, and whether it takes typing and holds something unsaved. */
    private class UnderBox(val text: String, val editing: Boolean, val unsaved: Boolean)

    companion object {
        // What is read off the settings is only kept current while a screen shows it.
        private val WHILE_SHOWN = SharingStarted.WhileSubscribed(5_000)

        /** Said when the switch is off: the text is kept, and none of it is in her prompt. */
        private const val SWITCH_IS_OFF =
            "It is left out of her prompt while \"Keep this under her awareness in every reply\" is off."

        /**
         * True when [draft], as it would be stored, is another caption than [stored]. White
         * space at the ends and empty lines are not kept, so they are not a change.
         */
        fun captionChanged(draft: String, stored: String): Boolean = PersonaPictureRules.fitCaption(draft) != stored

        /**
         * After Save: what was saved, and whether it reaches her, which hangs on the switch
         * ([inHerPrompt]). An empty text is not a wording ([ownWording] is false): saving it
         * removes his.
         */
        internal fun savedLine(ownWording: Boolean, herFilesHaveText: Boolean, inHerPrompt: Boolean): String = when {
            !ownWording -> "An empty text was saved. " + removedLine(herFilesHaveText, inHerPrompt)
            inHerPrompt -> "Saved. This is what lies under her awareness from her next reply on."
            else -> "Saved. $SWITCH_IS_OFF"
        }

        /** After "Back to the text from her files", in the same way. */
        internal fun removedLine(herFilesHaveText: Boolean, inHerPrompt: Boolean): String = when {
            !herFilesHaveText ->
                "Your wording is removed. This build has no such text in her files, so nothing lies under her awareness."
            inHerPrompt -> "Your wording is removed. The text from her files applies again."
            else -> "Your wording is removed. The text from her files is the one kept. $SWITCH_IS_OFF"
        }

        /**
         * After the picture was read into the box. [replacedUnsavedTyping] says he had
         * typed something he had not saved. [cutOff] says the model stopped at its length
         * limit: what is in the box is then only the first part of the page.
         */
        internal fun readLine(replacedUnsavedTyping: Boolean, cutOff: Boolean = false): String =
            (if (cutOff) "Read into the box below, but not to the end: $CUT_OFF_READING " else "Read into the box below. ") +
                "Check it and change what is wrong; nothing is saved until you press Save. " +
                if (replacedUnsavedTyping) {
                    "What you had typed is not lost: \"Undo the reading\" puts it back."
                } else {
                    "\"Undo the reading\" puts back what the box held before."
                }

        /** What a reading of the page is when the model stopped at its length limit. */
        private const val CUT_OFF_READING =
            "the model stopped at its length limit, so the page says more than the box does. Type in what is missing."

        /**
         * After she looked at a picture: where her words are and what becomes of them.
         * [hadCaption] says the picture has a caption, which stays until he decides.
         */
        internal fun lookedLine(hadCaption: Boolean, cutOff: Boolean = false): String =
            "She looked. What she said stands under the picture" +
                (if (cutOff) ", cut short where her model reached its length limit" else "") +
                ". It is not the caption yet: \"Keep what she said\" makes it the caption" +
                if (hadCaption) ", and until then the caption you have is unchanged." else "."

        /**
         * After she looked at a picture that was removed while she did. What she said is
         * not kept: there is no picture for it to stand under, or to be the caption of.
         */
        internal const val REMOVED_WHILE_SHE_LOOKED_LINE =
            "That picture was removed while she looked at it. What she said about it was not kept."

        /** Ends the line about a look that failed, when the picture was removed while it ran. */
        private const val REMOVED_MEANWHILE = "The picture was removed meanwhile."

        /** After Save, when the text could not be written. The box still holds it. */
        internal const val NOT_SAVED_LINE =
            "The text could not be saved: the phone's storage did not take it. It is still in the box. " +
                "Free some storage and press Save again."

        /** After "Back to the text from her files", when his saved wording could not be deleted. */
        internal const val NOT_REMOVED_LINE =
            "Your wording could not be removed from the phone's storage, so it still applies. Try again."

        /**
         * What the screen says before it is left with something on it that is stored
         * nowhere: one sentence for each thing that would be lost, and nothing else.
         */
        internal fun leavingLine(unsaved: Unsaved): String = listOfNotNull(
            "The text under her awareness has changes that are not saved.".takeIf { unsaved.underText },
            when (unsaved.captions) {
                0 -> null
                1 -> "A caption you changed is not saved."
                else -> "${unsaved.captions} captions you changed are not saved."
            },
            when (unsaved.herWords) {
                0 -> null
                1 -> "What she said about a picture is not kept yet, and is let go when you leave."
                else -> "What she said about ${unsaved.herWords} pictures is not kept yet, and is let go when you leave."
            },
            "Her model is still being asked about a picture. Its answer is thrown away when you leave."
                .takeIf { unsaved.working }
        ).joinToString(" ")

        /** Asked before a picture of her is removed. Removing deletes the stored copy, and the caption with it. */
        internal const val REMOVE_PICTURE_QUESTION =
            "The copy in the app's storage is deleted, and its caption goes with it. Your original is not touched."

        /** Asked before the background picture is removed. The text in the box is not made from it and stays. */
        internal const val REMOVE_BACKGROUND_QUESTION =
            "The copy in the app's storage is deleted. The text under her awareness stays as it is. " +
                "Your original is not touched."

        /** After the background picture was added or replaced. Adding it puts nothing into her prompt. */
        internal const val BACKGROUND_ADDED_LINE =
            "This is the background picture now. She is never shown it, and nothing of it is in her prompt " +
                "until the text below says it."

        /**
         * Under the heading for the background picture. The picture itself is never read
         * for her prompt: what lies under her awareness is the text in the box, and the
         * picture only gets into that text when he types it or has it read and saves.
         */
        internal const val BACKGROUND_NOTE =
            "One picture: the page she comes from. It is kept here for you and is never shown to her. What lies " +
                "under her awareness is the text in the box below, not the picture: the text from her files, until " +
                "you save a wording of your own. Nothing of the picture is in it until you type it in, or press " +
                "\"Read the picture into the text\" and then Save. What that text says was done to her she cannot " +
                "recall or talk about. It only shapes her."

        /**
         * Why her model is sent no picture with [config], and what he can do about it, or
         * null when it is sent them. The reason is the one that holds for these settings:
         * the route, the switch or the provider, in the order [PersonaEngine.imagesReachChatModel]
         * and [whereAPictureGoes] look at them.
         */
        internal fun whyNoPicture(config: LLMConfig): String? = when {
            PersonaEngine.imagesReachChatModel(config) -> null
            RouteClassifier.personaRoute(config) == RoutePrivacy.ENCRYPTED ->
                "her replies are end to end encrypted, and that route carries no pictures. Type the words " +
                    "yourself, or give her replies a model that reads images on a route that carries them."
            !config.personaChatSeesImages ->
                "\"Her model sees pictures\" under HER OWN SENSES in Settings is off, so her model is sent no pictures. Switch " +
                    "it on if her model reads images, or type the words yourself."
            else ->
                "the provider that writes her replies (${PersonaEngine.chatProviderOrMain(config)}) cannot pass " +
                    "a picture on to its model. Type the words yourself, or give her replies another provider."
        }

        /** Under a disabled "Let her look" and a disabled "Read the picture into the text": the button, then [why]. */
        internal fun buttonIsOffLine(button: String, why: String): String =
            "\"$button\" is off: " + why.ifBlank { NO_PICTURES_AS_SET }

        /** Said when the reason is not known at that moment. It claims nothing about a route or a switch. */
        private const val NO_PICTURES_AS_SET = "as things are set her model is sent no pictures."

        /**
         * Where a picture goes when she is shown it, for the configuration as it is. Kept
         * on the phone is one thing and shown to her model is another, and the screen
         * says both: a hosted model's provider can see a picture it is sent.
         */
        internal fun whereAPictureGoes(config: LLMConfig, refusedByHerModel: Boolean = false): String {
            val route = RouteClassifier.personaRoute(config)
            return when {
                !config.routePolicy.allows(route) ->
                    "The model set for her replies is on a route your privacy setting refuses (${route.label}), " +
                        "so nothing is sent to it, and no picture either."
                route == RoutePrivacy.ENCRYPTED ->
                    "Her replies are end to end encrypted, and that route carries no pictures. She is not shown any; " +
                        "she is told in words what is on them, from the captions."
                !config.personaChatSeesImages ->
                    "Her model is not set to read images (\"Her model sees pictures\" under HER OWN SENSES in Settings is off). " +
                        "She is not shown any picture; she is told in words what is on them, from the captions."
                !PersonaEngine.imagesReachChatModel(config) -> {
                    val provider = PersonaEngine.chatProviderOrMain(config)
                    "The provider that writes her replies ($provider) cannot pass a picture on to its model. " +
                        "She is not shown any; she is told in words what is on them, from the captions."
                }
                // Sent once and turned down: she is not shown one again, so nothing here may say she is.
                refusedByHerModel ->
                    "The model that writes her replies would not take the last picture of her it was sent, and wrote " +
                        "that reply without it. Until the app is restarted or her model is changed she is not sent " +
                        "another; she is told in words what is on them, from the captions. If her model does not read " +
                        "images, switch off \"Her model sees pictures\" under HER OWN SENSES in Settings. If it does, \"Let her look\" " +
                        "tries a picture again."
                route == RoutePrivacy.ON_DEVICE ->
                    "When she is shown a picture of herself it goes to the model that writes her replies, which runs " +
                        "on this phone. It does not leave the phone."
                route == RoutePrivacy.OWN_NETWORK ->
                    "When she is shown a picture of herself it goes to the model that writes her replies, which runs " +
                        "on your own network. It leaves the phone and stays on your own machine."
                route == RoutePrivacy.PRIVATE_TIER ->
                    "When she is shown a picture of herself it goes to the model that writes her replies, on Venice's " +
                        "Private tier, which you trust for her: she sees it herself. Venice reads it to answer and keeps nothing."
                else ->
                    "When she is shown a picture of herself it is sent to the model that writes her replies. That " +
                        "model is hosted, and its provider can read what it is sent, the picture included."
            }
        }

        /**
         * Why nothing came of showing a picture, in one plain line that ends on [unchanged].
         * [noPictureReason] is why her model is sent no picture with the settings as they
         * are ([whyNoPicture]), for the case that this is what stopped it.
         */
        internal fun failureLine(failed: PictureReading.Failed, unchanged: String, noPictureReason: String? = null): String {
            val why = when (failed.reason) {
                PictureReading.Reason.SHE_IS_OFF -> "She is switched off in Settings, so there is nobody to look."
                PictureReading.Reason.NO_PICTURES_ON_THIS_ROUTE -> "Not sent: " + (noPictureReason ?: NO_PICTURES_AS_SET)
                PictureReading.Reason.CALL_FAILED -> failed.failure?.let { failure ->
                    val error = ChatErrorUiState(
                        sessionId = "",
                        requestId = "",
                        runId = "",
                        category = failure.error,
                        provider = failure.provider,
                        model = failure.model
                    )
                    "${error.title()}. ${error.guidance()}"
                } ?: "The request to her model failed."
                PictureReading.Reason.TOOK_TOO_LONG -> "Her model took too long to answer."
                PictureReading.Reason.DECLINED -> "Her model declined to look at the picture."
                PictureReading.Reason.EMPTY -> "Her model sent nothing back."
                // Her silence is hers, not a fault of her model's.
                PictureReading.Reason.LEFT -> "She wrote nothing about it."
            }
            return "$why $unchanged"
        }
    }
}
