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
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.NodeId
import app.rubblemesh.sync.HqSync
import app.rubblemesh.sync.MeshLinks
import app.rubblemesh.ui.rescuer.VictimBoard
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
    )

    /** Emits on every change of what HQ sees; `true` while the rescuer is on duty. Drives [HqSync] auto-sync. */
    val hqChanges: Flow<Boolean> = combine(store.records, store.commands, sightings.sightings, ownState.state) { _, _, _, own ->
        own.mode == Mode.RESCUER
    }

    val actions = NodeActions(app, this)

    /** S1: listens for SOS beacons while IDLE; registered for the whole process lifetime (SPEC §15.4). */
    val autoRelay = AutoRelay(app, settings, ownState.state, EventLog::add).also { it.bind(scope) }
}
