package com.opendroid.ai

import android.app.Application
import android.util.Log
import com.opendroid.ai.core.crash.CrashLogRecorder
import com.opendroid.ai.core.crash.DeviceMetadata
import com.opendroid.ai.core.crash.OpenDroidCrashHandler
import com.opendroid.ai.core.llm.OnDeviceEngineReleaseMonitor
import com.opendroid.ai.core.llm.providers.LiteRTLMProvider
import com.opendroid.ai.core.memory.LegacyPoisonedMemoryCleanup
import com.opendroid.ai.core.memory.graph.PersonalGrowthEngine
import com.opendroid.ai.core.security.LegacyPreferenceMigration
import com.opendroid.ai.data.crash.CrashLogRepository
import com.opendroid.ai.data.repository.SettingsRepository
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class OpenDroidApp : Application() {

    @Inject
    lateinit var legacyPoisonedMemoryCleanup: LegacyPoisonedMemoryCleanup

    @Inject
    lateinit var personalGrowthEngine: PersonalGrowthEngine

    @Inject
    lateinit var crashLogRepository: CrashLogRepository

    @Inject
    lateinit var legacyPreferenceMigration: LegacyPreferenceMigration

    @Inject
    lateinit var settingsRepository: SettingsRepository

    @Inject
    lateinit var liteRTProvider: dagger.Lazy<LiteRTLMProvider>

    @Inject
    lateinit var socialReminders: dagger.Lazy<com.opendroid.ai.social.core.worker.SocialReminderStartup>

    private val appScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // The cached LiteRT engine keeps its whole model mapped; drop it when it is not needed.
    private val engineReleaseMonitor by lazy {
        OnDeviceEngineReleaseMonitor(appScope) { liteRTProvider.get().releaseEngine() }
    }

    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(base)
        // Her inner life exists before anything is injected: her engine and her senses find it ready (1.0.21).
        com.opendroid.ai.core.life.inner.InnerLife.install(java.io.File(base.filesDir, "inner"))
    }

    override fun onCreate() {
        super.onCreate()
        // What last went right or wrong in each part of her is kept on the phone and shown to him (1.0.28).
        com.opendroid.ai.core.alive.HerHealth.attach(this)
        // What she would do in public on his phone waits for him as a draft, kept across restarts (1.0.28).
        com.opendroid.ai.core.life.HerDrafts.attach(this)
        com.opendroid.ai.core.life.inner.InnerBody.start(this)
        // Whether my hands are on his screen is told to me on every turn: it is read from the accessibility service as it is then.
        com.opendroid.ai.core.life.phone.HerHands.connected = { com.opendroid.ai.accessibility.OpenDroidAccessibilityService.getInstance() != null }
        // My body, as far as my model is here: a description he puts under my files, read each time, nothing built on it.
        com.opendroid.ai.core.life.inner.HerBody.present = com.opendroid.ai.core.life.inner.HerBody.fromFiles(filesDir)
        // His switches for the sense of sound and the tuning log reach her inner life as they change.
        appScope.launch {
            settingsRepository.llmConfig.map { it.personaHearScene to it.personaTelemetry }.collect { (scene, telemetry) ->
                com.opendroid.ai.core.life.inner.InnerLife.current?.let { it.sceneConsent = scene; it.telemetryOn = telemetry }
            }
        }

        // Installed first so that a crash in any later startup step is captured.
        installCrashHandler()

        // Retire the legacy preference files into the direct-Keystore stores. This opens the
        // Keystore and the legacy keyset, so it runs off the main thread; splash routing and
        // onboarding await it before reading. It is a no-op once every value has been imported.
        legacyPreferenceMigration.start()

        // One-time startup cleanup: remove the invalid-action entries that
        // previous versions of the app stored in semantic memory
        appScope.launch {
            // Crash records kept from before they held names and numbers only lose every word they had (I8).
            try {
                crashLogRepository.scrubWords()
            } catch (e: Exception) {
                Log.w(TAG, "Old crash records were not scrubbed: ${e.javaClass.simpleName}")
            }
            try {
                legacyPoisonedMemoryCleanup.cleanPoisonedMemories()
            } catch (e: Exception) {
                // Silently ignore cleanup errors to not block app startup
            }
            // Collapse the per-run routine memories older versions wrote. A no-op once they're gone.
            try {
                personalGrowthEngine.pruneDuplicateRoutineMemories()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to collapse duplicate routine memories", e)
            }
            // A scheduled post is a reminder at its time: arm any that has none (posts
            // scheduled before reminders existed). A no-op for a post that has one.
            try {
                socialReminders.get().armMissing()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to arm social post reminders: ${e.javaClass.simpleName}")
            }
        }

        engineReleaseMonitor.watch(settingsRepository.llmConfig.map { it.activeProvider })
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        engineReleaseMonitor.onTrimMemory(level)
    }

    private fun installCrashHandler() {
        try {
            val recorder = CrashLogRecorder(
                sink = crashLogRepository,
                // Read here, at startup, rather than at crash time - a dying
                // process is the wrong place to be querying PackageManager.
                metadata = DeviceMetadata.fromContext(this),
                onRecordingFailed = { Log.e(TAG, "Failed to record crash", it) }
            )
            OpenDroidCrashHandler.install(recorder)
        } catch (t: Throwable) {
            // Crash logging is best-effort. Failing to install it must never be
            // the reason the app does not start.
            Log.e(TAG, "Failed to install crash handler", t)
        }
    }

    companion object {
        private const val TAG = "OpenDroidApp"
    }
}
