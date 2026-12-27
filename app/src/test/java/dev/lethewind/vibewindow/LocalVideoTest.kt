package dev.lethewind.vibewindow

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.view.Surface
import androidx.activity.ComponentActivity
import dev.lethewind.vibewindow.audio.sceneMix
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.util.ReflectionHelpers
import java.io.FileNotFoundException
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class LocalVideoTest {
    @Test fun launcherResolvesOnlyVideoContentForTheInstalledFlavor() {
        val app = RuntimeEnvironment.getApplication()
        val view = videoIntent("clip.mp4").setPackage(app.packageName)
        val launcher = ComponentName(app, MainActivity::class.java)
        assertEquals(launcher, view.resolveActivity(app.packageManager))
        val info = app.packageManager.getActivityInfo(launcher, 0)
        assertTrue(info.exported)
        assertEquals(ActivityInfo.LAUNCH_SINGLE_TOP, info.launchMode)
        assertNull(Intent(view).setDataAndType(view.data, "image/png").resolveActivity(app.packageManager))
        assertNull(Intent(view).setDataAndType(Uri.parse("file:///clip.mp4"), "video/mp4")
            .resolveActivity(app.packageManager))
    }

    @Test fun singleTopReceivesTemporaryVideoBeforeAttachAndReplacesItOnNewIntent() {
        val app = RuntimeEnvironment.getApplication()
        val documents = testDocuments()
        val session = WindowSession(app, ::sceneMix, documents)
        session.selectScene(Scene.CABIN)
        val cold = videoIntent("first.mp4")
        Robolectric.buildActivity(ComponentActivity::class.java, cold).setup().use { controller ->
            controller.get().receiveVideos(session, null)
            assertEquals(cold.data, session.video)
            assertEquals(Scene.VIDEO, session.state.scene)
            assertTrue(session.state.soundtrackMuted)
            session.setSoundtrackMuted(false)
            val warm = videoIntent("second.mp4")
            controller.newIntent(warm)
            assertEquals(warm.data, session.video)
            assertTrue(session.state.soundtrackMuted)
            session.setBrightness(.6f)
            session.selectFrame(FrameStyle.TRAIN)
            assertTrue(app.contentResolver.persistedUriPermissions.isEmpty())
            val prefs = app.getSharedPreferences("window", 0)
            assertFalse(prefs.contains("mediaUri") || prefs.contains("mediaType") || prefs.contains("mediaTitle"))
            val restored = WindowSession(app, ::sceneMix, documents)
            assertEquals(Scene.CABIN, restored.state.scene)
            assertEquals(FrameStyle.WOOD, restored.state.frame)
            assertEquals(.6f, restored.state.brightness)
        }
    }

    @Test fun deniedMissingOrNonVideoSharesKeepTheSelectedDocumentAndItsGrant() {
        val app = RuntimeEnvironment.getApplication()
        val documents = testDocuments()
        val session = WindowSession(app, ::sceneMix, documents)
        val selected = Uri.parse("content://documents/saved.webm")
        session.importMedia(Scene.VIDEO, selected)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            controller.get().receiveVideos(session, null)
            val requests = listOf(
                videoIntent("clip.mp4").setFlags(0),
                videoIntent("clip.mp4").setAction(Intent.ACTION_SEND),
                videoIntent("clip.mp4").setDataAndType(selected, "image/jpeg"),
                videoIntent("clip.mp4").setDataAndType(Uri.parse("https://example.org/clip.mp4"), "video/mp4"),
                videoIntent("wrong.webp"),
                videoIntent("missing.mp4"),
                videoIntent("blocked.mp4")
            )
            for (request in requests) {
                controller.newIntent(request)
                assertEquals(selected, session.video)
                assertTrue(documents.retained(selected))
            }
            controller.newIntent(videoIntent("next.mp4"))
            assertTrue(app.contentResolver.persistedUriPermissions.isEmpty())
        }
    }

    @Test fun pickerOnlyRequestsPersistableLocalOpenableVideos() {
        val contract = LocalMediaDocument()
        val intent = contract.createIntent(RuntimeEnvironment.getApplication(), LocalMedia.videoTypes)
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
        assertTrue(intent.hasCategory(Intent.CATEGORY_OPENABLE))
        assertTrue(intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false))
        assertArrayEquals(arrayOf("video/mp4", "video/webm"), intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES))
        assertTrue(intent.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val uri = Uri.parse("content://documents/clip")
        val result = Intent().setData(uri)
        assertNull(contract.parseResult(Activity.RESULT_CANCELED, result))
        assertEquals(uri, contract.parseResult(Activity.RESULT_OK, result))
    }

    @Test fun decoderRejectsLocalUrisAsRadioAndReleasesOnError() {
        val failures = mutableListOf<Uri>()
        val loop = LoopPlayer(RuntimeEnvironment.getApplication(), { failures.add(it) })
        val uri = Uri.parse("content://documents/clip")
        loop.play(uri)
        shadowOf(Looper.getMainLooper()).idle()
        loop.close()
        loop.close()
        assertEquals(listOf(uri), failures)
    }

    @Test fun documentLoopsMutedAndReleasesItsDecoderOnSceneChange() {
        val uri = Uri.parse("content://documents/clip")
        val failures = mutableListOf<Uri>()
        val loop = LoopPlayer(RuntimeEnvironment.getApplication(), { failures.add(it) })
        lateinit var decoder: MediaPlayer
        testDocuments()
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(200, 5) }
        ShadowMediaPlayer.setCreateListener { player, _ -> decoder = player }
        val texture = SurfaceTexture(0)
        val surface = Surface(texture)
        try {
            loop.play(uri, surface)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25))
            assertTrue(failures.isEmpty())
            assertTrue(decoder.isLooping)
            assertTrue(decoder.isPlaying)
            assertEquals(0f, shadowOf(decoder).leftVolume)
            assertEquals(0f, shadowOf(decoder).rightVolume)
            loop.play(null)
            assertEquals(ShadowMediaPlayer.State.END, shadowOf(decoder).state)
        } finally {
            loop.close()
            surface.release()
            texture.release()
        }
    }

    @Test fun videoRequiresAFrameFromThePreparedTextureAndCancelsAnOldErrorOnReopen() {
        val app = RuntimeEnvironment.getApplication()
        val uri = Uri.parse("content://documents/clip")
        testDocuments()
        val decoders = mutableListOf<ShadowMediaPlayer>()
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(8000, 10) }
        ShadowMediaPlayer.setCreateListener { _, decoder ->
            ReflectionHelpers.setField(decoder, "videoWidth", 640)
            ReflectionHelpers.setField(decoder, "videoHeight", 360)
            decoders.add(decoder)
        }
        val failures = mutableListOf<Uri>()
        var visible = false
        val loop = LoopPlayer(app, { failures.add(it) })
        val video = VideoPane(app, loop) { visible = it }
        val texture = SurfaceTexture(0)
        val other = SurfaceTexture(1)
        try {
            video.setSurfaceTexture(texture)
            video.onSurfaceTextureAvailable(texture, 640, 360)
            video.bind(uri)
            loop.setGain(.45f)
            video.onSurfaceTextureUpdated(texture)
            assertFalse(visible)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25))
            assertEquals(0f, decoders.single().leftVolume)
            video.onSurfaceTextureUpdated(other)
            assertFalse(visible)
            video.onSurfaceTextureUpdated(texture)
            assertTrue(visible)
            assertEquals(.45f, decoders.single().rightVolume)
            loop.setGain(0f)
            assertEquals(0f, decoders.single().leftVolume)
            loop.setGain(.25f)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(11))
            assertTrue(failures.isEmpty())
            assertTrue(decoders.single().isReallyPlaying)
            assertEquals(.25f, decoders.single().leftVolume)
            video.onSurfaceTextureDestroyed(texture)
            assertFalse(visible)
            video.onSurfaceTextureAvailable(texture, 640, 360)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25))
            video.onSurfaceTextureUpdated(texture)
            assertTrue(visible)
            assertEquals(2, decoders.size)
            decoders.last().invokeErrorListener(MediaPlayer.MEDIA_ERROR_UNKNOWN, 0)
            video.bind(null)
            assertFalse(visible)
            video.bind(uri)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25))
            assertTrue(failures.isEmpty())
            assertEquals(3, decoders.size)
            assertTrue(decoders.last().isReallyPlaying)
            assertFalse(visible)
            video.onSurfaceTextureUpdated(texture)
            assertTrue(visible)
        } finally {
            video.onSurfaceTextureDestroyed(texture)
            texture.release()
            other.release()
        }
        assertFalse(visible)
        assertEquals(ShadowMediaPlayer.State.END, decoders.last().state)
    }

    @Test fun aPresentedVideoKeepsItsDecoderAndSoundtrackWhenTheHostReplacesTheTexture() {
        val app = RuntimeEnvironment.getApplication()
        testDocuments()
        val uri = Uri.parse("content://documents/scene.webm")
        val decoders = mutableListOf<ShadowMediaPlayer>()
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(8000, 5) }
        ShadowMediaPlayer.setCreateListener { _, decoder ->
            ReflectionHelpers.setField(decoder, "videoWidth", 640)
            ReflectionHelpers.setField(decoder, "videoHeight", 360)
            decoders.add(decoder)
        }
        var transferring = false
        val player = LoopPlayer(app, { fail("Unexpected media failure") }) { transferring }
        val stage = VideoPane(app, player) {}
        var ready = false
        val window = VideoPane(app, player) { ready = it }
        val from = SurfaceTexture(0)
        val to = SurfaceTexture(1)
        val clock = shadowOf(Looper.getMainLooper())
        try {
            player.setGain(.4f)
            stage.setSurfaceTexture(from)
            stage.onSurfaceTextureAvailable(from, 640, 360)
            stage.bind(uri)
            clock.idleFor(Duration.ofMillis(25))
            assertEquals(0f, decoders.single().leftVolume)
            stage.onSurfaceTextureUpdated(from)
            transferring = true
            stage.bind(null)
            clock.idleFor(Duration.ofMillis(603))
            assertTrue(decoders.single().isReallyPlaying)
            assertEquals(.4f, decoders.single().leftVolume)
            player.setGain(.08f)
            window.bind(uri)
            transferring = false
            window.setSurfaceTexture(to)
            window.onSurfaceTextureAvailable(to, 640, 360)
            stage.onSurfaceTextureDestroyed(from)
            assertFalse(ready)
            window.onSurfaceTextureUpdated(to)
            assertTrue(ready)
            assertTrue(decoders.single().isReallyPlaying)
            assertEquals(.08f, decoders.single().rightVolume)
            window.bind(null)
            assertEquals(ShadowMediaPlayer.State.END, decoders.single().state)
        } finally {
            window.onSurfaceTextureDestroyed(to)
            player.close()
            from.release()
            to.release()
        }
    }

    @Test fun audioOnlyAndMissingFramesTimeOutButLeavingCancelsTheDeadline() {
        val app = RuntimeEnvironment.getApplication()
        testDocuments()
        var hasVideo = false
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(80000, 5) }
        ShadowMediaPlayer.setCreateListener { _, decoder ->
            ReflectionHelpers.setField(decoder, "videoWidth", if (hasVideo) 640 else 0)
            ReflectionHelpers.setField(decoder, "videoHeight", if (hasVideo) 360 else 0)
        }
        val audioOnly = Uri.parse("content://documents/audio")
        val stalled = Uri.parse("content://documents/stalled")
        val failures = mutableListOf<Uri>()
        val video = VideoPane(app, LoopPlayer(app, { failures.add(it) })) { assertFalse(it) }
        val texture = SurfaceTexture(0)
        val clock = shadowOf(Looper.getMainLooper())
        try {
            video.setSurfaceTexture(texture)
            video.onSurfaceTextureAvailable(texture, 640, 360)
            video.bind(audioOnly)
            clock.idleFor(Duration.ofSeconds(1))
            video.onSurfaceTextureUpdated(texture)
            assertTrue(failures.isEmpty())
            clock.idleFor(Duration.ofSeconds(9))
            assertEquals(listOf(audioOnly), failures)
            hasVideo = true
            video.bind(audioOnly)
            clock.idleFor(Duration.ofSeconds(6))
            video.bind(stalled)
            clock.idleFor(Duration.ofSeconds(5))
            assertEquals(listOf(audioOnly), failures)
            clock.idleFor(Duration.ofSeconds(5))
            assertEquals(listOf(audioOnly, stalled), failures)
            video.bind(stalled)
            video.bind(null)
            clock.idleFor(Duration.ofSeconds(11))
            assertEquals(2, failures.size)
        } finally {
            video.onSurfaceTextureDestroyed(texture)
            texture.release()
        }
    }

    @Test fun radioGainsFollowMixAndLateErrorsDoNotCloseANewStream() {
        val decoders = mutableListOf<ShadowMediaPlayer>()
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(8000, 5) }
        ShadowMediaPlayer.setCreateListener { _, player -> decoders.add(player) }
        val failures = mutableListOf<Uri>()
        val loop = LoopPlayer(RuntimeEnvironment.getApplication(), { failures.add(it) })
        val replacement = Uri.parse("https://example.org/replacement")
        loop.play(Uri.parse("https://example.org/stream"))
        loop.setGain(0.4f)
        loop.play(replacement)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25))
        assertEquals(ShadowMediaPlayer.State.END, decoders.first().state)
        assertTrue(decoders.last().isReallyPlaying)
        assertEquals(0.4f, decoders.last().leftVolume)
        loop.setGain(0f)
        assertEquals(0f, decoders.last().rightVolume)
        decoders.last().invokeErrorListener(MediaPlayer.MEDIA_ERROR_UNKNOWN, 0)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(replacement), failures)
        assertEquals(ShadowMediaPlayer.State.END, decoders.last().state)
    }

    @Test fun missingVideoNotifiesOnlyOnceAndReleasesTheDecoder() {
        testDocuments()
        val uri = Uri.parse("content://documents/missing.mp4")
        val failures = mutableListOf<Uri>()
        val loop = LoopPlayer(RuntimeEnvironment.getApplication(), { failures.add(it) })
        lateinit var decoder: ShadowMediaPlayer
        ShadowMediaPlayer.setCreateListener { _, player -> decoder = player }
        val texture = SurfaceTexture(0)
        val surface = Surface(texture)
        try {
            loop.play(uri, surface)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(uri), failures)
            assertEquals(ShadowMediaPlayer.State.END, decoder.state)
        } finally {
            loop.close()
            surface.release()
            texture.release()
        }
    }
}

internal fun videoIntent(name: String): Intent {
    val uri = Uri.parse("content://dev.lethewind.picodrop.files/items/$name?displayName=$name")
    return Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, "video/mp4")
        clipData = ClipData.newRawUri(name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

internal fun testDocuments(io: CoroutineDispatcher = Dispatchers.Main.immediate): LocalDocuments {
    val app = RuntimeEnvironment.getApplication()
    for (host in listOf("documents", "dev.lethewind.picodrop.files")) {
        val provider = ClipProvider()
        provider.attachInfo(app, ProviderInfo().apply { authority = host })
        ShadowContentResolver.registerProviderInternal(host, provider)
    }
    return LocalDocuments(app.contentResolver, io)
}

private class ClipProvider : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = when (uri.lastPathSegment?.substringAfterLast('.')) {
        "webp" -> "image/webp"
        "webm" -> "video/webm"
        "bin" -> "application/octet-stream"
        "denied" -> throw SecurityException()
        else -> "video/mp4"
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (uri.lastPathSegment == "blocked.mp4") throw SecurityException()
        // Robolectric's native ImageDecoder supports streams but has no Android FD binding.
        if (getType(uri) == "image/webp" || uri.lastPathSegment == "missing.mp4") throw FileNotFoundException()
        val pipe = ParcelFileDescriptor.createPipe()
        pipe[1].close()
        return pipe[0]
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor =
        MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(uri.lastPathSegment)) }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?,
        selectionArgs: Array<out String>?) = 0
}
