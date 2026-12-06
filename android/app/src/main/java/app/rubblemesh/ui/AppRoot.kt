package app.rubblemesh.ui

import android.widget.Toast
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.rubblemesh.AppGraph
import app.rubblemesh.data.Role
import app.rubblemesh.mesh.PeerView
import app.rubblemesh.node.EventLog
import app.rubblemesh.node.GuardService
import app.rubblemesh.protocol.Command
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.NodeId
import app.rubblemesh.ui.civilian.CivilianHomeScreen
import app.rubblemesh.ui.civilian.CivilianUi
import app.rubblemesh.ui.debug.DebugScreen
import app.rubblemesh.ui.debug.DebugUi
import app.rubblemesh.ui.finder.FinderScreen
import app.rubblemesh.sync.MeshLinks
import app.rubblemesh.ui.rescuer.ImportKeysScreen
import app.rubblemesh.ui.rescuer.MeshGraph
import app.rubblemesh.ui.rescuer.MeshGraphScreen
import app.rubblemesh.ui.rescuer.RescuerUi
import app.rubblemesh.ui.rescuer.VictimDetailScreen
import app.rubblemesh.ui.rescuer.VictimItem
import app.rubblemesh.ui.rescuer.VictimListScreen
import app.rubblemesh.ui.settings.SettingsScreen
import app.rubblemesh.ui.settings.SettingsUi
import app.rubblemesh.ui.setup.ProfileScreen
import app.rubblemesh.ui.setup.Readiness
import app.rubblemesh.ui.setup.ReadinessScreen
import app.rubblemesh.ui.setup.RoleScreen
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Screens pushed on top of the role's home screen. */
private sealed interface Route {
    data object Settings : Route
    data object Readiness : Route
    data object Debug : Route
    data object EditProfile : Route
    data class Detail(val node: NodeId) : Route
    data class Finder(val node: NodeId) : Route
    data object MeshGraph : Route
}

private val RouteStackSaver = listSaver<SnapshotStateList<Route>, String>(
    save = { list ->
        list.map { r ->
            when (r) {
                Route.Settings -> "Settings"
                Route.Readiness -> "Readiness"
                Route.Debug -> "Debug"
                Route.EditProfile -> "EditProfile"
                Route.MeshGraph -> "MeshGraph"
                is Route.Detail -> "Detail:${r.node.hex}"
                is Route.Finder -> "Finder:${r.node.hex}"
            }
        }
    },
    restore = { saved ->
        mutableStateListOf<Route>().apply {
            saved.mapNotNull { s ->
                when {
                    s == "Settings" -> Route.Settings
                    s == "Readiness" -> Route.Readiness
                    s == "Debug" -> Route.Debug
                    s == "EditProfile" -> Route.EditProfile
                    s == "MeshGraph" -> Route.MeshGraph
                    s.startsWith("Detail:") -> runCatching { Route.Detail(NodeId.fromHex(s.removePrefix("Detail:"))) }.getOrNull()
                    s.startsWith("Finder:") -> runCatching { Route.Finder(NodeId.fromHex(s.removePrefix("Finder:"))) }.getOrNull()
                    else -> null
                }
            }.forEach(::add)
        }
    },
)

/** Navigation: a tiny back stack over the role's home screen. All state comes from [AppGraph] flows. */
@Composable
fun AppRoot(graph: AppGraph) {
    val context = LocalContext.current
    val role by graph.settings.role.collectAsStateWithLifecycle()
    val stack = rememberSaveable(saver = RouteStackSaver) { mutableStateListOf() }
    val push: (Route) -> Unit = { stack.add(it) }
    val pop: () -> Unit = { stack.removeLastOrNull() }
    val shortId = graph.self.shortId
    val openDebug = { push(Route.Debug) }

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        graph.autoRelay.refresh()
    }
    LaunchedEffect(Unit) {
        if (!Readiness.permissionsGranted(context)) permissions.launch(Readiness.requiredPermissions())
    }
    BackHandler(enabled = stack.isNotEmpty(), onBack = pop)
    PeriodicHqSync(graph)

    when (val route = stack.lastOrNull()) {
        null -> Home(graph, role, push)
        Route.Debug -> DebugRoute(graph, pop)
        Route.Readiness -> {
            val keys = role != Role.RESCUER || graph.rescuerKeys.imported.collectAsStateWithLifecycle().value
            ReadinessScreen(shortId, keys, onBack = pop, onDebug = openDebug)
        }
        Route.EditProfile -> {
            val profile by graph.profiles.profile.collectAsStateWithLifecycle()
            ProfileScreen(shortId, profile, onBack = pop, onDebug = openDebug) { p, consentAt ->
                withContext(Dispatchers.IO) { graph.profiles.save(p, consentAt) }
                pop()
            }
        }
        // Settings is a bottom sheet: the home screen stays underneath, dimmed.
        Route.Settings -> Box(Modifier.fillMaxSize()) {
            Home(graph, role, push)
            SettingsRoute(graph, role, push, pop)
        }
        is Route.Detail -> {
            val victims = rememberVictims(graph)
            val actions = rescuerActions(graph, push)
            VictimDetailScreen(
                victims.firstOrNull { it.nodeId == route.node && it.isSos }, shortId, pop, openDebug,
                onDownloaded = actions.downloaded, onFind = actions.find, onRing = actions.ring, onRingStop = actions.ringStop,
            )
        }
        Route.MeshGraph -> {
            val showNames by graph.settings.graphNames.collectAsStateWithLifecycle()
            MeshGraphScreen(
                rememberMeshGraph(graph), shortId, showNames, graph.settings::setGraphNames,
                onBack = pop, onDebug = openDebug, onOpen = { push(Route.Detail(it)) },
            )
        }
        is Route.Finder -> {
            val lifecycle = LocalLifecycleOwner.current.lifecycle
            LaunchedEffect(route.node, lifecycle) {
                lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    graph.finderTarget.value = route.node
                    try {
                        awaitCancellation()
                    } finally {
                        if (graph.finderTarget.value == route.node) graph.finderTarget.value = null
                    }
                }
            }
            val victims = rememberVictims(graph)
            val victim = victims.firstOrNull { it.nodeId == route.node && it.isSos }
            val actions = rescuerActions(graph, push)
            FinderScreen(
                route.node, graph.sightings.raw, onBack = pop,
                onRing = { victim?.let(actions.ring) },
                onRingStop = { victim?.let(actions.ringStop) },
            )
        }
    }
}

@Composable
private fun Home(graph: AppGraph, role: Role?, push: (Route) -> Unit) {
    val context = LocalContext.current
    val shortId = graph.self.shortId
    val openDebug = { push(Route.Debug) }
    val profile by graph.profiles.profile.collectAsStateWithLifecycle()
    val imported by graph.rescuerKeys.imported.collectAsStateWithLifecycle()
    var finishingImport by rememberSaveable { mutableStateOf(false) }

    when {
        role == null -> RoleScreen(
            shortId, openDebug,
            onCivilian = { graph.settings.setRole(Role.CIVILIAN) },
            onRescuer = { graph.settings.setRole(Role.RESCUER) },
        )
        role == Role.CIVILIAN && profile == null -> ProfileScreen(
            shortId, null, onBack = { graph.settings.setRole(null) }, onDebug = openDebug,
        ) { p, consentAt ->
            withContext(Dispatchers.IO) { graph.profiles.save(p, consentAt) }
            push(Route.Readiness)
        }
        role == Role.CIVILIAN -> {
            val own by graph.ownState.state.collectAsStateWithLifecycle()
            val peers by graph.meshPeers.collectAsStateWithLifecycle()
            val records by graph.store.records.collectAsStateWithLifecycle()
            val guard by graph.guardStatus.collectAsStateWithLifecycle()
            CivilianHomeScreen(
                CivilianUi(own, peers, records.count { it.record.isSos }, profile != null, guard.countdownEndsAtMs),
                shortId, openDebug,
                onSettings = { push(Route.Settings) },
                onSos = { graph.actions.triggerSos(context) },
                onCancelSos = { graph.actions.cancelSos(context) },
                onRelay = { graph.actions.startRelay(context) },
                onRescued = { graph.actions.rescued(context) },
                onGuardOk = { GuardService.send(context, GuardService.ACTION_OK) },
            )
        }
        !imported || finishingImport -> ImportKeysScreen(
            shortId,
            openDebug,
            onBack = { finishingImport = false; graph.settings.setRole(null) },
            onDone = { finishingImport = false },
        ) { bytes ->
            finishingImport = true
            val error = withContext(Dispatchers.IO) {
                runCatching { graph.rescuerKeys.import(bytes); graph.victimBoard.forget() }
                    .exceptionOrNull()?.let { it.message ?: "Import failed" }
            }
            if (error != null) finishingImport = false
            error
        }
        else -> RescuerHome(graph, push)
    }
}

@Composable
private fun RescuerHome(graph: AppGraph, push: (Route) -> Unit) {
    val context = LocalContext.current
    val own by graph.ownState.state.collectAsStateWithLifecycle()
    val sync by graph.hqSync.status.collectAsStateWithLifecycle()
    val position by graph.rescuerPosition.collectAsStateWithLifecycle()
    val victims = rememberVictims(graph)
    val actions = rescuerActions(graph, push)

    LaunchedEffect(Unit) {
        graph.hqSync.registerAutoSync(context.applicationContext, graph.hqChanges)
        graph.positionCapture.capture(null)?.let { graph.rescuerPosition.value = it }
    }
    VictimListScreen(
        RescuerUi(victims, own.mode == Mode.RESCUER, sync, position != null),
        graph.self.shortId,
        onDebug = { push(Route.Debug) },
        onSettings = { push(Route.Settings) },
        onDuty = { on ->
            graph.actions.setRescuerDuty(context, on)
            if (on) graph.scope.launch { graph.positionCapture.capture(null)?.let { graph.rescuerPosition.value = it } }
        },
        onSync = graph.hqSync::syncNow, // takes a fresh GPS fix itself
        onMeshGraph = { push(Route.MeshGraph) },
        onOpen = { push(Route.Detail(it.nodeId)) },
        onDownloaded = actions.downloaded,
        onFind = actions.find,
        onRing = actions.ring,
    )
}

private class RescuerActions(
    val downloaded: (VictimItem) -> Unit,
    val find: (VictimItem) -> Unit,
    val ring: (VictimItem) -> Unit,
    val ringStop: (VictimItem) -> Unit,
)

@Composable
private fun rescuerActions(graph: AppGraph, push: (Route) -> Unit): RescuerActions {
    val context = LocalContext.current
    fun issue(kind: Command.Kind, v: VictimItem) {
        runCatching { graph.actions.issueCommand(kind, v.nodeId, v.createdAt) }
            .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_SHORT).show() }
        if (graph.modeController.mode != Mode.RESCUER) {
            Toast.makeText(context, "Start search to send it", Toast.LENGTH_SHORT).show()
        }
    }
    return RescuerActions(
        downloaded = { issue(Command.Kind.DOWNLOADED, it) },
        find = { push(Route.Finder(it.nodeId)) },
        ring = { issue(Command.Kind.RING, it) },
        ringStop = { issue(Command.Kind.RING_STOP, it) },
    )
}

/** Victim list, recomputed when records, commands, sightings or the rescuer position change, and every 30 s. */
@Composable
private fun rememberVictims(graph: AppGraph): List<VictimItem> {
    val records by graph.store.records.collectAsStateWithLifecycle()
    val commands by graph.store.commands.collectAsStateWithLifecycle()
    val sightings by graph.sightings.sightings.collectAsStateWithLifecycle()
    val position by graph.rescuerPosition.collectAsStateWithLifecycle()
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            tick++
        }
    }
    val items by produceState<List<VictimItem>>(emptyList(), records, commands, sightings, position, tick) {
        value = withContext(Dispatchers.Default) {
            graph.victimBoard.items(records, sightings, position, System.currentTimeMillis() / 1000)
        }
    }
    return items
}

/** Rescuer on duty with the app on screen: sync to HQ every 10 s (SPEC §13.1). Stops in the background. */
@Composable
private fun PeriodicHqSync(graph: AppGraph) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            graph.hqSync.syncPeriodically(graph.ownState.state.map { it.mode == Mode.RESCUER })
        }
    }
}

/** Mesh graph for the rescuer: rebuilt with the victim list, and when Nearby links come or go. */
@Composable
private fun rememberMeshGraph(graph: AppGraph): MeshGraph {
    val victims = rememberVictims(graph)
    val records by graph.store.records.collectAsStateWithLifecycle()
    val sightings by graph.sightings.sightings.collectAsStateWithLifecycle()
    val peers: List<PeerView> by graph.meshPeers.collectAsStateWithLifecycle()
    val allowList by graph.settings.linkAllowList.collectAsStateWithLifecycle()
    return remember(victims, records, sightings, peers, allowList) {
        val links = MeshLinks.collect(records, sightings, graph.self, SystemClock.elapsedRealtime(), allowList)
        val receivedFrom = records
            .filter { it.record.isSos || it.record.beacon.mode != Mode.IDLE }
            .mapNotNull { r -> r.receivedFrom?.let { r.record.nodeId to it } }
            .toMap()
        MeshGraph.build(graph.self, victims, links, receivedFrom, peers)
    }
}

@Composable
private fun SettingsRoute(graph: AppGraph, role: Role?, push: (Route) -> Unit, pop: () -> Unit) {
    val context = LocalContext.current
    val peers by graph.meshPeers.collectAsStateWithLifecycle()
    val allowList by graph.settings.allowList.collectAsStateWithLifecycle()
    val demoTopology by graph.settings.demoTopology.collectAsStateWithLifecycle()
    val autoRelay by graph.settings.autoRelay.collectAsStateWithLifecycle()
    val guard by graph.settings.guard.collectAsStateWithLifecycle()
    val guardStatus by graph.guardStatus.collectAsStateWithLifecycle()
    val autoDownloaded by graph.settings.autoDownloaded.collectAsStateWithLifecycle()
    SettingsScreen(
        SettingsUi(
            role, graph.settings.hqUrl, graph.settings.hqApiKey, peers, allowList, demoTopology, autoRelay, guard, guardStatus,
            autoDownloaded,
        ),
        graph.self.shortId,
        onBack = pop,
        onDebug = { push(Route.Debug) },
        onSaveHq = { url, key ->
            graph.settings.hqUrl = url
            graph.settings.hqApiKey = key
            Toast.makeText(context, "Saved", Toast.LENGTH_SHORT).show()
        },
        onAllow = graph.settings::setAllowed,
        onDemoTopology = graph.settings::setDemoTopology,
        onAutoRelay = graph.settings::setAutoRelay,
        onGuard = { graph.actions.setGuard(context, it) },
        onAutoDownloaded = graph.settings::setAutoDownloaded,
        onClearAllowList = graph.settings::clearAllowList,
        onReadiness = { push(Route.Readiness) },
        onEditProfile = { push(Route.EditProfile) },
        onForgetKeys = {
            graph.actions.setRescuerDuty(context, false)
            graph.rescuerKeys.forget()
            graph.victimBoard.forget()
            pop()
        },
        onSwitchRole = {
            if (role == Role.RESCUER) graph.actions.setRescuerDuty(context, false) else graph.actions.rescued(context)
            graph.actions.setGuard(context, false)
            graph.hqSync.unregisterAutoSync(context.applicationContext)
            graph.settings.setRole(null)
            pop()
        },
    )
}

@Composable
private fun DebugRoute(graph: AppGraph, pop: () -> Unit) {
    val own by graph.ownState.state.collectAsStateWithLifecycle()
    val hash by graph.store.dataHashHex.collectAsStateWithLifecycle()
    val stats by graph.store.stats.collectAsStateWithLifecycle()
    val sightings by graph.sightings.sightings.collectAsStateWithLifecycle()
    val peers by graph.meshPeers.collectAsStateWithLifecycle()
    val log by EventLog.lines.collectAsStateWithLifecycle()
    DebugScreen(DebugUi(graph.self, own, hash, stats, sightings, peers, log), onBack = pop)
}
