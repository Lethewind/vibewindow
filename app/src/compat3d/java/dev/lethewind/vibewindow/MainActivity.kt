package dev.lethewind.vibewindow

import android.os.Bundle
import android.view.WindowInsets
import android.view.WindowInsetsController
import androidx.activity.ComponentActivity
import dev.lethewind.vibewindow.audio.sceneMix

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val session = WindowSession(applicationContext, ::sceneMix)
        setContentView(VibeWindow(this, session = session))
        receiveVideos(session, savedInstanceState)
        window.insetsController?.apply {
            systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsets.Type.systemBars())
        }
    }
}
