package com.opendroid.ai.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.opendroid.ai.core.security.CredentialStoreResult
import com.opendroid.ai.core.security.ProviderCredentialId
import com.opendroid.ai.core.security.ProviderCredentialRecoveryState
import com.opendroid.ai.core.security.ProviderCredentialStore
import com.opendroid.ai.data.models.BuildSwitchOffs
import com.opendroid.ai.data.models.LLMConfig
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Since 1.0.21 no voice but hers speaks, so a saved "own voice off" is silence. The update
 * puts it back on once; after that the switch is his and stays where he leaves it.
 */
class OwnVoiceRestoreTest {

    @Test
    fun `her voice is on by default`() {
        assertTrue(LLMConfig().personaOwnVoice)
    }

    @Test
    fun `a saved off is put back on once, and nothing else saved is touched`() = runBlocking {
        val dataStore = newDataStore()
        dataStore.edit { it[KEY] = """{"personaOwnVoice":false,"wakePhrases":"hey you"}""" }
        val repository = newRepository(dataStore)

        repository.restoreOwnVoiceOnce()

        val read = repository.llmConfig.first()
        assertTrue(read.personaOwnVoice)
        assertEquals("hey you", read.wakePhrases)

        // He mutes her afterwards: that stays.
        dataStore.edit { it[KEY] = """{"personaOwnVoice":false}""" }
        repository.restoreOwnVoiceOnce()
        assertEquals(false, repository.llmConfig.first().personaOwnVoice)
    }

    @Test
    fun `a phone with no saved setting gets none written`() = runBlocking {
        val dataStore = newDataStore()
        newRepository(dataStore).restoreOwnVoiceOnce()
        assertNull(dataStore.data.first()[KEY])
    }

    @Test
    fun `only a saved off is rewritten`() {
        assertNull(BuildSwitchOffs.withOwnVoiceOn("""{"personaOwnVoice":true}"""))
        assertNull(BuildSwitchOffs.withOwnVoiceOn("""{"routePolicy":"ANY"}"""))
        assertNull(BuildSwitchOffs.withOwnVoiceOn("not a setting"))
        assertEquals("{}", BuildSwitchOffs.withOwnVoiceOn("""{"personaOwnVoice":false}"""))
    }

    private fun newRepository(dataStore: DataStore<Preferences>) = SettingsRepository(
        dataStore = dataStore,
        providerCredentialStore = NoCredentials,
        runStartupMigration = false
    )

    private fun newDataStore() = PreferenceDataStoreFactory.create(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        produceFile = { Files.createTempDirectory("opendroid-own-voice-test").resolve("settings.preferences_pb").toFile() }
    )

    private object NoCredentials : ProviderCredentialStore {
        override val recoveryState: StateFlow<ProviderCredentialRecoveryState> =
            MutableStateFlow(ProviderCredentialRecoveryState.Ready)
        override fun read(credential: ProviderCredentialId): CredentialStoreResult<String?> = CredentialStoreResult.Success(null)
        override fun readProviderApiKeys(): CredentialStoreResult<Map<String, String>> = CredentialStoreResult.Success(emptyMap())
        override fun write(credential: ProviderCredentialId, value: String): CredentialStoreResult<Unit> = CredentialStoreResult.Success(Unit)
        override fun remove(credential: ProviderCredentialId): CredentialStoreResult<Unit> = CredentialStoreResult.Success(Unit)
        override fun migrateLegacyCredentials(): CredentialStoreResult<Unit> = CredentialStoreResult.Success(Unit)
        override fun resetForReentry(): CredentialStoreResult<Unit> = CredentialStoreResult.Success(Unit)
    }

    private companion object {
        val KEY = stringPreferencesKey("llm_config")
    }
}
