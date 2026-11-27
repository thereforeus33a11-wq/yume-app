package com.opendroid.ai.core.life.eyes

import com.opendroid.ai.core.life.reading.ReadingSpace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * How her eyes are wired, read off the source like the other walls: nothing of his or hers
 * reaches the describer's code (I5), nothing it holds touches a file (I6), and her reading
 * space has eyes and no camera.
 */
class HerEyesWallTest {

    private val main = File("src/main/java/com/opendroid/ai")
    private fun source(path: String) = File(main, path).readText()

    /** Code without its comments, so that a word in a comment is not taken for a reach. */
    private fun code(text: String) = text.replace(Regex("""/\*[\s\S]*?\*/"""), "").replace(Regex("""(?m)//.*$"""), "")

    private val eyesFiles = File(main, "core/life/eyes").listFiles().orEmpty().filter { it.name.endsWith(".kt") }

    @Test
    fun `I6 - nothing in her eyes writes to disk, and the describer's client keeps no cache`() {
        assertTrue(eyesFiles.map { it.name }.containsAll(listOf("HerEyes.kt", "Describe.kt", "EyesModels.kt", "EyesImage.kt")))
        for (file in eyesFiles) {
            val body = code(file.readText())
            for (disk in listOf(
                "java.io.File", "File(", "FileOutputStream", "openFileOutput", "writeBytes", "writeText", "createTempFile",
                "cacheDir", "filesDir", "MediaStore", "ContentResolver", "SharedPreferences", "DataStore", "Cache(", "outputStream("
            )) {
                assertFalse("${file.name} reaches $disk", body.contains(disk))
            }
        }
        val eyes = code(source("core/life/eyes/HerEyes.kt"))
        assertTrue(eyes.contains(".cache(null)"))
        assertTrue(eyes.contains(".cookieJar(CookieJar.NO_COOKIES)"))
        assertTrue(eyes.contains(".followRedirects(false)"))
        // The picture's bytes and the request's are zeroed once the call is over.
        assertTrue(eyes.contains("jpeg.fill(0)"))
        assertTrue(eyes.contains("body.fill(0)"))
        assertTrue(eyes.contains("encoded.fill(0)"))
        // The caller zeroes what it fetched.
        assertTrue(code(source("core/life/reading/ReadingSpace.kt")).contains("fetched.bytes.fill(0)"))
    }

    @Test
    fun `I5 - the describer code reads nothing of his or hers, no card, no notes, no profile, no prompt of hers`() {
        for (file in eyesFiles) {
            val body = code(file.readText())
            for (his in listOf(
                "PersonaMemory", "PersonaNotes", "PersonaStore", "PersonaLibrary", "UserProfile", "ownerName", "chatSystemPrompt",
                "PersonaPrompts", "PersonaThoughts", "PersonaMood", "OutgoingGuard.His", "HisDetails", "contacts", "card"
            )) {
                assertFalse("${file.name} reaches $his", body.contains(his))
            }
        }
        // The one request it sends is built by body(model, source, bytes).
        val eyes = code(source("core/life/eyes/HerEyes.kt"))
        assertEquals(1, Regex("""\.post\(""").findAll(eyes).count())
        assertTrue(eyes.contains(".post(body.toRequestBody(JSON_TYPE))"))
        assertTrue(eyes.contains("val body = try {\n            body(model, source, jpeg)"))
        // The age check of a picture made of her is the same request with its own neutral constants.
        assertTrue(eyes.contains("val body = try {\n            checkBody(model, jpeg)"))
        assertTrue(eyes.contains("bodyWith(model, Describe.MADE_CHECK, Describe.MADE_CHECK_TURN, 0.0, CHECK_MAX_TOKENS, jpeg)"))
    }

    @Test
    fun `her reading space has eyes and no camera, and her eyes have no way to one`() {
        // Every way into her reading space, and every way of her eyes: no camera, no screen, no microphone.
        for (constructor in ReadingSpace::class.java.declaredConstructors) {
            for (type in constructor.parameterTypes) {
                for (never in listOf("Camera", "Screen", "Audio", "Microphone", "Accessibility")) {
                    assertFalse("${type.name} in ReadingSpace", type.name.contains(never))
                }
            }
        }
        // ownEyes: whether a picture goes to her own model as it is (HerSight); still no camera, no screen, no microphone.
        assertEquals(setOf("open", "leftToday", "describe", "ownEyes", "sees"), Eyes::class.java.declaredMethods.map { it.name }.filterNot { it.contains('$') }.toSet())
        for (path in listOf("core/life/reading/ReadingSpace.kt", "core/life/OutingHost.kt", "core/life/eyes/HerEyes.kt")) {
            val body = code(source(path))
            for (never in listOf("CameraManager", "HerCamera", "ImageReader", "takeScreenshot", "AudioRecord", "MediaProjection")) {
                assertFalse("$path reaches $never", body.contains(never))
            }
        }
    }

    @Test
    fun `her own-time key goes only with her own calls, and only to Venice`() {
        val wrapper = code(source("core/llm/LLMProviderFactory.kt"))
        assertTrue(
            wrapper.contains(
                "if (own.isNotEmpty() && currentCoroutineContext()[OwnCall] != null && RouteClassifier.hostOf(endpoint) == OWN_TIME_KEY_HOST) own else his"
            )
        )
        assertTrue(wrapper.contains("const val OWN_TIME_KEY_HOST = \"api.venice.ai\""))
        // Her eyes: her own-time key first, else his Venice provider's.
        assertTrue(code(source("core/life/eyes/HerEyes.kt")).contains("fun keyFor(config: LLMConfig): String? = PersonaSelfPictures.keyFor(config, ownTime = true)"))
        assertTrue(
            code(source("core/persona/PersonaSelfPictures.kt"))
                .contains("(if (ownTime) config.personaOwnTimeKey.trim().takeIf { it.isNotEmpty() } else null) ?: veniceKey(config)")
        )
    }
}
