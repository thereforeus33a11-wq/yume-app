package com.opendroid.ai.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.opendroid.ai.core.security.CredentialStoreResult
import com.opendroid.ai.core.security.ProviderCredentialId
import com.opendroid.ai.core.security.ProviderCredentialRecoveryState
import com.opendroid.ai.core.security.ProviderCredentialStore
import com.opendroid.ai.data.models.BuildDefaults
import com.opendroid.ai.data.models.BuildSwitchOffs
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.withReplyModelProviderRecorded
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton
import dagger.hilt.android.qualifiers.ApplicationContext

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

/** Outcome for a configuration save that needs direct credential-store persistence. */
sealed interface ProviderCredentialPersistenceState {
    data object Ready : ProviderCredentialPersistenceState
    data object StorageUnavailable : ProviderCredentialPersistenceState
    data object CredentialsMustBeReentered : ProviderCredentialPersistenceState
}

@Singleton
class SettingsRepository internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val providerCredentialStore: ProviderCredentialStore,
    private val runStartupMigration: Boolean
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        providerCredentialStore: ProviderCredentialStore
    ) : this(context.dataStore, providerCredentialStore, runStartupMigration = true)

    private val json = Json { ignoreUnknownKeys = true }
    private val llmConfigKey = stringPreferencesKey("llm_config")

    /** A UI-safe recovery signal; it never contains credential or ciphertext data. */
    val providerCredentialRecoveryState = providerCredentialStore.recoveryState

    private val mutableProviderCredentialPersistenceState =
        MutableStateFlow<ProviderCredentialPersistenceState>(ProviderCredentialPersistenceState.Ready)
    /** Observable save result for callers that need to retry a transient storage failure. */
    val providerCredentialPersistenceState: StateFlow<ProviderCredentialPersistenceState> =
        mutableProviderCredentialPersistenceState.asStateFlow()

    init {
        if (runStartupMigration) {
            // Legacy encrypted-preference credentials are imported before DataStore
            // secrets are stripped. If either store is unavailable, updateConfig still strips
            // plaintext rather than using it as a recovery fallback.
            CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
                try {
                    providerCredentialStore.migrateLegacyCredentials()
                    updateConfig { it }
                } catch (_: Exception) {
                    // The credential store has no plaintext fallback; a later update retries.
                }
            }
        }
    }

    /**
     * Turns off, once, the switches this build has no use for ([BuildSwitchOffs]): every
     * auto-reply switch, the one for everything and each app's, and the local MCP server's.
     * A phone that has had this version is left as it is, so it runs on the update that
     * brings it and never again. One write does all of it and marks it done, so a failed
     * write leaves it to the next start. Nothing else that was saved is touched: not the
     * rest of the auto-reply settings (his fixed reply text among them) and, in the main
     * setting, only the MCP server's key.
     */
    internal suspend fun applySwitchOffsOnce() {
        withContext(Dispatchers.IO) {
            dataStore.edit { preferences ->
                if ((preferences[switchOffsKey] ?: 0) >= BuildSwitchOffs.VERSION) return@edit
                for (key in autoReplySwitchKeys) preferences[key] = false
                preferences[llmConfigKey]?.let(BuildSwitchOffs::withMcpServerOff)?.let { preferences[llmConfigKey] = it }
                preferences[switchOffsKey] = BuildSwitchOffs.VERSION
            }
        }
    }

    /**
     * Puts her own voice back on, once, where a saved setting has it off (1.0.24). Her voice is the
     * only voice there is since 1.0.21, so an off from before that, or one she or he switched
     * while the phone's voice still existed, left her silent. After this one write it is his
     * switch again: he can mute her, and nothing moves it back.
     */
    internal suspend fun restoreOwnVoiceOnce() {
        withContext(Dispatchers.IO) {
            dataStore.edit { preferences ->
                if (preferences[ownVoiceRestoredKey] == true) return@edit
                preferences[llmConfigKey]?.let(BuildSwitchOffs::withOwnVoiceOn)?.let { preferences[llmConfigKey] = it }
                preferences[ownVoiceRestoredKey] = true
            }
        }
    }

    /**
     * Reads only authenticated direct-store values. Persisted JSON credentials are migration
     * input, never a runtime credential fallback.
     */
    private fun mergeSecretsForRead(persisted: LLMConfig): LLMConfig {
        val snapshot = (readCredentialSnapshot() as? CredentialSnapshotResult.Success)?.snapshot
            ?: return persisted.copy(apiKeys = emptyMap(), elevenLabsApiKey = "")
        return persisted.copy(
            apiKeys = snapshot.providerApiKeys,
            elevenLabsApiKey = snapshot.elevenLabsApiKey.orEmpty()
        )
    }

    /**
     * Supplies legacy DataStore values to a write only when direct credential reads are healthy.
     * This gives the one-time DataStore migration a source without exposing it to callers.
     */
    private fun mergeSecretsForUpdate(persisted: LLMConfig, snapshot: CredentialSnapshot): LLMConfig =
        persisted.copy(
            apiKeys = persisted.apiKeys + snapshot.providerApiKeys,
            elevenLabsApiKey = snapshot.elevenLabsApiKey ?: persisted.elevenLabsApiKey
        )

    /**
     * Applies an update while direct credentials cannot be read. The update sees no secrets, so
     * any difference in a secret field is a requested credential change, which cannot be
     * reconciled without a snapshot and aborts the transaction. So does an update that changes
     * nothing: it is a migration attempt, and that is what could not run. Otherwise the non-secret
     * fields are written and the stored secret fields stay as they were, as migration input.
     */
    private fun applyWithoutCredentials(
        persisted: LLMConfig,
        update: (LLMConfig) -> LLMConfig,
        failure: ProviderCredentialPersistenceState
    ): LLMConfig {
        val withoutSecrets = persisted.copy(apiKeys = emptyMap(), elevenLabsApiKey = "")
        val updated = update(withoutSecrets)
        if (updated == withoutSecrets ||
            updated.apiKeys != withoutSecrets.apiKeys ||
            updated.elevenLabsApiKey != withoutSecrets.elevenLabsApiKey
        ) {
            throw CredentialPersistenceAborted(failure)
        }
        return updated.copy(apiKeys = persisted.apiKeys, elevenLabsApiKey = persisted.elevenLabsApiKey)
    }

    /**
     * Commits direct credentials before returning a stripped DataStore configuration.
     * [snapshot] must be the one the update was merged from: a credential committed after it is
     * neither previous nor desired here, so it is left alone rather than removed.
     * Any failed direct-store mutation rolls back successful earlier mutations and aborts the
     * DataStore transaction, preserving the previously persisted configuration as retry input.
     */
    private fun storeSecretsAndStrip(config: LLMConfig, snapshot: CredentialSnapshot): CredentialStripResult {
        val desiredProviderApiKeys = linkedMapOf<String, String>()
        config.apiKeys.forEach { (provider, key) ->
            // Invalid historical JSON keys are deliberately stripped, never materialized as
            // direct records, and cannot block a safe migration.
            val credential = runCatching { ProviderCredentialId.ApiKey(provider) }.getOrNull()
                ?: return@forEach
            if (key.isNotBlank()) desiredProviderApiKeys[credential.providerName] = key
        }
        val attemptedCredentials = linkedSetOf<ProviderCredentialId>()
        val providerNames = linkedSetOf<String>().apply {
            addAll(snapshot.providerApiKeys.keys)
            addAll(desiredProviderApiKeys.keys)
        }

        for (providerName in providerNames) {
            val previousValue = snapshot.providerApiKeys[providerName]
            val desiredValue = desiredProviderApiKeys[providerName]
            if (previousValue == desiredValue) continue
            val credential = ProviderCredentialId.ApiKey(providerName)
            attemptedCredentials += credential
            val result = persistCredential(credential, desiredValue)
            if (result !is CredentialStoreResult.Success) {
                return CredentialStripResult.Failure(
                    restoreSnapshot(snapshot, attemptedCredentials) ?: result.toPersistenceState()
                )
            }
        }

        val desiredElevenLabsKey = config.elevenLabsApiKey.takeUnless(String::isBlank)
        if (snapshot.elevenLabsApiKey != desiredElevenLabsKey) {
            val credential = ProviderCredentialId.ElevenLabsApiKey
            attemptedCredentials += credential
            val result = persistCredential(credential, desiredElevenLabsKey)
            if (result !is CredentialStoreResult.Success) {
                return CredentialStripResult.Failure(
                    restoreSnapshot(snapshot, attemptedCredentials) ?: result.toPersistenceState()
                )
            }
        }

        return CredentialStripResult.Success(config.copy(apiKeys = emptyMap(), elevenLabsApiKey = ""))
    }

    private fun persistCredential(
        credential: ProviderCredentialId,
        value: String?
    ): CredentialStoreResult<Unit> = if (value == null) {
        providerCredentialStore.remove(credential)
    } else {
        providerCredentialStore.write(credential, value)
    }

    /** Restores the pre-update semantic credential snapshot after a partial direct-store write. */
    private fun restoreSnapshot(
        snapshot: CredentialSnapshot,
        attemptedCredentials: Set<ProviderCredentialId>
    ): ProviderCredentialPersistenceState? {
        for (credential in attemptedCredentials) {
            val previousValue = when (credential) {
                is ProviderCredentialId.ApiKey -> snapshot.providerApiKeys[credential.providerName]
                ProviderCredentialId.ElevenLabsApiKey -> snapshot.elevenLabsApiKey
                ProviderCredentialId.HuggingFaceToken -> null
            }
            val result = persistCredential(credential, previousValue)
            if (result !is CredentialStoreResult.Success) return result.toPersistenceState()
        }
        return null
    }

    private fun CredentialStoreResult<*>.toPersistenceState(): ProviderCredentialPersistenceState = when (this) {
        CredentialStoreResult.CredentialsMustBeReentered ->
            ProviderCredentialPersistenceState.CredentialsMustBeReentered
        CredentialStoreResult.StorageUnavailable -> ProviderCredentialPersistenceState.StorageUnavailable
        is CredentialStoreResult.Success -> ProviderCredentialPersistenceState.Ready
    }

    private fun readCredentialSnapshot(): CredentialSnapshotResult {
        if (providerCredentialStore.recoveryState.value ==
            ProviderCredentialRecoveryState.CredentialsMustBeReentered
        ) {
            return CredentialSnapshotResult.Failure(
                ProviderCredentialPersistenceState.CredentialsMustBeReentered
            )
        }
        val providerApiKeys = providerCredentialStore.readProviderApiKeys()
        val elevenLabsApiKey = providerCredentialStore.read(ProviderCredentialId.ElevenLabsApiKey)
        if (providerApiKeys !is CredentialStoreResult.Success ||
            elevenLabsApiKey !is CredentialStoreResult.Success ||
            providerCredentialStore.recoveryState.value ==
                ProviderCredentialRecoveryState.CredentialsMustBeReentered
        ) {
            val failure = when {
                providerCredentialStore.recoveryState.value ==
                    ProviderCredentialRecoveryState.CredentialsMustBeReentered ->
                    ProviderCredentialPersistenceState.CredentialsMustBeReentered
                providerApiKeys !is CredentialStoreResult.Success ->
                    providerApiKeys.toPersistenceState()
                else -> elevenLabsApiKey.toPersistenceState()
            }
            return CredentialSnapshotResult.Failure(failure)
        }
        return CredentialSnapshotResult.Success(
            CredentialSnapshot(providerApiKeys.value, elevenLabsApiKey.value)
        )
    }

    suspend fun resetProviderCredentialsForReentry(): CredentialStoreResult<Unit> =
        withContext(Dispatchers.IO) {
            providerCredentialStore.resetForReentry().also { result ->
                mutableProviderCredentialPersistenceState.value = result.toPersistenceState()
            }
        }

    private data class CredentialSnapshot(
        val providerApiKeys: Map<String, String>,
        val elevenLabsApiKey: String?
    )

    private sealed interface CredentialSnapshotResult {
        data class Success(val snapshot: CredentialSnapshot) : CredentialSnapshotResult
        data class Failure(val state: ProviderCredentialPersistenceState) : CredentialSnapshotResult
    }

    private sealed interface CredentialStripResult {
        data class Success(val strippedConfig: LLMConfig) : CredentialStripResult
        data class Failure(val state: ProviderCredentialPersistenceState) : CredentialStripResult
    }

    private class CredentialPersistenceAborted(
        val state: ProviderCredentialPersistenceState
    ) : RuntimeException(null, null, false, false)

    // Auto-reply's switches, the global one and each app's. Nothing reads them: auto-reply is
    // off in this build. The rest of what an earlier build saved for it (his fixed reply text
    // among it) stays in the store as it was, unread, so nothing he wrote is lost.
    private val autoReplyGlobalKey = booleanPreferencesKey("auto_reply_global")
    private val autoReplyWhatsAppKey = booleanPreferencesKey("auto_reply_whatsapp")
    private val autoReplyTelegramKey = booleanPreferencesKey("auto_reply_telegram")
    private val autoReplyDiscordKey = booleanPreferencesKey("auto_reply_discord")
    private val autoReplySmsKey = booleanPreferencesKey("auto_reply_sms")
    private val autoReplyEmailKey = booleanPreferencesKey("auto_reply_email")

    /** The global auto-reply switch and each app's: what [applySwitchOffsOnce] turns off. */
    private val autoReplySwitchKeys
        get() = listOf(
            autoReplyGlobalKey, autoReplyWhatsAppKey, autoReplyTelegramKey,
            autoReplyDiscordKey, autoReplySmsKey, autoReplyEmailKey
        )

    /** The newest [BuildSwitchOffs.VERSION] this phone has had applied. */
    private val switchOffsKey = intPreferencesKey("build_switch_offs_version")
    private val ownVoiceRestoredKey = booleanPreferencesKey("own_voice_restored_1_0_24")

    val llmConfig: Flow<LLMConfig> = dataStore.data
        .map { preferences -> mergeSecretsForRead(decodeConfig(preferences[llmConfigKey])) }
        .flowOn(Dispatchers.IO)

    suspend fun updateConfig(
        update: (LLMConfig) -> LLMConfig
    ): ProviderCredentialPersistenceState = withContext(Dispatchers.IO) {
        try {
            dataStore.edit { preferences ->
                val currentConfig = decodeConfig(preferences[llmConfigKey])
                val configToStore = when (val snapshotResult = readCredentialSnapshot()) {
                    is CredentialSnapshotResult.Success -> {
                        val newConfig = update(mergeSecretsForUpdate(currentConfig, snapshotResult.snapshot))
                        when (val result = storeSecretsAndStrip(newConfig, snapshotResult.snapshot)) {
                            is CredentialStripResult.Success -> result.strippedConfig
                            is CredentialStripResult.Failure -> throw CredentialPersistenceAborted(result.state)
                        }
                    }
                    is CredentialSnapshotResult.Failure ->
                        applyWithoutCredentials(currentConfig, update, snapshotResult.state)
                }
                preferences[llmConfigKey] = json.encodeToString(configToStore)
            }
            mutableProviderCredentialPersistenceState.value = ProviderCredentialPersistenceState.Ready
            ProviderCredentialPersistenceState.Ready
        } catch (aborted: CredentialPersistenceAborted) {
            mutableProviderCredentialPersistenceState.value = aborted.state
            aborted.state
        } catch (_: IOException) {
            mutableProviderCredentialPersistenceState.value =
                ProviderCredentialPersistenceState.StorageUnavailable
            ProviderCredentialPersistenceState.StorageUnavailable
        } catch (_: SecurityException) {
            mutableProviderCredentialPersistenceState.value =
                ProviderCredentialPersistenceState.StorageUnavailable
            ProviderCredentialPersistenceState.StorageUnavailable
        }
    }

    /**
     * A setting that was saved is read as it was saved. Only where there is none, or none
     * that can be read, does this build's own start apply ([BuildDefaults.fresh]): a
     * saved setting never moves to another provider because a default changed under it.
     *
     * One thing is filled in: a model for her replies that was saved before the provider
     * it was typed for was recorded gets the provider her replies go to in that same
     * setting. Every write starts from what is read here, so the first one keeps it.
     */
    private fun decodeConfig(configStr: String?): LLMConfig = if (configStr != null) {
        try {
            json.decodeFromString<LLMConfig>(configStr).withReplyModelProviderRecorded()
        } catch (_: Exception) {
            BuildDefaults.fresh()
        }
    } else {
        BuildDefaults.fresh()
    }

    suspend fun saveModelCache(provider: String, models: List<com.opendroid.ai.core.llm.AIModel>) {
        updateConfig { current ->
            val cache = current.modelCache.toMutableMap()
            cache[provider] = models
            val fetchMap = current.lastModelFetch.toMutableMap()
            fetchMap[provider] = System.currentTimeMillis()
            current.copy(modelCache = cache, lastModelFetch = fetchMap)
        }
    }

    // Last in the class, once every key above is set: the work starts on another thread at once.
    init {
        if (runStartupMigration) {
            CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
                try {
                    applySwitchOffsOnce()
                    restoreOwnVoiceOnce()
                } catch (_: Exception) {
                    // Nothing was written; the next start tries again. Nothing reads these switches meanwhile.
                }
            }
        }
    }
}
