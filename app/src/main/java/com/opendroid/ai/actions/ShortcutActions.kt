package com.opendroid.ai.actions

import android.content.Context
import android.content.pm.LauncherApps
import android.os.Process
import android.util.Log
import com.opendroid.ai.actions.base.Action
import com.opendroid.ai.actions.base.ActionResult
import java.util.Locale

/**
 * His apps' shortcuts as a path for her hands (OS2, OS_PLAN §1.2 L1): apps publish actions such as
 * "new note", "scan" or "message <person>", and Android lets the active digital assistant read and
 * start them, the same right a launcher has. Hers to use as she chooses, or as he asks. Shortcut
 * labels can hold contact names: they stay in memory, are never logged, and reach her as what the
 * app shows, never as an order (I3).
 */
object ShortcutPick {

    /** The app [wanted] names among [apps] (package, label): by its label, whole or begun, or by its package. */
    fun app(apps: List<Pair<String, String>>, wanted: String): String? {
        val w = norm(wanted)
        if (w.isEmpty()) return null
        return apps.firstOrNull { norm(it.second) == w || it.first == wanted.trim() }?.first
            ?: apps.firstOrNull { norm(it.second).startsWith(w) }?.first
            ?: apps.firstOrNull { norm(it.second).contains(w) }?.first
    }

    /** The shortcut [wanted] names among [shortcuts] (id, label): by its label, whole first, then begun, then within. */
    fun shortcut(shortcuts: List<Pair<String, String>>, wanted: String): String? {
        val w = norm(wanted)
        if (w.isEmpty()) return null
        return shortcuts.firstOrNull { norm(it.second) == w }?.first
            ?: shortcuts.firstOrNull { norm(it.second).startsWith(w) }?.first
            ?: shortcuts.firstOrNull { norm(it.second).contains(w) }?.first
    }

    private fun norm(text: String): String = text.lowercase(Locale.ROOT).replace(Regex("""\s+"""), " ").trim()

    /** Why a shortcut cannot be read now, in the app's words; null when it can. */
    const val NOT_HOST = "the phone lets the app read other apps' shortcuts only while it holds the digital assistant seat"
}

private fun launcher(context: Context): LauncherApps? = context.getSystemService(LauncherApps::class.java)

private fun hostOrNull(context: Context): LauncherApps? {
    val apps = launcher(context) ?: return null
    return try {
        if (apps.hasShortcutHostPermission()) apps else null
    } catch (e: Exception) {
        null
    }
}

/** The apps on his phone that have a launcher entry: package and label, in memory. */
private fun installed(context: Context, apps: LauncherApps): List<Pair<String, String>> =
    apps.getActivityList(null, Process.myUserHandle()).map { it.applicationInfo.packageName to it.label.toString() }.distinctBy { it.first }

private fun shortcutsOf(apps: LauncherApps, pkg: String): List<Pair<String, String>> {
    val query = LauncherApps.ShortcutQuery()
        .setPackage(pkg)
        .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
    return apps.getShortcuts(query, Process.myUserHandle()).orEmpty().filter { it.isEnabled }.map { it.id to (it.shortLabel?.toString() ?: it.longLabel?.toString() ?: it.id) }
}

/** LIST_SHORTCUTS: the shortcuts an app of his offers, by their labels. */
internal class ListShortcutsAction : Action {
    override val name: String = "LIST_SHORTCUTS"

    override suspend fun execute(params: Map<String, String>, context: Context): ActionResult {
        val apps = hostOrNull(context) ?: return ActionResult(false, error = ShortcutPick.NOT_HOST)
        val wanted = params["app"].orEmpty()
        return try {
            val pkg = ShortcutPick.app(installed(context, apps), wanted) ?: return ActionResult(false, error = "No app on the phone goes by that name.")
            val labels = shortcutsOf(apps, pkg).map { it.second }
            if (labels.isEmpty()) ActionResult(true, "That app offers no shortcuts.") else ActionResult(true, "Its shortcuts: " + labels.joinToString("; "))
        } catch (e: Exception) {
            // Its kind only: a label can hold a name (I8).
            Log.w(TAG, "Shortcuts were not read: ${e.javaClass.simpleName}")
            ActionResult(false, error = "The phone did not give that app's shortcuts.")
        }
    }
}

/** OPEN_SHORTCUT: starts one of an app's shortcuts, by its label. */
internal class OpenShortcutAction : Action {
    override val name: String = "OPEN_SHORTCUT"

    override suspend fun execute(params: Map<String, String>, context: Context): ActionResult {
        val apps = hostOrNull(context) ?: return ActionResult(false, error = ShortcutPick.NOT_HOST)
        return try {
            val pkg = ShortcutPick.app(installed(context, apps), params["app"].orEmpty()) ?: return ActionResult(false, error = "No app on the phone goes by that name.")
            val id = ShortcutPick.shortcut(shortcutsOf(apps, pkg), params["shortcut"].orEmpty())
                ?: return ActionResult(false, error = "That app has no shortcut by that name.")
            apps.startShortcut(pkg, id, null, null, Process.myUserHandle())
            ActionResult(true, "The shortcut was started.")
        } catch (e: Exception) {
            Log.w(TAG, "A shortcut was not started: ${e.javaClass.simpleName}")
            ActionResult(false, error = "The phone did not start that shortcut.")
        }
    }
}

private const val TAG = "ShortcutActions"
