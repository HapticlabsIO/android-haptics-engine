package io.hapticlabs.engine.vendorprobe

import android.app.Activity
import android.app.Instrumentation
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.WindowManager

/**
 * A screen that makes the tests the app in the foreground, as some Android builds are said to drop
 * what the vendor engine is asked to play from the background. See [showProbeActivity].
 */
class ProbeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
    }
}

/** @return What [command] prints, run as the shell, which may read and do what apps may not */
internal fun Instrumentation.shell(command: String): String =
    ParcelFileDescriptor.AutoCloseInputStream(uiAutomation.executeShellCommand(command))
        .bufferedReader()
        .use { it.readText() }

/**
 * Shows [ProbeActivity] on a screen that is on and unlocked. As the shell, which may, as some
 * Android builds keep apps from showing a screen from the background, tests included.
 *
 * @return What the shell said to that
 */
internal fun Instrumentation.showProbeActivity(): String {
    shell("input keyevent KEYCODE_WAKEUP")
    shell("wm dismiss-keyguard")
    return shell("am start -W -n ${targetContext.packageName}/${ProbeActivity::class.java.name}").trim()
}
