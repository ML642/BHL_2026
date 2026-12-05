package app.rubblemesh.ui.civilian

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rubblemesh.data.OwnState
import app.rubblemesh.mesh.LinkState
import app.rubblemesh.mesh.PeerView
import app.rubblemesh.node.ModeController.Companion.CANCEL_WINDOW_S
import app.rubblemesh.protocol.Mode
import app.rubblemesh.ui.components.BigButton
import app.rubblemesh.ui.components.ButtonKind
import app.rubblemesh.ui.components.Caption
import app.rubblemesh.ui.components.HoldButton
import app.rubblemesh.ui.components.IconCircleButton
import app.rubblemesh.ui.components.Notice
import app.rubblemesh.ui.components.Numeric
import app.rubblemesh.ui.components.Palette
import app.rubblemesh.ui.components.Panel
import app.rubblemesh.ui.components.ScreenScaffold
import app.rubblemesh.ui.components.Tone
import app.rubblemesh.ui.components.softGlow
import kotlinx.coroutines.delay

/** What the civilian home screen needs; built by the caller from AppGraph flows. */
data class CivilianUi(
    val state: OwnState,
    val peers: List<PeerView>,
    val heldSos: Int,
    val hasProfile: Boolean,
    /** Guard mode felt strong shaking (SPEC §15.4): wall-clock ms when SOS fires by itself; null when no countdown. */
    val guardCountdownEndsAtMs: Long? = null,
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
    onGuardOk: () -> Unit,
) {
    ScreenScaffold(
        "RubbleMesh",
        shortId,
        onDebug = onDebug,
        tone = Tone.Accent,
        actions = { IconCircleButton(Icons.Outlined.Settings, "Settings", onSettings) },
    ) {
        when (ui.state.mode) {
            Mode.IDLE, Mode.RESCUER -> {
                val countdown = ui.guardCountdownEndsAtMs
                if (countdown != null) GuardCountdown(countdown, onGuardOk, onSos) else Idle(ui.hasProfile, onSos, onRelay)
            }
            Mode.SOS -> Sos(ui, onCancelSos, onRescued)
            Mode.BEACON_ONLY -> BeaconOnly(onRescued)
            Mode.RELAY -> Relay(ui, onRescued)
        }
    }
}

@Composable
private fun Idle(hasProfile: Boolean, onSos: () -> Unit, onRelay: () -> Unit) {
    SosButton(onSos)
    Text(
        "Trapped? Tap once.",
        fontSize = 24.sp,
        fontWeight = FontWeight.SemiBold,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
    if (!hasProfile) Notice("No profile yet — rescuers will see only your position.")
    BigButton("I'm safe — help relay", ButtonKind.Glass, height = 72.dp, onClick = onRelay)
}

/** Guard mode felt a quake: SOS goes out by itself unless the owner answers. */
@Composable
private fun GuardCountdown(endsAtMs: Long, onOk: () -> Unit, onSos: () -> Unit) {
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(endsAtMs) {
        while (nowMs < endsAtMs) {
            delay(250)
            nowMs = System.currentTimeMillis()
        }
    }
    val left = ((endsAtMs - nowMs + 999) / 1000).coerceAtLeast(0)
    Hero(Icons.Outlined.Warning, "Strong shaking")
    Text(
        "SOS in $left s",
        style = Numeric,
        fontSize = 40.sp,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
    BigButton("I'm OK", ButtonKind.OnAccent, height = 96.dp, fontSize = 26.sp, onClick = onOk)
    BigButton("SOS now", ButtonKind.Glass, height = 80.dp, fontSize = 22.sp, onClick = onSos)
}

/** White disc with two soft halo rings; the whole circle is the tap target. */
@Composable
private fun SosButton(onSos: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .aspectRatio(1f)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.08f))
            .clickable(role = Role.Button, onClickLabel = "Send SOS", onClick = onSos),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.fillMaxSize(0.86f).clip(CircleShape).background(Color.White.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .fillMaxSize(0.84f)
                    .softGlow(Color.Black, CircleShape, elevation = 24.dp)
                    .clip(CircleShape)
                    .background(Palette.White),
                contentAlignment = Alignment.Center,
            ) {
                Text("SOS", fontSize = 84.sp, fontWeight = FontWeight.Black, color = Palette.Red, letterSpacing = 2.sp)
            }
        }
    }
}

@Composable
private fun Sos(ui: CivilianUi, onCancel: () -> Unit, onRescued: () -> Unit) {
    var nowMs by remember(ui.state.createdAt) { mutableLongStateOf(System.currentTimeMillis()) }
    // Counted from the trigger itself, never from when this screen appeared: reopening the app later must not
    // show Cancel again (ModeController rejects a late cancel anyway).
    val anchorMs = ui.state.createdAt * 1000L
    val leftMs = CANCEL_WINDOW_S * 1000L - (nowMs - anchorMs)
    val left = if (leftMs > 0L) ((leftMs + 999L) / 1000L).coerceAtMost(CANCEL_WINDOW_S.toLong()) else 0L
    LaunchedEffect(ui.state.createdAt) {
        while (System.currentTimeMillis() - anchorMs < CANCEL_WINDOW_S * 1000L) {
            delay(200)
            nowMs = System.currentTimeMillis()
        }
        nowMs = System.currentTimeMillis()
    }
    Hero(Icons.Outlined.Notifications, "SOS sent")
    if (left > 0) {
        BigButton("Cancel  $left", ButtonKind.OnAccent, height = 96.dp, fontSize = 26.sp, onClick = onCancel)
        return
    }
    Panel {
        Big("Stay calm. Save battery.")
        Status(ui.state.position != null, "Position saved", "Looking for position…")
        LinkStatus(ui.peers)
        if (ui.heldSos > 1) Line("Carrying ${ui.heldSos - 1} other SOS")
    }
    Caption("Help phones near you find you. Keep the phone on.")
    HoldButton("I'm rescued", onRescued)
}

@Composable
private fun BeaconOnly(onRescued: () -> Unit) {
    Hero(Icons.Outlined.CheckCircle, "Rescuers have your data")
    Panel {
        Big("Beacon only.")
        Line("Saving battery. Rescuers can still find this phone.")
    }
    HoldButton("I'm rescued", onRescued)
}

@Composable
private fun Relay(ui: CivilianUi, onStop: () -> Unit) {
    Hero(Icons.Outlined.Share, "Relaying")
    Panel {
        // Auto-relay woke without a tap (SPEC §15.4 S1): explain why the phone is suddenly busy.
        Big(if (ui.state.autoRelay) "Someone nearby sent SOS. Relaying it automatically." else "Thank you.")
        LinkStatus(ui.peers)
        Line("Carrying ${ui.heldSos} SOS")
    }
    HoldButton("Stop relaying", onStop)
}

/** Mode headline on the red screen: an outline icon in a glass circle above a bold title. */
@Composable
private fun Hero(icon: ImageVector, title: String) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            Modifier.size(104.dp).clip(CircleShape).background(Palette.OnRedGlass),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(52.dp))
        }
        Text(title, fontSize = 34.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    }
}

/** Dot plus text: green when done, yellow while waiting. The text alone also tells the state. */
@Composable
private fun Status(done: Boolean, doneText: String, waitingText: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(if (done) Palette.Green else Palette.Yellow))
        Text(if (done) doneText else waitingText, fontSize = 19.sp, modifier = Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun LinkStatus(peers: List<PeerView>) {
    val linked = peers.count { it.link == LinkState.CONNECTED }
    Status(linked > 0, "Linked to $linked phone(s)", "Searching for phones nearby…")
}

@Composable
private fun Big(text: String) = Text(text, fontSize = 24.sp, fontWeight = FontWeight.Bold)

@Composable
private fun Line(text: String) = Text(text, fontSize = 19.sp, style = Numeric)