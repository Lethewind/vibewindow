package dev.lethewind.vibewindow

import android.app.Application
import android.os.Bundle
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.viewinterop.AndroidView
import com.pico.spatial.ui.foundation.dsl.launch
import com.pico.spatial.ui.platform.stub.SpatialLaunchActivity
import dev.lethewind.vibewindow.audio.sceneMix

class SpatialApp : Application() {
    private val compact = mutableStateOf(false)
    internal val session by lazy {
        WindowSession(this, ::sceneMix, compactChanged = { compact.value = it })
    }

    override fun onCreate() {
        super.onCreate()
        launch {
            portalWindows(session.playback, compact = { compact.value }) { modifier, action ->
                AndroidView(
                    factory = { VibeWindow(it, action, session) },
                    modifier = modifier
                )
            }
        }
    }
}

class MainActivity : SpatialLaunchActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        receiveVideos((application as SpatialApp).session, savedInstanceState)
    }
}
