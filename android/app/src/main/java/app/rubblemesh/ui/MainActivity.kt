package app.rubblemesh.ui

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.rubblemesh.RubbleMeshApp
import app.rubblemesh.data.Role
import app.rubblemesh.ui.components.RubbleMeshTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val graph = RubbleMeshApp.graph
        graph.actions.resumeIfNeeded(this)
        if (savedInstanceState == null) handle(intent)
        setContent { RubbleMeshTheme { AppRoot(graph) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    /** "Someone nearby needs help — tap to relay" (auto-relay fallback, SPEC §15.4). */
    private fun handle(intent: Intent?) {
        if (intent?.action != ACTION_START_RELAY) return
        val graph = RubbleMeshApp.graph
        if (graph.settings.role.value == Role.CIVILIAN) graph.actions.startRelay(this)
    }

    companion object {
        const val ACTION_START_RELAY = "app.rubblemesh.START_RELAY"
    }
}

/**
 * Opened by the Quick Settings tile (SPEC §15.2): shows over the lock screen and triggers SOS at once,
 * then shows the normal home screen with the 5-s cancel.
 */
class SosActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showOverLockScreen()
        enableEdgeToEdge()
        val graph = RubbleMeshApp.graph
        if (savedInstanceState == null && graph.settings.role.value != Role.RESCUER) {
            if (graph.settings.role.value == null) graph.settings.setRole(Role.CIVILIAN)
            graph.actions.triggerSos(this)
        }
        setContent { RubbleMeshTheme { AppRoot(graph) } }
    }

    private fun showOverLockScreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
    }
}
