package dev.lethewind.vibewindow

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35])
class PhotoDecodeTest {
    private val documents = testDocuments(Dispatchers.Unconfined)
    private val uri = Uri.parse("content://documents/picture.webp")

    private fun decode(bytes: ByteArray): Bitmap? {
        shadowOf(RuntimeEnvironment.getApplication().contentResolver)
            .registerInputStreamSupplier(uri) { bytes.inputStream() }
        return (runBlocking { documents.photo(uri) } as LocalPhoto?)?.photo
    }

    private fun picture(width: Int, height: Int, format: Bitmap.CompressFormat, color: Int): ByteArray {
        val source = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        source.eraseColor(color)
        return ByteArrayOutputStream().also { source.compress(format, 90, it) }.toByteArray()
            .also { source.recycle() }
    }

    @Test fun largeOpaquePhotosAreBoundedAndUseTwoBytesPerPixel() {
        for ((w, h) in listOf(5200 to 3900, 6000 to 600)) {
            val image = checkNotNull(decode(picture(w, h, Bitmap.CompressFormat.JPEG, Color.GRAY)))
            assertEquals(Bitmap.Config.RGB_565, image.config)
            assertTrue(maxOf(image.width, image.height) <= MAX_PHOTO_SIDE)
            assertTrue(image.width.toLong() * image.height <= MAX_PHOTO_PIXELS + MAX_PHOTO_SIDE)
            assertEquals(w.toFloat() / h, image.width.toFloat() / image.height, .02f)
        }
    }

    @Test fun smallPhotosAreNotEnlargedAndTransparencySurvives() {
        val image = checkNotNull(decode(picture(320, 200, Bitmap.CompressFormat.PNG, 0x40FF0000)))
        assertEquals(320, image.width)
        assertEquals(200, image.height)
        assertTrue(image.hasAlpha())
        assertEquals(0x40, Color.alpha(image.getPixel(10, 10)))
    }

    @Test fun damagedTruncatedAndMissingFilesReturnNothing() {
        assertNull(decode(ByteArray(0)))
        assertNull(decode(byteArrayOf(1, 2, 3)))
        val whole = picture(800, 600, Bitmap.CompressFormat.JPEG, Color.BLUE)
        assertNull(decode(whole.copyOf(whole.size / 3)))
        assertNotNull(decode(whole))
        assertTrue(runBlocking { documents.readable(uri) })
        assertFalse(runBlocking { documents.readable(Uri.parse("content://documents/gone.webp")) })
    }
}
