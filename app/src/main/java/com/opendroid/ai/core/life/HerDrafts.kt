package com.opendroid.ai.core.life

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * What she would do in public on his phone, held for him (1.0.28). The apps she visits are his,
 * logged in as him: a like, a follow, a comment, a reply, a post, a message, a share, a save, a
 * buy, a gift, a sign-in or a new account would act as him, so none of them is ever tapped or
 * typed. Each is kept here as a draft, with her words where she gave some, and shown to him in her
 * Mind tab. His Approve only marks it approved and puts her words on his clipboard: nothing is
 * ever done in an app from a draft, by her or by the phone. Throw away forgets it.
 */
object HerDrafts {

    enum class Status { WAITING, APPROVED, THROWN_AWAY }

    @Serializable
    data class Draft(
        val id: String,
        val at: Long,
        /** The app it would have been in. */
        val app: String,
        /** What it would have been, in the guard's words ("a like or a dislike"). */
        val what: String,
        /** What she had open when she wanted it (other people's words, cut short), or empty. */
        val about: String = "",
        /** Her own words for it (a comment, a reply, a post), or empty. */
        val words: String = "",
        val status: Status = Status.WAITING
    )

    @Volatile var clock: () -> Long = System::currentTimeMillis

    private val state = MutableStateFlow<List<Draft>>(emptyList())
    val drafts: StateFlow<List<Draft>> = state.asStateFlow()

    @Volatile private var prefs: SharedPreferences? = null
    private val json = Json { ignoreUnknownKeys = true }

    fun attach(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        val kept = try {
            p.getString(KEY, null)?.let { json.decodeFromString<List<Draft>>(it) }.orEmpty()
        } catch (e: Exception) {
            emptyList()
        }
        state.value = (state.value + kept).distinctBy { it.id }.sortedByDescending { it.at }.take(MAX)
    }

    /** Holds what she would have done as a draft for him; the same draft twice in a row is kept once. */
    fun hold(app: String, what: String, about: String = "", words: String = ""): Draft {
        val now = clock()
        val draft = Draft("d$now-${state.value.size}", now, app.take(60), what.take(80), about.trim().take(MAX_ABOUT), words.trim().take(MAX_WORDS))
        val last = state.value.firstOrNull()
        if (last != null && last.status == Status.WAITING && last.app == draft.app && last.what == draft.what && last.about == draft.about && last.words == draft.words) return last
        state.value = (listOf(draft) + state.value).take(MAX)
        save()
        return draft
    }

    fun approve(id: String) = set(id, Status.APPROVED)

    fun throwAway(id: String) = set(id, Status.THROWN_AWAY)

    fun waiting(): List<Draft> = state.value.filter { it.status == Status.WAITING }

    fun clear() {
        state.value = emptyList()
        save()
    }

    private fun set(id: String, status: Status) {
        state.value = state.value.map { if (it.id == id) it.copy(status = status) else it }
        save()
    }

    private fun save() {
        prefs?.edit { putString(KEY, json.encodeToString(state.value)) }
    }

    /** What she is told when one is held. */
    fun told(what: String): String =
        "not done: that would be $what, in public as him. i hold it as a draft for him to approve; he sees it in my mind tab, and nothing of it is done in the app"

    private const val PREFS = "her_drafts"
    private const val KEY = "drafts"
    private const val MAX = 50
    const val MAX_ABOUT = 120
    const val MAX_WORDS = 500
}
