package com.opendroid.ai.accessibility

import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.opendroid.ai.core.life.phone.Box
import com.opendroid.ai.core.life.phone.ScreenNode
import com.opendroid.ai.core.life.vision.PixelReader
import com.opendroid.ai.core.life.vision.Shot
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * The words on the picture of a screen, read on the phone (ML Kit's bundled text recognition, no network, nothing
 * sent anywhere), for where the node tree says too little: a game, a drawn or web screen, a launcher that hides its labels.
 * Each line comes back as a node at the place it is, which a tap on lands on, and which the same guards read as any other.
 */
internal class MlKitPixelReader(private val screenWidth: () -> Int) : PixelReader {

    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    override suspend fun read(shot: Shot): List<ScreenNode> {
        val bitmap = (shot as? AndroidShot)?.bitmap ?: return emptyList()
        if (bitmap.isRecycled) return emptyList()
        val text: com.google.mlkit.vision.text.Text = suspendCancellableCoroutine<com.google.mlkit.vision.text.Text?> { going ->
            try {
                recognizer.process(InputImage.fromBitmap(bitmap, 0))
                    .addOnSuccessListener { if (going.isActive) going.resume(it) }
                    .addOnFailureListener { if (going.isActive) going.resume(null) }
            } catch (e: Exception) {
                if (going.isActive) going.resume(null)
            }
        } ?: return emptyList()
        // The picture is of the window; the screen's own pixels are what a touch is made in.
        val k = screenWidth().takeIf { it > 0 }?.let { it.toDouble() / bitmap.width } ?: 1.0
        return text.textBlocks.flatMap { it.lines }.mapNotNull { line ->
            val box = line.boundingBox ?: return@mapNotNull null
            val said = line.text.trim()
            if (said.length < MIN_CHARS || box.width() < MIN_PX || box.height() < MIN_PX) return@mapNotNull null
            ScreenNode(
                text = said.take(MAX_CHARS),
                className = PIXELS,
                bounds = Box((box.left * k).toInt(), (box.top * k).toInt(), (box.right * k).toInt(), (box.bottom * k).toInt()),
                clickable = true
            )
        }.take(MAX_LINES)
    }

    companion object {
        /** The class name a line read from the picture carries: it is not a view of the app. */
        const val PIXELS = "pixels"
        const val MIN_CHARS = 2
        const val MIN_PX = 12
        const val MAX_CHARS = 120
        const val MAX_LINES = 60
    }
}
