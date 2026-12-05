package app.rubblemesh.spike.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rubblemesh.spike.mesh.LinkState
import app.rubblemesh.spike.mesh.MeshLog
import app.rubblemesh.spike.mesh.MeshNode
import app.rubblemesh.spike.mesh.MeshService
import app.rubblemesh.spike.mesh.MessageView
import app.rubblemesh.spike.mesh.NodeId
import app.rubblemesh.spike.mesh.PeerView

private val Green = Color(0xFF2E7D32)
private val Red = Color(0xFFC62828)
private val Amber = Color(0xFFB27C00)
private val Blue = Color(0xFF1565C0)
private val Gray = Color(0xFF424242)
private val Panel = Color(0xFF1C1C1C)
private val Muted = Color(0xFFB0B0B0)
private val PanelShape = RoundedCornerShape(8.dp)

@Composable
fun SpikeScreen() {
    val context = LocalContext.current
    val state by MeshNode.state.collectAsStateWithLifecycle()
    val log by MeshLog.lines.collectAsStateWithLifecycle()
    var checks by remember { mutableStateOf(Readiness.checks(context)) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { checks = Readiness.checks(context) }
    val requestPermissions = { permissionLauncher.launch(Readiness.requiredPermissions()) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { checks = Readiness.checks(context) }
    LaunchedEffect(Unit) { if (!Readiness.permissionsGranted(context)) requestPermissions() }

    val linked = state.peers.count { it.link == LinkState.CONNECTED }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { Header(state.self) }
        item { Text(DeviceInfo.summary(context), color = Muted, fontSize = 13.sp) }

        items(checks, key = { "check-${it.kind}" }) { check ->
            CheckRow(check) {
                if (check.kind == CheckKind.PERMISSIONS) requestPermissions()
                else Readiness.settingsIntent(check.kind)?.let { context.startActivitySafely(it) }
            }
        }

        item {
            if (state.running) {
                BigButton("STOP MESH", Gray) { context.stopService(Intent(context, MeshService::class.java)) }
            } else {
                BigButton("START MESH", Green) {
                    if (Readiness.permissionsGranted(context)) {
                        ContextCompat.startForegroundService(context, Intent(context, MeshService::class.java))
                    } else {
                        requestPermissions()
                    }
                }
            }
        }
        item {
            BigButton("SEND TEST MESSAGE", Blue, enabled = state.running) { MeshNode.sendTestMessage() }
        }

        item { SectionTitle("Peers · $linked/${MeshNode.MAX_LINKS} links") }
        item {
            SwitchRow("Demo allow-list: link only to checked peers", state.allowListEnabled) {
                MeshNode.setAllowListEnabled(it)
            }
        }
        if (state.peers.isEmpty()) item { Text("No peers yet", color = Muted) }
        items(state.peers, key = { "peer-${it.nodeId.hex}" }) { PeerRow(it, state.allowListEnabled) }

        item {
            val s = state.stats
            SectionTitle("Messages · sent ${s.sent} · received ${s.received} · duplicates ${s.duplicates}")
        }
        items(state.messages, key = { "msg-${it.id}" }) { MessageRow(it, state.self) }

        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("Log", Modifier.weight(1f))
                TextButton(onClick = { copyLog(context, log) }) { Text("COPY", fontSize = 16.sp) }
            }
        }
        items(log) { Text(it, color = Muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
    }
}

@Composable
private fun Header(self: NodeId?) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Mesh spike", fontSize = 20.sp, color = Muted, modifier = Modifier.weight(1f))
        Text(self?.short ?: "----", fontSize = 40.sp, fontWeight = FontWeight.Black, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun CheckRow(check: Check, onClick: () -> Unit) {
    val color = when {
        check.ok -> Green
        check.required -> Red
        else -> Amber
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .background(color, PanelShape)
            .clickable(enabled = !check.ok, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(check.label, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        Text(if (check.ok) "OK" else "FIX ›", fontSize = 18.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun BigButton(text: String, color: Color, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp),
        shape = PanelShape,
        colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = Color.White),
    ) {
        Text(text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = modifier.padding(top = 12.dp))
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).background(Panel, PanelShape).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 16.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun PeerRow(peer: PeerView, allowListEnabled: Boolean) {
    val (label, color) = when {
        peer.link == LinkState.CONNECTED -> "linked" to Green
        peer.link == LinkState.CONNECTING -> "connecting…" to Amber
        !peer.inRange -> "out of range" to Muted
        !peer.allowed -> "in range · blocked" to Red
        else -> "in range" to Color.White
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).background(Panel, PanelShape).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(peer.nodeId.short, fontSize = 26.sp, fontWeight = FontWeight.Black, fontFamily = FontFamily.Monospace)
        Spacer(Modifier.width(16.dp))
        Text(label, color = color, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        if (allowListEnabled) {
            Switch(checked = peer.allowed, onCheckedChange = { MeshNode.setAllowed(peer.nodeId, it) })
        }
    }
}

@Composable
private fun MessageRow(message: MessageView, self: NodeId?) {
    Column(Modifier.fillMaxWidth().background(Panel, PanelShape).padding(12.dp)) {
        Text(message.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Text(
            message.route.joinToString(" → ") { if (it == self) "me" else it.short },
            fontSize = 16.sp,
            fontFamily = FontFamily.Monospace,
        )
        val details = if (message.own) {
            "sent by me"
        } else {
            val seconds = (message.receivedAt - message.createdAt) / 1000.0
            "${message.hops} hop(s) · arrived ${"%.1f".format(seconds)} s after send (phone clocks may differ)"
        }
        Text(details, color = Muted, fontSize = 13.sp)
    }
}

private fun copyLog(context: Context, log: List<String>) {
    val text = buildString {
        appendLine(DeviceInfo.summary(context))
        appendLine("node ${MeshNode.self.hex}")
        log.asReversed().forEach(::appendLine)
    }
    context.getSystemService(ClipboardManager::class.java)
        ?.setPrimaryClip(ClipData.newPlainText("mesh spike log", text))
    Toast.makeText(context, "Log copied", Toast.LENGTH_SHORT).show()
}

private fun Context.startActivitySafely(intent: Intent) {
    runCatching { startActivity(intent) }
        .onFailure { Toast.makeText(this, "Cannot open settings", Toast.LENGTH_SHORT).show() }
}
