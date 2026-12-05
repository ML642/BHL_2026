package app.rubblemesh.ui.setup

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rubblemesh.location.HomeGeocoder
import app.rubblemesh.protocol.Beacon
import app.rubblemesh.protocol.ProfileV1
import app.rubblemesh.ui.components.AppShapes
import app.rubblemesh.ui.components.BigButton
import app.rubblemesh.ui.components.Palette
import app.rubblemesh.ui.components.Caption
import app.rubblemesh.ui.components.InputField
import app.rubblemesh.ui.components.ScreenScaffold
import app.rubblemesh.ui.components.SectionTitle
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val MED_FLAGS = listOf(
    ProfileV1.MED_INSULIN to "Insulin",
    ProfileV1.MED_CRITICAL_MEDICATION to "Other critical medication",
    ProfileV1.MED_PREGNANT to "Pregnant",
    ProfileV1.MED_REDUCED_MOBILITY to "Reduced mobility",
    ProfileV1.MED_HEARING_IMPAIRED to "Hearing impaired",
)

/**
 * Profile form (SPEC §6). Saving requires explicit consent for health data (RODO/GDPR art. 9).
 * The home address is geocoded here, on save, never at SOS time.
 *
 * The form state uses plain `remember`, not `rememberSaveable`: saved instance state is handed to the system in
 * plain text, and these fields are health data that may only be stored encrypted (SPEC §6.2). Unsaved edits are
 * lost on rotation; that is the price.
 */
@Composable
fun ProfileScreen(
    shortId: String,
    initial: ProfileV1?,
    onBack: (() -> Unit)?,
    onDebug: () -> Unit,
    onSave: suspend (ProfileV1, consentAt: Long) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(initial?.displayName.orEmpty()) }
    var birthYear by remember { mutableStateOf(initial?.birthYear?.takeIf { it > 0 }?.toString().orEmpty()) }
    var adults by remember { mutableStateOf((initial?.adults ?: 1).toString()) }
    var children by remember { mutableStateOf((initial?.children ?: 0).toString()) }
    var flags by remember { mutableIntStateOf(initial?.medFlags ?: 0) }
    var address by remember { mutableStateOf("") }
    var floor by remember { mutableStateOf(initial?.homeFloor?.takeIf { it != Beacon.FLOOR_UNKNOWN }?.toString().orEmpty()) }
    var notes by remember { mutableStateOf(initial?.medicalNotes.orEmpty()) }
    var contact by remember { mutableStateOf(initial?.emergencyContact.orEmpty()) }
    var consent by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }

    ScreenScaffold("My profile", shortId, onBack = onBack, onDebug = onDebug) {
        Caption("Only rescuers can read this. It stays encrypted on your phone.")
        Field("Name", name, ProfileV1.MAX_NAME) { name = it }
        Field("Birth year", birthYear, 4, KeyboardType.Number) { birthYear = it.filter(Char::isDigit) }
        Row {
            Field("Adults at home", adults, 2, KeyboardType.Number, Modifier.weight(1f)) { adults = it.filter(Char::isDigit) }
            Field("Children < 14", children, 2, KeyboardType.Number, Modifier.weight(1f).padding(start = 8.dp)) {
                children = it.filter(Char::isDigit)
            }
        }

        SectionTitle("Medical")
        MED_FLAGS.forEach { (flag, label) ->
            CheckRow(label, flags and flag != 0) { checked -> flags = if (checked) flags or flag else flags and flag.inv() }
        }
        Field("Notes: allergies, medication", notes, ProfileV1.MAX_NOTES) { notes = it }
        Field("Emergency contact phone", contact, ProfileV1.MAX_CONTACT, KeyboardType.Phone) { contact = it }

        SectionTitle("Home")
        Field(if (initial?.hasHome() == true) "Home address (leave empty to keep)" else "Home address", address, 120) { address = it }
        Field("Floor", floor, 3, KeyboardType.Number) { floor = it.filter { c -> c.isDigit() || c == '-' } }

        SectionTitle("Consent")
        CheckRow("I agree that my health data is stored encrypted on this phone and shared only with rescuers.", consent) {
            consent = it
        }
        BigButton(if (saving) "Saving…" else "Save", enabled = consent && !saving) {
            saving = true
            scope.launch {
                try {
                    val home = if (address.isNotBlank()) HomeGeocoder.geocode(context, address) else null
                    val builder = (initial?.toBuilder() ?: ProfileV1.builder())
                        .displayName(name.trim())
                        .birthYear(birthYear.toIntOrNull()?.coerceIn(0, 2100) ?: 0)
                        .adults(adults.toIntOrNull()?.coerceIn(0, 255) ?: 0)
                        .children(children.toIntOrNull()?.coerceIn(0, 255) ?: 0)
                        .medFlags(flags)
                        .homeFloor(floor.toIntOrNull()?.coerceIn(-127, 127) ?: Beacon.FLOOR_UNKNOWN)
                        .medicalNotes(notes.trim())
                        .emergencyContact(contact.trim())
                    if (home != null) builder.home((home.first * 1e6).roundToInt(), (home.second * 1e6).roundToInt())
                    if (address.isNotBlank() && home == null) {
                        // A new address replaces the old home even when it cannot be located: an SOS without GPS
                        // must never point rescuers to the previous home.
                        builder.home(ProfileV1.LAT_UNKNOWN, 0)
                        Toast.makeText(context, "Address not found (no internet?). Saved without it.", Toast.LENGTH_LONG).show()
                    }
                    onSave(builder.build(), System.currentTimeMillis())
                } finally {
                    saving = false
                }
            }
        }
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    maxLength: Int,
    keyboard: KeyboardType = KeyboardType.Text,
    modifier: Modifier = Modifier.fillMaxWidth(),
    onChange: (String) -> Unit,
) {
    InputField(
        label = label,
        value = value,
        onChange = { if (it.length <= maxLength) onChange(it) },
        singleLine = maxLength <= 48,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        modifier = modifier,
    )
}

@Composable
private fun CheckRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(AppShapes.Card)
            .background(Palette.Surface)
            .clickable(role = Role.Checkbox) { onChange(!checked) }
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Text(label, fontSize = 18.sp, lineHeight = 24.sp, modifier = Modifier.weight(1f).padding(end = 8.dp))
    }
}
