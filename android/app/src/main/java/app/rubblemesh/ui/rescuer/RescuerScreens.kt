package app.rubblemesh.ui.rescuer

import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.ProfileV1
import app.rubblemesh.protocol.Tag
import app.rubblemesh.sync.SyncStatus
import app.rubblemesh.ui.components.BigButton
import app.rubblemesh.ui.components.Palette
import app.rubblemesh.ui.components.Panel
import app.rubblemesh.ui.components.ScreenScaffold
import app.rubblemesh.ui.components.SectionTitle
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

/**
 * Rescuer provisioning (SPEC §3): `adb push rescuer_bundle.json /sdcard/Download/`, pick it here, then delete the
 * source file. The bundle is kept only re-encrypted with the local key.
 */
@Composable
fun ImportKeysScreen(shortId: String, onDebug: () -> Unit, onBack: () -> Unit, onImport: (ByteArray) -> String?) {
    val context = LocalContext.current
    var error by remember { mutableStateOf<String?>(null) }
    var imported by remember { mutableStateOf<Uri?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val bytes = runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
        error = if (bytes == null) "Cannot read the file" else onImport(bytes)
        if (error == null) imported = uri
    }

    ScreenScaffold("Rescuer keys", shortId, onBack = onBack, onDebug = onDebug) {
        val uri = imported
        if (uri == null) {
            Panel {
                Text("1. Copy rescuer_bundle.json to this phone's Download folder.", fontSize = 18.sp)
                Text("2. Tap the button and pick it.", fontSize = 18.sp)
            }
            BigButton("Choose key bundle", Palette.Relay) { picker.launch(arrayOf("application/json", "application/octet-stream", "*/*")) }
            error?.let { Text(it, color = Palette.Warn, fontSize = 20.sp) }
        } else {
            Panel(color = Palette.Safe) { Text("Keys imported", fontSize = 26.sp, fontWeight = FontWeight.Bold) }
            Text("Delete the source file now so the private keys are not left in Downloads.", fontSize = 18.sp)
            BigButton("Delete source file", Palette.Sos) {
                val deleted = runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }.getOrDefault(false)
                error = if (deleted) null else "Could not delete. Delete it in the Files app."
                imported = null
                onBack()
            }
            BigButton("Keep it (not recommended)", Palette.Gray, onClick = onBack)
        }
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
    onOpen: (VictimItem) -> Unit,
    onDownloaded: (VictimItem) -> Unit,
    onFind: (VictimItem) -> Unit,
    onRing: (VictimItem) -> Unit,
) {
    ScreenScaffold(
        "Rescuer",
        shortId,
        onDebug = onDebug,
        actions = { Text("⚙", fontSize = 32.sp, modifier = Modifier.clickable(onClick = onSettings)) },
    ) {
        if (!ui.onDuty) {
            BigButton("Start search", Palette.Safe, height = 96.dp) { onDuty(true) }
            Text("Turns on the mesh and your rescuer beacon.", color = Palette.Muted, fontSize = 18.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BigButton(syncLabel(ui.sync), Palette.Relay, Modifier.weight(1f), height = 64.dp, onClick = onSync)
            if (ui.onDuty) BigButton("Stop", Palette.Gray, Modifier.weight(0.5f), height = 64.dp) { onDuty(false) }
        }
        (ui.sync as? SyncStatus.Failed)?.let { Text("Sync: ${it.reason}", color = Palette.Warn, fontSize = 16.sp) }
        if (!ui.positionKnown) {
            // Victim positions are offsets inside a grid cell, resolved against ours (SPEC §5): no fix, no map.
            Text(
                "Your position is unknown: victim positions and distances are hidden, HQ gets no map points. " +
                    "Turn on location and press Sync.",
                color = Palette.Warn,
                fontSize = 16.sp,
            )
        }

        val sos = ui.victims.filter { it.isSos }
        val relays = ui.victims.filter { !it.isSos }
        SectionTitle("Victims · ${sos.size}")
        if (sos.isEmpty()) Text("No SOS received yet.", fontSize = 20.sp, color = Palette.Muted)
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
    Panel(Modifier.clickable { onOpen(v) }, color = if (v.downloaded) Palette.PanelMuted else Palette.Panel) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(v.nodeId.shortId, fontSize = 30.sp, fontWeight = FontWeight.Black, fontFamily = FontFamily.Monospace)
            Text("score ${v.score}", fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            if (v.downloaded) Text("✓ downloaded", fontSize = 18.sp, color = Palette.Safe)
        }
        if (v.tags.isNotEmpty()) Text(v.tags.joinToString("  ") { tagLabel(it) }, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(facts(v), fontSize = 18.sp)
        Text(
            listOfNotNull(v.via?.let { "via $it" } ?: "direct", v.lastRssi?.let { "signal $it dBm" }, v.mode.label()).joinToString(" · "),
            fontSize = 16.sp,
            color = Palette.Muted,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // "Downloaded" is the longest label: a wider button keeps it on one line.
            BigButton("Downloaded", Palette.Safe, Modifier.weight(1.6f), enabled = !v.downloaded, height = 56.dp, fontSize = 18.sp) {
                onDownloaded(v)
            }
            BigButton("Find", Palette.Relay, Modifier.weight(1f), height = 56.dp, fontSize = 18.sp) { onFind(v) }
            BigButton("Ring", Palette.Sos, Modifier.weight(1f), height = 56.dp, fontSize = 18.sp) { onRing(v) }
        }
    }
}

@Composable
private fun RelayRow(v: VictimItem) {
    Panel(color = Palette.PanelMuted) {
        Text(
            "${v.nodeId.shortId} · relay · battery ${v.battery}%" + (v.via?.let { " · via $it" } ?: ""),
            fontSize = 18.sp,
            color = Palette.Muted,
        )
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
            Text("No longer in the list.", fontSize = 20.sp)
            return@ScreenScaffold
        }
        Panel {
            Text("score ${v.score}", fontSize = 30.sp, fontWeight = FontWeight.Black)
            if (v.tags.isNotEmpty()) Text(v.tags.joinToString("  ") { tagLabel(it) }, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text(facts(v), fontSize = 20.sp)
            Text("SOS at ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(v.createdAt * 1000))}", fontSize = 18.sp)
        }
        ProfilePanel(v)
        BigButton("Mark downloaded", Palette.Safe, enabled = !v.downloaded) { onDownloaded(v) }
        BigButton("Find", Palette.Relay) { onFind(v) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BigButton("Ring", Palette.Sos, Modifier.weight(1f)) { onRing(v) }
            BigButton("Stop ring", Palette.Gray, Modifier.weight(1f)) { onRingStop(v) }
        }
    }
}

@Composable
private fun ProfilePanel(v: VictimItem) {
    val p: ProfileV1? = v.profile
    Panel {
        when {
            p != null -> {
                Text(p.displayName.ifBlank { "(no name)" }, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                if (p.birthYear > 0) Text("Born ${p.birthYear}", fontSize = 20.sp)
                Text("Household: ${p.adults} adult(s), ${p.children} child(ren)", fontSize = 20.sp)
                if (p.medicalNotes.isNotBlank()) Text(p.medicalNotes, fontSize = 20.sp)
                if (p.emergencyContact.isNotBlank()) Text("Contact: ${p.emergencyContact}", fontSize = 20.sp)
            }
            v.hasProfile -> Text("Profile cannot be decrypted with these keys.", fontSize = 20.sp, color = Palette.Warn)
            else -> Text("No profile filled in.", fontSize = 20.sp, color = Palette.Muted)
        }
    }
}

private fun facts(v: VictimItem): String = listOfNotNull(
    v.floor?.let { "floor $it" },
    v.dhDm.takeIf { it != 0 }?.let { "fell ${"%.1f".format(-it / 10.0)} m" },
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
