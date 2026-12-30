package dev.lethewind.vibewindow

import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.pico.spatial.core.ecs.AnchorComponent
import com.pico.spatial.core.ecs.AttachmentPanelComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.anchor.AnchorTarget
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.foundation.annotation.ExperimentalSpatialUIApi
import com.pico.spatial.ui.foundation.content.AttachmentPanelStyle
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.dsl.DefaultWindowContainer
import com.pico.spatial.ui.foundation.dsl.Immersion
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope
import com.pico.spatial.ui.foundation.dsl.Stage
import com.pico.spatial.ui.platform.Material
import com.pico.spatial.ui.platform.MaterialHighlight
import com.pico.spatial.ui.platform.containers.OpenStageResult
import com.pico.spatial.ui.platform.containers.StageStyle
import com.pico.spatial.ui.platform.containers.closeStage
import com.pico.spatial.ui.platform.containers.openStage
import dev.lethewind.vibewindow.audio.PicoBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

private const val MIXED = "vibe_mixed"
private const val PANEL = "vibe_landscape"

internal fun SpatialAppScope.portalWindows(
    playback: WindowPlayback,
    compact: () -> Boolean,
    content: @Composable (Modifier, StageAction) -> Unit
) {
    var showingStage by mutableStateOf(false)
    DefaultWindowContainer {
        if (!showingStage) {
            content(portalWindowModifier(compact()), rememberEnterAction(playback))
        }
    }
    Stage(id = MIXED, immersion = Immersion(default = 0, min = 0, max = 100)) {
        DisposableEffect(Unit) {
            showingStage = true
            onDispose { showingStage = false }
        }
        val context = LocalContext.current
        // The attachment itself can receive a presentation context without an Activity.
        val owner = LocalActivity.current as? ComponentActivity
        val transition = remember { PortalTransition(playback::beginHandoff) }
        val exit = remember(owner) { StageAction(inPortal = true, owner = owner, perform = transition::exit) }
        if (owner != null) BackHandler(onBack = transition::exit)
        when (transition.phase) {
            PortalTransition.Phase.PANEL -> PortalPanel(playback::pushPose, onPlace = playback::placeWindow, onFailure = {
                if (transition.panelFailed()) {
                    Toast.makeText(context, "透视面板暂不可用", Toast.LENGTH_SHORT).show()
                }
            }) {
                content(if (compact()) Modifier.size(540.dp, 360.dp) else Modifier.size(1280.dp, 800.dp), exit)
            }
            PortalTransition.Phase.CLOSING -> LaunchedEffect(Unit) {
                // Commit removal of the attachment before the SDK destroys its Activity.
                yield()
                transition.closeOrRecover { closeStage() }
            }
            PortalTransition.Phase.RECOVERY -> {
                // Use the stage host directly. Retrying a failed attachment here can loop forever.
                LaunchedEffect(Unit) {
                    Toast.makeText(context, "请点返回窗口或按返回键重试", Toast.LENGTH_SHORT).show()
                }
                content(Modifier.fillMaxSize(), exit)
            }
        }
    }
}

@Composable
private fun rememberEnterAction(playback: WindowPlayback): StageAction {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val owner = LocalActivity.current as? ComponentActivity
    return remember(context, owner) {
        var busy = false
        StageAction(inPortal = false, owner = owner) {
            if (!busy) scope.launch {
                busy = true
                playback.beginHandoff()
                try {
                    if (context.openStage(MIXED, StageStyle.Mixed) != OpenStageResult.Allowed) {
                        playback.cancelHandoff()
                        Toast.makeText(context, "透视空间暂不可用", Toast.LENGTH_SHORT).show()
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    playback.cancelHandoff()
                    Toast.makeText(context, "暂时无法切换空间", Toast.LENGTH_SHORT).show()
                } finally {
                    busy = false
                }
            }
        }
    }
}

private val Entity.transform get() = checkNotNull(components[TransformComponent::class.java])

@OptIn(ExperimentalSpatialUIApi::class)
@Composable
private fun PortalPanel(
    onPose: (ByteBuffer) -> Unit,
    onPlace: (Float, Float, Float) -> Unit,
    onFailure: () -> Unit,
    window: @Composable () -> Unit
) {
    val root = remember { Entity() }
    val camera = remember { Entity() }
    val anchor = remember { Entity() }
    var panelEntity by remember { mutableStateOf<Entity?>(null) }
    var placed by remember { mutableStateOf(false) }
    DisposableEffect(root) {
        onDispose { if (root.valid) root.destroy() }
    }
    SpatialView(
        modifier = Modifier.fillMaxSize(),
        attachments = {
            AttachmentPanel(
                PANEL,
                style = AttachmentPanelStyle(
                    backgroundMaterial = Material.None,
                    highlight = MaterialHighlight.Hidden
                ),
                alignment = AttachmentPanelComponent.Alignment.CENTER
            ) { window() }
        },
        initial = { content, panels ->
            try {
                val panel = checkNotNull(panels.entity(PANEL))
                root.addChild(camera)
                camera.components.set(AnchorComponent(AnchorTarget.createCameraTarget()))
                root.addChild(anchor)
                anchor.transform.position = Vector3(0f, 1.5f, 0f)
                anchor.addChild(panel)
                panelEntity = panel
                panel.transform.position = Vector3(0f, 0f, -1.85f)
                content.addEntity(root)
                placed = true
            } catch (_: RuntimeException) {
                onFailure()
            }
        }
    )
    // Sample once after tracking starts. The portal then stays in the room as the head turns.
    LaunchedEffect(placed) {
        if (!placed) return@LaunchedEffect
        val aligned = awaitPortalPose { elapsed ->
            alignPortal(root, camera, anchor, elapsed)
        }
        if (!aligned) {
            onFailure()
            return@LaunchedEffect
        }
        val pose = PortalPose(onPose)
        val identity = Quat()
        try {
            while (true) {
                withFrameNanos { }
                try {
                    if (!root.valid || !anchor.valid || !camera.valid) break
                    if (!camera.enabledInHierarchy) continue
                    // Both entities are direct children of the same world root.
                    val fixed = anchor.transform
                    // The panel is a child of the anchor, so this is already anchor-relative.
                    panelEntity?.takeIf { it.valid }?.transform?.position?.let {
                        onPlace(it.x, it.y, it.z)
                    }
                    pose.publish(
                        System.nanoTime(), root.convertPositionFrom(Vector3.ZERO, camera),
                        camera.convertRotationTo(identity, root), fixed.position, fixed.quaternion
                    )
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: IllegalStateException) {
                    // Tracking can drop for a frame. The native queue bounds prediction.
                }
            }
        } finally {
            pose.recenter(System.nanoTime())
            onPlace(0f, 0f, -1f) // back to the default direction with the flat window
        }
    }
}

internal class PortalPose(private val send: (ByteBuffer) -> Unit) {
    private val packet = ByteBuffer.allocateDirect(PicoBridge.POSE_BYTES).order(ByteOrder.nativeOrder())

    // Entity and audio both use metres, +X right, +Y up, -Z forward and Hamilton xyzw.
    // p = R(anchor)^T (pCamera - pAnchor), q = conjugate(qAnchor) * qCamera.
    // The engine applies the inverse of this head-to-anchor rotation to the source rays.
    fun publish(timeNs: Long, eye: Vector3, head: Quat, origin: Vector3, anchor: Quat) {
        val inverse = anchor.conjugate()
        val position = inverse.rotateVector(eye - origin)
        val orientation = inverse * head
        packet.clear()
        packet.putLong(timeNs).putFloat(position.x).putFloat(position.y).putFloat(position.z)
        packet.putFloat(orientation.x).putFloat(orientation.y).putFloat(orientation.z).putFloat(orientation.w)
        packet.flip()
        send(packet)
    }

    fun recenter(timeNs: Long) {
        // Two stationary samples stop extrapolation when the flat window takes over.
        val identity = Quat()
        publish(timeNs - 1, Vector3.ZERO, identity, Vector3.ZERO, identity)
        publish(timeNs, Vector3.ZERO, identity, Vector3.ZERO, identity)
    }
}

internal suspend fun awaitPortalPose(
    frameNanos: suspend () -> Long = { withFrameNanos { it } },
    align: (Long) -> Boolean
): Boolean {
    val start = frameNanos()
    frameNanos()
    while (true) {
        val elapsed = frameNanos() - start
        if (elapsed > 2_000_000_000L) return false
        try {
            if (align(elapsed)) return true
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: IllegalStateException) {
            // The camera anchor can be present before its transform is ready.
        }
    }
}

private fun alignPortal(root: Entity, camera: Entity, anchor: Entity, elapsedNanos: Long): Boolean {
    if (!root.valid || !camera.valid || !anchor.valid || !camera.enabledInHierarchy) return false
    val eye = root.convertPositionFrom(Vector3.ZERO, camera)
    val front = camera.convertRotationTo(Quat(), root).rotateVector(Vector3(0f, 0f, -1f))
    if (!eye.x.isFinite() || !eye.y.isFinite() || !eye.z.isFinite() ||
        !front.x.isFinite() || !front.z.isFinite() || hypot(front.x, front.z) <= 0.001f) return false
    // A tracking origin at eye level can legitimately report identity. Give startup poses time to settle.
    if (elapsedNanos < 1_000_000_000L && eye.x == 0f && eye.y == 0f && eye.z == 0f &&
        front.x == 0f && front.z == -1f) return false
    val halfYaw = atan2(-front.x, -front.z) * 0.5f
    anchor.transform.position = eye
    anchor.transform.quaternion = Quat(0f, sin(halfYaw), 0f, cos(halfYaw))
    return true
}

internal class PortalTransition(private val beforeClose: () -> Unit = {}) {
    enum class Phase { PANEL, CLOSING, RECOVERY }

    var phase by mutableStateOf(Phase.PANEL)
        private set

    fun panelFailed(): Boolean {
        if (phase != Phase.PANEL) return false
        exit()
        return true
    }

    fun exit() {
        if (phase == Phase.CLOSING) return
        beforeClose()
        phase = Phase.CLOSING
    }

    suspend fun closeOrRecover(close: suspend () -> Unit) {
        if (phase != Phase.CLOSING) return
        try {
            withTimeoutOrNull<Unit>(3_000L) {
                close()
                // Successful stage disposal cancels the enclosing LaunchedEffect.
                awaitCancellation()
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // Keep a user-initiated retry available even when the SDK rejects closure.
        }
        phase = Phase.RECOVERY
    }
}
