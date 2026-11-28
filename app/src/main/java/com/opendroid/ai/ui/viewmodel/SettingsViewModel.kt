package com.opendroid.ai.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opendroid.ai.data.models.AutoMode
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.OllamaTimeout
import com.opendroid.ai.data.models.CloudTimeout
import com.opendroid.ai.data.models.SpeechTuning
import com.opendroid.ai.data.models.effectiveGrantedActions
import com.opendroid.ai.data.models.withActiveProvider
import com.opendroid.ai.data.models.withSelectedModel
import com.opendroid.ai.data.models.withOwnTimeKey
import com.opendroid.ai.data.repository.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import javax.inject.Inject

import com.opendroid.ai.core.llm.ClaudeModelCatalog
import com.opendroid.ai.core.llm.ConnectionTestPlanner
import com.opendroid.ai.core.llm.ConnectionTestState
import com.opendroid.ai.core.llm.ImportLocalModelResult
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.ModelFetchOutcome
import com.opendroid.ai.core.llm.ProviderCatalog
import com.opendroid.ai.core.llm.keyHostNow
import com.opendroid.ai.core.llm.withKeyHost
import com.opendroid.ai.core.llm.ResponseFormat
import com.opendroid.ai.core.llm.RetryPolicy
import com.opendroid.ai.core.llm.error.SecretRegistry
import com.opendroid.ai.data.models.resolveClaudeModelOrNull
import com.opendroid.ai.data.models.selectedModelFor
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.opendroid.ai.core.security.CredentialStoreResult
import com.opendroid.ai.core.security.ProviderCredentialId
import com.opendroid.ai.core.security.ProviderCredentialRecoveryState
import com.opendroid.ai.core.security.ProviderCredentialStore
import com.opendroid.ai.core.settings.AppSettingsStore
import com.opendroid.ai.data.repository.ProviderCredentialPersistenceState
import dagger.hilt.android.qualifiers.ApplicationContext
import okhttp3.OkHttpClient
import okhttp3.Request
import dagger.Lazy
import com.opendroid.ai.data.models.ChatMessage
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    val settingsRepository: SettingsRepository,
    val notificationDao: com.opendroid.ai.data.db.dao.NotificationDao,
    private val llmProviderFactory: Lazy<com.opendroid.ai.core.llm.LLMProviderFactory>,
    private val modelFetcher: Lazy<com.opendroid.ai.core.llm.ModelFetcher>,
    val modelRepository: com.opendroid.ai.data.repository.ModelRepository,
    private val okHttpClient: OkHttpClient,
    private val providerCredentialStore: ProviderCredentialStore,
    // The verification timestamp says when a token was last checked, never what the token is,
    // so it lives with ordinary settings rather than in encrypted storage.
    private val appSettingsStore: AppSettingsStore
) : ViewModel() {

    private val _huggingFaceToken = MutableStateFlow("")
    val huggingFaceToken: StateFlow<String> = _huggingFaceToken

    private val _huggingFaceValidationStatus = MutableStateFlow("Token Required")
    val huggingFaceValidationStatus: StateFlow<String> = _huggingFaceValidationStatus

    private val _huggingFaceLastVerified = MutableStateFlow("Never")
    val huggingFaceLastVerified: StateFlow<String> = _huggingFaceLastVerified

    private val _localImportStatus = MutableStateFlow<String?>(null)
    val localImportStatus: StateFlow<String?> = _localImportStatus

    private val _llmConfig = MutableStateFlow(LLMConfig())
    val llmConfig: StateFlow<LLMConfig> = _llmConfig

    private val configSaver = OptimisticConfigSaver(
        uiConfig = _llmConfig,
        persist = { update -> settingsRepository.updateConfig(update) },
        readStored = { settingsRepository.llmConfig.first() }
    )

    private val _modelsLoading = MutableStateFlow(false)
    val modelsLoading: StateFlow<Boolean> = _modelsLoading

    /**
     * Why the model list is not the provider's live catalog — a missing key, or
     * a failed lookup. Null once a list has been fetched successfully. The app
     * ships no hardcoded model names to fall back on, so this is what the user
     * sees instead of a list that silently went stale.
     */
    private val _modelFetchNotice = MutableStateFlow<String?>(null)
    val modelFetchNotice: StateFlow<String?> = _modelFetchNotice.asStateFlow()

    private val _connectionResults =
        MutableStateFlow<Map<String, ConnectionTestState>>(emptyMap())
    val connectionResults: StateFlow<Map<String, ConnectionTestState>> = _connectionResults.asStateFlow()

    private val _connectionBatchProgress = MutableStateFlow<ConnectionTestState.Testing?>(null)
    val connectionBatchProgress: StateFlow<ConnectionTestState.Testing?> =
        _connectionBatchProgress.asStateFlow()

    private var connectionTestJob: Job? = null
    private val apiKeyUpdateJobs = mutableMapOf<String, Job>()
    private val modelSelectionJobs = mutableMapOf<String, Job>()
    /** Model picks still inside their debounce, by provider; a provider switch writes them at once. */
    private val pendingModelSelections = mutableMapOf<String, String>()
    private var elevenLabsApiKeyJob: Job? = null
    private var elevenLabsVoiceIdJob: Job? = null
    private var ollamaUrlJob: Job? = null
    private var ollamaTimeoutJob: Job? = null
    private var copilotUrlJob: Job? = null
    private var customEndpointJob: Job? = null
    private var wakePhrasesJob: Job? = null
    private var ownTimeKeyJob: Job? = null
    private var cloudTimeoutJob: Job? = null
    private var extraBodyJob: Job? = null
    private var elevenLabsModelIdJob: Job? = null
    private var speechTuningJob: Job? = null
    private var ownVoiceSpeedJob: Job? = null
    private var personaChatModelJob: Job? = null
    private var personaChatExtraBodyJob: Job? = null

    private var isLoaded = false

    val providerCredentialRecoveryState = providerCredentialStore.recoveryState
    val providerCredentialPersistenceState = settingsRepository.providerCredentialPersistenceState

    init {
        viewModelScope.launch(Dispatchers.IO) {
            providerCredentialStore.migrateLegacyCredentials()
            val token = when (
                val result = providerCredentialStore.read(ProviderCredentialId.HuggingFaceToken)
            ) {
                is CredentialStoreResult.Success -> result.value.orEmpty()
                CredentialStoreResult.CredentialsMustBeReentered,
                CredentialStoreResult.StorageUnavailable -> ""
            }
            val lastVerified =
                appSettingsStore.huggingFaceLastVerified() ?: "Never"
            withContext(Dispatchers.Main.immediate) {
                _huggingFaceToken.value = token
                _huggingFaceLastVerified.value = lastVerified
                if (token.isNotBlank()) {
                    _huggingFaceValidationStatus.value = "Token Required"
                }
            }
        }
        viewModelScope.launch {
            settingsRepository.llmConfig.collect { config ->
                if (!isLoaded) {
                    _llmConfig.value = config
                    isLoaded = true
                } else {
                    // A key typed a moment ago is on screen before it is saved, and so is
                    // the host it belongs to: the stored host is the previous key's.
                    val shownHosts = _llmConfig.value.apiKeyHosts
                    val keysBeingSaved = apiKeyUpdateJobs.filterValues { it.isActive }.keys.map(ProviderCatalog::canonicalName)
                    // Her model and its options are written from outside this screen too: the
                    // move of her brain in HER OWN SENSES and "Use this one" in Try her brain.
                    // What he typed is kept on screen only while it still waits to be saved;
                    // otherwise the stored values are shown, so a move shows at once.
                    val shown = _llmConfig.value
                    val modelBeingTyped = personaChatModelJob?.isActive == true
                    val optionsBeingTyped = personaChatExtraBodyJob?.isActive == true
                    // Her voice's speed is set by its own slider, and pinned when the phone voice's moves.
                    val herSpeedBeingSet = ownVoiceSpeedJob?.isActive == true || speechTuningJob?.isActive == true
                    _llmConfig.value = config.copy(
                        apiKeys = _llmConfig.value.apiKeys,
                        apiKeyHosts = keysBeingSaved.fold(config.apiKeyHosts) { hosts, name -> hosts.withEntryFrom(shownHosts, name) },
                        customEndpoints = _llmConfig.value.customEndpoints,
                        elevenLabsApiKey = _llmConfig.value.elevenLabsApiKey,
                        elevenLabsVoiceId = _llmConfig.value.elevenLabsVoiceId,
                        ollamaUrl = _llmConfig.value.ollamaUrl,
                        ollamaTimeoutSeconds = _llmConfig.value.ollamaTimeoutSeconds,
                        copilotUrl = _llmConfig.value.copilotUrl,
                        wakePhrases = _llmConfig.value.wakePhrases,
                        cloudTimeoutSeconds = _llmConfig.value.cloudTimeoutSeconds,
                        extraBodyParams = _llmConfig.value.extraBodyParams,
                        elevenLabsModelId = _llmConfig.value.elevenLabsModelId,
                        ttsPitch = _llmConfig.value.ttsPitch,
                        ttsSpeechRate = _llmConfig.value.ttsSpeechRate,
                        personaOwnVoiceSpeed = if (herSpeedBeingSet) shown.personaOwnVoiceSpeed else config.personaOwnVoiceSpeed,
                        personaChatModel = if (modelBeingTyped) shown.personaChatModel else config.personaChatModel,
                        personaChatModelProvider = if (modelBeingTyped) shown.personaChatModelProvider else config.personaChatModelProvider,
                        personaChatExtraBody = if (optionsBeingTyped) shown.personaChatExtraBody else config.personaChatExtraBody
                    )
                }
            }
        }
        viewModelScope.launch {
            providerCredentialStore.recoveryState.collect { state ->
                if (state == ProviderCredentialRecoveryState.CredentialsMustBeReentered) {
                    // An already hydrated in-memory snapshot must not become a credential
                    // fallback after direct-store recovery begins.
                    _huggingFaceToken.value = ""
                    _llmConfig.value = _llmConfig.value.copy(
                        apiKeys = emptyMap(),
                        elevenLabsApiKey = ""
                    )
                }
            }
        }
        viewModelScope.launch {
            // Wait for initial config loading
            settingsRepository.llmConfig.first()
            refreshModels(force = false)
        }
    }

    fun updateHuggingFaceToken(token: String) {
        _huggingFaceToken.value = token
        _huggingFaceValidationStatus.value = "Token Required"
        viewModelScope.launch(Dispatchers.IO) {
            if (token.isBlank()) {
                providerCredentialStore.remove(ProviderCredentialId.HuggingFaceToken)
            } else {
                providerCredentialStore.write(ProviderCredentialId.HuggingFaceToken, token)
            }
        }
    }

    fun removeHuggingFaceToken() {
        _huggingFaceToken.value = ""
        _huggingFaceValidationStatus.value = "Token Required"
        _huggingFaceLastVerified.value = "Never"
        viewModelScope.launch(Dispatchers.IO) {
            providerCredentialStore.remove(ProviderCredentialId.HuggingFaceToken)
            clearHuggingFaceVerificationMetadata()
        }
    }

    /** Removes only unavailable provider credential records so the user can enter new values. */
    fun resetProviderCredentialsForReentry() {
        viewModelScope.launch(Dispatchers.IO) {
            if (settingsRepository.resetProviderCredentialsForReentry() is CredentialStoreResult.Success) {
                withContext(Dispatchers.Main.immediate) {
                    _huggingFaceToken.value = ""
                    _huggingFaceValidationStatus.value = "Token Required"
                    _llmConfig.value = _llmConfig.value.copy(
                        apiKeys = emptyMap(),
                        elevenLabsApiKey = ""
                    )
                }
            }
        }
    }

    fun validateHuggingFaceToken() {
        val token = _huggingFaceToken.value
        if (token.isBlank()) {
            _huggingFaceValidationStatus.value = "Token Required"
            return
        }

        _huggingFaceValidationStatus.value = "Verifying..."
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val request = Request.Builder()
                .url("https://huggingface.co/api/whoami-v2")
                .header("Authorization", "Bearer $token")
                .build()

            try {
                okHttpClient.newCall(request).execute().use { response ->
                    if (response.code == 200) {
                        _huggingFaceValidationStatus.value = "Valid"
                        val sdf = java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault())
                        val dateStr = "Today " + sdf.format(java.util.Date())
                        _huggingFaceLastVerified.value = dateStr
                        if (!appSettingsStore.setHuggingFaceLastVerified(dateStr)) {
                            // The in-memory value still reflects this verification; only the
                            // persisted timestamp is stale, so surface it in the log rather than
                            // interrupting a successful token check.
                            android.util.Log.w(
                                "SettingsViewModel",
                                "Failed to persist Hugging Face verification timestamp"
                            )
                        }
                    } else if (response.code == 401) {
                        _huggingFaceValidationStatus.value = "Invalid"
                    } else {
                        _huggingFaceValidationStatus.value = "Unable to verify"
                    }
                }
            } catch (e: Exception) {
                _huggingFaceValidationStatus.value = "Unable to verify"
            }
        }
    }

    fun importLocalModel(modelId: String, uri: android.net.Uri) {
        _localImportStatus.value = "Importing..."
        viewModelScope.launch {
            // Repository already switches to Dispatchers.IO; yield so "Importing..." can paint first.
            when (val result = modelRepository.importLocalModel(modelId, uri)) {
                is ImportLocalModelResult.Success ->
                    _localImportStatus.value = "Success"
                is ImportLocalModelResult.Failure ->
                    _localImportStatus.value = result.reason
            }
        }
    }

    fun importCustomLocalModel(uri: android.net.Uri) {
        _localImportStatus.value = "Importing..."
        viewModelScope.launch {
            when (val result = modelRepository.importCustomLocalModel(uri)) {
                is ImportLocalModelResult.Success ->
                    _localImportStatus.value = "Success"
                is ImportLocalModelResult.Failure ->
                    _localImportStatus.value = result.reason
            }
        }
    }

    fun clearImportStatus() {
        _localImportStatus.value = null
    }

    fun refreshModels(force: Boolean = false) {
        viewModelScope.launch {
            try {
                val config = _llmConfig.value
                val provider = config.activeProvider

                // Migrate a legacy Claude selection regardless of cache state, so a
                // migratable ID is never left persisted or treated as absent below.
                // Live-fetched IDs (present in modelCache) are trusted the same as
                // catalog entries — see resolveClaudeModelOrNull.
                val isClaude = provider == "Anthropic Claude"
                val claudeResolved = if (isClaude) config.resolveClaudeModelOrNull(config.activeModel) else null
                val activeModel = if (isClaude) {
                    if (claudeResolved != null && claudeResolved != config.activeModel) {
                        updateActiveModel(claudeResolved, provider)
                    }
                    claudeResolved ?: config.activeModel
                } else {
                    config.activeModel
                }
                // Catalog+cache reject this ID: re-fetch so auto-selection can move
                // onto a live model (or the catalog default) rather than leave a
                // hand-edited / attacker-controlled string persisted.
                val unsupportedClaudeModel = isClaude && config.activeModel.isNotBlank() && claudeResolved == null

                // Check cache time limit (1 hour) unless forced
                val lastFetch = config.lastModelFetch[provider] ?: 0L
                val cacheExists = config.modelCache[provider]?.isNotEmpty() == true
                val cacheExpired = System.currentTimeMillis() - lastFetch > 60 * 60 * 1000

                if (force || !cacheExists || cacheExpired || unsupportedClaudeModel) {
                    _modelsLoading.value = true
                    when (val outcome = modelFetcher.get().fetchModels(provider)) {
                        is ModelFetchOutcome.Success -> {
                            _modelFetchNotice.value = null
                            val models = outcome.models
                            try {
                                settingsRepository.saveModelCache(provider, models)
                            } catch (e: Exception) {
                                android.util.Log.e("SettingsViewModel", "Failed to save model cache: ${e.message}", e)
                            }
                            // Local state must include the fresh list before any
                            // withSelectedModel call: selection trusts modelCache,
                            // and the DataStore collect may lag behind this coroutine.
                            _llmConfig.value = _llmConfig.value.copy(
                                modelCache = _llmConfig.value.modelCache + (provider to models),
                                lastModelFetch = _llmConfig.value.lastModelFetch +
                                    (provider to System.currentTimeMillis())
                            )

                            // On most providers the live list is authoritative: a selection
                            // the provider no longer serves is replaced. A previously
                            // untrusted ID that now appears in the fetch is kept (it came
                            // from Anthropic), not forced onto the catalog default.
                            // Where the id is typed by hand, and for any e2ee- id, nothing
                            // is ever chosen in its place: see modelAfterRefresh.
                            when (modelAfterRefresh(provider, activeModel, models.map { it.id })) {
                                ModelAfterRefresh.KEEP -> Unit
                                ModelAfterRefresh.KEEP_UNLISTED ->
                                    _modelFetchNotice.value = unlistedModelNotice(provider, activeModel)
                                ModelAfterRefresh.REPLACE -> {
                                    val providerDefault = if (provider == "Anthropic Claude") {
                                        models.find { it.id == ClaudeModelCatalog.defaultModelId }
                                    } else {
                                        null
                                    }
                                    val recommended = providerDefault
                                        ?: models.find { it.isRecommended }
                                        ?: models.firstOrNull()
                                    // The fetch may finish after a provider switch, so name
                                    // the provider it was for rather than the active one.
                                    recommended?.let {
                                        updateActiveModel(it.id, provider)
                                    }
                                }
                            }
                        }
                        // Neither non-success state writes the cache: no timestamp is
                        // stamped, so the next visit retries instead of treating an
                        // empty or unverified list as fresh.
                        is ModelFetchOutcome.NeedsCredentials -> {
                            _modelFetchNotice.value = outcome.message
                        }
                        is ModelFetchOutcome.Failed -> {
                            android.util.Log.e("SettingsViewModel", "Failed to fetch models for $provider: ${outcome.message}")
                            _modelFetchNotice.value = outcome.message
                        }
                    }
                    _modelsLoading.value = false
                }
            } catch (e: Exception) {
                android.util.Log.e("SettingsViewModel", "Failed to refresh models: ${e.message}", e)
                _modelsLoading.value = false
            }
        }
    }

    fun updateActiveProvider(provider: String) {
        val updated = _llmConfig.value.withActiveProvider(provider)
        _llmConfig.value = updated
        // Only jobs still in their debounce are cancelled; one already saving is left to finish.
        val pendingPicks = pendingModelSelections.toMap()
        pendingModelSelections.clear()
        pendingPicks.keys.forEach { modelSelectionJobs.remove(it)?.cancel() }
        val pickUpdates = pendingPicks.map { (pickedFor, model) -> selectedModelUpdate(pickedFor, model) }
        viewModelScope.launch {
            try {
                // One write for the picks and the switch: a separate pick write would suspend
                // first and let a later switch save before this one.
                val saved = configSaver.save(
                    revert = { stored ->
                        copy(
                            activeProvider = stored.activeProvider,
                            activeModel = stored.activeModel,
                            selectedModels = if (pickUpdates.isEmpty()) selectedModels else stored.selectedModels
                        )
                    }
                ) { current ->
                    pickUpdates.fold(current) { config, applyPick -> applyPick(config) }
                        .withActiveProvider(provider)
                }
                if (saved) refreshModels(force = false)
            } catch (e: Exception) {
                android.util.Log.e("SettingsViewModel", "Failed to update active provider: ${e.message}", e)
            }
        }
    }

    /**
     * Selects [model] for [provider], the active one unless a caller picked for another.
     * The save is debounced, and is always written for [provider]: the user may switch
     * provider before it runs.
     */
    fun updateActiveModel(model: String, provider: String = _llmConfig.value.activeProvider) {
        val updated = _llmConfig.value.withSelectedModel(provider, model)
        _llmConfig.value = updated
        modelSelectionJobs[provider]?.cancel()
        pendingModelSelections[provider] = model
        modelSelectionJobs[provider] = viewModelScope.launch {
            try {
                delay(1000)
                pendingModelSelections.remove(provider)
                persistSelectedModel(provider, model)
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    android.util.Log.e("SettingsViewModel", "Failed to update active model: ${e.message}", e)
                }
            }
        }
    }

    private suspend fun persistSelectedModel(provider: String, model: String) {
        configSaver.save(
            revert = { stored -> copy(activeModel = stored.activeModel, selectedModels = stored.selectedModels) },
            update = selectedModelUpdate(provider, model)
        )
    }

    /** The stored-config edit that records [model] as [provider]'s pick. */
    private fun selectedModelUpdate(provider: String, model: String): (LLMConfig) -> LLMConfig {
        // Prefer this session's in-memory Claude/live list for the provider
        // if DataStore has not absorbed refreshModels yet.
        val memoryModels = _llmConfig.value.modelCache[provider]
        return { current ->
            val config = if (!memoryModels.isNullOrEmpty()) {
                current.copy(modelCache = current.modelCache + (provider to memoryModels))
            } else {
                current
            }
            config.withSelectedModel(provider, model)
        }
    }

    /**
     * Stores an explicit planning fallback allowlist. No provider is inferred
     * from credentials alone; the list is the user's authorization boundary.
     */
    fun updateFallbackProvider(providerName: String, enabled: Boolean) {
        val provider = ProviderCatalog.canonicalName(providerName)
        val updated = _llmConfig.value.fallbackProviders.toMutableList().apply {
            if (enabled) add(provider) else removeAll { it == provider }
        }.distinct()
        _llmConfig.value = _llmConfig.value.copy(fallbackProviders = updated)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(fallbackProviders = stored.fallbackProviders) }
            ) { current ->
                current.copy(fallbackProviders = updated)
            }
        }
    }

    fun updateApiKey(providerName: String, key: String) {
        val keys = _llmConfig.value.apiKeys.toMutableMap()
        keys[providerName] = key
        // A key belongs to the host it is typed for; see LLMConfig.apiKeyHosts. The host
        // is read now, from the address on screen, which may not have been saved yet.
        val keyHost = _llmConfig.value.keyHostNow(providerName)
        _llmConfig.value = _llmConfig.value.copy(apiKeys = keys).withKeyHost(providerName, key, keyHost)
        
        apiKeyUpdateJobs[providerName]?.cancel()
        apiKeyUpdateJobs[providerName] = viewModelScope.launch {
            try {
                delay(1000)
                val saved = configSaver.save(
                    revert = { stored ->
                        copy(
                            apiKeys = apiKeys.withEntryFrom(stored.apiKeys, providerName),
                            apiKeyHosts = apiKeyHosts.withEntryFrom(stored.apiKeyHosts, providerName)
                        )
                    }
                ) { current ->
                    val currentKeys = current.apiKeys.toMutableMap()
                    currentKeys[providerName] = key
                    current.copy(apiKeys = currentKeys).withKeyHost(providerName, key, keyHost)
                }
                if (saved && providerName == _llmConfig.value.activeProvider) {
                    refreshModels(force = true)
                }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    android.util.Log.e("SettingsViewModel", "Failed to update API Key: ${e.message}", e)
                }
            }
        }
    }

    fun updateElevenLabsApiKey(key: String) {
        _llmConfig.value = _llmConfig.value.copy(elevenLabsApiKey = key)
        elevenLabsApiKeyJob?.cancel()
        elevenLabsApiKeyJob = viewModelScope.launch {
            try {
                delay(1000)
                configSaver.save(
                    revert = { stored -> copy(elevenLabsApiKey = stored.elevenLabsApiKey) }
                ) { current ->
                    current.copy(elevenLabsApiKey = key)
                }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    android.util.Log.e("SettingsViewModel", "Failed to update ElevenLabs API Key: ${e.message}", e)
                }
            }
        }
    }

    fun updateElevenLabsVoiceId(voiceId: String) {
        _llmConfig.value = _llmConfig.value.copy(elevenLabsVoiceId = voiceId)
        elevenLabsVoiceIdJob?.cancel()
        elevenLabsVoiceIdJob = viewModelScope.launch {
            try {
                delay(1000)
                configSaver.save(
                    revert = { stored -> copy(elevenLabsVoiceId = stored.elevenLabsVoiceId) }
                ) { current ->
                    current.copy(elevenLabsVoiceId = voiceId)
                }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    android.util.Log.e("SettingsViewModel", "Failed to update ElevenLabs Voice ID: ${e.message}", e)
                }
            }
        }
    }

    fun updateOllamaUrl(url: String) {
        _llmConfig.value = _llmConfig.value.copy(ollamaUrl = url)
        ollamaUrlJob?.cancel()
        ollamaUrlJob = viewModelScope.launch {
            try {
                delay(1000)
                configSaver.save(
                    revert = { stored -> copy(ollamaUrl = stored.ollamaUrl) }
                ) { current ->
                    current.copy(ollamaUrl = url)
                }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    android.util.Log.e("SettingsViewModel", "Failed to update Ollama URL: ${e.message}", e)
                }
            }
        }
    }

    /** Out-of-range values are clamped rather than rejected, so a half-typed number still saves. */
    fun updateOllamaTimeout(seconds: Int) {
        val clamped = OllamaTimeout.clamp(seconds)
        _llmConfig.value = _llmConfig.value.copy(ollamaTimeoutSeconds = clamped)
        ollamaTimeoutJob?.cancel()
        ollamaTimeoutJob = viewModelScope.launch {
            try {
                delay(1000)
                configSaver.save(
                    revert = { stored -> copy(ollamaTimeoutSeconds = stored.ollamaTimeoutSeconds) }
                ) { current ->
                    current.copy(ollamaTimeoutSeconds = clamped)
                }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    android.util.Log.e("SettingsViewModel", "Failed to update Ollama timeout: ${e.message}", e)
                }
            }
        }
    }

    // ── Persona build settings ───────────────────────────────────────────────────────

    fun updatePersonaEnabled(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(personaEnabled = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaEnabled = stored.personaEnabled) }
            ) { current -> current.copy(personaEnabled = enabled) }
        }
    }

    /** [provider] blank means "use the active provider for her replies too". */
    fun updatePersonaChatProvider(provider: String) {
        _llmConfig.value = _llmConfig.value.copy(personaChatProvider = provider)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaChatProvider = stored.personaChatProvider) }
            ) { current -> current.copy(personaChatProvider = provider) }
        }
    }

    /** [model] blank means "the model selected for that provider". */
    fun updatePersonaChatModel(model: String) {
        // The provider her replies go to at this moment is recorded with the id: it is
        // the provider the id was typed for, and it is used on no other.
        val typedFor = if (model.isBlank()) "" else personaChatModelProviderFor(_llmConfig.value)
        _llmConfig.value = _llmConfig.value.copy(personaChatModel = model, personaChatModelProvider = typedFor)
        personaChatModelJob?.cancel()
        personaChatModelJob = viewModelScope.launch {
            try {
                delay(1000)
                configSaver.save(
                    revert = { stored ->
                        copy(
                            personaChatModel = stored.personaChatModel,
                            personaChatModelProvider = stored.personaChatModelProvider
                        )
                    }
                ) { current -> current.copy(personaChatModel = model, personaChatModelProvider = typedFor) }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    android.util.Log.e("SettingsViewModel", "Failed to update persona chat model: ${e.message}", e)
                }
            }
        }
    }

    fun updatePersonaChatExtraBody(json: String) {
        _llmConfig.value = _llmConfig.value.copy(personaChatExtraBody = json)
        personaChatExtraBodyJob?.cancel()
        personaChatExtraBodyJob = viewModelScope.launch {
            try {
                delay(1000)
                configSaver.save(
                    revert = { stored -> copy(personaChatExtraBody = stored.personaChatExtraBody) }
                ) { current -> current.copy(personaChatExtraBody = json) }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    android.util.Log.e("SettingsViewModel", "Failed to update persona chat options: ${e.message}", e)
                }
            }
        }
    }

    // ── Her mind as one stream of beats: his decisions 3, 5, 6, 8 and 9 ──

    private fun saveMind(change: (LLMConfig) -> LLMConfig, revert: LLMConfig.(LLMConfig) -> LLMConfig) {
        _llmConfig.value = change(_llmConfig.value)
        viewModelScope.launch { configSaver.save(revert = revert) { current -> change(current) } }
    }

    /** Decision 3: what talk with her may cost in any 24 hours. */
    fun updateMindTalkUsdPerDay(usd: Double) =
        saveMind({ it.copy(mindTalkUsdPerDay = usd) }) { stored -> copy(mindTalkUsdPerDay = stored.mindTalkUsdPerDay) }

    /** Decision 3: what her own time may cost in any 24 hours. */
    fun updateMindOwnUsdPerDay(usd: Double) =
        saveMind({ it.copy(mindOwnUsdPerDay = usd) }) { stored -> copy(mindOwnUsdPerDay = stored.mindOwnUsdPerDay) }

    /** Decision 8: slower beats and smaller sound on mobile data. */
    fun updateMindSlowOnMobileData(enabled: Boolean) =
        saveMind({ it.copy(mindSlowOnMobileData = enabled) }) { stored -> copy(mindSlowOnMobileData = stored.mindSlowOnMobileData) }

    /** Decision 5: she may speak aloud on her own. */
    fun updateMindSpeaksOnOwn(enabled: Boolean) =
        saveMind({ it.copy(mindSpeaksOnOwn = enabled) }) { stored -> copy(mindSpeaksOnOwn = stored.mindSpeaksOnOwn) }

    /** Decision 5: how many times an hour at most. */
    fun updateMindSpeaksOnOwnPerHour(times: Int) =
        saveMind({ it.copy(mindSpeaksOnOwnPerHour = times) }) { stored -> copy(mindSpeaksOnOwnPerHour = stored.mindSpeaksOnOwnPerHour) }

    /** Decision 6: her heard: lines are her memories, and his chat rows are written from them. */
    fun updateMindKeepsHeard(enabled: Boolean) =
        saveMind({ it.copy(mindKeepsHeard = enabled) }) { stored -> copy(mindKeepsHeard = stored.mindKeepsHeard) }

    /** His decision 7: whether Venice keeps the start of her prompt cached for longer. */
    fun updatePersonaPromptCacheExtended(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(personaPromptCacheExtended = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaPromptCacheExtended = stored.personaPromptCacheExtended) }
            ) { current -> current.copy(personaPromptCacheExtended = enabled) }
        }
    }

    fun updatePersonaMakesPictures(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(personaMakesPictures = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaMakesPictures = stored.personaMakesPictures) }
            ) { current -> current.copy(personaMakesPictures = enabled) }
        }
    }

    /** The model a new picture of her is drawn with. An id that is no generate model falls back to the build's own where it is read. */
    fun updatePersonaPictureModel(id: String) {
        val chosen = id.trim().takeIf { it.isNotEmpty() } ?: return
        _llmConfig.value = _llmConfig.value.copy(personaPictureModel = chosen)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaPictureModel = stored.personaPictureModel) }
            ) { current -> current.copy(personaPictureModel = chosen) }
        }
    }

    /** The model a small change to one of her pictures is made with. An id that is no edit model falls back where it is read. */
    fun updatePersonaPictureEditModel(id: String) {
        val chosen = id.trim().takeIf { it.isNotEmpty() } ?: return
        _llmConfig.value = _llmConfig.value.copy(personaPictureEditModel = chosen)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaPictureEditModel = stored.personaPictureEditModel) }
            ) { current -> current.copy(personaPictureEditModel = chosen) }
        }
    }

    fun updatePersonaPictureMatch(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(personaPictureMatch = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaPictureMatch = stored.personaPictureMatch) }
            ) { current -> current.copy(personaPictureMatch = enabled) }
        }
    }

    fun updatePersonaOwnVoice(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(personaOwnVoice = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaOwnVoice = stored.personaOwnVoice) }
            ) { current -> current.copy(personaOwnVoice = enabled) }
        }
    }

    /** Her lines in the optional voice pack, when it is on the phone; her own voice otherwise. */
    fun updatePersonaVoicePack(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(personaVoicePack = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaVoicePack = stored.personaVoicePack) }
            ) { current -> current.copy(personaVoicePack = enabled) }
        }
    }

    /** How fast her own voice speaks: saved once the slider rests, like the phone voice's. */
    fun updatePersonaOwnVoiceSpeed(speed: Float) {
        val safe = SpeechTuning.clamp(speed)
        _llmConfig.value = _llmConfig.value.copy(personaOwnVoiceSpeed = safe)
        ownVoiceSpeedJob?.cancel()
        ownVoiceSpeedJob = viewModelScope.launch {
            delay(500)
            configSaver.save(
                revert = { stored -> copy(personaOwnVoiceSpeed = stored.personaOwnVoiceSpeed) }
            ) { current -> current.copy(personaOwnVoiceSpeed = safe) }
        }
    }

    fun updatePrivateMode(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(privateMode = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(privateMode = stored.privateMode) }
            ) { current -> current.copy(privateMode = enabled) }
        }
    }

    fun updatePersonaActions(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(personaActionsEnabled = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaActionsEnabled = stored.personaActionsEnabled) }
            ) { current -> current.copy(personaActionsEnabled = enabled) }
        }
    }

    fun updateRoutePolicy(policy: com.opendroid.ai.data.models.RoutePolicy) {
        _llmConfig.value = _llmConfig.value.copy(routePolicy = policy)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(routePolicy = stored.routePolicy) }
            ) { current -> current.copy(routePolicy = policy) }
        }
    }

    /** He read the hosted-model disclosure and accepted it: the gate lets the model he chose through. */
    fun acceptHostedDisclosure() {
        val now = System.currentTimeMillis()
        _llmConfig.value = com.opendroid.ai.core.llm.HostedDisclosure.accept(_llmConfig.value, now)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(routePolicy = stored.routePolicy, hostedDisclosureAt = stored.hostedDisclosureAt) }
            ) { current -> com.opendroid.ai.core.llm.HostedDisclosure.accept(current, now) }
        }
    }

    /** Points the custom OpenAI-compatible provider at Venice with [model], as his choice. */
    fun useVenice(model: String) {
        updateActiveProvider("Custom OpenAI Compatible")
        updateCustomEndpoint("Custom OpenAI Compatible", com.opendroid.ai.core.llm.HostedDisclosure.VENICE_BASE_URL)
        updateActiveModel(model, "Custom OpenAI Compatible")
    }

    fun updatePersonaRein(rein: com.opendroid.ai.data.models.PersonaRein) {
        _llmConfig.value = _llmConfig.value.copy(personaRein = rein)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaRein = stored.personaRein) }
            ) { current -> current.copy(personaRein = rein) }
        }
    }


    fun updateCheckInShowsText(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(checkInShowsText = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(checkInShowsText = stored.checkInShowsText) }
            ) { current -> current.copy(checkInShowsText = enabled) }
        }
    }

    fun updatePersonaLibraryChars(chars: Int) {
        _llmConfig.value = _llmConfig.value.copy(personaLibraryChars = chars)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaLibraryChars = stored.personaLibraryChars) }
            ) { current -> current.copy(personaLibraryChars = chars) }
        }
    }

    /** The least time between two moments of her own, in minutes. */
    fun updatePersonaOwnTimeMinGap(minutes: Int) {
        val gap = minutes.coerceAtLeast(1)
        _llmConfig.value = _llmConfig.value.copy(personaOwnTimeMinGapMinutes = gap)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaOwnTimeMinGapMinutes = stored.personaOwnTimeMinGapMinutes) }
            ) { current -> current.copy(personaOwnTimeMinGapMinutes = gap) }
        }
    }

    /** The most moments of her own in any 24 hours. 0 gives her none. */
    fun updatePersonaOwnTimeMaxPerDay(count: Int) {
        val most = count.coerceAtLeast(0)
        _llmConfig.value = _llmConfig.value.copy(personaOwnTimeMaxPerDay = most)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaOwnTimeMaxPerDay = stored.personaOwnTimeMaxPerDay) }
            ) { current -> current.copy(personaOwnTimeMaxPerDay = most) }
            // None at all switches her own time off, and any other count switches it back on.
            com.opendroid.ai.core.service.OwnTimeWorker.lookNow(context)
        }
    }

    // ── Her own life (OWN_LIFE_PLAN). Every one of these is his; none is hers to change.

    /** Her own life on the phone: outings of her own and her list of wonders. Off as shipped. */
    fun updatePersonaOwnLife(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(personaOwnLife = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaOwnLife = stored.personaOwnLife) }
            ) { current -> current.copy(personaOwnLife = enabled) }
        }
    }

    /** His number of model calls on her own in any 24 hours. */
    fun updatePersonaOwnCallsPerDay(count: Int) {
        val calls = count.coerceIn(1, 1_000)
        _llmConfig.value = _llmConfig.value.copy(personaOwnCallsPerDay = calls)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaOwnCallsPerDay = stored.personaOwnCallsPerDay) }
            ) { current -> current.copy(personaOwnCallsPerDay = calls) }
        }
    }

    /** The longest an outing of hers runs, in minutes. */
    fun updatePersonaOutingMaxMinutes(minutes: Int) {
        val most = minutes.coerceIn(1, 120)
        _llmConfig.value = _llmConfig.value.copy(personaOutingMaxMinutes = most)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaOutingMaxMinutes = stored.personaOutingMaxMinutes) }
            ) { current -> current.copy(personaOutingMaxMinutes = most) }
        }
    }

    /** The most steps (model calls) one outing of hers takes. */
    fun updatePersonaOutingMaxSteps(steps: Int) {
        val most = steps.coerceIn(1, 50)
        _llmConfig.value = _llmConfig.value.copy(personaOutingMaxSteps = most)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaOutingMaxSteps = stored.personaOutingMaxSteps) }
            ) { current -> current.copy(personaOutingMaxSteps = most) }
        }
    }

    /** Each outing of hers waits for his yes first. */
    fun updatePersonaOutingsAsk(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(personaOutingsAsk = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaOutingsAsk = stored.personaOutingsAsk) }
            ) { current -> current.copy(personaOutingsAsk = enabled) }
        }
    }

    /** His screen, lent to her: phone time in one of his apps, look only, ending at his touch. */
    fun updatePersonaLendScreen(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(personaLendScreen = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaLendScreen = stored.personaLendScreen) }
            ) { current -> current.copy(personaLendScreen = enabled) }
        }
    }

    /** She may go and read while her own life is on. */
    fun updatePersonaReads(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(personaReads = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaReads = stored.personaReads) }
            ) { current -> current.copy(personaReads = enabled) }
        }
    }

    /** A search of hers goes to Venice web search as well as Wikipedia, or to Wikipedia only. */
    fun updatePersonaVeniceSearch(enabled: Boolean) {
        val search = if (enabled) com.opendroid.ai.data.models.PersonaSearch.VENICE else com.opendroid.ai.data.models.PersonaSearch.WIKIPEDIA_ONLY
        _llmConfig.value = _llmConfig.value.copy(personaSearch = search)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaSearch = stored.personaSearch) }
            ) { current -> current.copy(personaSearch = search) }
        }
    }

    // ── Her eyes (OWN_LIFE_PLAN phase 2). Each save of these clears a stop the app made
    // (personaEyesStoppedWhy): her eyes start again once he has looked at their settings.

    /**
     * Switches her eyes off, or on where he has taken the consent sheet already for where
     * pictures go now ([com.opendroid.ai.core.life.eyes.HerEyes.consentCovers]). The card
     * shows the sheet first when he has not ([acceptPersonaEyesConsent]); without it they stay shut.
     */
    fun updatePersonaEyes(enabled: Boolean) {
        val on = enabled && com.opendroid.ai.core.life.eyes.HerEyes.consentCovers(_llmConfig.value)
        _llmConfig.value = _llmConfig.value.copy(personaEyes = on, personaEyesStoppedWhy = "")
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaEyes = stored.personaEyes, personaEyesStoppedWhy = stored.personaEyesStoppedWhy) }
            ) { current -> current.copy(personaEyes = on && current.personaEyesConsentAt > 0L, personaEyesStoppedWhy = "") }
        }
    }

    /**
     * He took the consent sheet: pictures go to Venice unencrypted on the Private tier, to the
     * describer or, where her own model sees, to it inside her prompt. Which of the two sheets
     * he read is kept, so that a consent for the describer is asked again once her own model
     * sees. Her eyes switch on.
     */
    fun acceptPersonaEyesConsent(atMillis: Long = System.currentTimeMillis()) {
        val brain = com.opendroid.ai.core.life.eyes.HerEyes.brainSees(_llmConfig.value)
        _llmConfig.value = _llmConfig.value.copy(
            personaEyes = true, personaEyesConsentAt = atMillis, personaEyesConsentBrain = brain, personaEyesStoppedWhy = ""
        )
        viewModelScope.launch {
            configSaver.save(
                revert = { stored ->
                    copy(
                        personaEyes = stored.personaEyes, personaEyesConsentAt = stored.personaEyesConsentAt,
                        personaEyesConsentBrain = stored.personaEyesConsentBrain, personaEyesStoppedWhy = stored.personaEyesStoppedWhy
                    )
                }
            ) { current ->
                // The sheet he read was the one for where pictures went as the card showed it.
                current.copy(personaEyes = true, personaEyesConsentAt = atMillis, personaEyesConsentBrain = brain, personaEyesStoppedWhy = "")
            }
        }
    }

    /** The model her eyes use, once the check made when it is saved took it ([com.opendroid.ai.core.life.eyes.HerEyes.checkModel]). */
    fun updatePersonaEyesModel(model: String) {
        val id = model.trim().lowercase()
        if (id.isEmpty() || com.opendroid.ai.core.life.eyes.EyesModels.anonymized(id)) return
        _llmConfig.value = _llmConfig.value.copy(personaEyesModel = id, personaEyesStoppedWhy = "")
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaEyesModel = stored.personaEyesModel, personaEyesStoppedWhy = stored.personaEyesStoppedWhy) }
            ) { current -> current.copy(personaEyesModel = id, personaEyesStoppedWhy = "") }
        }
    }

    /** The most pictures described for her in any 24 hours. */
    fun updatePersonaEyesPerDay(count: Int) {
        val most = count.coerceIn(0, com.opendroid.ai.data.models.EyesBounds.MAX_PER_DAY)
        _llmConfig.value = _llmConfig.value.copy(personaEyesPerDay = most, personaEyesStoppedWhy = "")
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaEyesPerDay = stored.personaEyesPerDay, personaEyesStoppedWhy = stored.personaEyesStoppedWhy) }
            ) { current -> current.copy(personaEyesPerDay = most, personaEyesStoppedWhy = "") }
        }
    }

    /** The most pictures described for her on one outing. */
    fun updatePersonaEyesPerOuting(count: Int) {
        val most = count.coerceIn(0, com.opendroid.ai.data.models.EyesBounds.MAX_PER_OUTING)
        _llmConfig.value = _llmConfig.value.copy(personaEyesPerOuting = most, personaEyesStoppedWhy = "")
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaEyesPerOuting = stored.personaEyesPerOuting, personaEyesStoppedWhy = stored.personaEyesStoppedWhy) }
            ) { current -> current.copy(personaEyesPerOuting = most, personaEyesStoppedWhy = "") }
        }
    }

    // ── Her camera looks (OWN_LIFE_PLAN phase 2) ─────────────────────────────────────

    /** Her camera looks on or off: one look through the phone's camera from a moment of hers, only while his screen is on. */
    fun updatePersonaCameraLooks(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(personaCameraLooks = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaCameraLooks = stored.personaCameraLooks) }
            ) { current -> current.copy(personaCameraLooks = enabled) }
        }
    }

    /** Which cameras her looks may use: the back one only, or the front one too. */
    fun updatePersonaCameraWhich(which: com.opendroid.ai.data.models.CameraWhich) {
        _llmConfig.value = _llmConfig.value.copy(personaCameraWhich = which)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaCameraWhich = stored.personaCameraWhich) }
            ) { current -> current.copy(personaCameraWhich = which) }
        }
    }

    /** The most camera looks in any 24 hours. */
    fun updatePersonaCameraPerDay(count: Int) {
        val most = count.coerceIn(0, com.opendroid.ai.data.models.CameraBounds.MAX_PER_DAY)
        _llmConfig.value = _llmConfig.value.copy(personaCameraPerDay = most)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaCameraPerDay = stored.personaCameraPerDay) }
            ) { current -> current.copy(personaCameraPerDay = most) }
        }
    }

    /** Whether he is told each time she looks: a silent notification that names the camera. */
    fun updatePersonaCameraTellMe(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(personaCameraTellMe = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaCameraTellMe = stored.personaCameraTellMe) }
            ) { current -> current.copy(personaCameraTellMe = enabled) }
        }
    }

    // ── Her ears (OWN_LIFE_PLAN phase 3) ─────────────────────────────────────────────

    /** Her ears on or off: the microphone open while she is awake, speech recognition on the phone only. */
    fun updatePersonaOpenMic(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(personaOpenMic = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaOpenMic = stored.personaOpenMic) }
            ) { current -> current.copy(personaOpenMic = enabled) }
        }
    }

    /** Her ears only while the phone is charging. */
    fun updatePersonaOpenMicOnlyCharging(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(personaOpenMicOnlyCharging = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaOpenMicOnlyCharging = stored.personaOpenMicOnlyCharging) }
            ) { current -> current.copy(personaOpenMicOnlyCharging = enabled) }
        }
    }

    /** His agreement to her continuous sense of sound (its own consent sheet), or taking it back. */
    fun updatePersonaHearScene(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(personaHearScene = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaHearScene = stored.personaHearScene) }
            ) { current -> current.copy(personaHearScene = enabled) }
        }
    }

    /** The on-device tuning log, on or off. */
    fun updatePersonaTelemetry(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(personaTelemetry = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaTelemetry = stored.personaTelemetry) }
            ) { current -> current.copy(personaTelemetry = enabled) }
        }
    }

    /** Whether another voice than his may talk to her. */
    fun updatePersonaEarsOthersMayTalk(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(personaEarsOthersMayTalk = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaEarsOthersMayTalk = stored.personaEarsOthersMayTalk) }
            ) { current -> current.copy(personaEarsOthersMayTalk = enabled) }
        }
    }

    /** Whether, with Bluetooth earbuds in, her ears hear him through the earbuds' own microphone (call quality). */
    fun updatePersonaEarsEarbudMic(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(personaEarsEarbudMic = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaEarsEarbudMic = stored.personaEarsEarbudMic) }
            ) { current -> current.copy(personaEarsEarbudMic = enabled) }
        }
    }

    /** Which recogniser her ears use, by its name ([com.opendroid.ai.core.life.ears.EarsModels.Recognizer]). */
    fun updatePersonaEarsModel(name: String) {
        val chosen = com.opendroid.ai.core.life.ears.EarsModels.Recognizer.of(name).name
        _llmConfig.value = _llmConfig.value.copy(personaEarsModel = chosen)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaEarsModel = stored.personaEarsModel) }
            ) { current -> current.copy(personaEarsModel = chosen) }
        }
    }

    /**
     * Her own-time key: a Venice key of its own for her calls on her own, kept encrypted
     * with the provider keys. Blank takes it away, and his Venice provider's key is used.
     */
    fun updatePersonaOwnTimeKey(key: String) {
        _llmConfig.value = _llmConfig.value.withOwnTimeKey(key).copy(personaEyesStoppedWhy = "")
        ownTimeKeyJob?.cancel()
        ownTimeKeyJob = viewModelScope.launch {
            try {
                delay(1000)
                configSaver.save(
                    revert = { stored ->
                        copy(
                            apiKeys = apiKeys.withEntryFrom(stored.apiKeys, com.opendroid.ai.data.models.EyesBounds.OWN_TIME_KEY_SLOT),
                            personaEyesStoppedWhy = stored.personaEyesStoppedWhy
                        )
                    }
                ) { current -> current.withOwnTimeKey(key).copy(personaEyesStoppedWhy = "") }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    android.util.Log.e("SettingsViewModel", "Failed to update her own-time key")
                }
            }
        }
    }

    /** Takes one of her default feeds away ([removed]) or gives it back, by its id. */
    fun updatePersonaReadFeedRemoved(id: String, removed: Boolean) {
        fun applied(list: List<String>) = if (removed) (list + id).distinct() else list - id
        _llmConfig.value = _llmConfig.value.copy(personaReadFeedsRemoved = applied(_llmConfig.value.personaReadFeedsRemoved))
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaReadFeedsRemoved = stored.personaReadFeedsRemoved) }
            ) { current -> current.copy(personaReadFeedsRemoved = applied(current.personaReadFeedsRemoved)) }
        }
    }

    /**
     * Adds a YouTube channel to her feeds by its channel id ([com.opendroid.ai.core.life.reading.Feeds.youtube]),
     * named [name]; false when the id is no channel id or the list is full.
     */
    fun addPersonaYouTubeChannel(id: String, name: String): Boolean {
        if (com.opendroid.ai.core.life.reading.Feeds.youtube(id) == null) return false
        val current = _llmConfig.value.personaReadYouTube
        if (id !in current && current.size >= com.opendroid.ai.data.models.OwnLifeBounds.MAX_YOUTUBE_CHANNELS) return false
        val named = name.replace(Regex("""\s+"""), " ").trim().take(60).ifEmpty { "YouTube" }
        _llmConfig.value = _llmConfig.value.copy(personaReadYouTube = current + (id to named))
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaReadYouTube = personaReadYouTube.withEntryFrom(stored.personaReadYouTube, id)) }
            ) { stored -> stored.copy(personaReadYouTube = stored.personaReadYouTube + (id to named)) }
        }
        return true
    }

    /** Takes a YouTube channel he added off her feeds. */
    fun removePersonaYouTubeChannel(id: String) {
        _llmConfig.value = _llmConfig.value.copy(personaReadYouTube = _llmConfig.value.personaReadYouTube - id)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaReadYouTube = personaReadYouTube.withEntryFrom(stored.personaReadYouTube, id)) }
            ) { current -> current.copy(personaReadYouTube = current.personaReadYouTube - id) }
        }
    }

    fun updatePersonaCheckIns(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(personaCheckInsEnabled = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personaCheckInsEnabled = stored.personaCheckInsEnabled) }
            ) { current -> current.copy(personaCheckInsEnabled = enabled) }
            // The alarm for her next moment is set, or taken off, from the saved setting
            // right away. It does not wait for the voice service to see the change: that
            // service only runs once the microphone was granted.
            com.opendroid.ai.core.service.OwnTimeWorker.lookNow(context)
        }
    }

    fun updateWakePhrases(phrases: String) {
        _llmConfig.value = _llmConfig.value.copy(wakePhrases = phrases)
        wakePhrasesJob?.cancel()
        wakePhrasesJob = viewModelScope.launch {
            try {
                delay(1000)
                configSaver.save(
                    revert = { stored -> copy(wakePhrases = stored.wakePhrases) }
                ) { current -> current.copy(wakePhrases = phrases) }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    android.util.Log.e("SettingsViewModel", "Failed to update wake phrases: ${e.message}", e)
                }
            }
        }
    }

    /** Out-of-range values are clamped rather than rejected, so a half-typed number still saves. */
    fun updateCloudTimeout(seconds: Int) {
        val clamped = CloudTimeout.clamp(seconds)
        _llmConfig.value = _llmConfig.value.copy(cloudTimeoutSeconds = clamped)
        cloudTimeoutJob?.cancel()
        cloudTimeoutJob = viewModelScope.launch {
            try {
                delay(1000)
                configSaver.save(
                    revert = { stored -> copy(cloudTimeoutSeconds = stored.cloudTimeoutSeconds) }
                ) { current -> current.copy(cloudTimeoutSeconds = clamped) }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    android.util.Log.e("SettingsViewModel", "Failed to update cloud timeout: ${e.message}", e)
                }
            }
        }
    }

    /** [json] is stored as typed; providers ignore it unless it parses as a JSON object. */
    fun updateExtraBodyParams(providerName: String, json: String) {
        val params = _llmConfig.value.extraBodyParams.toMutableMap()
        params[providerName] = json
        _llmConfig.value = _llmConfig.value.copy(extraBodyParams = params)
        extraBodyJob?.cancel()
        extraBodyJob = viewModelScope.launch {
            try {
                delay(1000)
                configSaver.save(
                    revert = { stored ->
                        copy(extraBodyParams = extraBodyParams.withEntryFrom(stored.extraBodyParams, providerName))
                    }
                ) { current ->
                    val currentParams = current.extraBodyParams.toMutableMap()
                    currentParams[providerName] = json
                    current.copy(extraBodyParams = currentParams)
                }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    android.util.Log.e("SettingsViewModel", "Failed to update extra request options: ${e.message}", e)
                }
            }
        }
    }

    fun updateElevenLabsModelId(modelId: String) {
        _llmConfig.value = _llmConfig.value.copy(elevenLabsModelId = modelId)
        elevenLabsModelIdJob?.cancel()
        elevenLabsModelIdJob = viewModelScope.launch {
            try {
                delay(1000)
                configSaver.save(
                    revert = { stored -> copy(elevenLabsModelId = stored.elevenLabsModelId) }
                ) { current -> current.copy(elevenLabsModelId = modelId) }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    android.util.Log.e("SettingsViewModel", "Failed to update ElevenLabs model: ${e.message}", e)
                }
            }
        }
    }

    /** Local speech pitch and rate; saved together once the slider settles. */
    fun updateSpeechTuning(pitch: Float, rate: Float) {
        val safePitch = SpeechTuning.clamp(pitch)
        val safeRate = SpeechTuning.clamp(rate)
        // The phone voice's speed is no longer hers: her voice keeps the speed it had from it.
        val hers = SpeechTuning.herVoiceSpeed(_llmConfig.value)
        _llmConfig.value = _llmConfig.value.copy(ttsPitch = safePitch, ttsSpeechRate = safeRate, personaOwnVoiceSpeed = hers)
        speechTuningJob?.cancel()
        speechTuningJob = viewModelScope.launch {
            try {
                delay(500)
                configSaver.save(
                    revert = { stored ->
                        copy(ttsPitch = stored.ttsPitch, ttsSpeechRate = stored.ttsSpeechRate, personaOwnVoiceSpeed = stored.personaOwnVoiceSpeed)
                    }
                ) { current ->
                    current.copy(ttsPitch = safePitch, ttsSpeechRate = safeRate, personaOwnVoiceSpeed = SpeechTuning.herVoiceSpeed(current))
                }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    android.util.Log.e("SettingsViewModel", "Failed to update speech tuning: ${e.message}", e)
                }
            }
        }
    }

    fun updateCopilotUrl(url: String) {
        _llmConfig.value = _llmConfig.value.copy(copilotUrl = url)
        copilotUrlJob?.cancel()
        copilotUrlJob = viewModelScope.launch {
            try {
                delay(1000)
                configSaver.save(
                    revert = { stored -> copy(copilotUrl = stored.copilotUrl) }
                ) { current ->
                    current.copy(copilotUrl = url)
                }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    android.util.Log.e("SettingsViewModel", "Failed to update Copilot URL: ${e.message}", e)
                }
            }
        }
    }

    fun updateCustomEndpoint(providerName: String, url: String) {
        val endpoints = _llmConfig.value.customEndpoints.toMutableMap()
        endpoints[providerName] = url
        _llmConfig.value = _llmConfig.value.copy(customEndpoints = endpoints)
        
        customEndpointJob?.cancel()
        customEndpointJob = viewModelScope.launch {
            try {
                delay(1000)
                configSaver.save(
                    revert = { stored ->
                        copy(customEndpoints = customEndpoints.withEntryFrom(stored.customEndpoints, providerName))
                    }
                ) { current ->
                    val currentEndpoints = current.customEndpoints.toMutableMap()
                    currentEndpoints[providerName] = url
                    current.copy(customEndpoints = currentEndpoints)
                }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    android.util.Log.e("SettingsViewModel", "Failed to update custom endpoint: ${e.message}", e)
                }
            }
        }
    }

    fun testConnection(providerName: String) {
        connectionTestJob?.cancel()
        clearInFlightConnectionState()
        connectionTestJob = viewModelScope.launch {
            runConnectionTest(providerName, index = 1, total = 1)
        }
    }

    fun testAllConfigured() {
        connectionTestJob?.cancel()
        clearInFlightConnectionState()
        connectionTestJob = viewModelScope.launch {
            val snapshot = _llmConfig.value
            val providers = ConnectionTestPlanner.configuredProviders(snapshot)
            providers.forEachIndexed { index, providerName ->
                if (!coroutineContext.isActive) return@launch
                _connectionBatchProgress.value = ConnectionTestState.Testing(
                    provider = providerName,
                    index = index + 1,
                    total = providers.size
                )
                runConnectionTest(providerName, index = index + 1, total = providers.size)
            }
            _connectionBatchProgress.value = null
        }
    }

    fun cancelConnectionTests() {
        connectionTestJob?.cancel()
        connectionTestJob = null
        clearInFlightConnectionState()
    }

    /**
     * Resets everything a cancelled test run would otherwise leave dangling: the batch
     * progress banner ("Testing X of Y") and any provider row still stuck at Testing.
     * Cancelled in-flight providers return to their terminal not-tested presentation
     * rather than being mislabeled as failures.
     */
    private fun clearInFlightConnectionState() {
        _connectionBatchProgress.value = null
        val results = _connectionResults.value
        if (results.values.any { it is ConnectionTestState.Testing }) {
            _connectionResults.value = results.filterValues { it !is ConnectionTestState.Testing }
        }
    }

    private suspend fun runConnectionTest(providerName: String, index: Int, total: Int) {
        val provider = ProviderCatalog.canonicalName(providerName)
        val snapshot = _llmConfig.value
        val model = snapshot.selectedModelFor(provider)
        val now = System.currentTimeMillis()
        val gap = ConnectionTestPlanner.configurationGap(snapshot, provider)
        if (gap != null) {
            publishConnectionResult(ConnectionTestPlanner.stamp(gap, now))
            return
        }

        publishConnectionResult(ConnectionTestState.Testing(provider, index, total))
        val candidateKey = snapshot.apiKeys[provider].orEmpty()
        val candidateEndpoint = when (provider) {
            "Ollama" -> snapshot.ollamaUrl
            "Copilot API" -> snapshot.copilotUrl
            else -> snapshot.customEndpoints[provider].orEmpty()
        }
        val registrations = buildList {
            if (candidateKey.isNotBlank()) add(SecretRegistry.register(candidateKey))
            if (candidateEndpoint.isNotBlank()) add(SecretRegistry.register(candidateEndpoint))
        }
        try {
            // Flush the on-screen key and endpoint first: the provider reads the saved
            // config, which lags typing by the save debounce.
            settingsRepository.updateConfig { current ->
                ConnectionTestPlanner.withCandidateConnection(current, snapshot, provider)
            }
            val factory = llmProviderFactory.get()
            val llmProvider = factory.getProviderByName(provider)
            val request = LLMRequest(
                systemPrompt = "You are a speed test server. Respond with 'pong'.",
                messages = listOf(
                    ChatMessage(id = "1", text = "ping", sender = ChatMessage.Sender.USER)
                ),
                responseFormat = ResponseFormat.TEXT,
                retryPolicy = RetryPolicy.NONE
            )
            val response = llmProvider.complete(request)
            val connected = ConnectionTestPlanner.success(
                provider = provider,
                model = response.model.ifBlank { model },
                latencyMs = response.latencyMs,
                testedAtMillis = System.currentTimeMillis()
            )
            publishConnectionResult(connected)
            val updatedBenchmarks = _llmConfig.value.latencyBenchmarks.toMutableMap()
            updatedBenchmarks[provider] = connected.latencyMs
            _llmConfig.value = _llmConfig.value.copy(latencyBenchmarks = updatedBenchmarks)
            configSaver.save(
                revert = { stored ->
                    copy(latencyBenchmarks = latencyBenchmarks.withEntryFrom(stored.latencyBenchmarks, provider))
                }
            ) { current ->
                current.copy(
                    latencyBenchmarks = current.latencyBenchmarks + (provider to connected.latencyMs)
                )
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            publishConnectionResult(
                ConnectionTestPlanner.fromException(
                    provider = provider,
                    model = model,
                    throwable = e,
                    testedAtMillis = System.currentTimeMillis()
                )
            )
        } finally {
            registrations.asReversed().forEach(AutoCloseable::close)
        }
    }

    private fun publishConnectionResult(state: ConnectionTestState) {
        val provider = when (state) {
            is ConnectionTestState.Idle -> return
            is ConnectionTestState.Testing -> state.provider
            is ConnectionTestState.Connected -> state.provider
            is ConnectionTestState.Failed -> state.provider
            is ConnectionTestState.ConfigMissing -> state.provider
        }
        _connectionResults.value = _connectionResults.value + (provider to state)
    }

    fun setAutoMode(mode: AutoMode) {
        _llmConfig.value = _llmConfig.value.copy(autoMode = mode, autoConfirmPlans = mode == AutoMode.YOLO)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(autoMode = stored.autoMode, autoConfirmPlans = stored.autoConfirmPlans) }
            ) { current ->
                current.copy(autoMode = mode, autoConfirmPlans = mode == AutoMode.YOLO)
            }
        }
    }

    /** Removes one grant. Writes the RESOLVED map minus the action, so the
     *  first revoke also materializes the seeded defaults (a revoked default
     *  must never come back on the next read). */
    fun revokeGrant(action: String) {
        val updated = _llmConfig.value.effectiveGrantedActions() - action
        _llmConfig.value = _llmConfig.value.copy(grantedActions = updated)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(grantedActions = stored.grantedActions) }
            ) { current ->
                current.copy(grantedActions = current.effectiveGrantedActions() - action)
            }
        }
    }

    fun updateMultiAgentMode(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(multiAgentModeEnabled = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(multiAgentModeEnabled = stored.multiAgentModeEnabled) }
            ) { current ->
                current.copy(multiAgentModeEnabled = enabled)
            }
        }
    }

    fun updateShowFloatingButton(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(showFloatingButton = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(showFloatingButton = stored.showFloatingButton) }
            ) { current ->
                current.copy(showFloatingButton = enabled)
            }
        }
    }

    fun updateDarkMode(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(isDarkMode = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(isDarkMode = stored.isDarkMode) }
            ) { current ->
                current.copy(isDarkMode = enabled)
            }
        }
    }

    // ── On-Device Model Lifecycle Management ──

    val allModels = modelRepository.allModelsFlow.stateIn(
        scope = viewModelScope,
        started = kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val storageInfo = modelRepository.getStorageInfoFlow().stateIn(
        scope = viewModelScope,
        started = kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5000),
        initialValue = com.opendroid.ai.data.repository.ModelRepository.StorageInfo(0L, 0L, 0L)
    )

    fun isCellularNetwork(): Boolean {
        return try {
            val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val network = connectivityManager.activeNetwork ?: return false
            val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return false
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                connectivityManager.isActiveNetworkMetered
        } catch (_: Exception) {
            false
        }
    }

    fun downloadModel(modelId: String) {
        viewModelScope.launch {
            val spec = com.opendroid.ai.core.llm.OnDeviceModelRegistry.findById(modelId)
            spec?.let {
                modelRepository.startDownload(it)
            }
        }
    }

    fun pauseDownload(modelId: String) {
        viewModelScope.launch {
            val spec = com.opendroid.ai.core.llm.OnDeviceModelRegistry.findById(modelId)
            spec?.let {
                modelRepository.pauseDownload(it)
            }
        }
    }

    fun resumeDownload(modelId: String) {
        viewModelScope.launch {
            val spec = com.opendroid.ai.core.llm.OnDeviceModelRegistry.findById(modelId)
            spec?.let {
                modelRepository.resumeDownload(it)
            }
        }
    }

    fun cancelDownload(modelId: String) {
        viewModelScope.launch {
            val catalog = com.opendroid.ai.core.llm.OnDeviceModelRegistry.findById(modelId)
            if (catalog != null) {
                modelRepository.cancelDownload(catalog)
            } else if (com.opendroid.ai.core.llm.OnDeviceModelRegistry.isCustomId(modelId)) {
                modelRepository.cancelDownload(
                    com.opendroid.ai.core.llm.OnDeviceModelRegistry.customSpec(
                        id = modelId,
                        displayName = modelId,
                        modelFilename = "model.litertlm"
                    )
                )
            }
        }
    }

    fun deleteModel(modelId: String) {
        viewModelScope.launch {
            val catalog = com.opendroid.ai.core.llm.OnDeviceModelRegistry.findById(modelId)
            if (catalog != null) {
                modelRepository.delete(catalog)
            } else if (com.opendroid.ai.core.llm.OnDeviceModelRegistry.isCustomId(modelId)) {
                modelRepository.delete(
                    com.opendroid.ai.core.llm.OnDeviceModelRegistry.customSpec(
                        id = modelId,
                        displayName = modelId,
                        modelFilename = "model.litertlm"
                    )
                )
            }
        }
    }

    fun loadModel(modelId: String) {
        viewModelScope.launch {
            val catalog = com.opendroid.ai.core.llm.OnDeviceModelRegistry.findById(modelId)
            val spec = catalog
                ?: modelRepository.resolveLiteRTSpec(modelId)
            spec?.let {
                modelRepository.load(it)
                // load() already switches the active on-device provider + model
            }
        }
    }

    fun deleteUnusedModels() {
        viewModelScope.launch {
            modelRepository.deleteUnusedModels()
        }
    }

    private fun clearHuggingFaceVerificationMetadata() {
        // Invoked only from the IO dispatcher because the commit is synchronous.
        if (!appSettingsStore.setHuggingFaceLastVerified(null)) {
            // The in-memory value is already reset to "Never"; only the persisted timestamp
            // survives, so surface it in the log rather than failing the token removal.
            android.util.Log.w(
                "SettingsViewModel",
                "Failed to clear persisted Hugging Face verification timestamp"
            )
        }
    }
}

/** Providers whose model id the user may type by hand (endpoint-specific and variant ids). */
private val HAND_TYPED_MODEL_PROVIDERS = setOf("Custom OpenAI Compatible", "OpenRouter")

/** What a refresh of the provider's model list does with the model that is selected. */
internal enum class ModelAfterRefresh {
    /** The list has it. */
    KEEP,

    /** The list does not have it. It stays selected and the owner is told. */
    KEEP_UNLISTED,

    /** The list does not have it and the provider's recommended model takes its place. */
    REPLACE
}

/**
 * Decides what happens to [model], the id selected for [provider], when the provider's
 * list has been fetched and holds [listed].
 *
 * On a provider where the id is typed by hand nothing is ever selected for the owner.
 * Hosted OpenAI-compatible endpoints accept ids their `/models` list never shows (options
 * written into the id, routing variants, aliases), and they retire and rename ids. Putting
 * the first listed model in the place of one that is missing silently changes which model
 * answers: an uncensored one becomes whatever sorts first, an encrypted one becomes a
 * plain one. So a missing id stays where it is, requests to it fail openly until he
 * chooses, and a notice says so. That holds for the untouched seed id too.
 *
 * An id that starts with e2ee- is never replaced on any provider: whatever took its place
 * would be sent the same words unencrypted.
 *
 * Every other provider keeps the stock behaviour: its list is the catalogue, and an id it
 * does not serve is replaced.
 */
internal fun modelAfterRefresh(provider: String, model: String, listed: List<String>): ModelAfterRefresh {
    if (model.isNotBlank() && model in listed) return ModelAfterRefresh.KEEP
    val canonical = ProviderCatalog.canonicalName(provider)
    val neverChosenForHim = canonical in HAND_TYPED_MODEL_PROVIDERS ||
        model.trim().startsWith("e2ee-", ignoreCase = true)
    return if (neverChosenForHim) ModelAfterRefresh.KEEP_UNLISTED else ModelAfterRefresh.REPLACE
}

/** The notice for a model that stays selected although the provider's list does not have it. */
internal fun unlistedModelNotice(provider: String, model: String): String {
    val canonical = ProviderCatalog.canonicalName(provider)
    val untouched = model.isBlank() ||
        (ProviderCatalog.isKnown(canonical) && model.trim() == ProviderCatalog.defaultModel(canonical))
    return if (untouched) {
        "No model is chosen for $provider yet. Type a model id or pick one from the list."
    } else {
        "\"$model\" is not in this provider's model list: it was typed by hand, or the provider no longer lists it. " +
            "It is kept and nothing is chosen in its place. If requests fail, choose another model."
    }
}

/** The provider that writes her replies under [config]: the one chosen for them, else the main one. */
internal fun personaChatModelProviderFor(config: LLMConfig): String =
    ProviderCatalog.canonicalName(config.personaChatProvider.trim().ifEmpty { config.activeProvider })
