package app.rubblemesh.ui

import android.app.KeyguardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rubblemesh.RubbleMeshApp
import app.rubblemesh.data.Role
import app.rubblemesh.node.GuardService
import app.rubblemesh.ui.civilian.CivilianHomeScreen
import app.rubblemesh.ui.civilian.CivilianUi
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

    override fun onResume() {
        super.onResume()
        RubbleMeshApp.graph.autoRelay.refresh()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    /**
     * "Someone nearby needs help — tap to relay" (auto-relay fallback, SPEC §15.4). Accepted only through the
     * non-exported [START_RELAY_ALIAS]: MainActivity itself is exported, so other apps could send the action too.
     */
    private fun handle(intent: Intent?) {
        if (intent?.action != ACTION_START_RELAY || intent.component?.className != START_RELAY_ALIAS) return
        val graph = RubbleMeshApp.graph
        if (graph.settings.role.value == Role.CIVILIAN) graph.actions.startRelay(this)
    }

    companion object {
        const val ACTION_START_RELAY = "app.rubblemesh.START_RELAY"
        /** activity-alias of MainActivity with exported="false" (AndroidManifest.xml). */
        const val START_RELAY_ALIAS = "app.rubblemesh.ui.StartRelay"
    }
}

/**
 * Opened by the Quick Settings tile (SPEC §15.2): shows over the lock screen and triggers SOS at once,
 * then shows only the civilian SOS/cancel screen so no private profile or rescuer data is exposed while locked.
 */
class SosActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val graph = RubbleMeshApp.graph
        if (graph.settings.role.value == Role.RESCUER) {
            // Never expose RescuerHome / decrypted victim profiles over the lock screen.
            val locked = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
            if (!locked) startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }
        showOverLockScreen()
        enableEdgeToEdge()
        if (savedInstanceState == null) triggerSos()
        setContent {
            RubbleMeshTheme {
                val own by graph.ownState.state.collectAsStateWithLifecycle()
                val peers by graph.meshPeers.collectAsStateWithLifecycle()
                val records by graph.store.records.collectAsStateWithLifecycle()
                val profile by graph.profiles.profile.collectAsStateWithLifecycle()
                val guard by graph.guardStatus.collectAsStateWithLifecycle()
                CivilianHomeScreen(
                    CivilianUi(own, peers, records.count { it.record.isSos }, profile != null, guard.countdownEndsAtMs),
                    graph.self.shortId,
                    onDebug = {},
                    onSettings = {},
                    onSos = { graph.actions.triggerSos(this) },
                    onCancelSos = { graph.actions.cancelSos(this) },
                    onRelay = { graph.actions.startRelay(this) },
                    onRescued = { graph.actions.rescued(this) },
                    onGuardOk = { GuardService.send(this, GuardService.ACTION_OK) },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        triggerSos()
    }

    private fun triggerSos() {
        val graph = RubbleMeshApp.graph
        if (graph.settings.role.value == Role.RESCUER) return
        if (graph.settings.role.value == null) graph.settings.setRole(Role.CIVILIAN)
        graph.actions.triggerSos(this)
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
