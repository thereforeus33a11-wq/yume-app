package com.opendroid.ai.core.life.eyes

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.ExifInterface
import com.opendroid.ai.data.db.MigrationTestApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A photo stored as landscape pixels with a note to turn it a quarter (EXIF orientation 6,
 * what a phone's camera writes for a portrait shot) reaches her upright: through her eyes
 * ([EyesImage.prepare], the path of a picture he sends her in chat and of the ones she
 * fetches) and through the decoder of Android 8 ([UprightImage.decodeByExif]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MigrationTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UprightImageTest {

    @get:Rule
    val folder = TemporaryFolder()

    /** 200 wide and 100 high as stored, red on its left half and blue on its right, with [orientation] written into it. */
    private fun stored(orientation: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawColor(Color.BLUE)
            drawRect(0f, 0f, 100f, 100f, Paint().apply { color = Color.RED })
        }
        val file = folder.newFile()
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        bitmap.recycle()
        ExifInterface(file.path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
            saveAttributes()
        }
        return file.readBytes()
    }

    private fun isRed(pixel: Int) = Color.red(pixel) > 180 && Color.blue(pixel) < 80
    private fun isBlue(pixel: Int) = Color.blue(pixel) > 180 && Color.red(pixel) < 80

    /** Turned a quarter clockwise: what was on the left is on top. */
    private fun assertUpright(bitmap: Bitmap) {
        assertEquals(100 to 200, bitmap.width to bitmap.height)
        assertTrue("the top is red", isRed(bitmap.getPixel(50, 30)))
        assertTrue("the bottom is blue", isBlue(bitmap.getPixel(50, 170)))
    }

    @Test
    fun `a picture he sends her with a note to turn it reaches her upright`() {
        val prepared = EyesImage.prepare(stored(ExifInterface.ORIENTATION_ROTATE_90)) as EyesImage.Prepared.Jpeg
        assertEquals(100 to 200, prepared.width to prepared.height)
        val sent = BitmapFactory.decodeByteArray(prepared.bytes, 0, prepared.bytes.size)
        assertUpright(sent)
        // The JPEG made for her carries no note to turn it, so nothing turns it a second time.
        assertNull(UprightImage.turning(UprightImage.orientationOf(prepared.bytes)))
    }

    @Test
    fun `a picture without a note keeps its shape`() {
        val prepared = EyesImage.prepare(stored(ExifInterface.ORIENTATION_NORMAL)) as EyesImage.Prepared.Jpeg
        assertEquals(200 to 100, prepared.width to prepared.height)
    }

    @Test
    fun `the decoder of Android 8 turns it by the note too`() {
        assertUpright(UprightImage.decodeByExif(stored(ExifInterface.ORIENTATION_ROTATE_90), 1024)!!)
        val halfTurn = UprightImage.decodeByExif(stored(ExifInterface.ORIENTATION_ROTATE_180), 1024)!!
        assertEquals(200 to 100, halfTurn.width to halfTurn.height)
        assertTrue(isBlue(halfTurn.getPixel(30, 50)))
        assertTrue(isRed(halfTurn.getPixel(170, 50)))
        val upright = UprightImage.decodeByExif(stored(ExifInterface.ORIENTATION_NORMAL), 1024)!!
        assertEquals(200 to 100, upright.width to upright.height)
        assertTrue(isRed(upright.getPixel(30, 50)))
    }

    @Test
    fun `every note an EXIF can hold has its turn, and no note none`() {
        assertNull(UprightImage.turning(ExifInterface.ORIENTATION_NORMAL))
        assertNull(UprightImage.turning(ExifInterface.ORIENTATION_UNDEFINED))
        for (orientation in 2..8) {
            assertTrue("orientation $orientation", UprightImage.turning(orientation) != null)
        }
    }
}
