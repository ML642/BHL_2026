package app.rubblemesh.ui.setup

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.rubblemesh.ui.components.BigButton
import app.rubblemesh.ui.components.Palette
import app.rubblemesh.ui.components.ScreenScaffold
import app.rubblemesh.ui.components.StatusRow

/** First launch: one APK, the role decides what the phone does (SPEC §2). */
@Composable
fun RoleScreen(shortId: String, onDebug: () -> Unit, onCivilian: () -> Unit, onRescuer: () -> Unit) {
    ScreenScaffold("Welcome", shortId, onDebug = onDebug) {
        Text("Who uses this phone?", fontSize = 26.sp)
        BigButton("I am a civilian", Palette.Safe, height = 96.dp, onClick = onCivilian)
        Text("Fill in a short profile now. If a building collapses, one tap sends SOS.", color = Palette.Muted, fontSize = 18.sp)
        BigButton("I am a rescuer", Palette.Relay, height = 96.dp, onClick = onRescuer)
        Text("Needs the rescuer key bundle from your team lead.", color = Palette.Muted, fontSize = 18.sp)
    }
}

/** Big red/green rows; tapping a red row fixes it (SPEC §15.1). */
@Composable
fun ReadinessScreen(shortId: String, keysPresent: Boolean, onBack: () -> Unit, onDebug: () -> Unit) {
    val context = LocalContext.current
    var checks by remember { mutableStateOf(Readiness.checks(context, keysPresent)) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        checks = Readiness.checks(context, keysPresent)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { checks = Readiness.checks(context, keysPresent) }

    ScreenScaffold("Ready?", shortId, onBack = onBack, onDebug = onDebug) {
        checks.forEach { check ->
            StatusRow(check.label, check.ok) {
                if (check.kind == CheckKind.PERMISSIONS) permissions.launch(Readiness.requiredPermissions())
                else Readiness.settingsIntent(check.kind)?.let { context.startActivitySafely(it) }
            }
        }
        val allOk = checks.all { it.ok }
        Text(
            if (allOk) "All set. Keep Bluetooth on." else "Tap each red row to fix it.",
            fontSize = 20.sp,
            color = if (allOk) Palette.Text else Palette.Warn,
        )
        BigButton("Done", if (allOk) Palette.Safe else Palette.Gray, onClick = onBack)
    }
}

fun Context.startActivitySafely(intent: Intent) {
    runCatching { startActivity(intent) }
        .onFailure { Toast.makeText(this, "Cannot open settings", Toast.LENGTH_SHORT).show() }
}
