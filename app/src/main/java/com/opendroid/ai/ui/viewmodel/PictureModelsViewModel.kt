package com.opendroid.ai.ui.viewmodel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opendroid.ai.actions.PersonaPictureActions
import com.opendroid.ai.core.life.HerLog
import com.opendroid.ai.core.persona.MadePictureAgeCheck
import com.opendroid.ai.core.persona.PersonaPicture
import com.opendroid.ai.core.persona.PersonaPictures
import com.opendroid.ai.core.persona.PersonaSelfPictures
import com.opendroid.ai.core.persona.PictureModels
import com.opendroid.ai.core.persona.PictureTrial
import com.opendroid.ai.core.persona.SelfPictureMaker
import com.opendroid.ai.core.persona.SourceImage
import com.opendroid.ai.core.persona.VeniceImages
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.repository.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import javax.inject.Inject

/**
 * "Try picture models" ([PictureTrial]): his choice of models, the price before he starts,
 * one test picture per model side by side as each comes back, and one tap to make a model
 * the one her pictures are made with. The test pictures live in this screen's memory only
 * and are zeroed when it closes or a new try starts.
 */
@HiltViewModel
class PictureModelsViewModel internal constructor(
    private val settings: suspend () -> LLMConfig,
    private val save: suspend ((LLMConfig) -> LLMConfig) -> Unit,
    private val pictures: suspend () -> List<PersonaPicture>,
    /** One of her pictures as an image model may work from it: an original or a master only ([PersonaPictures.source]). */
    private val source: suspend (String) -> SourceImage?,
    private val trialOf: (key: String) -> PictureTrial
) : ViewModel() {

    @Inject
    constructor(
        settings: SettingsRepository,
        pictures: PersonaPictures,
        client: OkHttpClient,
        ageCheck: MadePictureAgeCheck,
        log: HerLog
    ) : this(
        settings = { settings.llmConfig.first() },
        save = { update -> settings.updateConfig(update) },
        pictures = { pictures.list() },
        source = { id -> pictures.source(id) },
        trialOf = { key ->
            PictureTrial(
                SelfPictureMaker(
                    send = { call -> VeniceImages.send(client, key, call) },
                    check = ageCheck,
                    counts = PersonaPictureActions.logCounts(log)
                )
            )
        }
    )

    /** One model's place on the screen: waiting, its test picture, or why there is none. */
    class Row(
        val model: PictureModels.Model,
        val cost: Double,
        val seconds: Long? = null,
        /** The test picture, after the age check passed it. In memory only. */
        val bytes: ByteArray? = null,
        val why: String = "",
        val thrownAway: Boolean = false,
        val note: String = ""
    ) {
        val done: Boolean get() = seconds != null || why.isNotEmpty()
    }

    /** Every model he can try, in the order they are offered. */
    val models: List<PictureModels.Model> = PictureModels.ALL

    /** The models chosen for the next try. */
    var chosen by mutableStateOf(DEFAULT_CHOSEN)
        private set

    /** Whether the new pictures are matched to his pictures of her too (as her pictures are when that is on). */
    var match by mutableStateOf(false)
        private set

    var running by mutableStateOf(false)
        private set

    /** What stands in the way of a try, or a word about the last one. */
    var status by mutableStateOf("")
        private set

    /** The models chosen for her pictures now, as [settings] has them. */
    var current by mutableStateOf<Pair<String, String>?>(null)
        private set

    val rows = mutableStateListOf<Row>()

    private var job: Job? = null

    init {
        viewModelScope.launch { refreshCurrent() }
    }

    private suspend fun refreshCurrent() {
        val config = settings()
        current = PictureModels.generateModelOf(config).id to PictureModels.editModelOf(config).id
    }

    fun toggle(model: PictureModels.Model) {
        if (running) return
        chosen = if (model.id in chosen) chosen - model.id else chosen + model.id
    }

    fun updateMatch(on: Boolean) {
        if (!running) match = on
    }

    /** What the chosen models cost in all, as the screen shows it before a try. */
    fun cost(hasReferences: Boolean = true): Double =
        PictureTrial.cost(models.filter { it.id in chosen }, match, hasReferences)

    /** One test picture per chosen model, one after the other. */
    fun start() {
        if (running) return
        val picked = models.filter { it.id in chosen }
        if (picked.isEmpty()) {
            status = "Choose at least one model."
            return
        }
        clear()
        running = true
        status = ""
        job = viewModelScope.launch {
            try {
                val config = settings()
                val blocked = PersonaSelfPictures.notAllowed(config)
                val key = PersonaSelfPictures.keyFor(config, ownTime = false)
                if (blocked != null || key == null) {
                    status = blocked ?: "No Venice key is set, so no picture can be made."
                    return@launch
                }
                val all = pictures()
                // Only her originals and masters: a picture a model made is never one a test starts from.
                val start = PersonaSelfPictures.editStart(all)?.let { source(it.id) }
                val references = if (match) PersonaSelfPictures.references(all).mapNotNull { source(it.id) } else emptyList()
                picked.forEach { rows += Row(it, PictureTrial.cost(listOf(it), match, references.isNotEmpty())) }
                trialOf(key).run(picked, references, start, match) { entry ->
                    val index = rows.indexOfFirst { it.model == entry.model }
                    val row = when (val shown = entry.shown) {
                        is PictureTrial.Shown.Picture -> Row(entry.model, entry.cost, entry.millis / 1000, bytes = shown.bytes, note = shown.note)
                        is PictureTrial.Shown.NotShown -> Row(entry.model, entry.cost, entry.millis / 1000, why = shown.why, thrownAway = shown.thrownAway)
                    }
                    if (index >= 0) rows[index] = row else rows += row
                }
                val thrown = rows.count { it.thrownAway }
                status = if (thrown > 0) "Done. $thrown thrown away unseen: the age check did not pass them." else "Done."
            } catch (e: CancellationException) {
                status = "Stopped."
                throw e
            } finally {
                running = false
            }
        }
    }

    fun stop() {
        job?.cancel()
    }

    /** Makes [model] the one her pictures are made with: new pictures for a generate model, small changes for an edit model. */
    fun use(model: PictureModels.Model) {
        viewModelScope.launch {
            save { config ->
                when (model.kind) {
                    PictureModels.Kind.GENERATE -> config.copy(personaPictureModel = model.id)
                    PictureModels.Kind.EDIT -> config.copy(personaPictureEditModel = model.id)
                }
            }
            refreshCurrent()
            status = "${model.label} is now the model for " + if (model.kind == PictureModels.Kind.GENERATE) "her new pictures." else "small changes to her pictures."
        }
    }

    private fun clear() {
        rows.forEach { it.bytes?.fill(0) }
        rows.clear()
    }

    override fun onCleared() {
        clear()
        super.onCleared()
    }

    companion object {
        /** What is tried unless he chooses otherwise: the uncensored Private-tier models, and the edit model as her pictures were made before. */
        val DEFAULT_CHOSEN: Set<String> = setOf(
            PictureModels.WAI.id, PictureModels.LUSTIFY_V8.id, PictureModels.CHROMA.id, PictureModels.KREA_TURBO.id, PictureModels.QWEN_EDIT.id
        )

        /** His settings' choices for the model of her new pictures, each with its price. */
        fun newPictureChoices(): List<Pair<String, String>> =
            PictureModels.GENERATE.map { it.id to PictureModels.choiceLabel(it, PictureModels.DEFAULT_GENERATE) }

        /** His settings' choices for the model of small changes to her pictures, each with its price. */
        fun changeChoices(): List<Pair<String, String>> =
            PictureModels.EDIT.map { it.id to PictureModels.choiceLabel(it, PictureModels.DEFAULT_EDIT) }

        /** The model her new pictures are drawn with as [config] stands. */
        fun newPictureModelOf(config: LLMConfig): String = PictureModels.generateModelOf(config).id

        /** The model small changes to her pictures are made with as [config] stands. */
        fun changeModelOf(config: LLMConfig): String = PictureModels.editModelOf(config).id
    }
}
