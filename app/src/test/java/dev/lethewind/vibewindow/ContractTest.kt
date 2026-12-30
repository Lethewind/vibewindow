package dev.lethewind.vibewindow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.streams.asSequence

/**
 * Pure-JVM contract tests for the shared window model and the flavor isolation
 * boundary. They deliberately avoid UI text, rendering and generated sources.
 */
class ContractTest {

    // ------------------------------------------------------------------
    // FocusState: work/rest durations and timer defaults
    // ------------------------------------------------------------------

    @Test
    fun focusDefaultsUse25MinuteWorkAnd5MinuteBreak() {
        val focus = FocusState()

        assertEquals(25, focus.workMinutes)
        assertEquals(5, focus.breakMinutes)
        assertFalse(focus.resting)
        assertFalse(focus.running)
        assertEquals(0, focus.completed)
        assertEquals(25 * 60, focus.remainingSeconds)
    }

    @Test
    fun focusDurationSecondsFollowsTheActivePhase() {
        val working = FocusState()
        assertEquals(25 * 60, working.durationSeconds)

        val resting = working.copy(resting = true)
        assertEquals(5 * 60, resting.durationSeconds)
    }

    @Test
    fun focusDurationSecondsUsesConfiguredMinutes() {
        val custom = FocusState(workMinutes = 30, breakMinutes = 10)

        assertEquals(30 * 60, custom.durationSeconds)
        assertEquals(10 * 60, custom.copy(resting = true).durationSeconds)
    }

    @Test
    fun focusDurationIsDerivedWhileRemainingSecondsIsIndependentState() {
        val focus = FocusState(resting = true, remainingSeconds = 999)

        assertEquals(5 * 60, focus.durationSeconds)
        assertEquals(999, focus.remainingSeconds)
    }

    @Test
    fun focusCopyDoesNotMutateTheOriginal() {
        val original = FocusState()
        val started = original.copy(running = true, completed = 1)

        assertTrue(started.running)
        assertEquals(1, started.completed)
        assertFalse(original.running)
        assertEquals(0, original.completed)
        assertEquals(25 * 60, original.remainingSeconds)
    }

    // ------------------------------------------------------------------
    // WindowState: offline defaults of the shared baseline
    // ------------------------------------------------------------------

    @Test
    fun windowStateDefaultsToOfflineSharedBaseline() {
        val state = WindowState()

        assertEquals(Scene.TOKYO, state.scene)
        assertEquals(FrameStyle.PORTAL, state.frame)
        assertEquals(Placement.SPLIT, state.placement)

        assertEquals(1f, state.brightness, 0f)
        assertEquals(0.85f, state.clockBrightness, 0f)

        assertTrue(state.levels.isEmpty())
        assertFalse(state.muted)
        assertFalse(state.radioOn)
        assertEquals("", state.radioUrl)
        assertFalse(state.hasPreset)

        assertTrue(state.clockVisible)
        assertTrue(state.controlsVisible)
        assertFalse(state.focusVisible)
        assertTrue(state.hour24)

        assertEquals(FocusState(), state.focus)
        assertEquals(0, state.sleepMinutes)
        assertEquals(0, state.sleepRemainingSeconds)
    }

    @Test
    fun windowStateCopyKeepsTheDefaultMixImmutable() {
        val default = WindowState()
        val mixed = default.copy(levels = mapOf(Track.RAIN to 0.5f, Track.FIRE to 0.25f))

        assertEquals(2, mixed.levels.size)
        assertEquals(0.5f, mixed.levels[Track.RAIN]!!, 0f)
        assertTrue(default.levels.isEmpty())
    }

    @Test
    fun windowStateCanSwitchToOnlineRadioWithoutBreakingOtherDefaults() {
        val online = WindowState().copy(radioUrl = "https://example.invalid/stream", radioOn = true)

        assertTrue(online.radioOn)
        assertTrue(online.radioUrl.isNotBlank())
        assertFalse(WindowState().radioOn)
        assertEquals(Scene.TOKYO, online.scene)
    }

    // ------------------------------------------------------------------
    // Catalogs: Track / Scene / Frame / Placement completeness
    // ------------------------------------------------------------------

    @Test
    fun sceneCatalogIsCompleteAndStable() {
        assertEquals(
            setOf("TOKYO", "ALPS", "CABIN", "AURORA", "VIDEO", "PHOTO"),
            Scene.entries.map { it.name }.toSet()
        )
        assertLabelsUnique(Scene.entries.map { it.title })
    }

    @Test
    fun frameCatalogIsCompleteAndStable() {
        assertEquals(
            setOf("PORTAL", "WOOD", "TRAIN", "FROST"),
            FrameStyle.entries.map { it.name }.toSet()
        )
        assertLabelsUnique(FrameStyle.entries.map { it.title })
    }

    @Test
    fun trackCatalogCoversAllSixAmbientSourcesWithUniquePositions() {
        assertEquals(
            setOf("RAIN", "THUNDER", "FIRE", "RAIL", "WIND", "LOFI"),
            Track.entries.map { it.name }.toSet()
        )

        val titles = Track.entries.map { it.title }
        val positions = Track.entries.map { it.position }
        assertLabelsUnique(titles)
        assertLabelsUnique(positions)
        Track.entries.forEach {
            assertNotNull(it.title)
            assertNotNull(it.position)
            assertTrue(it.title.isNotBlank())
            assertTrue(it.position.isNotBlank())
        }
    }

    @Test
    fun placementCatalogIsComplete() {
        assertEquals(
            setOf("LEFT", "SPLIT", "RIGHT"),
            Placement.entries.map { it.name }.toSet()
        )
        assertLabelsUnique(Placement.entries.map { it.title })
    }

    // ------------------------------------------------------------------
    // WindowActions: shared action contract (existing methods must stay)
    // ------------------------------------------------------------------

    @Test
    fun windowActionsDeclareFocusMixAndSceneControls() {
        val declared = WindowActions::class.java.declaredMethods.map { it.name }.toSet()

        assertTrue(
            declared.containsAll(
                listOf(
                    "selectScene", "selectFrame",
                    "setBrightness", "setLevel", "toggleMute",
                    "savePreset", "loadPreset", "resetMix",
                    "setRadio",
                    "showClock", "showFocus",
                    "setPlacement", "setHour24", "setClockDate", "setClockBrightness",
                    "setDurations", "toggleFocus", "resetFocus", "clearFocusDay",
                    "setSleep", "extendSleep", "toggleControls", "toggleCompact",
                    "setControlsPinned", "setFocusChime",
                    "saveSoundPreset", "applySoundPreset", "renameSoundPreset", "deleteSoundPreset",
                    "restoreBuiltInPresets",
                    "toggleCollected", "stepGallery", "setRotation",
                    "previewPeriod", "setCoexist", "setSoundtrackMuted", "setSoundtrackLevel"
                )
            )
        )
    }

    // ------------------------------------------------------------------
    // Isolation boundary: PICO references may only live in the spatial
    // flavor source set and its manifest. Shared main sources, the
    // compat3d flavor and the shared manifest must stay PICO-free.
    // ------------------------------------------------------------------

    @Test
    fun sharedMainKotlinSourcesContainNoPicoReferences() {
        assertNoPicoReferencesInDirectory("main/java")
    }

    @Test
    fun compat3dKotlinSourcesContainNoPicoReferences() {
        assertNoPicoReferencesInDirectory("compat3d/java")
    }

    @Test
    fun sharedMainManifestHasNoPicoMetadataAndDoesNotBindSpatialApp() {
        val manifest = readSourceFile("main/AndroidManifest.xml")

        assertFalse(PICO_REFERENCE.containsMatchIn(manifest))
        assertFalse(manifest.contains("SpatialApp"))
        assertTrue(manifest.contains(".MainActivity"))
    }

    @Test
    fun spatialFlavorKeepsPicoIntegrationAsBoundaryControl() {
        // Reverse control: the scan paths above are real and the PICO
        // integration is allowed (and required) only in this flavor.
        assertDirectoryContainsPicoReference("spatial/java")
        assertTrue(PICO_REFERENCE.containsMatchIn(readSourceFile("spatial/AndroidManifest.xml")))
    }

    @Test
    fun bothNativeLibrariesEmbedThePackagedAcousticTable() {
        val main = sourceRoot().resolve("main")
        val bank = Files.readAllBytes(main.resolve("assets/tables.bin"))
        assertEquals(5_488_640, bank.size)
        for (abi in listOf("arm64-v8a", "x86_64")) {
            val library = Files.readAllBytes(Paths.get(checkNotNull(System.getProperty("pico.nativeLibs")), abi, "libpico.so"))
            val embedded = (0..library.size - bank.size).any { start ->
                library[start] == bank[0] &&
                    java.util.Arrays.equals(library, start, start + bank.size, bank, 0, bank.size)
            }
            assertTrue("Embedded bank mismatch for $abi", embedded)
        }
    }

    private fun assertNoPicoReferencesInDirectory(relativeDir: String) {
        val files = sourceFiles(relativeDir)
        assertTrue("Expected Java or Kotlin sources under $relativeDir", files.isNotEmpty())
        files.forEach { file ->
            val text = Files.readString(file)
            assertFalse(
                "PICO hard reference found in shared source: $file",
                PICO_REFERENCE.containsMatchIn(text)
            )
        }
    }

    private fun assertDirectoryContainsPicoReference(relativeDir: String) {
        val files = sourceFiles(relativeDir)
        assertTrue("Expected Java or Kotlin sources under $relativeDir", files.isNotEmpty())
        val hasReference = files.any { PICO_REFERENCE.containsMatchIn(Files.readString(it)) }
        assertTrue("Expected PICO integration in $relativeDir", hasReference)
    }

    private fun sourceFiles(relativeDir: String): List<Path> {
        val root = sourceRoot().resolve(relativeDir)
        assertTrue("Source directory missing: $root", Files.isDirectory(root))
        return Files.walk(root).use { stream ->
            stream.asSequence()
                .filter { Files.isRegularFile(it) && it.fileName.toString().matches(SOURCE_FILE) }
                .toList()
        }
    }

    private fun readSourceFile(relativeFile: String): String {
        val file = sourceRoot().resolve(relativeFile)
        assertTrue("Source file missing: $file", Files.isRegularFile(file))
        return Files.readString(file)
    }

    /**
     * The Gradle test worker runs with app/ as its working directory, but the
     * lookup also tolerates running from the repository root. Only fixed
     * source directories are inspected; build output is never walked.
     */
    private fun sourceRoot(): Path {
        var dir: Path? = Paths.get(System.getProperty("user.dir"))
        while (dir != null) {
            val underApp = dir.resolve("app/src")
            if (Files.isDirectory(underApp)) return underApp
            val direct = dir.resolve("src")
            if (Files.isDirectory(direct) && Files.isDirectory(direct.resolve("main"))) {
                return direct
            }
            dir = dir.parent
        }
        error("Could not locate app/src from user.dir=${System.getProperty("user.dir")}")
    }

    private fun assertLabelsUnique(labels: List<String>) {
        labels.forEach { assertTrue(it.isNotBlank()) }
        assertEquals("Labels must be unique", labels.size, labels.toSet().size)
    }

    private companion object {
        val SOURCE_FILE = Regex(""".*\.(kt|java)""")
        val PICO_REFERENCE = Regex("""com\.pico|pico\.spatial""", RegexOption.IGNORE_CASE)
    }
}
