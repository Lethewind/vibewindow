package dev.lethewind.vibewindow

import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.TextureView

/** One asynchronous decoder per source. Late callbacks from an old player have no effect. */
internal class LoopPlayer(
    private val context: Context,
    private val failed: (Uri) -> Unit,
    private val retainVideo: () -> Boolean = { false }
) : AutoCloseable {
    private val callbacks = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var source: Uri? = null
    private var volume = 0f
    private var ready = false
    private var waitingForFrame = false
    var videoAspect = 0f
        private set
    val canShowVideo get() = ready && videoAspect > 0f

    fun play(uri: Uri?, surface: Surface? = null) {
        if (uri != null && source == uri) {
            if (surface == null) return
            // The same prepared video can follow the window to a replacement texture.
            try {
                player?.setSurface(surface)
                return
            } catch (_: RuntimeException) {
                // A decoder that cannot switch outputs gets a fresh, muted first-frame start.
            }
        }
        close()
        if (uri == null) return
        source = uri
        waitingForFrame = surface != null
        try {
            val decoder = MediaPlayer()
            player = decoder
            decoder.setOnErrorListener { current, _, _ ->
                if (current === player) fail(uri)
                true
            }
            decoder.setOnPreparedListener { current ->
                if (current === player) {
                    try {
                        current.isLooping = true
                        val initial = if (waitingForFrame) 0f else volume
                        current.setVolume(initial, initial)
                        if (waitingForFrame) videoSize(current.videoWidth, current.videoHeight)
                        current.start()
                        ready = true
                    } catch (_: RuntimeException) {
                        fail(uri)
                    }
                }
            }
            decoder.setOnVideoSizeChangedListener { current, width, height ->
                if (current === player) videoSize(width, height)
            }
            decoder.setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build())
            if (surface != null) {
                decoder.setSurface(surface)
                // A local document is opened via its grant, never by resolving a filesystem path.
                context.contentResolver.openAssetFileDescriptor(uri, "r").use { file ->
                    decoder.setDataSource(requireNotNull(file))
                }
            } else {
                require(validRadioUri(uri.toString()))
                decoder.setDataSource(uri.toString())
            }
            decoder.prepareAsync()
        } catch (_: Exception) {
            fail(uri)
        }
    }

    private fun videoSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        videoAspect = width.toFloat() / height
    }

    fun detachSurface() {
        if (!retainVideo() || waitingForFrame || !canShowVideo) {
            close()
            return
        }
        try {
            player?.setSurface(null)
        } catch (_: RuntimeException) {
            close()
        }
    }

    fun framePresented() {
        if (!waitingForFrame || !canShowVideo) return
        waitingForFrame = false
        applyVolume()
    }

    fun setGain(value: Float) {
        val next = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
        if (volume == next) return
        volume = next
        if (ready && !waitingForFrame) applyVolume()
    }

    private fun applyVolume() {
        try {
            player?.setVolume(volume, volume)
        } catch (_: RuntimeException) {
            source?.let(::fail)
        }
    }

    fun fail(uri: Uri) {
        close()
        // A synchronous setup error must not re-enter the host's render pass.
        // Closing or replacing this decoder cancels its error, even for the same URI.
        callbacks.post { failed(uri) }
    }

    override fun close() {
        callbacks.removeCallbacksAndMessages(null)
        val old = player
        player = null
        source = null
        ready = false
        videoAspect = 0f
        waitingForFrame = false
        old?.release()
    }
}

/** The texture belongs to the current View. The playback session owns the decoder. */
internal class VideoPane(context: Context, private val loop: LoopPlayer, private val showFrame: (Boolean) -> Unit) :
    TextureView(context), TextureView.SurfaceTextureListener {
    private val timer = Handler(Looper.getMainLooper())
    private val timeout = Runnable {
        source?.let(loop::fail)
        source = null
    }
    private var surface: Surface? = null
    private var source: Uri? = null
    private var aspect = 0f
    private var hasFrame = false

    init {
        surfaceTextureListener = this
        isOpaque = false
    }

    fun bind(uri: Uri?) {
        if (source == uri) return
        source = uri
        waitForFrame()
        if (uri == null) loop.detachSurface() else surface?.let { loop.play(uri, it) }
    }

    private fun waitForFrame() {
        timer.removeCallbacks(timeout)
        hasFrame = false
        aspect = 0f
        showFrame(false)
        // Prepared audio-only files and stalled decoders can otherwise stay silent indefinitely.
        if (source != null) timer.postDelayed(timeout, 10_000L)
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        surface = Surface(texture)
        waitForFrame()
        source?.let { loop.play(it, surface) }
    }

    private fun updateTransform() {
        if (width == 0 || height == 0 || aspect == 0f) return
        val scale = aspect * height / width
        val transform = Matrix()
        transform.setScale(maxOf(1f, scale), maxOf(1f, 1f / scale), width * 0.5f, height * 0.5f)
        setTransform(transform)
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) =
        updateTransform()

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        if (source != null) loop.detachSurface()
        timer.removeCallbacks(timeout)
        hasFrame = false
        showFrame(false)
        surface?.release()
        surface = null
        return true
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
        if (source == null || !loop.canShowVideo || surfaceTexture !== texture) return
        if (aspect != loop.videoAspect) {
            aspect = loop.videoAspect
            updateTransform()
        }
        if (!hasFrame) {
            timer.removeCallbacks(timeout)
            hasFrame = true
            loop.framePresented()
            showFrame(true)
        }
    }
}
