package com.opendroid.ai.ui.viewmodel

import android.app.Activity
import android.app.AppOpsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opendroid.ai.BuildConfig
import com.opendroid.ai.core.alive.AccessibilityKeeper
import com.opendroid.ai.core.alive.BuilderWall
import com.opendroid.ai.core.alive.HandsBack
import com.opendroid.ai.core.alive.HerAccess
import com.opendroid.ai.core.alive.HerPhoneCard
import com.opendroid.ai.core.alive.HerStart
import com.opendroid.ai.core.alive.HisOpening
import com.opendroid.ai.core.alive.PhoneHealth
import com.opendroid.ai.core.alive.PhoneTidy
import com.opendroid.ai.core.service.OpenDroidService
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * "Her phone", "Her access" and "Her setup" (OS0, J, K): what the phone says now, read on each
 * look ([refresh]), and her Stop. Read only: nothing here takes a role or a grant; each is his tap
 * on Android's own screen.
 */
@HiltViewModel
class HerPhoneViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val gemma: dagger.Lazy<com.opendroid.ai.core.llm.providers.GemmaProvider>
) : ViewModel() {

    val label: String = BuildConfig.SETTINGS_LABEL

    /** The app's real package id, for his computer session's commands. */
    val pkg: String = context.packageName

    var rows by mutableStateOf<List<HerPhoneCard.Row>>(emptyList())
        private set

    /** Each grant of "Her access", with whether she has it now (null: the phone cannot say). */
    var grants by mutableStateOf<List<Pair<HerAccess.Grant, Boolean?>>>(emptyList())
        private set

    /** The four one-time grants of "Her setup", in order, with whether each holds now. */
    var setupHeld by mutableStateOf<List<Boolean?>>(emptyList())
        private set

    var asleep by mutableStateOf(false)
        private set

    /** The removal list as his phone has it now ([PhoneTidy.onHisPhone]), and a line for each entry held back as his. */
    var tidy by mutableStateOf<Pair<List<PhoneTidy.Entry>, List<String>>>(PhoneTidy.LIST to emptyList())
        private set

    private var nano: HerPhoneCard.NanoStatus? = null

    fun refresh() {
        val since = System.currentTimeMillis() - DAY_MILLIS
        rows = HerPhoneCard.rows(
            HerPhoneCard.Facts(
                release = Build.VERSION.RELEASE.orEmpty(),
                sdk = Build.VERSION.SDK_INT,
                securityPatch = Build.VERSION.SECURITY_PATCH.orEmpty(),
                unrestricted = PhoneHealth.unrestricted(context),
                exactAlarms = PhoneHealth.exactAlarms(context),
                sideButton = PhoneHealth.holdsSideKey(context),
                stops = HerStart.countsSince(context, since),
                nano = nano,
                label = label
            )
        )
        grants = HerAccess.grants(label).filter { Build.VERSION.SDK_INT >= it.minSdk }.map { it to held(it) }
        val unrestricted = PhoneHealth.unrestricted(context)
        setupHeld = listOf(granted("android.permission.WRITE_SECURE_SETTINGS"), PhoneHealth.runsInBackground(context), unrestricted, PhoneHealth.holdsSideKey(context))
        asleep = HerStart.book(context).asleep()
        tidy = PhoneTidy.onHisPhone(
            PhoneHealth.messagesPackage(context),
            BuilderWall.keyboardPackage(runCatching { Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) }.getOrNull())
        )
        if (nano == null) {
            // ML Kit's own status check for Gemini Nano (D58): it downloads nothing.
            viewModelScope.launch {
                nano = HerPhoneCard.NanoStatus.of(runCatching { gemma.get().getFeatureStatus() }.getOrNull())
                refresh()
            }
        }
    }

    /**
     * Her Stop: she sleeps until he opens the app again or calls her up, and the app leaves his
     * screen ([HisOpening.putHerToSleep]), so that the screen turning on again does not wake her.
     */
    fun putHerToSleep(activity: Activity?) {
        if (activity != null) HisOpening.putHerToSleep(activity) else OpenDroidService.putHerToSleep(context)
        asleep = true
    }

    private fun held(grant: HerAccess.Grant): Boolean? = when (grant.id) {
        "seat" -> PhoneHealth.holdsSideKey(context)
        "hands" -> AccessibilityKeeper.holds(Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), HandsBack.component(context))
        "notifications" -> NotificationManagerCompat.getEnabledListenerPackages(context).contains(pkg)
        "usage" -> appOp(AppOpsManager.OPSTR_GET_USAGE_STATS)
        "overlay" -> Settings.canDrawOverlays(context)
        "battery" -> PhoneHealth.unrestricted(context)
        "alarms" -> PhoneHealth.exactAlarms(context)
        else -> (grant.ask as? HerAccess.Ask.Permissions)?.permissions?.all { granted(it) }
    }

    private fun granted(permission: String): Boolean = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun appOp(op: String): Boolean? = try {
        val ops = context.getSystemService(AppOpsManager::class.java)
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ops.unsafeCheckOpNoThrow(op, Process.myUid(), pkg)
        } else {
            @Suppress("DEPRECATION") ops.checkOpNoThrow(op, Process.myUid(), pkg)
        }
        mode == AppOpsManager.MODE_ALLOWED
    } catch (e: Exception) {
        null
    }

    private companion object {
        const val DAY_MILLIS = 24 * 3_600_000L
    }
}
