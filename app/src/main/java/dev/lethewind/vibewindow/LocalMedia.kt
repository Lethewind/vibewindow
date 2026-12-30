package dev.lethewind.vibewindow

import android.content.ContentResolver
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.provider.OpenableColumns
import dev.lethewind.vibewindow.scenery.Scenery
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sqrt

@ConsistentCopyVisibility
data class LocalMedia private constructor(
    val uri: Uri,
    val mime: String,
    val title: String,
    internal val temporary: Boolean
) {
    val scene: Scene get() = if (mime.startsWith("image/")) Scene.PHOTO else Scene.VIDEO

    internal companion object {
        val videoTypes = arrayOf("video/mp4", "video/webm")
        val photoTypes = arrayOf("image/jpeg", "image/png", "image/webp", "image/heif", "image/heic", "image/avif")

        fun validUri(uri: Uri) = uri.scheme == ContentResolver.SCHEME_CONTENT &&
            !uri.authority.isNullOrBlank() && !uri.path.isNullOrBlank()

        fun from(uri: Uri, type: String?, name: String?, temporary: Boolean = false): LocalMedia? {
            val mime = type?.lowercase() ?: return null
            val supported = if (temporary) mime.startsWith("video/") else mime in videoTypes || mime in photoTypes
            if (!validUri(uri) || !supported) return null
            val title = name.orEmpty().filterNot { it.isISOControl() }.trim().take(120)
            return LocalMedia(uri, mime, title, temporary)
        }
    }
}

internal const val MAX_GALLERY = 40

// Memory follows the area. The side alone still allows a sharp panorama.
internal const val MAX_PHOTO_SIDE = 4096
internal const val MAX_PHOTO_PIXELS = 2560 * 1600
internal val rotationChoices = listOf(0, 1, 5, 15)

internal fun encodeGallery(items: List<LocalMedia>): String = JSONArray().apply {
    for (item in items) put(JSONObject().put("uri", item.uri.toString()).put("type", item.mime).put("title", item.title))
}.toString()

internal fun decodeGallery(raw: String?): List<LocalMedia> = decodeEach(raw) { item ->
    LocalMedia.from(Uri.parse(item.getString("uri")), item.getString("type"), item.optString("title"))
}.distinctBy { it.uri }.take(MAX_GALLERY)

/** Only the selected and the collected documents are retained. The provider owns each file and its location. */
internal class LocalDocuments(
    private val resolver: ContentResolver,
    val io: CoroutineDispatcher = Dispatchers.IO
) {
    // A running decode cannot be interrupted. Fast page turns wait here and most are cancelled in time.
    private val decoding = Mutex()
    private val read = Intent.FLAG_GRANT_READ_URI_PERMISSION

    suspend fun inspect(uri: Uri, sharedVideoType: String? = null): LocalMedia? = withContext(io) {
        if (!LocalMedia.validUri(uri)) return@withContext null
        val provided = runCatching { resolver.getType(uri) }.getOrElse { return@withContext null }
        val mime = provided?.takeUnless { it == "application/octet-stream" } ?: sharedVideoType
        if (sharedVideoType != null) {
            // The Intent flag alone is no proof of access. Check the grant before replacing the scene.
            val readable = runCatching {
                resolver.openAssetFileDescriptor(uri, "r")?.use { true } == true
            }.getOrDefault(false)
            if (!readable) return@withContext null
        }
        val name = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
        LocalMedia.from(uri, mime, name, temporary = sharedVideoType != null)
    }

    fun retain(uri: Uri): Boolean = runCatching {
        resolver.takePersistableUriPermission(uri, read)
    }.isSuccess

    fun retained(uri: Uri): Boolean = runCatching {
        resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
    }.getOrDefault(false)

    fun release(uri: Uri) {
        runCatching { resolver.releasePersistableUriPermission(uri, read) }
    }

    /** Far cheaper than decoding the picture again. */
    suspend fun readable(uri: Uri): Boolean = withContext(io) {
        runCatching { resolver.openInputStream(uri)?.use { it.read() >= 0 } == true }.getOrDefault(false)
    }

    suspend fun photo(uri: Uri): Scenery? = decoding.withLock { withContext(io) { decode(uri) } }

    private fun decode(uri: Uri): Scenery? {
        return try {
            val image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                // The oriented dimensions include EXIF rotation. Bound both panoramas and large square photos.
                val w = info.size.width
                val h = info.size.height
                val scale = minOf(1.0, MAX_PHOTO_SIDE.toDouble() / maxOf(w, h),
                    sqrt(MAX_PHOTO_PIXELS.toDouble() / w / h))
                decoder.setTargetSize((w * scale).roundToInt().coerceAtLeast(1),
                    (h * scale).roundToInt().coerceAtLeast(1))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                // RGB_565 for opaque pictures. Transparent ones keep their alpha channel.
                decoder.memorySizePolicy = ImageDecoder.MEMORY_POLICY_LOW_RAM
                decoder.setOnPartialImageListener { false }
            }
            LocalPhoto(image, uri)
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }
}

/** A gentle, periodic camera move with zero velocity at both ends of the loop. */
internal class LocalPhoto(internal val photo: Bitmap, val uri: Uri? = null) : Scenery {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val target = RectF()

    override fun draw(canvas: Canvas, width: Int, height: Int, time: Float) {
        val zoom = 1f + .012f * (1f - cos(2 * PI * (time % 60f) / 60).toFloat())
        val scale = maxOf(width.toFloat() / photo.width, height.toFloat() / photo.height) * zoom
        val left = (width - photo.width * scale) / 2f
        val top = (height - photo.height * scale) / 2f
        target.set(left, top, width - left, height - top)
        if (photo.hasAlpha()) canvas.drawColor(Color.BLACK)
        canvas.drawBitmap(photo, null, target, paint)
    }
}
