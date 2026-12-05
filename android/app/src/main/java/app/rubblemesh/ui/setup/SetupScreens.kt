package app.rubblemesh.ui.setup

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.rubblemesh.ui.components.AppShapes
import app.rubblemesh.ui.components.BigButton
import app.rubblemesh.ui.components.ButtonKind
import app.rubblemesh.ui.components.Caption
import app.rubblemesh.ui.components.Palette
import app.rubblemesh.ui.components.ScreenScaffold
import app.rubblemesh.ui.components.StatusRow
import app.rubblemesh.ui.components.Tone
import app.rubblemesh.ui.components.softGlow

/** First launch: one APK, the role decides what the phone does (SPEC §2). */
@Composable
fun RoleScreen(shortId: String, onDebug: () -> Unit, onCivilian: () -> Unit, onRescuer: () -> Unit) {
    ScreenScaffold("Welcome", shortId, onDebug = onDebug, tone = Tone.Accent) {
        Text("Who uses this phone?", fontSize = 30.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 12.dp))
        RoleCard(
            Icons.Outlined.Person,
            "I am a civilian",
            "Fill in a short profile now. If a building collapses, one tap sends SOS.",
            onCivilian,
        )
        RoleCard(Icons.Outlined.Search, "I am a rescuer", "Needs the rescuer key bundle from your team lead.", onRescuer)
    }
}

/** White choice card on the red welcome screen: red icon badge, title, one-line explanation, chevron. */
@Composable
private fun RoleCard(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 112.dp)
            .softGlow(Color.Black, AppShapes.Card)
            .clip(AppShapes.Card)
            .background(Palette.White)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(56.dp).clip(CircleShape).background(Palette.RedTint), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = Palette.Red, modifier = Modifier.size(28.dp))
        }
        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Palette.Ink)
            Text(subtitle, fontSize = 16.sp, color = Palette.Muted, lineHeight = 22.sp)
        }
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = Palette.Muted)
    }
}

/** One card per check with a green or red status stripe; tapping a red one fixes it (SPEC §15.1). */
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
        Caption(if (allOk) "All set. Keep Bluetooth on." else "Tap each red row to fix it.")
        BigButton("Done", if (allOk) ButtonKind.Primary else ButtonKind.Secondary, onClick = onBack)
    }
}

fun Context.startActivitySafely(intent: Intent) {
    runCatching { startActivity(intent) }
        .onFailure { Toast.makeText(this, "Cannot open settings", Toast.LENGTH_SHORT).show() }
}
