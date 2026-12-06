package app.rubblemesh.ui.rescuer

import android.net.Uri
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.ProfileV1
import app.rubblemesh.protocol.Tag
import app.rubblemesh.sync.SyncStatus
import app.rubblemesh.ui.components.BigButton
import app.rubblemesh.ui.components.ButtonKind
import app.rubblemesh.ui.components.Caption
import app.rubblemesh.ui.components.IconCircleButton
import app.rubblemesh.ui.components.Notice
import app.rubblemesh.ui.components.Numeric
import app.rubblemesh.ui.components.Palette
import app.rubblemesh.ui.components.Panel
import app.rubblemesh.ui.components.ScreenScaffold
import app.rubblemesh.ui.components.SectionTitle
import app.rubblemesh.ui.components.TagPill
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

/**
 * Rescuer provisioning (SPEC §3): `adb push rescuer_bundle.json /sdcard/Download/`, pick it here, then delete the
 * source file. The bundle is kept only re-encrypted with the local key.
 */
@Composable
fun ImportKeysScreen(
    shortId: String,
    onDebug: () -> Unit,
    onBack: () -> Unit,
    onDone: () -> Unit,
    onImport: suspend (ByteArray) -> String?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var importedUri by rememberSaveable { mutableStateOf<String?>(null) }
    val imported = importedUri?.let(Uri::parse)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
            }
            error = if (bytes == null) "Cannot read the file" else onImport(bytes)
            if (error == null) importedUri = uri.toString()
            busy = false
        }
    }

    ScreenScaffold("Rescuer keys", shortId, onBack = if (imported == null) onBack else onDone, onDebug = onDebug) {
        val uri = imported
        if (uri == null) {
            Panel {
                Step(1, "Copy rescuer_bundle.json to this phone's Download folder.")
                Step(2, "Tap the button and pick it.")
            }
            BigButton(if (busy) "Importing…" else "Choose key bundle", enabled = !busy) {
                picker.launch(arrayOf("application/json", "application/octet-stream", "*/*"))
            }
            error?.let { Notice(it) }
        } else {
            Panel(stripe = Palette.Green) { Text("Keys imported", fontSize = 24.sp, fontWeight = FontWeight.Bold) }
            Caption("Delete the source file now so the private keys are not left in Downloads.")
            BigButton("Delete source file") {
                val deleted = runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }.getOrDefault(false)
                if (!deleted) {
                    Toast.makeText(context, "Could not delete. Delete it in the Files app.", Toast.LENGTH_LONG).show()
                }
                importedUri = null
                onDone()
            }
            BigButton("Keep it (not recommended)", ButtonKind.Secondary) {
                importedUri = null
                onDone()
            }
        }
    }
}

@Composable
private fun Step(n: Int, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.size(32.dp).clip(CircleShape).background(Palette.RedTint), contentAlignment = Alignment.Center) {
            Text("$n", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Palette.Red)
        }
        Text(text, fontSize = 18.sp, modifier = Modifier.weight(1f))
    }
}

/** Rescuer state for the list screen, built by the caller from AppGraph flows. */
data class RescuerUi(
    val victims: List<VictimItem>,
    val onDuty: Boolean,
    val sync: SyncStatus,
    val positionKnown: Boolean,
)

/** Prioritized victim list (SPEC §12): SOS first by score, relays in a grey section below. */
@Composable
fun VictimListScreen(
    ui: RescuerUi,
    shortId: String,
    onDebug: () -> Unit,
    onSettings: () -> Unit,
    onDuty: (Boolean) -> Unit,
    onSync: () -> Unit,
    onMeshGraph: () -> Unit,
    onOpen: (VictimItem) -> Unit,
    onDownloaded: (VictimItem) -> Unit,
    onFind: (VictimItem) -> Unit,
    onRing: (VictimItem) -> Unit,
) {
    ScreenScaffold(
        "Rescuer",
        shortId,
        onDebug = onDebug,
        actions = { IconCircleButton(Icons.Outlined.Settings, "Settings", onSettings) },
    ) {
        if (!ui.onDuty) {
            BigButton("Start search", height = 88.dp, fontSize = 24.sp) { onDuty(true) }
            Caption("Turns on the mesh and your rescuer beacon.")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigButton(syncLabel(ui.sync), ButtonKind.Secondary, Modifier.weight(1f), height = 60.dp, fontSize = 18.sp, onClick = onSync)
            if (ui.onDuty) BigButton("Stop", ButtonKind.Secondary, Modifier.weight(0.5f), height = 60.dp, fontSize = 18.sp) { onDuty(false) }
        }
        (ui.sync as? SyncStatus.Failed)?.let { Notice("Sync: ${it.reason}") }
        BigButton("Mesh graph: who relays whom", ButtonKind.Secondary, height = 56.dp, fontSize = 18.sp, onClick = onMeshGraph)
        if (!ui.positionKnown) {
            // Victim positions are offsets inside a grid cell, resolved against ours (SPEC §5): no fix, no map.
            Notice(
                "Your position is unknown: victim positions and distances are hidden, HQ gets no map points. " +
                    "Turn on location and press Sync.",
            )
        }

        val sos = ui.victims.filter { it.isSos }
        val relays = ui.victims.filter { !it.isSos && it.mode != Mode.IDLE }
        SectionTitle("Victims · ${sos.size}")
        if (sos.isEmpty()) Caption("No SOS received yet.", Modifier.padding(start = 4.dp))
        sos.forEach { VictimCard(it, onOpen, onDownloaded, onFind, onRing) }
        if (relays.isNotEmpty()) {
            SectionTitle("Helpers relaying · ${relays.size}")
            relays.forEach { RelayRow(it) }
        }
    }
}

@Composable
private fun VictimCard(
    v: VictimItem,
    onOpen: (VictimItem) -> Unit,
    onDownloaded: (VictimItem) -> Unit,
    onFind: (VictimItem) -> Unit,
    onRing: (VictimItem) -> Unit,
) {
    // Red stripe: still waiting for a download; green: rescuers have the data.
    Panel(Modifier.clickable { onOpen(v) }, stripe = if (v.downloaded) Palette.Green else Palette.Red) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(v.nodeId.shortId, style = Numeric, fontSize = 28.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            if (v.downloaded) DownloadedMark()
            Score(v.score)
        }
        Tags(v.tags)
        Text(facts(v), fontSize = 18.sp, style = Numeric)
        Text(
            listOfNotNull(v.via?.let { "via $it" } ?: "direct", v.lastRssi?.let { "signal $it dBm" }, v.mode.label()).joinToString(" · "),
            fontSize = 16.sp,
            color = Palette.Muted,
        )
        LastUpdate(v)
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // "Downloaded" is the longest label: a wider button keeps it on one line.
            BigButton("Downloaded", ButtonKind.Secondary, Modifier.weight(1.6f), enabled = !v.downloaded, height = 56.dp, fontSize = 17.sp) {
                onDownloaded(v)
            }
            BigButton("Find", ButtonKind.Primary, Modifier.weight(1f), height = 56.dp, fontSize = 17.sp) { onFind(v) }
            BigButton("Ring", ButtonKind.Secondary, Modifier.weight(1f), height = 56.dp, fontSize = 17.sp) { onRing(v) }
        }
    }
}

/**
 * Not heard over BLE right now: say how old the newest news from this phone is. A victim whose "no longer in SOS"
 * never arrived stays listed, so old news turns red after [STALE_MINUTES].
 */
@Composable
private fun LastUpdate(v: VictimItem) {
    if (v.lastRssi != null) return
    val minutes = v.minutesSinceUpdate
    val stale = minutes >= STALE_MINUTES
    Text(
        if (minutes < 1) "Updated just now" else "No news for $minutes min",
        fontSize = 16.sp,
        fontWeight = if (stale) FontWeight.Bold else FontWeight.Normal,
        color = if (stale) Palette.Red else Palette.Muted,
    )
}

private const val STALE_MINUTES = 5

@Composable
private fun Score(score: Int) {
    Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(start = 12.dp)) {
        Text("$score", style = Numeric, fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Palette.Red)
        Text("score", fontSize = 13.sp, color = Palette.Muted)
    }
}

@Composable
private fun DownloadedMark() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.Check, contentDescription = null, tint = Palette.Green, modifier = Modifier.size(20.dp))
        Text("downloaded", fontSize = 16.sp, color = Palette.Muted, modifier = Modifier.padding(start = 4.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Tags(tags: List<Tag>) {
    if (tags.isEmpty()) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        tags.forEach { TagPill(tagLabel(it)) }
    }
}

@Composable
private fun RelayRow(v: VictimItem) {
    val line = "${v.nodeId.shortId} · ${if (v.autoRelay) "auto-relay" else "relay"} · battery ${v.battery}%" +
        (v.via?.let { " · via $it" } ?: "")
    if (!v.autoRelay) {
        // Helpers are secondary: a plain grey line, no card (SPEC §12).
        Text(line, style = Numeric, fontSize = 17.sp, color = Palette.Muted, modifier = Modifier.padding(start = 4.dp))
        return
    }
    // Woke by itself on an SOS: nobody pressed anything, so the owner may be hurt or unconscious.
    Panel(stripe = Palette.Yellow) {
        Text(line, style = Numeric, fontSize = 17.sp, color = Palette.Muted)
        Text("Phone present, no SOS — owner may be unconscious", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Card details: name, notes and contact appear only here, decrypted in memory (SPEC §12). */
@Composable
fun VictimDetailScreen(
    v: VictimItem?,
    shortId: String,
    onBack: () -> Unit,
    onDebug: () -> Unit,
    onDownloaded: (VictimItem) -> Unit,
    onFind: (VictimItem) -> Unit,
    onRing: (VictimItem) -> Unit,
    onRingStop: (VictimItem) -> Unit,
) {
    ScreenScaffold(v?.nodeId?.shortId ?: "Victim", shortId, onBack = onBack, onDebug = onDebug) {
        if (v == null) {
            Caption("No longer in the list.")
            return@ScreenScaffold
        }
        Panel(stripe = if (v.downloaded) Palette.Green else Palette.Red) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text("${v.score}", style = Numeric, fontSize = 44.sp, fontWeight = FontWeight.Bold, color = Palette.Red)
                Text("score", fontSize = 16.sp, color = Palette.Muted, modifier = Modifier.padding(start = 8.dp, bottom = 8.dp))
                Spacer(Modifier.weight(1f))
                if (v.downloaded) DownloadedMark()
            }
            Tags(v.tags)
            Text(facts(v), fontSize = 19.sp, style = Numeric)
            Text("SOS at ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(v.createdAt * 1000))}", fontSize = 16.sp, color = Palette.Muted)
        }
        ProfilePanel(v)
        BigButton("Mark downloaded", enabled = !v.downloaded) { onDownloaded(v) }
        BigButton("Find", ButtonKind.Secondary) { onFind(v) }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigButton("Ring", ButtonKind.Secondary, Modifier.weight(1f)) { onRing(v) }
            BigButton("Stop ring", ButtonKind.Secondary, Modifier.weight(1f)) { onRingStop(v) }
        }
    }
}

@Composable
private fun ProfilePanel(v: VictimItem) {
    val p: ProfileV1? = v.profile
    Panel {
        when {
            p != null -> {
                Text(p.displayName.ifBlank { "(no name)" }, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                if (p.birthYear > 0) Fact("Born", "${p.birthYear}")
                Fact("Household", "${p.adults} adult(s), ${p.children} child(ren)")
                if (p.medicalNotes.isNotBlank()) Fact("Notes", p.medicalNotes)
                if (p.emergencyContact.isNotBlank()) Fact("Contact", p.emergencyContact)
            }
            v.hasProfile -> Text("Profile cannot be decrypted with these keys.", fontSize = 19.sp)
            else -> Text("No profile filled in.", fontSize = 19.sp, color = Palette.Muted)
        }
    }
}

/** Label above value: grey caption, then the fact in regular weight. */
@Composable
private fun Fact(label: String, value: String) {
    Column(Modifier.padding(top = 4.dp)) {
        Text(label, fontSize = 14.sp, color = Palette.Muted)
        Text(value, fontSize = 19.sp)
    }
}

private fun facts(v: VictimItem): String = listOfNotNull(
    v.floor?.let { "floor $it" },
    v.dhDm.takeIf { it != 0 }?.let { if (it < 0) "fell ${"%.1f".format(-it / 10.0)} m" else "rose ${"%.1f".format(it / 10.0)} m" },
    v.distanceM?.let { "${it.roundToInt()} m ${compass(v.bearingDeg)}" },
    "${v.minutesSinceTrigger} min",
    "battery ${v.battery}%",
).joinToString(" · ")

private fun compass(bearing: Double?): String {
    if (bearing == null) return ""
    val names = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
    return names[((bearing + 22.5) / 45).toInt() % 8]
}

fun tagLabel(tag: Tag): String = when (tag) {
    Tag.CHILD -> "CHILD"
    Tag.ELDERLY -> "70+"
    Tag.CRITICAL_MEDICATION -> "MEDS"
    Tag.PREGNANT -> "PREGNANT"
    Tag.REDUCED_MOBILITY -> "MOBILITY"
    Tag.HEARING_IMPAIRED -> "DEAF"
}

private fun Mode.label() = name.replace('_', ' ').lowercase()

private fun syncLabel(status: SyncStatus): String = when (status) {
    SyncStatus.Idle -> "Sync to HQ"
    SyncStatus.Running -> "Syncing…"
    is SyncStatus.Done -> "Synced ${status.accepted} ✓"
    is SyncStatus.Failed -> "Sync failed — retry"
}
