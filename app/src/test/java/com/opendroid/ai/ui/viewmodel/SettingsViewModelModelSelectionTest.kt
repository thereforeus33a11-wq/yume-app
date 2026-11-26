package com.opendroid.ai.ui.viewmodel

import android.content.Context
import android.os.Looper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import com.opendroid.ai.core.llm.ModelDownloadTestApplication
import com.opendroid.ai.core.llm.ModelFetcher
import com.opendroid.ai.core.llm.OnDeviceEngineReleaser
import com.opendroid.ai.core.security.CredentialStoreResult
import com.opendroid.ai.core.security.ProviderCredentialId
import com.opendroid.ai.core.security.ProviderCredentialRecoveryState
import com.opendroid.ai.core.security.ProviderCredentialStore
import com.opendroid.ai.core.settings.AppSettingsStore
import com.opendroid.ai.data.db.OpenDroidDatabase
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.selectedModelFor
import com.opendroid.ai.data.models.withSelectedModel
import com.opendroid.ai.data.repository.ModelRepository
import com.opendroid.ai.data.repository.SettingsRepository
import java.nio.file.Files
import java.time.Duration
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Drives the real ViewModel against a real DataStore. The ViewModel's coroutines run on the
 * paused Robolectric main looper, so the test advances that clock past the 1 s model debounce
 * and waits for the DataStore writes, which run on the IO dispatcher.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ModelDownloadTestApplication::class)
class SettingsViewModelModelSelectionTest {

    private lateinit var context: Context
    private lateinit var database: OpenDroidDatabase
    private lateinit var settings: SettingsRepository

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        if (!WorkManager.isInitialized()) {
            WorkManager.initialize(
                context,
                Configuration.Builder().setTaskExecutor(Executors.newSingleThreadExecutor()).build()
            )
        }
        database = Room.inMemoryDatabaseBuilder(context, OpenDroidDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        settings = SettingsRepository(
            dataStore = PreferenceDataStoreFactory.create(
                scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
                produceFile = {
                    Files.createTempDirectory("opendroid-settings-vm-test")
                        .resolve("settings.preferences_pb")
                        .toFile()
                }
            ),
            providerCredentialStore = EmptyProviderCredentialStore(),
            runStartupMigration = false
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `a model picked just before a provider switch is saved for the provider it was picked for`() {
        runBlocking {
            settings.updateConfig {
                LLMConfig(activeProvider = "OpenAI", activeModel = "gpt-4o").withSelectedModel("Groq", GROQ_MODEL)
            }
        }
        val viewModel = viewModel()
        pumpUntil("initial config loaded") { viewModel.llmConfig.value.activeProvider == "OpenAI" }

        viewModel.updateActiveModel("gpt-4o-mini")
        viewModel.updateActiveProvider("Groq")

        pumpUntil("both edits persisted") {
            val stored = stored()
            stored.activeProvider == "Groq" && stored.selectedModelFor("OpenAI") == "gpt-4o-mini"
        }
        // Let any write still waiting on the debounce land before checking it did no damage.
        pump(Duration.ofSeconds(2))

        val stored = stored()
        assertEquals("gpt-4o-mini", stored.selectedModelFor("OpenAI"))
        assertEquals(GROQ_MODEL, stored.selectedModelFor("Groq"))
        assertEquals("Groq", stored.activeProvider)
        assertEquals(GROQ_MODEL, stored.activeModel)
        assertEquals(GROQ_MODEL, viewModel.llmConfig.value.activeModel)
    }

    @Test
    fun `switching provider saves the pending model pick without waiting for the debounce`() {
        runBlocking { settings.updateConfig { LLMConfig(activeProvider = "OpenAI", activeModel = "gpt-4o") } }
        val viewModel = viewModel()
        pumpUntil("initial config loaded") { viewModel.llmConfig.value.activeProvider == "OpenAI" }

        viewModel.updateActiveModel("gpt-4o-mini")
        viewModel.updateActiveProvider("Groq")

        // Well inside the 1 s debounce: only a flush on the switch can have written the pick.
        pumpUntil("pick flushed on switch", clockStep = Duration.ofMillis(1)) {
            stored().selectedModelFor("OpenAI") == "gpt-4o-mini"
        }
    }

    @Test
    fun `a later provider switch is not overwritten by an earlier one that flushed a model pick`() {
        runBlocking { settings.updateConfig { LLMConfig(activeProvider = "OpenAI", activeModel = "gpt-4o") } }
        val viewModel = viewModel()
        pumpUntil("initial config loaded") { viewModel.llmConfig.value.activeProvider == "OpenAI" }

        viewModel.updateActiveModel("gpt-4o-mini")
        viewModel.updateActiveProvider("Groq")
        viewModel.updateActiveProvider("Google Gemini")

        pumpUntil("pick flushed") { stored().selectedModelFor("OpenAI") == "gpt-4o-mini" }
        // Let every launched save land, in whatever order it resumes.
        repeat(10) {
            pump(Duration.ofMillis(200))
            Thread.sleep(20)
        }

        assertEquals("Google Gemini", stored().activeProvider)
        assertEquals("gpt-4o-mini", stored().selectedModelFor("OpenAI"))
        assertEquals("Google Gemini", viewModel.llmConfig.value.activeProvider)
    }

    @Test
    fun `her model and options written from another screen show here once no edit of his waits`() {
        runBlocking { settings.updateConfig { LLMConfig(activeProvider = "OpenAI", personaChatModel = "her-old-model") } }
        val viewModel = viewModel()
        pumpUntil("initial config loaded") { viewModel.llmConfig.value.personaChatModel == "her-old-model" }

        // What the move of her brain in HER OWN SENSES, or "Use this one" in Try her brain, writes.
        runBlocking {
            settings.updateConfig {
                it.copy(
                    personaChatProvider = OUTSIDE_PROVIDER,
                    personaChatModel = OUTSIDE_MODEL,
                    personaChatModelProvider = OUTSIDE_PROVIDER,
                    personaChatExtraBody = OUTSIDE_OPTIONS
                )
            }
        }

        pumpUntil("the written model and options shown") {
            val shown = viewModel.llmConfig.value
            shown.personaChatModel == OUTSIDE_MODEL && shown.personaChatModelProvider == OUTSIDE_PROVIDER &&
                shown.personaChatExtraBody == OUTSIDE_OPTIONS
        }
        assertEquals(OUTSIDE_PROVIDER, viewModel.llmConfig.value.personaChatProvider)
    }

    @Test
    fun `an edit of his still waiting to be saved stays on screen and is saved over a write from elsewhere`() {
        runBlocking { settings.updateConfig { LLMConfig(activeProvider = "OpenAI", personaChatModel = "her-old-model") } }
        val viewModel = viewModel()
        pumpUntil("initial config loaded") { viewModel.llmConfig.value.personaChatModel == "her-old-model" }

        viewModel.updatePersonaChatModel(TYPED_MODEL)
        viewModel.updatePersonaChatExtraBody(TYPED_OPTIONS)
        runBlocking {
            settings.updateConfig {
                it.copy(personaChatModel = OUTSIDE_MODEL, personaChatExtraBody = OUTSIDE_OPTIONS, trustVenicePrivate = true)
            }
        }

        // Well inside the 1 s debounce the write from elsewhere has reached the screen (its other
        // field shows), and what he typed is still what is shown.
        pumpUntil("the write from elsewhere shown", clockStep = Duration.ofMillis(1)) { viewModel.llmConfig.value.trustVenicePrivate }
        assertEquals(TYPED_MODEL, viewModel.llmConfig.value.personaChatModel)
        assertEquals(TYPED_OPTIONS, viewModel.llmConfig.value.personaChatExtraBody)

        pumpUntil("his edits saved") { stored().personaChatModel == TYPED_MODEL && stored().personaChatExtraBody == TYPED_OPTIONS }
        pump(Duration.ofSeconds(2))
        assertEquals(TYPED_MODEL, viewModel.llmConfig.value.personaChatModel)
        assertEquals(TYPED_OPTIONS, viewModel.llmConfig.value.personaChatExtraBody)
        assertEquals("OpenAI", viewModel.llmConfig.value.personaChatModelProvider)
    }

    private fun viewModel() = SettingsViewModel(
        context = context,
        settingsRepository = settings,
        notificationDao = database.notificationDao(),
        llmProviderFactory = { error("no provider calls in this test") },
        modelFetcher = { ModelFetcher(OkHttpClient(), settings) },
        modelRepository = ModelRepository(context, database.modelDao(), settings, OnDeviceEngineReleaser { }),
        okHttpClient = OkHttpClient(),
        providerCredentialStore = EmptyProviderCredentialStore(),
        appSettingsStore = NoOpAppSettingsStore()
    )

    private fun stored(): LLMConfig = runBlocking { settings.llmConfig.first() }

    private fun pump(duration: Duration) {
        shadowOf(Looper.getMainLooper()).idleFor(duration)
    }

    /**
     * Advances the main-looper clock in [clockStep] steps, letting IO work finish in real time
     * between steps, until [condition] holds. At most 100 steps, so the 1 ms variant covers
     * 100 ms of ViewModel time and cannot reach the debounce.
     */
    private fun pumpUntil(
        what: String,
        clockStep: Duration = Duration.ofMillis(100),
        condition: () -> Boolean
    ) {
        repeat(100) {
            pump(clockStep)
            if (condition()) return
            Thread.sleep(20)
        }
        throw AssertionError("Timed out waiting for: $what; stored = ${stored()}")
    }

    private class NoOpAppSettingsStore : AppSettingsStore {
        override fun isOnboardingCompleted(): Boolean = true
        override fun setOnboardingCompleted(completed: Boolean): Boolean = true
        override fun huggingFaceLastVerified(): String? = null
        override fun setHuggingFaceLastVerified(value: String?): Boolean = true
        override fun migrateLegacySettings(): Boolean = true
    }

    private class EmptyProviderCredentialStore : ProviderCredentialStore {
        override val recoveryState: StateFlow<ProviderCredentialRecoveryState> =
            MutableStateFlow(ProviderCredentialRecoveryState.Ready)

        override fun read(credential: ProviderCredentialId): CredentialStoreResult<String?> =
            CredentialStoreResult.Success(null)

        override fun readProviderApiKeys(): CredentialStoreResult<Map<String, String>> =
            CredentialStoreResult.Success(emptyMap())

        override fun write(credential: ProviderCredentialId, value: String): CredentialStoreResult<Unit> =
            CredentialStoreResult.Success(Unit)

        override fun remove(credential: ProviderCredentialId): CredentialStoreResult<Unit> =
            CredentialStoreResult.Success(Unit)

        override fun migrateLegacyCredentials(): CredentialStoreResult<Unit> =
            CredentialStoreResult.Success(Unit)

        override fun resetForReentry(): CredentialStoreResult<Unit> =
            CredentialStoreResult.Success(Unit)
    }

    private companion object {
        const val GROQ_MODEL = "llama-3.1-8b-instant"
        const val OUTSIDE_PROVIDER = "Custom OpenAI Compatible"
        const val OUTSIDE_MODEL = "her-seeing-model"
        const val OUTSIDE_OPTIONS = "{\"reasoning_effort\":\"none\"}"
        const val TYPED_MODEL = "his-typed-model"
        const val TYPED_OPTIONS = "{\"temperature\":0.9}"
    }
}
