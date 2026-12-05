package app.rubblemesh.node

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import app.rubblemesh.AppGraph
import app.rubblemesh.protocol.Command
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.NodeId
import kotlinx.coroutines.launch

/**
 * User actions that change the node's mode. Each one updates [ModeController] and then starts or stops
 * [NodeService] to match, so the service always runs exactly when the mode is not IDLE (SPEC §2).
 * Call from an Activity in the foreground: Android 12+ forbids starting the service from the background.
 */
class NodeActions(private val app: Context, private val graph: AppGraph) {

    /** Starts SOS at once (no confirmation), then captures the position in the background (SPEC §5.3, §15.2). */
    fun triggerSos(context: Context) {
        if (!graph.modeController.onSos()) return
        syncService(context)
        val session = graph.ownState.state.value.createdAt
        graph.scope.launch {
            graph.positionCapture.capture(graph.profiles.profile.value)?.let {
                graph.modeController.onPositionCaptured(it, session)
            }
        }
    }

    fun cancelSos(context: Context) {
        graph.modeController.onCancel()
        syncService(context)
    }

    fun startRelay(context: Context) {
        graph.modeController.onRelay()
        syncService(context)
    }

    fun rescued(context: Context) {
        graph.modeController.onRescued()
        syncService(context)
    }

    fun setRescuerDuty(context: Context, on: Boolean) {
        graph.modeController.onRescuerDuty(on)
        syncService(context)
    }

    /** Signs a command and drops it into the local store; NodeService gossips it out at once (SPEC §8.2). */
    fun issueCommand(kind: Command.Kind, target: NodeId, targetCreatedAt: Long) {
        val command = graph.rescuerKeys.issueCommand(kind, target, targetCreatedAt, graph.self)
        graph.store.addCommand(command.encode(), from = null)
        EventLog.add("issued ${kind.name} for ${target.shortId}")
    }

    /** Re-starts the service after process death or reboot if the persisted mode needs it. */
    fun resumeIfNeeded(context: Context) = syncService(context)

    private fun syncService(context: Context) {
        val intent = Intent(app, NodeService::class.java)
        if (graph.modeController.mode == Mode.IDLE) {
            app.stopService(intent)
        } else {
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { EventLog.add("✗ cannot start service: ${it.message}") }
        }
    }
}
