package app.rubblemesh.ui.rescuer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rubblemesh.protocol.NodeId
import app.rubblemesh.ui.components.AppShapes
import app.rubblemesh.ui.components.BigButton
import app.rubblemesh.ui.components.Caption
import app.rubblemesh.ui.components.Palette
import app.rubblemesh.ui.components.Panel
import app.rubblemesh.ui.components.ScreenScaffold
import app.rubblemesh.ui.components.SwitchRow
import kotlin.math.max
import kotlin.math.min

/**
 * Who is connected through whom (SPEC §12 mesh graph): this phone in the centre, victims red (green once
 * downloaded), relays grey, rescuers blue. Tap a phone to highlight the route its data takes to you.
 */
@Composable
fun MeshGraphScreen(
    graph: MeshGraph,
    shortId: String,
    showNames: Boolean,
    onShowNames: (Boolean) -> Unit,
    onBack: () -> Unit,
    onDebug: () -> Unit,
    onOpen: (NodeId) -> Unit,
) {
    var selected by remember { mutableStateOf<NodeId?>(null) }
    var points by remember { mutableStateOf<Map<NodeId, GraphPoint>>(emptyMap()) }
    // Off the main thread, and only when the structure changes (not on every RSSI reading). Until it finishes the
    // canvas draws what already has a position: a phone that just appeared shows up a moment later.
    LaunchedEffect(graph.layoutKey) {
        val seed = points
        points = withContext(Dispatchers.Default) { GraphLayout.relax(graph, seed) }
    }
    val target = selected?.let(graph::node)
    val path = remember(graph, target) { target?.let { graph.path(it.id) } }
    val label = { n: GraphNode ->
        when {
            n.kind == GraphKind.SELF -> "You"
            showNames && n.name != null -> n.name
            else -> n.id.shortId
        }
    }

    ScreenScaffold("Mesh graph", shortId, onBack = onBack, onDebug = onDebug, scroll = false) {
        Box(Modifier.fillMaxWidth().weight(1f).clip(AppShapes.Card).background(Palette.Surface)) {
            GraphCanvas(graph, points, path, target?.id, label) { tapped -> selected = tapped.takeIf { it != selected } }
            if (graph.nodes.size <= 1) {
                Caption("No neighbours yet. Start search to join the mesh.", Modifier.align(Alignment.Center).padding(24.dp))
            }
        }
        Legend()
        if (target == null) {
            Caption("Tap a phone to see the route its data takes to you.")
        } else {
            Panel {
                Text(
                    path?.joinToString("  →  ") { id -> graph.node(id)?.let(label) ?: id.shortId }
                        ?: "${label(target)} · not connected to you yet",
                    fontSize = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                path?.let { Caption("${it.size - 1} hop(s)") }
                if (target.kind == GraphKind.VICTIM) BigButton("Open victim", height = 56.dp, fontSize = 18.sp) { onOpen(target.id) }
            }
        }
        SwitchRow("Show names", "From decrypted profiles. Stays on this phone.", showNames, onShowNames)
    }
}

@Composable
private fun GraphCanvas(
    graph: MeshGraph,
    points: Map<NodeId, GraphPoint>,
    path: List<NodeId>?,
    selected: NodeId?,
    label: (GraphNode) -> String,
    onTap: (NodeId?) -> Unit,
) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    val measurer = rememberTextMeasurer()
    val fit = remember(points, size) { Fit.of(points.values, size, padding = 72f) }
    val onPath = remember(path) { path.orEmpty().zipWithNext().map { (a, b) -> setOf(a, b) }.toSet() }
    Canvas(
        Modifier
            .fillMaxSize()
            .onSizeChanged { size = it }
            .pointerInput(fit, points) {
                detectTapGestures { tap ->
                    val near = points.minByOrNull { (_, p) -> (fit.toScreen(p) - tap).getDistance() }
                    onTap(near?.takeIf { (fit.toScreen(it.value) - tap).getDistance() < 40.dp.toPx() }?.key)
                }
            },
    ) {
        fun at(id: NodeId): Offset? = points[id]?.let(fit::toScreen)
        // The layout runs in the background, so the graph can hold a phone it has not placed yet: skip it this frame.
        val placed = graph.edges.filter { it.a in points && it.b in points }
        placed.filter { setOf(it.a, it.b) in onPath }.forEach {
            drawLine(Palette.Blue, at(it.a)!!, at(it.b)!!, strokeWidth = 10.dp.toPx(), cap = StrokeCap.Round)
        }
        placed.forEach { e ->
            val a = at(e.a)!!
            val b = at(e.b)!!
            val dashed = if (e.meshLink) null else PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 6.dp.toPx()))
            val color = if (e.meshLink) Palette.Ink else Palette.Muted
            drawLine(color, a, b, strokeWidth = (if (e.meshLink) 3 else 2).dp.toPx(), pathEffect = dashed)
            e.rssi?.let { tag(measurer, "$it", (a + b) / 2f, 12, Palette.Muted, FontWeight.Normal) }
        }
        graph.nodes.forEach { n ->
            val c = at(n.id) ?: return@forEach
            val r = (if (n.kind == GraphKind.SELF || n.kind == GraphKind.VICTIM) 18 else 14).dp.toPx()
            if (n.id == selected) drawCircle(Palette.Ink, r + 6.dp.toPx(), c, style = Stroke(3.dp.toPx()))
            drawCircle(nodeColor(n), r, c)
            drawCircle(Color.White, r, c, style = Stroke(3.dp.toPx()))
            tag(measurer, label(n), c + Offset(0f, r + 14.dp.toPx()), 15, Palette.Ink, FontWeight.Bold)
        }
    }
}

/** Text centred on [center] over a white rounded backdrop, so labels stay readable across lines. */
private fun DrawScope.tag(measurer: TextMeasurer, text: String, center: Offset, sizeSp: Int, color: Color, weight: FontWeight) {
    val layout = measurer.measure(text, TextStyle(fontSize = sizeSp.sp, fontWeight = weight, color = color))
    val topLeft = center - Offset(layout.size.width / 2f, layout.size.height / 2f)
    val pad = 4.dp.toPx()
    drawRoundRect(
        Color.White.copy(alpha = 0.9f), topLeft - Offset(pad, 0f),
        androidx.compose.ui.geometry.Size(layout.size.width + 2 * pad, layout.size.height.toFloat()),
        CornerRadius(pad, pad),
    )
    drawText(layout, topLeft = topLeft)
}

private fun nodeColor(n: GraphNode): Color = when (n.kind) {
    GraphKind.SELF, GraphKind.RESCUER -> Palette.Blue
    GraphKind.VICTIM -> if (n.downloaded) Palette.Green else Palette.Red
    GraphKind.RELAY -> Palette.Muted
}

/** Maps layout units to canvas pixels: centred, uniform scale, never zoomed in so far that two phones look huge. */
private class Fit(private val scale: Float, private val dx: Float, private val dy: Float) {
    fun toScreen(p: GraphPoint) = Offset(p.x * scale + dx, p.y * scale + dy)

    companion object {
        fun of(points: Collection<GraphPoint>, size: IntSize, padding: Float): Fit {
            if (points.isEmpty() || size.width == 0) return Fit(1f, size.width / 2f, size.height / 2f)
            val minX = points.minOf { it.x }
            val maxX = points.maxOf { it.x }
            val minY = points.minOf { it.y }
            val maxY = points.maxOf { it.y }
            val scale = min(
                min((size.width - 2 * padding) / max(maxX - minX, 1f), (size.height - 2 * padding) / max(maxY - minY, 1f)),
                MAX_SCALE,
            ).coerceAtLeast(0.1f)
            return Fit(scale, size.width / 2f - (minX + maxX) / 2f * scale, size.height / 2f - (minY + maxY) / 2f * scale)
        }

        private const val MAX_SCALE = 3f
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Legend() {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        LegendDot(Palette.Red, "victim")
        LegendDot(Palette.Green, "downloaded")
        LegendDot(Palette.Muted, "relay")
        LegendDot(Palette.Blue, "rescuer")
        Text("solid: data link · dashed: Bluetooth, dBm", fontSize = 15.sp, color = Palette.Muted)
    }
}

@Composable
private fun LegendDot(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(12.dp).clip(CircleShape).background(color))
        Text(text, fontSize = 15.sp, color = Palette.Muted, modifier = Modifier.padding(start = 6.dp))
    }
}
