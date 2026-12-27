package dev.lethewind.vibewindow

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner

/** Deliver cold and singleTop launches to the same session, even before a spatial view attaches. */
internal fun ComponentActivity.receiveVideos(session: WindowSession, savedState: Bundle?) {
    fun receive(intent: Intent) {
        if (intent.action != Intent.ACTION_VIEW ||
            intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0) return
        val uri = intent.data ?: return
        val type = intent.type?.lowercase() ?: return
        if (!type.startsWith("video/") || !LocalMedia.validUri(uri) || uri.userInfo != null) return
        session.importMedia(Scene.VIDEO, uri, sharedVideoType = type)
    }
    addOnNewIntentListener(::receive)
    if (savedState == null) intent?.let(::receive)
}

internal class LocalMediaDocument : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

/** The launcher and Back callback belong to the current window or stage, never the application. */
internal class WindowBindings(
    private val view: View,
    private val stageOwner: ComponentActivity?,
    private val active: (Boolean) -> Unit,
    private val selected: (Scene, Uri) -> Unit,
    private val back: () -> Boolean,
    private val escape: (KeyEvent) -> Boolean
) : DefaultLifecycleObserver {
    private var owner: LifecycleOwner? = null
    private var videoPicker: ActivityResultLauncher<Array<String>>? = null
    private var photoPicker: ActivityResultLauncher<Array<String>>? = null
    private var activity: ComponentActivity? = null
    private var unbindKeys: (() -> Unit)? = null

    private val callback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            if (back()) return
            isEnabled = false
            try {
                activity?.onBackPressedDispatcher?.onBackPressed()
            } finally {
                isEnabled = true
            }
        }
    }

    fun bind() {
        val treeOwner = view.findViewTreeLifecycleOwner()
        val host = stageOwner ?: generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<ComponentActivity>().firstOrNull() ?: treeOwner as? ComponentActivity
        activity = host
        owner = stageOwner ?: treeOwner ?: host
        videoPicker = host?.activityResultRegistry?.register("window-video", LocalMediaDocument()) {
            if (it != null) selected(Scene.VIDEO, it)
        }
        photoPicker = host?.activityResultRegistry?.register("window-photo", LocalMediaDocument()) {
            if (it != null) selected(Scene.PHOTO, it)
        }
        host?.onBackPressedDispatcher?.addCallback(callback)
        host?.window?.let(::bindKeys)
        owner?.lifecycle?.addObserver(this) ?: active(true)
    }

    // Intercept Escape before the spatial focus manager can move out of the AndroidView.
    private fun bindKeys(window: Window) {
        val original = window.callback ?: return
        val keys = object : Window.Callback by original {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean =
                escape(event) || original.dispatchKeyEvent(event)
        }
        window.callback = keys
        unbindKeys = { if (window.callback === keys) window.callback = original }
    }

    fun unbind() {
        active(false)
        unbindKeys?.invoke()
        unbindKeys = null
        owner?.lifecycle?.removeObserver(this)
        owner = null
        callback.remove()
        activity = null
        videoPicker?.unregister()
        videoPicker = null
        photoPicker?.unregister()
        photoPicker = null
    }

    override fun onResume(owner: LifecycleOwner) {
        callback.isEnabled = true
        active(true)
    }

    override fun onPause(owner: LifecycleOwner) {
        callback.isEnabled = false
        // A visible split-screen neighbor may receive input while this pane stays STARTED.
        if (activity?.isInMultiWindowMode != true) active(false)
    }

    override fun onStop(owner: LifecycleOwner) {
        active(false)
    }

    fun pick(scene: Scene): Boolean {
        val video = scene == Scene.VIDEO
        val launcher = (if (video) videoPicker else photoPicker) ?: return false
        return try {
            launcher.launch(if (video) LocalMedia.videoTypes else LocalMedia.photoTypes)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}
