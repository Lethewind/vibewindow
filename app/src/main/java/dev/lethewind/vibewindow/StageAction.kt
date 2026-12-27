package dev.lethewind.vibewindow

import androidx.activity.ComponentActivity

internal class StageAction(inPortal: Boolean, val owner: ComponentActivity? = null, val perform: () -> Unit) {
    val title = if (inPortal) "返回窗口" else "进入透视"
}
