package com.opendroid.ai.core.voice.pack

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/**
 * Her style for the voice pack, in the APK (assets/supertonic): her_style.bin, one speaker in the model's own style
 * format (the preset nearest her clips), and her_voice.json with what was set from the clips' analysis: pitch in
 * semitones, pace, level and the number of steps. Made by voice-analysis/make_style.py on the build box.
 */
object HerSupertonicStyle {

    const val ASSETS = "supertonic"
    const val STYLE = "her_style.bin"
    const val PARAMS = "her_voice.json"

    data class Params(
        val styleFile: File,
        val pitchSemitones: Double,
        val speed: Float,
        val gain: Float,
        val steps: Int,
        /** Her English in her accent (katakana, said as Japanese), as in her own voice; false: the model's own English. */
        val accentedEnglish: Boolean = true,
    )

    /** What the JSON says, with safe bounds. */
    fun parse(json: String, styleFile: File): Params {
        val o = Json.parseToJsonElement(json).jsonObject
        return Params(
            styleFile = styleFile,
            pitchSemitones = o.num("pitch_semitones", 0.0).coerceIn(-3.0, 3.0),
            speed = o.num("speed", 1.0).toFloat().coerceIn(0.7f, 1.4f),
            gain = o.num("gain", 1.0).toFloat().coerceIn(0.5f, 2.0f),
            steps = (o["steps"]?.jsonPrimitive?.intOrNull ?: 8).coerceIn(2, 16),
            accentedEnglish = o["english"]?.jsonPrimitive?.content != "native",
        )
    }

    private fun JsonObject.num(key: String, default: Double): Double = this[key]?.jsonPrimitive?.doubleOrNull ?: default

    /** Copies her style out of the APK beside the pack (the model reads it from a file) and reads her settings. */
    fun load(context: Context, root: File): Params? = runCatching {
        val style = File(root, STYLE)
        val bytes = context.assets.open("$ASSETS/$STYLE").use { it.readBytes() }
        if (!style.isFile || style.length() != bytes.size.toLong() || !style.readBytes().contentEquals(bytes)) style.writeBytes(bytes)
        parse(context.assets.open("$ASSETS/$PARAMS").use { it.readBytes().toString(Charsets.UTF_8) }, style)
    }.getOrNull()
}
