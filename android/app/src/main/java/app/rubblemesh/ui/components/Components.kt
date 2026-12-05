package app.rubblemesh.ui.components

import androidx.compose.ui.unit.TextUnit
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.withTimeoutOrNull

/** High-contrast palette: readable in poor light, colour is never the only signal. */
object Palette {
    val Background = Color(0xFF000000)
    val Panel = Color(0xFF1C1C1C)
    val PanelMuted = Color(0xFF2A2A2A)
    val Text = Color.White
    val Muted = Color(0xFFB8B8B8)
    val Sos = Color(0xFFD50000)
    val Safe = Color(0xFF2E7D32)
    val Relay = Color(0xFF1565C0)
    val Warn = Color(0xFFF9A825)
    val Gray = Color(0xFF424242)
}

val PanelShape = RoundedCornerShape(10.dp)

@Composable
fun RubbleMeshTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(background = Palette.Background, surface = Palette.Background)) {
        // Without this, Text defaults to black: invisible on the black background.
        CompositionLocalProvider(LocalContentColor provides Palette.Text) {
            Box(Modifier.fillMaxSize().background(Palette.Background)) { content() }
        }
    }
}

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
    scroll: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 16.dp),
    ) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) {
                Box(
                    Modifier.sizeIn(minWidth = 56.dp, minHeight = 56.dp).clip(PanelShape).clickable(onClick = onBack),
                    contentAlignment = Alignment.Center,
                ) { Text("‹", fontSize = 40.sp, fontWeight = FontWeight.Bold) }
            }
            Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f).padding(start = 4.dp))
            actions()
            Text(
                shortId,
                fontSize = 36.sp,
                fontWeight = FontWeight.Black,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier
                    .padding(start = 12.dp)
                    .pointerInput(Unit) { detectTapGestures(onLongPress = { onDebug() }) },
            )
        }
        val body = Modifier.fillMaxWidth().weight(1f)
        Column(
            if (scroll) body.verticalScroll(rememberScrollState()) else body,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

@Composable
fun BigButton(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    height: Dp = 72.dp,
    textColor: Color = Color.White,
    fontSize: TextUnit = 22.sp,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.fillMaxWidth().heightIn(min = height),
        shape = PanelShape,
        colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = textColor),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
    ) {
        Text(text, fontSize = fontSize, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    }
}

/** Fires [onConfirmed] only after a continuous 2-s press, so it cannot happen by accident (SPEC §2). */
@Composable
fun HoldButton(text: String, color: Color, onConfirmed: () -> Unit) {
    var pressed by remember { mutableStateOf(false) }
    val progress by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = tween(if (pressed) HOLD_MS.toInt() else 150),
        label = "hold",
    )
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .clip(PanelShape)
            .background(Palette.Gray)
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    pressed = true
                    val released = withTimeoutOrNull(HOLD_MS) { tryAwaitRelease() }
                    pressed = false
                    if (released == null) onConfirmed()
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.matchParentSize()) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(progress).background(color))
        }
        Text("$text (hold 2 s)", fontSize = 20.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun Panel(modifier: Modifier = Modifier, color: Color = Palette.Panel, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().clip(PanelShape).background(color).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        content = content,
    )
}

@Composable
fun SectionTitle(text: String) {
    Text(text, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Palette.Muted, modifier = Modifier.padding(top = 8.dp))
}

@Composable
fun StatusRow(label: String, ok: Boolean, okText: String = "OK", badText: String = "FIX ›", onClick: (() -> Unit)? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(PanelShape)
            .background(if (ok) Palette.Safe else Palette.Sos)
            .let { if (!ok && onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        Text(if (ok) okText else badText, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    }
}

private const val HOLD_MS = 2_000L
