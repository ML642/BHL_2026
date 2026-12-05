package app.rubblemesh.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rubblemesh.data.Role as AppRole
import app.rubblemesh.mesh.LinkState
import app.rubblemesh.mesh.PeerView
import app.rubblemesh.node.GuardStatus
import app.rubblemesh.protocol.NodeId
import app.rubblemesh.ui.components.AppShapes
import app.rubblemesh.ui.components.BigButton
import app.rubblemesh.ui.components.ButtonKind
import app.rubblemesh.ui.components.Caption
import app.rubblemesh.ui.components.InputField
import app.rubblemesh.ui.components.ListRow
import app.rubblemesh.ui.components.Numeric
import app.rubblemesh.ui.components.Palette
import app.rubblemesh.ui.components.SectionTitle
import app.rubblemesh.ui.components.SheetScreen

data class SettingsUi(
    val role: AppRole?,
    val hqUrl: String,
    val hqApiKey: String,
    val peers: List<PeerView>,
    val allowList: Set<NodeId>,
    val demoTopology: Boolean,
    val autoRelay: Boolean,
    val guard: Boolean,
    val guardStatus: GuardStatus,
)

/**
 * Settings: HQ connection (rescuer), auto-relay and Guard mode (civilian, SPEC §15.4), nearby phones and the demo
 * topology (SPEC §16), readiness, profile, role.
 */
@Composable
fun SettingsScreen(
    ui: SettingsUi,
    shortId: String,
    onBack: () -> Unit,
    onDebug: () -> Unit,
    onSaveHq: (url: String, apiKey: String) -> Unit,
    onAllow: (NodeId, Boolean) -> Unit,
    onDemoTopology: (Boolean) -> Unit,
    onAutoRelay: (Boolean) -> Unit,
    onGuard: (Boolean) -> Unit,
    onClearAllowList: () -> Unit,
    onReadiness: () -> Unit,
    onEditProfile: () -> Unit,
    onForgetKeys: () -> Unit,
    onSwitchRole: () -> Unit,
) {
    SheetScreen("Settings", shortId, onDismiss = onBack, onDebug = onDebug) {
        if (ui.role == AppRole.RESCUER) {
            SectionTitle("HQ")
            var url by remember { mutableStateOf(ui.hqUrl) }
            var key by remember { mutableStateOf(ui.hqApiKey) }
            InputField(
                "HQ URL", url, { url = it },
                placeholder = "http://<laptop IP>:8080",
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            InputField("API key", key, { key = it })
            BigButton("Save HQ", height = 56.dp, fontSize = 18.sp) { onSaveHq(url, key) }
        }

        if (ui.role == AppRole.CIVILIAN) {
            SectionTitle("Help automatically")
            SwitchRow("Relay when someone nearby sends SOS", "Listens for SOS while idle, with very little battery.", ui.autoRelay, onAutoRelay)
            SwitchRow("Guard: detect an earthquake", guardText(ui), ui.guard, onGuard)
        }

        SectionTitle("Nearby phones")
        SwitchRow(
            "Demo: link only chosen phones",
            if (ui.demoTopology) "Only phones switched on below may link. For the A ↔ B ↔ C ↔ D demo."
            else "Links with every phone nearby automatically.",
            ui.demoTopology,
            onDemoTopology,
        )
        if (ui.peers.isEmpty()) Caption("No phones seen yet. Start SOS, relay or search first.", Modifier.padding(start = 4.dp))
        ui.peers.forEach { peer ->
            PeerRow(peer, peer.nodeId in ui.allowList, showSwitch = ui.demoTopology) { onAllow(peer.nodeId, it) }
        }
        if (ui.demoTopology && ui.allowList.isNotEmpty()) {
            BigButton("Clear chosen phones", ButtonKind.Secondary, height = 56.dp, fontSize = 18.sp, onClick = onClearAllowList)
        }

        SectionTitle("Phone")
        ListRow("Readiness check", onClick = onReadiness)
        if (ui.role == AppRole.CIVILIAN) ListRow("Edit my profile", onClick = onEditProfile)
        if (ui.role == AppRole.RESCUER) ListRow("Forget rescuer keys", destructive = true, onClick = onForgetKeys)
        ListRow("Switch role", destructive = true, onClick = onSwitchRole)
    }
}

private fun guardText(ui: SettingsUi): String = when {
    !ui.guard -> "Strong shaking starts a 60-s countdown, then SOS if you do not answer. Measures how far you fell."
    !ui.guardStatus.running -> "Starting…"
    ui.guardStatus.barometer -> "On · barometer ready: fall height will be measured."
    else -> "On · no barometer on this phone: shaking trigger only."
}

/** Grey card: title and an explanation on the left, a red-when-on switch on the right. */
@Composable
private fun SwitchRow(title: String, caption: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clip(AppShapes.Card)
            .background(Palette.Surface)
            .toggleable(checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            if (caption != null) Text(caption, fontSize = 15.sp, lineHeight = 20.sp, color = Palette.Muted)
        }
        Switch(checked = checked, onCheckedChange = null, colors = SwitchDefaults.colors(checkedTrackColor = Palette.Red))
    }
}

/** Peer short id, a status dot with its word (colour is never the only signal), and the allow-list switch. */
@Composable
private fun PeerRow(peer: PeerView, allowed: Boolean, showSwitch: Boolean, onChange: (Boolean) -> Unit) {
    val (label, dot) = when {
        peer.link == LinkState.CONNECTED -> "linked" to Palette.Green
        peer.link == LinkState.CONNECTING -> "connecting…" to Palette.Yellow
        !peer.inRange -> "out of range" to Palette.Hairline
        !peer.allowed -> "blocked" to Palette.Red
        else -> "in range" to Palette.Muted
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clip(AppShapes.Card)
            .background(Palette.Surface)
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(peer.nodeId.shortId, style = Numeric, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(16.dp))
        Box(Modifier.size(10.dp).clip(CircleShape).background(dot))
        Text(label, fontSize = 17.sp, color = Palette.Muted, modifier = Modifier.weight(1f).padding(start = 8.dp))
        if (showSwitch) {
            Switch(checked = allowed, onCheckedChange = onChange, colors = SwitchDefaults.colors(checkedTrackColor = Palette.Red))
        }
    }
}
