package io.hapticlabs.engine.video

import android.app.Activity
import android.os.Bundle
import android.view.WindowManager

/** Holds the views under test in a window, which they need to play */
class VideoTestActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
}
