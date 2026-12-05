package app.rubblemesh.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rubblemesh.data.Role
import app.rubblemesh.mesh.LinkState
import app.rubblemesh.mesh.PeerView
import app.rubblemesh.protocol.NodeId
import app.rubblemesh.ui.components.BigButton
import app.rubblemesh.ui.components.Palette
import app.rubblemesh.ui.components.PanelShape
import app.rubblemesh.ui.components.ScreenScaffold
import app.rubblemesh.ui.components.SectionTitle

data class SettingsUi(
    val role: Role?,
    val hqUrl: String,
    val hqApiKey: String,
    val peers: List<PeerView>,
    val allowList: Set<NodeId>,
    val demoTopology: Boolean,
)

/** Settings: HQ connection (rescuer), nearby phones and the demo topology (SPEC §16), readiness, profile, role. */
@Composable
fun SettingsScreen(
    ui: SettingsUi,
    shortId: String,
    onBack: () -> Unit,
    onDebug: () -> Unit,
    onSaveHq: (url: String, apiKey: String) -> Unit,
    onAllow: (NodeId, Boolean) -> Unit,
    onDemoTopology: (Boolean) -> Unit,
    onClearAllowList: () -> Unit,
    onReadiness: () -> Unit,
    onEditProfile: () -> Unit,
    onForgetKeys: () -> Unit,
    onSwitchRole: () -> Unit,
) {
    ScreenScaffold("Settings", shortId, onBack = onBack, onDebug = onDebug) {
        if (ui.role == Role.RESCUER) {
            SectionTitle("HQ")
            var url by remember { mutableStateOf(ui.hqUrl) }
            var key by remember { mutableStateOf(ui.hqApiKey) }
            OutlinedTextField(url, { url = it }, label = { Text("HQ URL") }, placeholder = { Text("http://<laptop IP>:8080") }, singleLine = true,
                textStyle = TextStyle(fontSize = 18.sp), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth())
            OutlinedTextField(key, { key = it }, label = { Text("API key") }, singleLine = true,
                textStyle = TextStyle(fontSize = 18.sp), modifier = Modifier.fillMaxWidth())
            BigButton("Save HQ", Palette.Relay, height = 56.dp) { onSaveHq(url, key) }
        }

        SectionTitle("Nearby phones")
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(PanelShape).background(Palette.Panel).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Demo: link only chosen phones", fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Switch(checked = ui.demoTopology, onCheckedChange = onDemoTopology)
        }
        Text(
            if (ui.demoTopology) "Only phones switched on below may link. For the A ↔ B ↔ C ↔ D demo."
            else "Links with every phone nearby automatically.",
            fontSize = 16.sp,
            color = Palette.Muted,
        )
        if (ui.peers.isEmpty()) Text("No phones seen yet. Start SOS, relay or search first.", fontSize = 16.sp)
        ui.peers.forEach { peer ->
            PeerRow(peer, peer.nodeId in ui.allowList, showSwitch = ui.demoTopology) { onAllow(peer.nodeId, it) }
        }
        if (ui.demoTopology && ui.allowList.isNotEmpty()) {
            BigButton("Clear chosen phones", Palette.Gray, height = 56.dp, onClick = onClearAllowList)
        }

        SectionTitle("Phone")
        BigButton("Readiness check", Palette.Gray, height = 56.dp, onClick = onReadiness)
        if (ui.role == Role.CIVILIAN) BigButton("Edit my profile", Palette.Gray, height = 56.dp, onClick = onEditProfile)
        if (ui.role == Role.RESCUER) BigButton("Forget rescuer keys", Palette.Gray, height = 56.dp, onClick = onForgetKeys)
        BigButton("Switch role", Palette.Gray, height = 56.dp, onClick = onSwitchRole)
    }
}

@Composable
private fun PeerRow(peer: PeerView, allowed: Boolean, showSwitch: Boolean, onChange: (Boolean) -> Unit) {
    val (label, color) = when {
        peer.link == LinkState.CONNECTED -> "linked" to Palette.Safe
        peer.link == LinkState.CONNECTING -> "connecting…" to Palette.Warn
        !peer.inRange -> "out of range" to Palette.Muted
        !peer.allowed -> "blocked" to Palette.Sos
        else -> "in range" to Palette.Text
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(PanelShape).background(Palette.Panel).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(peer.nodeId.shortId, fontSize = 28.sp, fontWeight = FontWeight.Black, fontFamily = FontFamily.Monospace)
        Spacer(Modifier.width(16.dp))
        Text(label, color = color, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        if (showSwitch) Switch(checked = allowed, onCheckedChange = onChange)
    }
}
