package app.rubblemesh.ui.civilian

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rubblemesh.data.OwnState
import app.rubblemesh.mesh.LinkState
import app.rubblemesh.mesh.PeerView
import app.rubblemesh.protocol.Mode
import app.rubblemesh.ui.components.BigButton
import app.rubblemesh.ui.components.HoldButton
import app.rubblemesh.ui.components.Palette
import app.rubblemesh.ui.components.Panel
import app.rubblemesh.ui.components.ScreenScaffold
import kotlinx.coroutines.delay

/** What the civilian home screen needs; built by the caller from AppGraph flows. */
data class CivilianUi(
    val state: OwnState,
    val peers: List<PeerView>,
    val heldSos: Int,
    val hasProfile: Boolean,
)

/**
 * Civilian home (SPEC §15.2): one huge SOS button that acts at once, a 5-s cancel window, relay mode,
 * and a hold-to-confirm "I'm rescued". No text walls.
 */
@Composable
fun CivilianHomeScreen(
    ui: CivilianUi,
    shortId: String,
    onDebug: () -> Unit,
    onSettings: () -> Unit,
    onSos: () -> Unit,
    onCancelSos: () -> Unit,
    onRelay: () -> Unit,
    onRescued: () -> Unit,
) {
    ScreenScaffold(
        "RubbleMesh",
        shortId,
        onDebug = onDebug,
        actions = { Text("⚙", fontSize = 32.sp, modifier = Modifier.clickable(onClick = onSettings)) },
    ) {
        when (ui.state.mode) {
            Mode.IDLE, Mode.RESCUER -> Idle(ui.hasProfile, onSos, onRelay)
            Mode.SOS -> Sos(ui, onCancelSos, onRescued)
            Mode.BEACON_ONLY -> BeaconOnly(onRescued)
            Mode.RELAY -> Relay(ui, onRescued)
        }
    }
}

@Composable
private fun Idle(hasProfile: Boolean, onSos: () -> Unit, onRelay: () -> Unit) {
    Spacer(Modifier.height(8.dp))
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(CircleShape)
            .background(Palette.Sos)
            .clickable(onClick = onSos),
        contentAlignment = Alignment.Center,
    ) {
        Text("SOS", fontSize = 88.sp, fontWeight = FontWeight.Black)
    }
    Text("Trapped? Tap once.", fontSize = 22.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    if (!hasProfile) Text("No profile yet — rescuers will see only your position.", color = Palette.Warn, fontSize = 16.sp)
    BigButton("I'm safe — help relay", Palette.Relay, onClick = onRelay)
}

@Composable
private fun Sos(ui: CivilianUi, onCancel: () -> Unit, onRescued: () -> Unit) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    val left = CANCEL_WINDOW_S - (now - ui.state.createdAt)
    LaunchedEffect(ui.state.createdAt) {
        while (System.currentTimeMillis() / 1000 - ui.state.createdAt <= CANCEL_WINDOW_S) {
            delay(250)
            now = System.currentTimeMillis() / 1000
        }
        now = System.currentTimeMillis() / 1000
    }
    Banner("SOS SENT", Palette.Sos)
    if (left > 0) {
        BigButton("CANCEL ($left)", Palette.Gray, height = 96.dp, onClick = onCancel)
        return
    }
    Panel {
        Big("Stay calm. Save battery.")
        Line(if (ui.state.position != null) "✓ Position saved" else "… Looking for position")
        Line(linkText(ui.peers))
        if (ui.heldSos > 1) Line("Carrying ${ui.heldSos - 1} other SOS")
    }
    Text("Help phones near you find you. Keep the phone on.", fontSize = 18.sp, color = Palette.Muted)
    HoldButton("I'm rescued", Palette.Safe, onRescued)
}

@Composable
private fun BeaconOnly(onRescued: () -> Unit) {
    Banner("RESCUERS HAVE YOUR DATA", Palette.Safe)
    Panel {
        Big("Beacon only.")
        Line("Saving battery. Rescuers can still find this phone.")
    }
    HoldButton("I'm rescued", Palette.Safe, onRescued)
}

@Composable
private fun Relay(ui: CivilianUi, onStop: () -> Unit) {
    Banner("RELAYING", Palette.Relay)
    Panel {
        Big("Thank you.")
        Line(linkText(ui.peers))
        Line("Carrying ${ui.heldSos} SOS")
    }
    HoldButton("Stop relaying", Palette.Gray, onStop)
}

@Composable
private fun Banner(text: String, color: androidx.compose.ui.graphics.Color) {
    Box(
        Modifier.fillMaxWidth().height(96.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp)).background(color),
        contentAlignment = Alignment.Center,
    ) { Text(text, fontSize = 30.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center) }
}

@Composable
private fun Big(text: String) = Text(text, fontSize = 26.sp, fontWeight = FontWeight.Bold)

@Composable
private fun Line(text: String) = Text(text, fontSize = 20.sp)

private fun linkText(peers: List<PeerView>): String {
    val linked = peers.count { it.link == LinkState.CONNECTED }
    return if (linked == 0) "… Searching for phones nearby" else "✓ Linked to $linked phone(s)"
}

private const val CANCEL_WINDOW_S = 5L
