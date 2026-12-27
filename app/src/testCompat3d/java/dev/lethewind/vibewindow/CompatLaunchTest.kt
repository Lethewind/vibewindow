package dev.lethewind.vibewindow

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.descendants
import dev.lethewind.vibewindow.audio.PicoTestRunner
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

@RunWith(PicoTestRunner::class)
@Config(sdk = [32], qualifiers = "zh-rCN-w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CompatLaunchTest {
    private fun render(host: Activity, name: String): IntArray {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        val root = host.findViewById<View>(android.R.id.content)
        assertEquals(1280, root.width)
        assertEquals(800, root.height)
        val image = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(image))
        val file = File(System.getProperty("vibe.visualDir"), "$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().buffered().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return IntArray(root.width * root.height).also {
            image.getPixels(it, 0, root.width, 0, 0, root.width, root.height)
        }
    }

    @Test fun minimumApiRendersTheSameGlassFramesAndScenery() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val host = controller.get()
            val root = host.findViewById<ViewGroup>(android.R.id.content)
            fun click(label: String) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
                root.descendants.first { it.isShown && it.contentDescription == label }.performClick()
            }
            click("场景")
            click("极光星空")
            click("混音")
            val busy = render(host, "compat3d-mixer")
            assertTrue((busy.indices step 97).mapTo(mutableSetOf()) { busy[it] }.size > 1_000)
            click("小组件")
            click("专注组件")
            click("一键纯净")
            val pure = render(host, "compat3d-pure")
            assertEquals("The rounded corner is not clear", busy.first(), pure.first())
            assertEquals(255, pure[640 + 400 * 1280] ushr 24)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun launcherDisplaysColdAndWarmVideoSharesInTheSameWindow() {
        testDocuments()
        Robolectric.buildActivity(MainActivity::class.java, videoIntent("cold.mp4")).setup().use { controller ->
            val root = controller.get().findViewById<ViewGroup>(android.R.id.content)
            root.descendants.first { it.contentDescription == "场景" }.performClick()
            fun awaitVideo(name: String) {
                val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
                while (root.descendants.filterIsInstance<TextView>().none { it.isShown && it.text == name }) {
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
                    check(System.nanoTime() < deadline) { "Video did not appear: $name" }
                    Thread.sleep(10)
                }
                assertEquals(1, root.descendants.count { it is VideoPane })
            }
            awaitVideo("cold.mp4")
            controller.newIntent(videoIntent("warm.mp4"))
            awaitVideo("warm.mp4")
        }
    }

    @Test fun launcherOpensAtMinimumApiAndSurvivesBackgrounding() {
        assertEquals(32, Build.VERSION.SDK_INT)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val host = controller.get()
            assertEquals("dev.lethewind.vibewindow.compat3d", host.packageName)
            val root = host.findViewById<ViewGroup>(android.R.id.content)
            val window = root.descendants.filterIsInstance<VibeWindow>().single()
            assertTrue(window.keepScreenOn)
            controller.pause()
            assertFalse(window.keepScreenOn)
            controller.resume()
            assertTrue(window.keepScreenOn)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
