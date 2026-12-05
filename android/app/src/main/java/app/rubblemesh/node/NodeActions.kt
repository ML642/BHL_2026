package app.rubblemesh.node

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import app.rubblemesh.AppGraph
import app.rubblemesh.protocol.Command
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.NodeId
import app.rubblemesh.ui.MainActivity
import kotlinx.coroutines.launch

/**
 * User actions that change the node's mode. Each one updates [ModeController] and then starts or stops
 * [NodeService] to match, so the service runs whenever the mode is not IDLE; on IDLE it stops itself once it has
 * told the mesh (SPEC §2).
 * Call from an Activity in the foreground: Android 12+ forbids starting the service from the background, unless the
 * owner turned battery optimisation off (the readiness check asks for that). The background entry points
 * ([startAutoRelay], [triggerSosInBackground]) fall back to a tap-to-continue notification when Android refuses.
 */
class NodeActions(private val app: Context, private val graph: AppGraph) {

    /** Starts SOS at once (no confirmation), then captures the position in the background (SPEC §5.3, §15.2). */
    fun triggerSos(context: Context) {
        if (!graph.modeController.onSos()) return
        syncService(context)
        capturePosition()
    }

    /**
     * Guard mode's SOS when nobody answered the countdown (SPEC §15.4 S2). The SOS session starts even if Android
     * refuses the service: the notification then asks for one tap, and MainActivity resumes the service.
     */
    fun triggerSosInBackground(context: Context) {
        if (!graph.modeController.onSos()) return
        if (!syncService(context)) {
            Alerts.show(context, Alerts.TAP_TO_SOS_ID, "SOS is ready", "Tap to start broadcasting it", openApp(context, null))
        }
        capturePosition()
    }

    /**
     * S1 auto-relay (SPEC §15.4): called when an SOS beacon is heard while IDLE. If Android refuses to start the
     * service from the background, the phone stays IDLE and the owner gets a tap-to-relay notification.
     */
    fun startAutoRelay(context: Context) {
        if (!graph.modeController.onRelay(auto = true)) return
        if (syncService(context)) return
        abortAutoRelay(context)
    }

    /** Called by [NodeService] when `startForeground()` fails asynchronously in `onCreate()`. */
    fun onServiceStartRefused(context: Context) {
        val state = graph.ownState.state.value
        when {
            state.mode == Mode.RELAY && state.autoRelay -> abortAutoRelay(context)
            state.mode == Mode.SOS -> Alerts.show(
                context, Alerts.TAP_TO_SOS_ID, "SOS is ready", "Tap to start broadcasting it", openApp(context, null),
            )
        }
    }

    private fun abortAutoRelay(context: Context) {
        graph.autoRelay.suppressSnoozeOnce()
        graph.modeController.onRescued()
        // onRescued() above sets the 30-min user snooze; replace it with a short cooldown since the owner did not stop it.
        graph.settings.autoRelaySnoozedUntilMs = System.currentTimeMillis() + AUTO_RELAY_RETRY_COOLDOWN_MS
        Alerts.show(
            context, Alerts.TAP_TO_RELAY_ID, "Someone nearby needs help", "Tap to relay their SOS to rescuers",
            openApp(context, MainActivity.ACTION_START_RELAY, MainActivity.START_RELAY_ALIAS),
        )
    }

    private fun capturePosition() {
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

    /** Re-starts the services after process death or reboot if the persisted mode or Guard setting needs them. */
    fun resumeIfNeeded(context: Context) {
        syncService(context)
        if (graph.settings.guard.value && graph.guardStatus.value.running.not()) GuardService.start(context)
    }

    /** Guard mode on/off from Settings (SPEC §15.4 S2). */
    fun setGuard(context: Context, on: Boolean) {
        graph.settings.setGuard(on)
        if (on) GuardService.start(context) else GuardService.stop(context)
    }

    /** @return false when Android refused to start the service. */
    private fun syncService(context: Context): Boolean {
        val intent = Intent(app, NodeService::class.java)
        // A running NodeService sees IDLE itself, gossips the node's final IDLE record, then stops (SPEC §2).
        if (graph.modeController.mode == Mode.IDLE) return true
        return runCatching { ContextCompat.startForegroundService(context, intent) }
            .onFailure { EventLog.add("✗ cannot start service: ${it.message}") }
            .isSuccess
    }

    private fun openApp(context: Context, action: String?, component: String = MainActivity::class.java.name): PendingIntent {
        val intent = Intent().setClassName(context, component).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(context, action.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private companion object {
        const val AUTO_RELAY_RETRY_COOLDOWN_MS = 60_000L
    }
}
