package app.rubblemesh

import android.app.Application
import android.os.SystemClock
import app.rubblemesh.ble.SightingRegistry
import app.rubblemesh.crypto.BundledKeys
import app.rubblemesh.crypto.Ed25519Verifier
import app.rubblemesh.crypto.LocalKeys
import app.rubblemesh.crypto.NodeKeys
import app.rubblemesh.crypto.RescuerKeys
import app.rubblemesh.crypto.Signer
import app.rubblemesh.data.AppSettings
import app.rubblemesh.data.CapturedPosition
import app.rubblemesh.data.FileStorePersistence
import app.rubblemesh.data.NodeStore
import app.rubblemesh.data.PrefsOwnStateStore
import app.rubblemesh.data.ProfileRepository
import app.rubblemesh.location.PositionCapture
import app.rubblemesh.mesh.PeerView
import app.rubblemesh.node.AutoRelay
import app.rubblemesh.node.EventLog
import app.rubblemesh.node.GuardStatus
import app.rubblemesh.node.ModeController
import app.rubblemesh.node.NodeActions
import app.rubblemesh.node.Siren
import app.rubblemesh.protocol.Command
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.NodeId
import app.rubblemesh.sync.HqSync
import app.rubblemesh.sync.MeshLinks
import app.rubblemesh.ui.rescuer.VictimBoard
import app.rubblemesh.ui.rescuer.VictimItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine

/**
 * Process-wide singletons, created once in [RubbleMeshApp]. The UI only observes these;
 * the radios themselves live in NodeService (SPEC §9.5 "Ownership").
 */
class AppGraph(app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val settings = AppSettings(app)
    private val localKeys = LocalKeys(app)
    val bundledKeys = BundledKeys(app)
    val signer: Signer = NodeKeys.loadOrCreate(localKeys)
    val self: NodeId = signer.nodeId
    val rescuerKeys = RescuerKeys(localKeys, bundledKeys)

    val store = NodeStore(
        verifier = Ed25519Verifier,
        commandPublicKey = bundledKeys.commandPublicKey,
        persistence = FileStorePersistence(app.filesDir),
    ).also { it.restore() }

    val ownState = PrefsOwnStateStore(app)
    val profiles = ProfileRepository(app, localKeys, bundledKeys, self)
    val sightings = SightingRegistry { self }
    val siren = Siren(app, EventLog::add)
    val modeController = ModeController(ownState, store, self, siren, log = EventLog::add)
    val positionCapture = PositionCapture(app)

    /** Node the rescuer's finder is tracking; NodeService narrows the scan to it (SPEC §10). */
    val finderTarget = MutableStateFlow<NodeId?>(null)

    /** Mirror of NearbyTransport's peers for the debug and allow-list screens. */
    val meshPeers = MutableStateFlow<List<PeerView>>(emptyList())

    /** Guard mode state for the UI; written by GuardService. */
    val guardStatus = MutableStateFlow(GuardStatus())

    /** Rescuer's own position: captured on opening the list and on Start search, refreshed by every HQ sync. */
    val rescuerPosition = MutableStateFlow<CapturedPosition?>(null)

    val victimBoard = VictimBoard(store, rescuerKeys)

    val hqSync = HqSync(
        context = app,
        rescuerId = self,
        hqUrl = { settings.hqUrl },
        apiKey = { settings.hqApiKey },
        victims = {
            victimBoard.items(store.records.value, sightings.sightings.value, rescuerPosition.value, System.currentTimeMillis() / 1000)
        },
        links = {
            MeshLinks.collect(
                store.records.value, sightings.sightings.value, self, SystemClock.elapsedRealtime(), settings.linkAllowList.value,
            )
        },
        locate = { positionCapture.freshFix()?.also { rescuerPosition.value = it } },
        scope = scope,
        onStored = ::markStoredDownloaded,
    )

    /**
     * Auto-downloaded (SPEC §12): once HQ holds a victim's data, their phone may stop spending battery on the mesh.
     * Only while the setting is on, and only for SOS sessions not yet downloaded.
     */
    private fun markStoredDownloaded(stored: List<VictimItem>) {
        if (!settings.autoDownloaded.value) return
        stored.filter { it.isSos && !it.downloaded }.forEach { v ->
            runCatching { actions.issueCommand(Command.Kind.DOWNLOADED, v.nodeId, v.createdAt) }
                .onFailure { EventLog.add("auto DOWNLOADED for ${v.nodeId.shortId} failed: ${it.message}") }
        }
    }

    /**
     * Emits when the mesh brings news (records, commands) or the duty state changes; `true` while the rescuer is on
     * duty. Drives [HqSync] auto-sync, also in the background (SPEC §13.1). BLE sightings are left out on purpose:
     * they change every second, which would turn this into a 10-s sync-and-GPS loop with the app in the background.
     * Fresh RSSI still reaches HQ with the next sync, and every 10 s while the app is on screen.
     */
    val hqChanges: Flow<Boolean> = combine(store.records, store.commands, ownState.state) { _, _, own ->
        own.mode == Mode.RESCUER
    }

    val actions = NodeActions(app, this)

    /** S1: listens for SOS beacons while IDLE; registered for the whole process lifetime (SPEC §15.4). */
    val autoRelay = AutoRelay(app, settings, ownState.state, EventLog::add).also { it.bind(scope) }
}
