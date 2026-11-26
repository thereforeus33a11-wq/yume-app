package com.opendroid.ai.core.agent

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.core.memory.WorkingMemory
import com.opendroid.ai.core.security.CredentialStoreResult
import com.opendroid.ai.core.security.ProviderCredentialId
import com.opendroid.ai.core.security.ProviderCredentialRecoveryState
import com.opendroid.ai.core.security.ProviderCredentialStore
import com.opendroid.ai.data.db.MigrationTestApplication
import com.opendroid.ai.data.repository.SettingsRepository
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MigrationTestApplication::class)
class DeviceStateLocationTest {

    private lateinit var context: Context
    private val release = CountDownLatch(1)

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        setLastKnownLocation(LAT, LNG)
    }

    @After
    fun tearDown() {
        release.countDown()
    }

    @Test
    fun `reading the working memory location never geocodes on the main thread`() {
        val calledOnMain = Collections.synchronizedList(mutableListOf<Boolean>())
        val provider = DeviceStateProvider(context, ReverseGeocoder { _, _ ->
            calledOnMain += Looper.myLooper() == Looper.getMainLooper()
            // A slow geocoder: hold the lookup until the test lets go.
            release.await(2, TimeUnit.SECONDS)
            "London, United Kingdom"
        }, placeNameLookupAllowed = { true })
        val workingMemory = WorkingMemory(context, provider)

        val started = System.nanoTime()
        val shown = workingMemory.locationContext
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)

        assertEquals("51.51, -0.13", shown)
        assertTrue("location read blocked for $elapsedMs ms", elapsedMs < 1000)
        assertFalse("geocoder ran on the main thread", calledOnMain.contains(true))
    }

    @Test
    fun `a background lookup publishes the resolved name for the screen to observe`() = runBlocking {
        val provider = lookingUp(ReverseGeocoder { _, _ -> "London, United Kingdom" })
        val workingMemory = WorkingMemory(context, provider)

        assertEquals("51.51, -0.13", workingMemory.locationContext)

        val published = withTimeout(2000) { workingMemory.resolvedLocation.first { it != null } }
        assertEquals("London, United Kingdom", published!!.second)
        assertEquals("London, United Kingdom", workingMemory.locationContext)
    }

    @Test
    fun `resolving a new cell with the same place name still changes the published state`() = runBlocking {
        val provider = lookingUp(ReverseGeocoder { _, _ -> "London, United Kingdom" })

        provider.refreshLocationContext(LAT, LNG)
        val first = provider.resolvedLocation.value

        // About 1 km north rounds to a different cache cell in the same city.
        provider.refreshLocationContext(LAT + 0.02, LNG)
        val second = provider.resolvedLocation.value

        assertEquals("London, United Kingdom", first!!.second)
        assertEquals("London, United Kingdom", second!!.second)
        assertNotEquals(first, second)
    }

    @Test
    fun `a finished lookup is served from the cache for nearby coordinates`() = runBlocking {
        var lookups = 0
        val provider = lookingUp(ReverseGeocoder { _, _ ->
            lookups++
            "London, United Kingdom"
        })

        assertEquals("London, United Kingdom", provider.refreshLocationContext(LAT, LNG))

        assertEquals("London, United Kingdom", provider.getLocationContext())
        // A few metres away rounds to the same cell, so there is no second lookup.
        setLastKnownLocation(LAT + 0.0004, LNG - 0.0004)
        assertEquals("London, United Kingdom", provider.getLocationContext())
        assertTrue(provider.getFullStateString().endsWith("Location: London, United Kingdom"))
        assertEquals(1, lookups)
    }

    @Test
    fun `withholding the location also withholds the time zone, which names a region`() = runBlocking {
        val provider = lookingUp(ReverseGeocoder { _, _ -> "London, United Kingdom" })
        provider.refreshLocationContext(LAT, LNG)

        val full = provider.getFullStateString()
        assertTrue(full, full.contains("Timezone: ${java.util.TimeZone.getDefault().id}"))
        assertTrue(full, full.endsWith("Location: London, United Kingdom"))

        val withheld = provider.getFullStateString(withholdLocation = true)
        assertFalse(withheld, withheld.contains("Timezone"))
        assertFalse(withheld, withheld.contains(java.util.TimeZone.getDefault().id))
        assertFalse(withheld, withheld.contains("London"))
        assertTrue(withheld, withheld.endsWith("Location: Unknown"))
        // The planner still knows what time it is and what the phone can do right now.
        assertTrue(withheld, withheld.contains("Time: "))
        assertTrue(withheld, withheld.contains("Battery: "))
    }

    @Test
    fun `a geocoder that never answers falls back to coordinates after the timeout`() = runBlocking {
        val provider = DeviceStateProvider(
            context,
            ReverseGeocoder { _, _ -> awaitCancellation() },
            geocodeTimeoutMs = 50,
            placeNameLookupAllowed = { true }
        )

        assertEquals("51.51, -0.13", provider.refreshLocationContext(LAT, LNG))
        assertEquals("51.51, -0.13", provider.getLocationContext())
    }

    // ── His position and the geocoding service ───────────────────────────────────────

    @Test
    fun `where no lookup is allowed his position is never handed to the geocoder`() = runBlocking {
        val handedOver = Collections.synchronizedList(mutableListOf<Pair<Double, Double>>())
        val asked = AtomicInteger()
        val provider = DeviceStateProvider(
            context,
            ReverseGeocoder { lat, lng ->
                handedOver += lat to lng
                "London, United Kingdom"
            },
            placeNameLookupAllowed = {
                asked.incrementAndGet()
                false
            }
        )
        val workingMemory = WorkingMemory(context, provider)

        // Asked for directly, and read the way a prompt and the Memory screen read it.
        assertEquals("51.51, -0.13", provider.refreshLocationContext(LAT, LNG))
        assertEquals("51.51, -0.13", workingMemory.locationContext)
        // A second background refresh starts only when the first has run to its end, so
        // once the question has been put three times the first one is over.
        withTimeout(5000) {
            while (asked.get() < 3) {
                assertEquals("51.51, -0.13", workingMemory.locationContext)
                delay(10)
            }
        }

        assertEquals(emptyList<Pair<Double, Double>>(), handedOver.toList())
        assertEquals(null, provider.resolvedLocation.value)
        // She is still told where he is on a private route, to about a kilometre.
        assertTrue(provider.getFullStateString().endsWith("Location: 51.51, -0.13"))
    }

    @Test
    fun `anything built without settings keeps his position on the phone`() = runBlocking {
        var lookups = 0
        val provider = DeviceStateProvider(context, ReverseGeocoder { _, _ ->
            lookups++
            "London, United Kingdom"
        })

        assertEquals("51.51, -0.13", provider.refreshLocationContext(LAT, LNG))
        assertEquals(0, lookups)
    }

    @Test
    fun `the app's own provider asks the geocoder only while private mode is off`() = runBlocking {
        var lookups = 0
        val settings = newSettings()
        val provider = DeviceStateProvider(
            context,
            ReverseGeocoder { _, _ ->
                lookups++
                "London, United Kingdom"
            },
            placeNameLookupAllowed = DeviceStateProvider.lookupAllowedBy(settings)
        )

        // Private mode is on as the build ships.
        assertTrue(settings.llmConfig.first().privateMode)
        assertEquals("51.51, -0.13", provider.refreshLocationContext(LAT, LNG))
        assertEquals(0, lookups)
        assertEquals(null, provider.resolvedLocation.value)

        settings.updateConfig { it.copy(privateMode = false) }
        assertEquals("London, United Kingdom", provider.refreshLocationContext(LAT, LNG))
        assertEquals(1, lookups)

        // Switched on again: the next cell he moves into is not looked up.
        settings.updateConfig { it.copy(privateMode = true) }
        assertEquals("51.61, -0.13", provider.refreshLocationContext(LAT + 0.1, LNG))
        assertEquals(1, lookups)

        // That is the answer the injected provider is built with.
        val source = java.io.File("src/main/java/com/opendroid/ai/core/agent/DeviceStateProvider.kt").readText()
        assertTrue(source.contains("placeNameLookupAllowed = lookupAllowedBy(settingsRepository)"))
    }

    /** A provider that may look place names up, as the app's own is while private mode is off. */
    private fun lookingUp(geocoder: ReverseGeocoder) =
        DeviceStateProvider(context, geocoder, placeNameLookupAllowed = { true })

    private fun newSettings() = SettingsRepository(
        dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            produceFile = {
                Files.createTempDirectory("opendroid-location-test").resolve("settings.preferences_pb").toFile()
            }
        ),
        providerCredentialStore = NoCredentials,
        runStartupMigration = false
    )

    private object NoCredentials : ProviderCredentialStore {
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

    private fun setLastKnownLocation(lat: Double, lng: Double) {
        val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        shadowOf(locationManager).setProviderEnabled(LocationManager.NETWORK_PROVIDER, true)
        shadowOf(locationManager).setLastKnownLocation(
            LocationManager.NETWORK_PROVIDER,
            Location(LocationManager.NETWORK_PROVIDER).apply {
                latitude = lat
                longitude = lng
                time = System.currentTimeMillis()
            }
        )
    }

    private companion object {
        const val LAT = 51.5074
        const val LNG = -0.1278
    }
}
