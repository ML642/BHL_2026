package app.rubblemesh.ui.debug

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rubblemesh.ble.BeaconSighting
import app.rubblemesh.data.OwnState
import app.rubblemesh.data.StoreStats
import app.rubblemesh.mesh.PeerView
import app.rubblemesh.protocol.NodeId
import app.rubblemesh.ui.components.BigButton
import app.rubblemesh.ui.components.ButtonKind
import app.rubblemesh.ui.components.Palette
import app.rubblemesh.ui.components.Panel
import app.rubblemesh.ui.components.ScreenScaffold
import app.rubblemesh.ui.components.SectionTitle

data class DebugUi(
    val self: NodeId,
    val own: OwnState,
    val dataHash: String,
    val stats: StoreStats,
    val sightings: Map<NodeId, BeaconSighting>,
    val peers: List<PeerView>,
    val log: List<String>,
)

/** Debug screen behind a long-press on the short id (SPEC §16). Mesh and radio facts only, no profile data. */
@Composable
fun DebugScreen(ui: DebugUi, onBack: () -> Unit) {
    val context = LocalContext.current
    ScreenScaffold("Debug", ui.self.shortId, onBack = onBack, onDebug = {}) {
        Panel {
            Mono("node ${ui.self.hex} · ${ui.own.mode} · createdAt ${ui.own.createdAt}")
            Mono("dataHash ${ui.dataHash}")
            Mono("records ${ui.stats.records} · commands ${ui.stats.commands}")
            Mono("invalid records ${ui.stats.invalidRecords} · invalid commands ${ui.stats.invalidCommands}")
            Mono("${Build.MANUFACTURER} ${Build.MODEL} · API ${Build.VERSION.SDK_INT}")
        }
        SectionTitle("BLE sightings · ${ui.sightings.size}")
        val now = SystemClock.elapsedRealtime()
        ui.sightings.values.sortedByDescending { it.rssi }.forEach { s ->
            Mono("${s.beacon.nodeId.shortId}  ${s.beacon.mode.name.padEnd(11)} ${s.rssi} dBm  ${(now - s.elapsedMs) / 1000}s ago  hash ${hex(s.beacon.dataHash)}")
        }
        SectionTitle("Nearby · ${ui.peers.size}")
        ui.peers.forEach { p ->
            Mono("${p.nodeId.shortId}  ${p.link}  ${if (p.inRange) "in range" else "gone"}  ${p.mode ?: ""}${if (!p.allowed) "  BLOCKED" else ""}")
        }
        SectionTitle("Log")
        BigButton("Copy log", ButtonKind.Secondary, height = 56.dp, fontSize = 18.sp) {
            val text = buildString {
                appendLine("${Build.MANUFACTURER} ${Build.MODEL} · node ${ui.self.hex}")
                ui.log.asReversed().forEach(::appendLine)
            }
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("RubbleMesh log", text))
            Toast.makeText(context, "Log copied", Toast.LENGTH_SHORT).show()
        }
        ui.log.take(150).forEach { Text(it, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = Palette.Muted) }
    }
}

@Composable
private fun Mono(text: String) = Text(text, fontSize = 13.sp, fontFamily = FontFamily.Monospace)

private fun hex(bytes: ByteArray) = app.rubblemesh.protocol.Bytes.toHex(bytes)
