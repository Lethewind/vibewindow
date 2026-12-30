package dev.lethewind.vibewindow

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.descendants
import dev.lethewind.vibewindow.audio.Soundscape
import dev.lethewind.vibewindow.audio.sceneMix
import dev.lethewind.vibewindow.controls.ControlDeck
import dev.lethewind.vibewindow.scenery.AlpsScenery
import dev.lethewind.vibewindow.scenery.AuroraScenery
import dev.lethewind.vibewindow.scenery.CabinScenery
import dev.lethewind.vibewindow.scenery.TokyoScenery
import dev.lethewind.vibewindow.widgets.WidgetLayer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration
import java.time.LocalTime
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/** Pixel and layout regressions for the frames, the glass, the widgets and the dock. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN-w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CraftTest {
    private val activity = Robolectric.buildActivity(ComponentActivity::class.java)
    private lateinit var window: VibeWindow
    private lateinit var session: WindowSession
    private var width = 1280
    private var height = 800

    private object Silence : Soundscape {
        override fun setMix(levels: Map<Track, Float>, master: Float, externalLofi: Boolean, soundtrack: Boolean) = Unit
        override fun setActive(active: Boolean, coexist: Boolean) = Unit
        override fun close() = Unit
        override fun chime(resting: Boolean) = Unit
    }

    @Before fun mount() {
        val context = activity.setup().get()
        session = WindowSession(context, ::sceneMix, testDocuments(), localTime = { LocalTime.NOON }) { 0L }
        window = VibeWindow(context, session = session, soundFactory = { _, _ -> Silence })
        context.setContentView(window)
        layout()
    }

    @After fun release() {
        activity.pause().stop().destroy()
    }

    private fun layout(millis: Long = 400) {
        window.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        window.layout(0, 0, width, height)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
        window.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        window.layout(0, 0, width, height)
    }

    private fun pixels(name: String? = null, paint: (Canvas) -> Unit = window::draw): IntArray {
        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        paint(Canvas(image))
        if (name != null) {
            val file = File(System.getProperty("vibe.visualDir"), "$name.png")
            file.parentFile?.mkdirs()
            file.outputStream().buffered().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        return IntArray(width * height).also {
            image.getPixels(it, 0, width, 0, 0, width, height)
            image.recycle()
        }
    }

    private fun click(label: String) {
        layout()
        val target = window.descendants.first {
            it.isShown && (it.contentDescription == label || (it as? TextView)?.text?.toString() == label)
        }
        assertTrue(target.performClick())
        layout()
    }

    private fun place(view: View) = Rect(0, 0, view.width, view.height).also { window.offsetDescendantRectToMyCoords(view, it) }

    @Test fun opaqueFramesHideEveryPixelOfSceneryUpToTheirInnerEdge() {
        session.showClock(false)
        session.toggleControls()
        val frame = window.descendants.filterIsInstance<WindowFrame>().single()
        for ((w, h) in listOf(1280 to 800, 720 to 480, 800 to 1180)) {
            width = w
            height = h
            for (style in FrameStyle.entries) {
                val shots = listOf(Scene.ALPS, Scene.AURORA).map {
                    session.selectScene(it)
                    assertEquals(it.defaultFrame, frame.style)
                    // Compare the same rim across different photographs after each recommendation.
                    session.selectFrame(style)
                    layout()
                    assertEquals(style, frame.style)
                    pixels()
                }
                for (corner in intArrayOf(0, w - 1, w * (h - 1), w * h - 1)) {
                    for (shot in shots) assertEquals("$style leaks at a corner of $w x $h", 0, shot[corner])
                }
                if (style != FrameStyle.WOOD && style != FrameStyle.TRAIN) continue
                val rim = if (style == FrameStyle.WOOD) 15 else 11
                for (y in 0 until h) for (x in 0 until w) {
                    if (min(min(x, y), min(w - 1 - x, h - 1 - y)) >= rim) continue
                    val i = y * w + x
                    if (shots[0][i] != shots[1][i]) fail("$style $w x $h shows scenery at $x, $y")
                }
                // And the view begins right behind it, without a gap.
                val inside = (h / 2) * w + rim + 6
                assertNotEquals("$style $w x $h has a gap", shots[0][inside], shots[1][inside])
            }
        }
    }

    @Test fun innerShadowsFallOffWithoutVisibleSteps() {
        for (style in FrameStyle.entries) {
            val frame = WindowFrame(activity.get()).apply { this.style = style }
            frame.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            frame.layout(0, 0, width, height)
            val shot = pixels { it.drawColor(Color.WHITE); frame.draw(it) }
            val start = frame.rimWidth.toInt() + 4
            for (x in start until start + 40) {
                val a = Color.red(shot[height / 2 * width + x])
                val b = Color.red(shot[height / 2 * width + x + 1])
                assertTrue("$style steps by ${abs(a - b)} at $x", abs(a - b) <= 14)
            }
        }
    }

    @Test fun auroraHasNoVerticalSeams() {
        val scenery = AuroraScenery(activity.get().assets)
        for (time in listOf(0f, 7f, 23f, 61f, 140f, 377f)) {
            val shot = pixels(if (time == 61f) "aurora-later" else null) { scenery.draw(it, width, height, time) }
            // A mesh folding over itself shows as one column whose whole height jumps at once.
            for (x in 1 until width) {
                var jump = 0
                for (y in 20 until 260) {
                    val a = shot[y * width + x - 1]
                    val b = shot[y * width + x]
                    jump += abs(Color.green(a) - Color.green(b))
                }
                assertTrue("Seam at $x after $time s: ${jump / 240}", jump / 240 < 14)
            }
        }
    }

    @Test fun sceneriesFillEveryPixelAtUnusualProportionsAndLateTimes() {
        for ((w, h) in listOf(1280 to 800, 720 to 480, 1600 to 500, 600 to 1100)) {
            width = w
            height = h
            for (scenery in sceneries()) {
                for (time in floatArrayOf(0f, 95f, 4_000f)) {
                    val shot = pixels { scenery.draw(it, w, h, time) }
                    assertTrue("${scenery.javaClass.simpleName} leaves holes at $w x $h, $time s",
                        shot.all { it ushr 24 == 255 })
                }
            }
        }
    }

    private fun sceneries() = activity.get().assets.let {
        listOf(TokyoScenery(it), AlpsScenery(it), CabinScenery(it), AuroraScenery(it))
    }

    private val photographs = listOf("tokyo_rain", "alps_train", "nordic_cabin", "aurora_lake")

    private fun luma(color: Int) = .299f * Color.red(color) + .587f * Color.green(color) + .114f * Color.blue(color)

    @Test fun everySceneryIsItsPhotographCroppedFromTheCentreWithoutDistortion() {
        for ((w, h) in listOf(1280 to 800, 1600 to 500, 600 to 1100)) {
            width = w
            height = h
            sceneries().zip(photographs).forEach { (scenery, file) ->
                val photo = activity.get().assets.open("scenery/$file.webp").use { BitmapFactory.decodeStream(it) }
                assertEquals(1920, photo.width)
                assertEquals(1080, photo.height)
                // The moving mountain keeps a small reserve beyond the edges of the window.
                val scale = max(w / 1920f, h / 1080f) * if (scenery is AlpsScenery) 1.025f else 1f
                val expected = pixels {
                    it.translate((w - 1920 * scale) / 2, (h - 1080 * scale) / 2)
                    it.scale(scale, scale)
                    it.drawBitmap(photo, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
                }
                for (time in floatArrayOf(0f, 14f, 333f)) {
                    val shot = pixels { scenery.draw(it, w, h, time) }
                    // Compare 10 px tiles: rain and snow may pass, the picture has to stay.
                    val a = mutableListOf<Float>()
                    val b = mutableListOf<Float>()
                    for (y in 0 until h - 9 step 10) for (x in 0 until w - 9 step 10) {
                        var p = 0f
                        var q = 0f
                        for (dy in 0..9) for (dx in 0..9) {
                            p += luma(shot[(y + dy) * w + x + dx])
                            q += luma(expected[(y + dy) * w + x + dx])
                        }
                        a += p / 100
                        b += q / 100
                    }
                    val ma = a.average()
                    val mb = b.average()
                    val covariance = a.indices.sumOf { (a[it] - ma) * (b[it] - mb) }
                    val match = covariance / sqrt(a.sumOf { (it - ma).pow(2) } * b.sumOf { (it - mb).pow(2) })
                    println("$file $w x $h at $time s: match $match, exposure ${ma / mb}")
                    assertTrue("$file $w x $h at $time s only matches by $match", match > .955)
                    assertTrue("$file is exposed ${ma / mb} times", ma / mb in .97..1.3)
                }
            }
        }
    }

    @Test fun photographsCarryNoMetadata() {
        for (file in photographs) {
            val bytes = activity.get().assets.open("scenery/$file.webp").use { it.readBytes() }
            var at = 12
            while (at + 8 <= bytes.size) {
                val name = String(bytes, at, 4, Charsets.US_ASCII)
                val size = (0..3).sumOf { (bytes[at + 4 + it].toInt() and 255) shl (8 * it) }
                assertTrue("$file contains a $name chunk", name == "VP8 " || name == "VP8X" || name == "ALPH")
                at += 8 + size + size % 2
            }
            assertTrue("$file is ${bytes.size} bytes", bytes.size in 150_000..700_000)
        }
    }

    @Test fun theSnowbankLeansPastTheDistantRange() {
        val scenery = AlpsScenery(activity.get().assets)
        val rest = pixels { scenery.draw(it, width, height, 0f) }
        val swayed = pixels { scenery.draw(it, width, height, AlpsScenery.PERIOD / 4) }
        fun shift(left: Int, top: Int, right: Int, bottom: Int) = (-4..16).minBy { d ->
            (top until bottom).sumOf { y -> (left until right).sumOf { x ->
                abs(luma(rest[y * width + x]) - luma(swayed[y * width + x + d])).toDouble()
            } }
        }
        val summit = shift(400, 120, 560, 240)
        val bank = shift(180, 640, 420, 780)
        println("Parallax: summit $summit px, snowbank $bank px")
        assertTrue("summit $summit, snowbank $bank", summit in 0..2 && bank in 6..12)
    }

    @Test fun localPhotoCropsFromTheCentreAndReturnsToTheSamePixelsAtTheLoopSeam() {
        width = 320
        height = 240
        val photo = activity.get().assets.open("scenery/alps_train.webp").use { BitmapFactory.decodeStream(it) }
        val local = LocalPhoto(photo)
        fun frame(time: Float) = pixels { local.draw(it, width, height, time) }
        val start = frame(0f)
        val middle = frame(30f)
        assertArrayEquals(start, frame(60f))
        assertArrayEquals(frame(59.99f), frame(.01f))
        assertTrue(start.indices.count { start[it] != middle[it] } > width * height / 2)
        assertTrue(start.all { Color.alpha(it) == 255 })
        val crop = pixels { canvas ->
            val left = (photo.width - photo.height * width / height) / 2
            canvas.drawBitmap(photo, Rect(left, 0, photo.width - left, photo.height),
                Rect(0, 0, width, height), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        val error = start.indices.sumOf { abs(Color.green(start[it]) - Color.green(crop[it])) }
        assertTrue(error.toDouble() / start.size < 1.0)
        photo.recycle()
    }

    @Test fun controlsStayNeutralAndLeaveColourToThePhotograph() {
        session.showFocus(true)
        session.toggleFocus()
        session.setSleep(30)
        for (tab in listOf("场景", "混音", "小组件", "睡眠")) {
            click(tab)
            val shot = pixels()
            val deck = window.descendants.filterIsInstance<ControlDeck>().single()
            val panes = window.descendants.filter { it.isShown && it.background is Glass }.map(::place).toList()
            assertTrue(panes.size >= 4)
            // Ten pixels in, a pane is clear of the scenery around its rounded corners.
            for (pane in panes) for (y in pane.top + 10 until pane.bottom - 10) for (x in pane.left + 10 until pane.right - 10) {
                val c = shot[y * width + x]
                // Lit strokes only. The darker body of the glass may take the colour of the scenery.
                if (luma(c) < 150) continue
                val spread = maxOf(Color.red(c), Color.green(c), Color.blue(c)) -
                    minOf(Color.red(c), Color.green(c), Color.blue(c))
                assertTrue("$tab: ${Integer.toHexString(c)} at $x, $y", spread < 64 && Color.green(c) <= Color.red(c) + 14)
            }
            assertTrue(deck.isShown)
        }
    }

    @Test fun mixerNeverClipsLabelsAndEveryTargetIsLargeEnough() {
        for ((w, h) in listOf(1280 to 800, 720 to 480)) {
            width = w
            height = h
            layout()
            for (tab in listOf("场景", "混音", "小组件", "睡眠")) {
                click(tab)
                val deck = window.descendants.filterIsInstance<ControlDeck>().single()
                val targets = deck.descendants.filter { it.isShown && (it is Button || it is SeekBar) }.toList()
                for (target in targets) {
                    assertTrue("$tab: ${target.contentDescription} is ${target.width} x ${target.height}",
                        target.width >= 56 && target.height >= 56)
                }
                val rects = targets.map(::place)
                val dock = deck.descendants.filterIsInstance<HorizontalScrollView>().single().descendants.toSet()
                for (i in rects.indices) for (j in 0 until i) {
                    if ((targets[i] in dock) == (targets[j] in dock))
                        assertFalse("$tab: ${targets[i].contentDescription} overlaps ${targets[j].contentDescription}",
                        Rect.intersects(rects[i], rects[j]))
                }
                for (text in deck.descendants.filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }) {
                    val lines = text.layout ?: continue
                    assertEquals("$tab wraps ${text.text}", 1, lines.lineCount)
                    assertEquals("$tab ellipsizes ${text.text}", 0, lines.getEllipsisCount(0))
                    val room = text.width - text.compoundPaddingLeft - text.compoundPaddingRight
                    assertTrue("$tab clips ${text.text}", lines.getLineWidth(0) <= room + 1f)
                }
            }
            if (w == 720) pixels("compact-timer")
            click("关闭面板")
        }
    }

    @Test fun glassKeepsLabelsReadableOverTheBrightestScenery() {
        session.selectScene(Scene.ALPS)
        session.setSleep(0)
        click("混音")
        val shot = pixels("mixer-alps")
        val caption = window.descendants.filterIsInstance<TextView>().first { it.isShown && it.text == "环绕" }
        val spot = place(caption)
        fun luminance(color: Int): Double {
            fun linear(v: Int) = (v / 255.0).let { if (it <= .03928) it / 12.92 else ((it + .055) / 1.055).pow(2.4) }
            return .2126 * linear(Color.red(color)) + .7152 * linear(Color.green(color)) + .0722 * linear(Color.blue(color))
        }
        val values = (spot.top until spot.bottom).flatMap { y -> (spot.left until spot.right).map { x -> luminance(shot[y * width + x]) } }
        val contrast = (values.max() + .05) / (values.min() + .05)
        assertTrue("Contrast is only $contrast", contrast >= 4.5)
        // The pane still lets the colour of the scenery through.
        val panel = generateSequence<View>(caption) { it.parent as? View }.first { it.background is Glass }
        val edge = place(panel)
        val y = edge.bottom - 8
        // Average the grain away before judging what shines through.
        val tones = (edge.left + 40 until edge.right - 60 step 20).map { x ->
            (0 until 20).map { luma(shot[y * width + x + it]) }.average()
        }
        assertTrue("The glass is opaque: ${tones.min()}..${tones.max()}", tones.max() - tones.min() > 6)
    }

    @Test fun pureViewReducesTheFocusCardToARingAndPassesTouchesThrough() {
        session.showFocus(true)
        session.toggleFocus()
        layout()
        pixels("widgets")
        val layer = window.descendants.filterIsInstance<WidgetLayer>().single()
        val focus = layer.getChildAt(1) as ViewGroup
        val full = focus.width * focus.height
        session.toggleControls()
        for (scene in listOf(Scene.TOKYO, Scene.ALPS)) {
            session.selectScene(scene)
            for (placement in Placement.entries) {
                session.setPlacement(placement)
                layout()
                val clock = place(layer.getChildAt(0))
                val ring = place(focus)
                assertFalse("$placement overlaps", Rect.intersects(clock, ring))
                assertTrue(Rect(0, 0, width, height).contains(ring))
                if (placement == Placement.SPLIT) pixels("pure-${scene.name.lowercase()}")
            }
        }
        assertTrue(focus.width * focus.height < full)
        assertTrue(focus.descendants.none { it.isShown })
        session.toggleControls()
        layout()
        // Start, reset and the bell.
        assertEquals(3, focus.descendants.count { it.isShown })
    }

    @Test fun dimmedClockIsWarmerAndDarker() {
        fun numerals(brightness: Float): Int {
            session.setClockBrightness(brightness)
            layout()
            val shot = pixels()
            val clock = place(window.descendants.filterIsInstance<WidgetLayer>().single().getChildAt(0))
            var best = 0
            // Inside the upper leaf of the first card, clear of the rim, the pins and the housing.
            for (y in clock.top + 20 until clock.top + 40) for (x in clock.left + 14 until clock.left + 52) {
                val c = shot[y * width + x]
                if (Color.red(c) + Color.green(c) + Color.blue(c) > Color.red(best) + Color.green(best) + Color.blue(best)) best = c
            }
            return best
        }
        val day = numerals(1f)
        val night = numerals(.4f)
        assertTrue(Color.red(night) < Color.red(day))
        val warmth = { c: Int -> Color.blue(c).toFloat() / max(1, Color.red(c)) }
        assertTrue(warmth(night) < warmth(day))
    }

    @Test @Config(qualifiers = "zh-rCN-w1280dp-h800dp-land-xhdpi")
    fun everythingScalesWithTheDisplayDensity() {
        width = 2560
        height = 1600
        session.selectScene(Scene.CABIN)
        session.showFocus(true)
        click("混音")
        val shot = pixels("density-2x")
        assertEquals(0, shot[0])
        val fader = window.descendants.filterIsInstance<SeekBar>().first { it.isShown }
        assertTrue(fader.height >= 112)
        val dock = window.descendants.first { it.contentDescription == "一键纯净" }
        assertTrue(place(dock).bottom < height - 32)
    }

    @Test fun clockDateAndHalfDayStayReadableOverDarkAndBrightScenery() {
        fun luminance(color: Int): Double {
            fun linear(v: Int) = (v / 255.0).let { if (it <= .03928) it / 12.92 else ((it + .055) / 1.055).pow(2.4) }
            return .2126 * linear(Color.red(color)) + .7152 * linear(Color.green(color)) + .0722 * linear(Color.blue(color))
        }
        session.setHour24(false)
        session.setClockDate(true)
        for (bare in listOf(false, true)) {
            if (bare) session.toggleControls()
            for (scene in listOf(Scene.TOKYO, Scene.ALPS)) {
                session.selectScene(scene)
                layout()
                val shot = pixels("clock-${scene.name.lowercase()}${if (bare) "-pure" else ""}")
                val clock = place(window.descendants.filterIsInstance<WidgetLayer>().single().getChildAt(0))
                val scale = clock.width() / 232f
                for ((label, area) in mapOf("date" to Rect(76, 77, 156, 92), "half day" to Rect(190, 56, 218, 76))) {
                    val values = (area.top until area.bottom).flatMap { y ->
                        (area.left until area.right).map { x ->
                            luminance(shot[(clock.top + (y * scale).toInt()) * width + clock.left + (x * scale).toInt()])
                        }
                    }.sorted()
                    val contrast = (values.last() + .05) / (values[values.size / 2] + .05)
                    println("clock $label on $scene bare=$bare contrast $contrast")
                    assertTrue("$label on $scene, bare=$bare: $contrast", contrast >= 4.5)
                }
            }
        }
    }

    @Test fun widgetPanelKeepsItsTargetsAndLabelsWhileAnIntervalIsHeld() {
        for ((w, h) in listOf(1280 to 800, 720 to 480)) {
            width = w
            height = h
            session.resetFocus()
            session.setDurations(25, 5)
            click("小组件")
            val button = window.descendants.first { it.contentDescription == "专注 50 分钟，休息 10 分钟" }
            val before = place(button)
            session.toggleFocus()
            assertTrue(button.performClick())
            layout()
            assertTrue(button.isSelected)
            assertTrue(session.state.focus.running)
            assertEquals(25 * 60, session.state.focus.remainingSeconds)
            assertEquals("The layout moved under the ray", before, place(button))
            val deck = window.descendants.filterIsInstance<ControlDeck>().single()
            for (target in deck.descendants.filter { it.isShown && it is Button }) {
                assertTrue("${target.contentDescription}", target.width >= 56 && target.height >= 56)
            }
            for (text in deck.descendants.filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }) {
                val lines = text.layout ?: continue
                assertEquals("Wraps ${text.text}", 1, lines.lineCount)
                assertTrue("Clips ${text.text}",
                    lines.getLineWidth(0) <= text.width - text.compoundPaddingLeft - text.compoundPaddingRight + 1f)
            }
            pixels("widget-panel-$w")
            click("关闭面板")
        }
    }
}
