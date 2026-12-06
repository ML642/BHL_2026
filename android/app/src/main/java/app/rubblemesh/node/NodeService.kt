package app.rubblemesh.node

import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import app.rubblemesh.RubbleMeshApp
import app.rubblemesh.ble.BeaconAdvertiser
import app.rubblemesh.ble.BeaconScanner
import app.rubblemesh.mesh.GossipEngine
import app.rubblemesh.mesh.LinkState
import app.rubblemesh.mesh.NearbyTransport
import app.rubblemesh.mesh.PeerPolicy
import app.rubblemesh.protocol.Bytes
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.Neighbour
import app.rubblemesh.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Foreground service that owns every radio (SPEC §9.5, §15.1): Nearby gossip, BLE beacon and BLE scan.
 * It runs in every mode except IDLE and keeps working with the screen off or the app swiped away.
 * The UI only observes state through [app.rubblemesh.AppGraph].
 */
class NodeService : Service() {
    private val graph get() = RubbleMeshApp.graph
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var engine: GossipEngine
    private lateinit var transport: NearbyTransport
    private lateinit var advertiser: BeaconAdvertiser
    private lateinit var scanner: BeaconScanner
    private lateinit var publisher: OwnRecordPublisher

    private val battery = MutableStateFlow(100)
    private val neighbours = MutableStateFlow<List<Neighbour>>(emptyList())
    private val rescuerNearby = MutableStateFlow(false)
    private var rescuerTimeout: Job? = null
    private var retireJob: Job? = null
    private var meshStopJob: Job? = null
    private var plan: RadioPlan? = null
    private var started = false

    override fun onCreate() {
        super.onCreate()
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(graph.modeController.mode), foregroundType())
        } catch (e: RuntimeException) {
            EventLog.add("✗ foreground service refused: ${e.message}")
            graph.actions.onServiceStartRefused(this)
            stopSelf()
            return
        }
        started = true
        val log = EventLog::add
        engine = GossipEngine(graph.self, graph.store, { graph.modeController.mode }, graph.modeController::onCommand, log)
        transport = NearbyTransport(
            context = this,
            self = graph.self,
            listener = engine,
            allowList = graph.settings.linkAllowList,
            policy = PeerPolicy(),
            peerHash = graph.sightings::dataHashHex,
            myHash = { graph.store.dataHashHex.value },
            log = log,
        )
        advertiser = BeaconAdvertiser(this, log)
        scanner = BeaconScanner(this, graph.sightings::add, log)
        publisher = OwnRecordPublisher(graph.signer, graph.store)
        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        registerReceiver(bluetoothReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
        observe()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!started) return START_NOT_STICKY
        if (intent?.action == ACTION_STOP) {
            if (graph.modeController.mode == Mode.RESCUER) graph.modeController.onRescuerDuty(false)
            else graph.modeController.onRescued()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        if (started) {
            unregisterReceiver(batteryReceiver)
            unregisterReceiver(bluetoothReceiver)
            transport.stop()
            advertiser.stop()
            scanner.stop()
            graph.meshPeers.value = emptyList()
        }
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @OptIn(FlowPreview::class)
    private fun observe() {
        val state = graph.ownState.state
        val mode = state.map { it.mode }.distinctUntilChanged()

        // Radios follow the mode, the rescuer-nearby window and the finder target.
        val rescuerInMesh = transport.peerViews
            .map { peers -> peers.any { it.mode == Mode.RESCUER && (it.inRange || it.link == LinkState.CONNECTED) } }
            .distinctUntilChanged()
        combine(mode, rescuerNearby, graph.finderTarget, rescuerInMesh) { m, nearby, target, inMesh ->
            m to RadioPlan.of(m, nearby, target, inMesh)
        }
            .onEach { (m, next) -> applyPlan(m, next) }
            .launchIn(scope)

        // Neighbours for the HQ graph: only a change in WHO we hear re-signs the record, never RSSI jitter (SPEC §7).
        // With demo topology on, only allow-listed phones count (SPEC §16).
        combine(graph.sightings.sightings, graph.settings.linkAllowList, minuteTicks()) { s, allow, _ ->
            NeighbourSelector.select(s, allow)
        }
            .distinctUntilChanged { a, b -> a.map { it.nodeId }.toSet() == b.map { it.nodeId }.toSet() }
            .debounce(NEIGHBOUR_DEBOUNCE_MS)
            .onEach { neighbours.value = it }
            .launchIn(scope)

        // Own record: re-signed only on meaningful changes (SPEC §7).
        combine(state, graph.profiles.sharedCiphertext, battery.map { it / 10 }.distinctUntilChanged(), neighbours) { s, ct, _, _ -> s to ct }
            .onEach { (s, ct) -> publishOwnRecord(s, ct) }
            .launchIn(scope)

        // Beacon payload: dataHash debounced 5 s; minutes tick once a minute (SPEC §4.2).
        val hash = graph.store.dataHashHex
        val debouncedHash = merge(flowOf(hash.value), hash.drop(1).debounce(HASH_DEBOUNCE_MS))
        combine(state, battery, debouncedHash, minuteTicks()) { s, b, h, _ -> Triple(s, b, h) }
            .onEach { (s, b, h) -> updateBeacon(s, b, h) }
            .launchIn(scope)

        // Gossip: push anything new to linked peers; re-check the BEACON_ONLY rule.
        merge(graph.store.records, graph.store.commands)
            .onEach {
                engine.pushAll()
                graph.modeController.evaluateBeaconOnly()
            }
            .launchIn(scope)

        // New rescuer commands bypass reconnect cooldown (SPEC §8.2).
        graph.store.commands.drop(1).onEach { transport.retryNow() }.launchIn(scope)

        graph.settings.linkAllowList.drop(1).onEach { transport.onAllowListChanged() }.launchIn(scope)
        transport.peerViews.onEach { graph.meshPeers.value = it }.launchIn(scope)
        graph.sightings.lastRescuerSeenMs.drop(1).onEach(::onRescuerSeen).launchIn(scope)
        mode.onEach { NotificationManagerCompat.from(this).notifyIfAllowed(it) }.launchIn(scope)
    }

    private fun applyPlan(mode: Mode, next: RadioPlan) {
        if (mode == Mode.IDLE) {
            retire()
            return
        }
        retireJob?.cancel()
        retireJob = null
        val previous = plan
        plan = next
        scanner.apply(next.scan)
        if (next.mesh) {
            meshStopJob?.cancel()
            meshStopJob = null
            if (!transport.isRunning) transport.start(mode)
            transport.updateMode(mode)
        } else if (transport.isRunning && meshStopJob == null) {
            // Brief grace window so in-flight DOWNLOADED commands and our BEACON_ONLY record finish transmitting.
            meshStopJob = scope.launch {
                delay(BEACON_ONLY_LINGER_MS)
                meshStopJob = null
                if (plan?.mesh != true && transport.isRunning) transport.stop()
            }
        }
        if (next.advertise == null) advertiser.stop()
        if (previous?.advertise != next.advertise) updateBeacon(graph.ownState.state.value, battery.value, graph.store.dataHashHex.value)
    }

    /**
     * Back to IDLE: beacon and scan stop at once, but a live own record is first replaced by a final IDLE one and
     * the mesh stays up until a peer has it, at most [RETIRE_MAX_LINGER_MS], so no phantom SOS stays behind
     * (SPEC §2). A fixed window was not enough: a link that had died unnoticed swallowed the final record.
     */
    private fun retire() {
        if (retireJob != null) return
        meshStopJob?.cancel()
        meshStopJob = null
        plan = null
        advertiser.stop()
        scanner.stop()
        if (!publisher.retire(battery.value, nowSeconds())) {
            stopSelf()
            return
        }
        val finalVersion = graph.store.record(graph.self)?.record?.version ?: 0L
        EventLog.add("leaving the mesh: telling peers this node is no longer in SOS")
        if (!transport.isRunning) transport.start(Mode.IDLE)
        retireJob = scope.launch {
            val delivered = withTimeoutOrNull(RETIRE_MAX_LINGER_MS) {
                engine.ownRecordDelivered.first { it >= finalVersion }
            } != null
            EventLog.add(if (delivered) "a peer has our final record: leaving" else "✗ no peer took our final record in 60 s")
            stopSelf()
        }
    }

    private fun publishOwnRecord(state: app.rubblemesh.data.OwnState, ciphertext: ByteArray?) {
        if (state.mode !in PUBLISHING_MODES) return
        publisher.publish(state, graph.profiles.profile.value, ciphertext, battery.value, nowSeconds(), neighbours.value)
    }

    private fun updateBeacon(state: app.rubblemesh.data.OwnState, batteryPct: Int, hashHex: String) {
        val interval = plan?.advertise ?: return
        val hasProfile = state.mode != Mode.RELAY && state.mode != Mode.RESCUER && graph.profiles.sharedCiphertext.value != null
        val beacon = BeaconFactory.build(
            graph.self, state, graph.profiles.profile.value, batteryPct, Bytes.fromHex(hashHex), nowSeconds(), hasProfile,
        )
        advertiser.advertise(beacon, interval)
    }

    /** A rescuer beacon opens a 60-s window: faster beacon and, in BEACON_ONLY, the mesh back on (SPEC §2, D14). */
    private fun onRescuerSeen(seenAtMs: Long) {
        rescuerNearby.value = true
        rescuerTimeout?.cancel()
        val remaining = RESCUER_WINDOW_MS - (SystemClock.elapsedRealtime() - seenAtMs)
        rescuerTimeout = scope.launch {
            delay(remaining.coerceAtLeast(0))
            rescuerNearby.value = false
        }
    }

    private fun minuteTicks() = flow {
        while (true) {
            emit(Unit)
            delay(60_000)
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (level >= 0 && scale > 0) battery.value = level * 100 / scale
        }
    }

    /** Bluetooth switched back on after SOS: restart beacon, scan and mesh instead of waiting for a mode change. */
    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_OFF -> {
                    scanner.onBluetoothOff()
                    advertiser.stop()
                    if (transport.isRunning) transport.stop()
                }
                BluetoothAdapter.STATE_ON -> plan?.let { active ->
                    scanner.retry()
                    updateBeacon(graph.ownState.state.value, battery.value, graph.store.dataHashHex.value)
                    if (active.mesh && !transport.isRunning) transport.start(graph.modeController.mode)
                }
            }
        }
    }

    private fun NotificationManagerCompat.notifyIfAllowed(mode: Mode) {
        if (areNotificationsEnabled()) runCatching { notify(NOTIFICATION_ID, notification(mode)) }
    }

    private fun notification(mode: Mode) = run {
        val manager = NotificationManagerCompat.from(this)
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW).setName("RubbleMesh").build(),
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(
            this, 1, Intent(this, NodeService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val (title, action) = when (mode) {
            Mode.SOS -> "SOS active — keep the phone with you" to "Cancel SOS / I'm rescued"
            Mode.BEACON_ONLY -> "Rescuers have your data — beacon only" to "I'm rescued"
            Mode.RELAY -> (if (graph.ownState.state.value.autoRelay) "Someone nearby sent SOS — relaying it" else "Relaying for people nearby") to
                "Stop relaying"
            Mode.RESCUER -> "Rescuer mode" to "Stop"
            Mode.IDLE -> "RubbleMesh" to "Stop"
        }
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(title)
            .setContentText("Node ${graph.self.shortId}")
            .setContentIntent(open)
            .addAction(0, action, stop)
            .setOngoing(true)
            .build()
    }

    private fun foregroundType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0

    private fun nowSeconds() = System.currentTimeMillis() / 1000

    companion object {
        const val ACTION_STOP = "app.rubblemesh.STOP"
        private const val CHANNEL_ID = "node"
        private const val NOTIFICATION_ID = 1
        private const val HASH_DEBOUNCE_MS = 5_000L
        private const val NEIGHBOUR_DEBOUNCE_MS = 10_000L
        private const val RESCUER_WINDOW_MS = 60_000L
        private const val BEACON_ONLY_LINGER_MS = 1_500L
        private const val RETIRE_MAX_LINGER_MS = 60_000L
        private val PUBLISHING_MODES = setOf(Mode.SOS, Mode.RELAY, Mode.BEACON_ONLY)
    }
}
