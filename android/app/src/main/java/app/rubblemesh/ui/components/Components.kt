package app.rubblemesh.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Every screen: optional back button, title, and this phone's short id in large type top-right (SPEC §16).
 * Long-press the short id to open the debug screen.
 */
@Composable
fun ScreenScaffold(
    title: String,
    shortId: String,
    onBack: (() -> Unit)? = null,
    onDebug: () -> Unit,
    actions: @Composable () -> Unit = {},
    tone: Tone = Tone.Plain,
    scroll: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    SystemBarIcons(dark = tone == Tone.Plain)
    CompositionLocalProvider(LocalTone provides tone, LocalContentColor provides tone.content) {
        Column(
            Modifier
                .fillMaxSize()
                .background(tone.background)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 20.dp),
        ) {
            TopBar(title, shortId, onBack, onDebug, actions)
            ScreenBody(scroll, content)
        }
    }
}

@Composable
private fun ColumnScope.ScreenBody(scroll: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val body = Modifier.fillMaxWidth().weight(1f)
    Column(
        (if (scroll) body.verticalScroll(rememberScrollState()) else body).padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        content = content,
    )
}

@Composable
private fun TopBar(title: String, shortId: String, onBack: (() -> Unit)?, onDebug: () -> Unit, actions: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 72.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (onBack != null) IconCircleButton(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "Back", onBack)
        Text(
            title,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        actions()
        ShortIdBadge(shortId, onDebug)
    }
}

@Composable
private fun ShortIdBadge(shortId: String, onDebug: () -> Unit) {
    val latestOnDebug by rememberUpdatedState(onDebug)
    Text(
        shortId,
        style = Numeric,
        fontSize = 28.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.sp,
        modifier = Modifier
            .clip(AppShapes.Pill)
            .background(LocalTone.current.glass)
            .pointerInput(Unit) { detectTapGestures(onLongPress = { latestOnDebug() }) }
            .padding(horizontal = 14.dp, vertical = 6.dp),
    )
}

/** Round 56-dp button with an outline icon: back, settings and other secondary actions. */
@Composable
fun IconCircleButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(56.dp)
            .clip(CircleShape)
            .background(LocalTone.current.glass)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = description, modifier = Modifier.size(28.dp))
    }
}

/**
 * Pill button styles. [Primary] (red, glowing) is the one main action of a white screen; [OnAccent] (white, red text)
 * is the main action of a red screen; [Secondary] and [Glass] are the quiet alternatives on white and red.
 */
enum class ButtonKind { Primary, Secondary, OnAccent, Glass }

@Composable
fun BigButton(
    text: String,
    kind: ButtonKind = ButtonKind.Primary,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    height: Dp = 64.dp,
    fontSize: TextUnit = 20.sp,
    onClick: () -> Unit,
) {
    val fill = when (kind) {
        ButtonKind.Primary -> AccentGradient
        ButtonKind.Secondary -> SolidColor(Palette.Surface)
        ButtonKind.OnAccent -> SolidColor(Palette.White)
        ButtonKind.Glass -> SolidColor(Palette.OnRedGlass)
    }
    val textColor = when (kind) {
        ButtonKind.Primary, ButtonKind.Glass -> Palette.White
        ButtonKind.Secondary -> Palette.Ink
        ButtonKind.OnAccent -> Palette.Red
    }
    val glow = when (kind) {
        ButtonKind.Primary -> Palette.Red
        ButtonKind.OnAccent -> Color.Black
        else -> null
    }
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = height)
            .alpha(if (enabled) 1f else 0.4f)
            .softGlow(if (enabled) glow else null, AppShapes.Pill)
            .clip(AppShapes.Pill)
            .background(fill)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = textColor, fontSize = fontSize, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    }
}

/** Diffuse coloured shadow that makes key controls feel tactile; a no-op when [color] is null. */
fun Modifier.softGlow(color: Color?, shape: androidx.compose.ui.graphics.Shape, elevation: Dp = 14.dp): Modifier =
    if (color == null) this else shadow(elevation, shape, clip = false, ambientColor = color.copy(alpha = 0.35f), spotColor = color.copy(alpha = 0.45f))

/** Fires [onConfirmed] only after a continuous 2-s press, so it cannot happen by accident (SPEC §2). */
@Composable
fun HoldButton(text: String, onConfirmed: () -> Unit) {
    val latestOnConfirmed by rememberUpdatedState(onConfirmed)
    var pressed by remember { mutableStateOf(false) }
    val progress by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = tween(if (pressed) HOLD_MS.toInt() else 150),
        label = "hold",
    )
    val accent = LocalTone.current == Tone.Accent
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .clip(AppShapes.Pill)
            .background(LocalTone.current.glass)
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    pressed = true
                    val released = withTimeoutOrNull(HOLD_MS) { tryAwaitRelease() }
                    pressed = false
                    if (released == null) latestOnConfirmed()
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.matchParentSize()) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(progress)
                    .background(if (accent) Palette.White.copy(alpha = 0.4f) else Palette.Red.copy(alpha = 0.25f)),
            )
        }
        Text("$text (hold 2 s)", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * Rounded card: light grey on white screens, white on red ones. An optional [stripe] on the left edge marks status;
 * it is never the only signal, the card text says the same thing.
 */
@Composable
fun Panel(modifier: Modifier = Modifier, stripe: Color? = null, content: @Composable ColumnScope.() -> Unit) {
    val onAccent = LocalTone.current == Tone.Accent
    CompositionLocalProvider(LocalContentColor provides Palette.Ink) {
        Column(
            modifier
                .fillMaxWidth()
                .softGlow(if (onAccent) Color.Black else null, AppShapes.Card, elevation = 10.dp)
                .clip(AppShapes.Card)
                .background(if (onAccent) Palette.White else Palette.Surface)
                .statusStripe(stripe)
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            content = content,
        )
    }
}

private fun Modifier.statusStripe(color: Color?): Modifier =
    if (color == null) this else drawBehind { drawRect(color, size = Size(5.dp.toPx(), size.height)) }

@Composable
fun SectionTitle(text: String) {
    val color = if (LocalTone.current == Tone.Accent) Palette.OnRedMuted else Palette.Muted
    Text(text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = color, modifier = Modifier.padding(top = 10.dp, start = 4.dp))
}

/** Secondary text that matches the screen tone. */
@Composable
fun Caption(text: String, modifier: Modifier = Modifier, textAlign: TextAlign? = null) {
    val color = if (LocalTone.current == Tone.Accent) Palette.OnRedMuted else Palette.Muted
    Text(text, fontSize = 17.sp, color = color, textAlign = textAlign, modifier = modifier)
}

/** A warning the user should act on: card with a yellow stripe and a warning icon. */
@Composable
fun Notice(text: String) {
    Panel(stripe = Palette.Yellow) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Outlined.Warning, contentDescription = null, tint = Palette.Yellow, modifier = Modifier.size(24.dp))
            Text(text, fontSize = 17.sp)
        }
    }
}

/** Readiness row (SPEC §15.1): green stripe and "OK", or red stripe and a tappable "Fix". */
@Composable
fun StatusRow(label: String, ok: Boolean, okText: String = "OK", badText: String = "Fix", onClick: (() -> Unit)? = null) {
    val tappable = !ok && onClick != null
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clip(AppShapes.Card)
            .background(Palette.Surface)
            .statusStripe(if (ok) Palette.Green else Palette.Red)
            .let { if (tappable) it.clickable(role = Role.Button, onClick = onClick!!) else it }
            .padding(start = 22.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Palette.Ink, modifier = Modifier.weight(1f))
        if (ok) {
            Icon(Icons.Outlined.Check, contentDescription = null, tint = Palette.Green, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(6.dp))
            Text(okText, fontSize = 18.sp, color = Palette.Muted)
        } else {
            Text(badText, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Palette.Red)
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = Palette.Red)
        }
    }
}

/** Small red pill for victim tags (CHILD, MEDS, …). */
@Composable
fun TagPill(text: String) {
    Text(
        text,
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
        color = Palette.RedDeep,
        modifier = Modifier.clip(AppShapes.Pill).background(Palette.RedTint).padding(horizontal = 12.dp, vertical = 4.dp),
    )
}

/** Tappable settings row with a chevron; [destructive] rows are red. */
@Composable
fun ListRow(label: String, destructive: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .clip(AppShapes.Card)
            .background(Palette.Surface)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = 20.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            fontSize = 18.sp,
            fontWeight = FontWeight.Medium,
            color = if (destructive) Palette.Red else Palette.Ink,
            modifier = Modifier.weight(1f),
        )
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = Palette.Muted)
    }
}

/** Text field: grey fill at rest, red outline while focused. */
@Composable
fun InputField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth(),
    singleLine: Boolean = true,
    placeholder: String? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it) } },
        singleLine = singleLine,
        textStyle = TextStyle(fontSize = 18.sp),
        keyboardOptions = keyboardOptions,
        shape = AppShapes.Field,
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = Palette.Ink,
            unfocusedTextColor = Palette.Ink,
            focusedContainerColor = Palette.White,
            unfocusedContainerColor = Palette.Surface,
            focusedBorderColor = Palette.Red,
            unfocusedBorderColor = Color.Transparent,
            focusedLabelColor = Palette.Red,
            unfocusedLabelColor = Palette.Muted,
            cursorColor = Palette.Red,
        ),
        modifier = modifier,
    )
}

/**
 * White bottom sheet with large rounded top corners, drawn over the dimmed screen it was opened from.
 * Tapping the dimmed area dismisses it. Keeps the short id visible and long-pressable (SPEC §16).
 */
@Composable
fun SheetScreen(
    title: String,
    shortId: String,
    onDismiss: () -> Unit,
    onDebug: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shown = remember { MutableTransitionState(false).apply { targetState = true } }
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(shown, enter = fadeIn(tween(200))) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Palette.Scrim)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
            )
        }
        AnimatedVisibility(
            shown,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(tween(280)) { it } + fadeIn(tween(200)),
        ) {
            CompositionLocalProvider(LocalTone provides Tone.Plain, LocalContentColor provides Palette.Ink) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .fillMaxHeight(0.9f)
                        .clip(AppShapes.Sheet)
                        .background(Palette.White)
                        .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                        .padding(horizontal = 20.dp),
                ) {
                    Box(
                        Modifier
                            .padding(top = 10.dp)
                            .align(Alignment.CenterHorizontally)
                            .size(width = 40.dp, height = 5.dp)
                            .clip(AppShapes.Pill)
                            .background(Palette.Hairline),
                    )
                    Row(Modifier.fillMaxWidth().height(72.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(title, fontSize = 26.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        ShortIdBadge(shortId, onDebug)
                    }
                    ScreenBody(scroll = true, content)
                }
            }
        }
    }
}

private const val HOLD_MS = 2_000L

/** Grey card: title and an explanation on the left, a red-when-on switch on the right. */
@Composable
fun SwitchRow(title: String, caption: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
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
