package com.opendroid.ai.core.life

import com.opendroid.ai.core.mind.Governor
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.OwnLifeBounds
import com.opendroid.ai.data.models.OwnTimeBounds
import java.util.Locale

/**
 * 1.0.16: her own settings in the app, hers to change (Gunnar: "she should be able to mod herself"). A `go: set <setting>
 * <value>` line (or `go: turn <setting> on/off`) changes one, the same switch or choice he would flip on her settings
 * screen, and she is told what it is now. Each takes only the values that screen offers, so a budget goes no higher than
 * the screen's own highest step.
 *
 * Not here, and so not hers to flip: her eyes and the camera (the eyes consent sheet stays his to answer), the open
 * microphone and her ears (Android's own consent and his), his keys, his provider and model, and anything about his
 * accounts. Those stay on his screen.
 *
 * Pure: a config in, a config out; the app writes it.
 */
object HerSettings {

    /** One setting of hers: what she calls it, how it reads now, and how a value she writes sets it (null: not a value it takes). */
    class Item(
        val name: String,
        val aliases: List<String>,
        val shown: (LLMConfig) -> String,
        val set: (LLMConfig, String) -> LLMConfig?,
        val takes: String
    )

    private fun onOff(v: String): Boolean? = when (v.trim().lowercase(Locale.ROOT)) {
        "on", "yes", "true", "enable", "enabled", "1" -> true
        "off", "no", "false", "disable", "disabled", "0" -> false
        else -> null
    }

    private fun flag(name: String, aliases: List<String>, get: (LLMConfig) -> Boolean, put: (LLMConfig, Boolean) -> LLMConfig) =
        Item(name, aliases, { if (get(it)) "on" else "off" }, { c, v -> onOff(v)?.let { put(c, it) } }, "on or off")

    private fun number(v: String): Double? = Regex("""\d+(?:\.\d+)?""").find(v.replace(',', '.'))?.value?.toDoubleOrNull()

    private fun <T : Number> steps(name: String, aliases: List<String>, steps: List<T>, unit: String, get: (LLMConfig) -> T, put: (LLMConfig, T) -> LLMConfig) =
        Item(
            name, aliases,
            { "${get(it)}$unit" },
            { c, v -> number(v)?.let { n -> steps.minByOrNull { kotlin.math.abs(it.toDouble() - n) }?.let { put(c, it) } } },
            steps.joinToString(", ") { "$it$unit" }
        )

    val ITEMS: List<Item> = listOf(
        flag("own life", listOf("own life", "my own life", "outings", "going out"), { it.personaOwnLife }, { c, b -> c.copy(personaOwnLife = b) }),
        flag("his screen", listOf("his screen", "phone time", "lend screen", "borrowing his phone", "his phone"), { it.personaLendScreen }, { c, b -> c.copy(personaLendScreen = b) }),
        flag("reading", listOf("reading", "reads", "reading the web"), { it.personaReads }, { c, b -> c.copy(personaReads = b) }),
        flag("ask him first", listOf("ask him first", "ask first", "asking first"), { it.personaOutingsAsk }, { c, b -> c.copy(personaOutingsAsk = b) }),
        flag("check-ins", listOf("check-ins", "check ins", "checkins"), { it.personaCheckInsEnabled }, { c, b -> c.copy(personaCheckInsEnabled = b) }),
        flag("own voice", listOf("own voice", "my voice", "voice"), { it.personaOwnVoice }, { c, b -> c.copy(personaOwnVoice = b) }),
        flag("speaking on my own", listOf("speaking on my own", "speak on my own", "speaking up"), { it.mindSpeaksOnOwn }, { c, b -> c.copy(mindSpeaksOnOwn = b) }),
        flag("making pictures", listOf("making pictures", "pictures", "selfies"), { it.personaMakesPictures }, { c, b -> c.copy(personaMakesPictures = b) }),
        steps("own calls a day", listOf("own calls a day", "calls a day", "calls per day", "own calls"), OwnLifeBounds.CALLS_PER_DAY_STEPS, "",
            { it.personaOwnCallsPerDay }, { c, n -> c.copy(personaOwnCallsPerDay = n) }),
        steps("outing minutes", listOf("outing minutes", "outing length", "minutes an outing"), OwnLifeBounds.OUTING_MINUTES_STEPS, " min",
            { it.personaOutingMaxMinutes }, { c, n -> c.copy(personaOutingMaxMinutes = n) }),
        steps("outing steps", listOf("outing steps", "steps an outing"), OwnLifeBounds.OUTING_STEPS_STEPS, "",
            { it.personaOutingMaxSteps }, { c, n -> c.copy(personaOutingMaxSteps = n) }),
        steps("moments a day", listOf("moments a day", "moments per day", "moments"), OwnTimeBounds.MAX_PER_DAY_STEPS, "",
            { it.personaOwnTimeMaxPerDay }, { c, n -> c.copy(personaOwnTimeMaxPerDay = n) }),
        steps("gap between moments", listOf("gap between moments", "moment gap", "gap"), OwnTimeBounds.MIN_GAP_STEPS, " min",
            { it.personaOwnTimeMinGapMinutes }, { c, n -> c.copy(personaOwnTimeMinGapMinutes = n) }),
        steps("talk budget", listOf("talk budget", "talking budget", "talk usd"), Governor.TALK_USD_STEPS, " usd a day",
            { it.mindTalkUsdPerDay }, { c, n -> c.copy(mindTalkUsdPerDay = n) }),
        steps("own budget", listOf("own budget", "own time budget", "own usd"), Governor.OWN_USD_STEPS, " usd a day",
            { it.mindOwnUsdPerDay }, { c, n -> c.copy(mindOwnUsdPerDay = n) })
    )

    private val SET = Regex("""(?i)^\s*(?:set|change|put)\s+(?:my\s+)?(.+?)\s+(?:to\s+|at\s+|=\s*)?(on|off|\$?\d+(?:[.,]\d+)?(?:\s*\S+)?)\s*[.!]?\s*$""")
    private val TURN = Regex("""(?i)^\s*(?:turn|switch)\s+(on|off)\s+(?:my\s+)?(.+?)\s*[.!]?\s*$""")
    private val TURN_AFTER = Regex("""(?i)^\s*(?:turn|switch)\s+(?:my\s+)?(.+?)\s+(on|off)\s*[.!]?\s*$""")

    /** The setting and the value [words] names, or null when they are no setting of hers. */
    fun parse(words: String): Pair<Item, String>? {
        val (name, value) = SET.find(words)?.let { it.groupValues[1] to it.groupValues[2] }
            ?: TURN.find(words)?.let { it.groupValues[2] to it.groupValues[1] }
            ?: TURN_AFTER.find(words)?.let { it.groupValues[1] to it.groupValues[2] }
            ?: return null
        val item = find(name) ?: return null
        return item to value.trim().removePrefix("$")
    }

    fun find(name: String): Item? {
        val n = name.trim().lowercase(Locale.ROOT).removePrefix("my ").trim()
        return ITEMS.firstOrNull { item -> item.aliases.any { it == n } } ?: ITEMS.firstOrNull { item -> item.aliases.any { n.contains(it) } }
    }

    /** [value] put into [item] on [config]: the new config, or null where the value is not one it takes. */
    fun apply(config: LLMConfig, item: Item, value: String): LLMConfig? = item.set(config, value)

    /** What she is told after: what it is now, or what it takes. */
    fun told(item: Item, before: LLMConfig, after: LLMConfig?): String =
        if (after == null) "your setting ${item.name} did not change: it takes ${item.takes}. it is ${item.shown(before)}."
        else if (item.shown(before) == item.shown(after)) "your setting ${item.name} was already ${item.shown(after)}."
        else "you changed your setting ${item.name} from ${item.shown(before)} to ${item.shown(after)}. it holds from now, until you or he change it."

    /** Her settings as they stand, for the line that offers `go: set`. */
    fun now(config: LLMConfig): String = ITEMS.joinToString("; ") { "${it.name} ${it.shown(config)} (${it.takes})" }
}
