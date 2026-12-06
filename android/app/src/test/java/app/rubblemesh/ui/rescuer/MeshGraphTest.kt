package app.rubblemesh.ui.rescuer

import app.rubblemesh.mesh.LinkState
import app.rubblemesh.mesh.PeerView
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.NodeId
import app.rubblemesh.protocol.ProfileV1
import app.rubblemesh.sync.MeshLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class MeshGraphTest {
    private val you = NodeId.fromHex("aaaaaaaaaaaa")
    private val relayB = NodeId.fromHex("bbbbbbbbbbbb")
    private val relayC = NodeId.fromHex("cccccccccccc")
    private val victimD = NodeId.fromHex("dddddddddddd")
    private val stranger = NodeId.fromHex("eeeeeeeeeeee")

    /** Demo topology A ↔ B ↔ C ↔ D: you hear B, B hears C, C hears D; D's record reached you through B. */
    private fun chain(): MeshGraph = MeshGraph.build(
        self = you,
        victims = listOf(item(victimD, sos = true, name = "Anna Kowalska"), item(relayB), item(relayC)),
        links = listOf(
            MeshLink(you, relayB, -60, 100, Mode.RESCUER),
            MeshLink(relayB, relayC, -70, 100, Mode.RELAY),
            MeshLink(relayC, relayB, -65, 101, Mode.RELAY),
            MeshLink(relayC, victimD, -80, 100, Mode.RELAY),
        ),
        receivedFrom = mapOf(victimD to relayB, relayC to relayB),
        peers = listOf(PeerView(relayB, Mode.RELAY, inRange = true, link = LinkState.CONNECTED, allowed = true)),
    )

    @Test
    fun mergesBothDirectionsIntoOneEdgeWithTheBestSignal() {
        val bc = chain().edges.single { setOf(it.a, it.b) == setOf(relayB, relayC) }
        assertEquals(-65, bc.rssi)
        assertEquals(false, bc.meshLink)
    }

    @Test
    fun marksThePeerThatHandedUsRecordsAsAMeshLink() {
        val youB = chain().edges.single { setOf(it.a, it.b) == setOf(you, relayB) }
        assertEquals(-60, youB.rssi)
        assertTrue(youB.meshLink)
    }

    @Test
    fun kindsAndNames() {
        val g = chain()
        assertEquals(GraphKind.SELF, g.node(you)?.kind)
        assertEquals(GraphKind.VICTIM, g.node(victimD)?.kind)
        assertEquals("Anna Kowalska", g.node(victimD)?.name)
        assertEquals(GraphKind.RELAY, g.node(relayC)?.kind)
        assertNull(g.node(relayC)?.name)
    }

    @Test
    fun pathFollowsTheChainOfRelays() {
        assertEquals(listOf(you, relayB, relayC, victimD), chain().path(victimD))
    }

    @Test
    fun pathIsNullForAPhoneNobodyConnectsTo() {
        val g = MeshGraph.build(you, listOf(item(stranger, sos = true)), emptyList(), emptyMap(), emptyList())
        assertNull(g.path(stranger))
    }

    @Test
    fun aPeerInRescuerModeIsDrawnAsARescuer() {
        val g = MeshGraph.build(
            you, emptyList(), emptyList(), emptyMap(),
            listOf(PeerView(stranger, Mode.RESCUER, inRange = true, link = LinkState.CONNECTED, allowed = true)),
        )
        assertEquals(GraphKind.RESCUER, g.node(stranger)?.kind)
    }

    @Test
    fun layoutPinsThisPhoneAndPutsStrongSignalsCloser() {
        val g = MeshGraph.build(
            you, emptyList(),
            listOf(MeshLink(you, relayB, -50, 1, Mode.RESCUER), MeshLink(you, relayC, -95, 1, Mode.RESCUER)),
            emptyMap(), emptyList(),
        )
        val p = GraphLayout.relax(g)
        assertEquals(GraphPoint(0f, 0f), p[you])
        val near = p.getValue(relayB).let { hypot(it.x, it.y) }
        val far = p.getValue(relayC).let { hypot(it.x, it.y) }
        assertTrue("strong $near should be closer than weak $far", near < far)
        assertEquals(p, GraphLayout.relax(g)) // deterministic: the same mesh draws the same way
    }

    @Test
    fun routeStartsAtThePeerThatHandedUsTheRecordEvenWhenThisPhoneHearsTheVictim() {
        // Demo table: every phone hears every phone over BLE, but D's data came in through B.
        val g = MeshGraph.build(
            you, listOf(item(victimD, sos = true), item(relayB), item(relayC)),
            listOf(
                MeshLink(you, victimD, -55, 100, Mode.RESCUER),
                MeshLink(relayB, relayC, -60, 100, Mode.RELAY),
                MeshLink(relayC, victimD, -60, 100, Mode.RELAY),
            ),
            receivedFrom = mapOf(victimD to relayB),
            peers = listOf(PeerView(relayB, Mode.RELAY, inRange = true, link = LinkState.CONNECTED, allowed = true)),
        )
        assertEquals(listOf(you, relayB, relayC, victimD), g.path(victimD))
    }

    @Test
    fun routeKeepsTheFirstHopWhenNothingIsKnownBeyondIt() {
        val g = MeshGraph.build(you, listOf(item(victimD, sos = true)), emptyList(), mapOf(victimD to relayB), emptyList())
        assertEquals(listOf(you, relayB, victimD), g.path(victimD))
    }

    @Test
    fun aRescuerHeardOverBluetoothIsDrawnAsARescuer() {
        val g = MeshGraph.build(you, emptyList(), listOf(MeshLink(you, stranger, -70, 1, Mode.RESCUER, Mode.RESCUER)), emptyMap(), emptyList())
        assertEquals(GraphKind.RESCUER, g.node(stranger)?.kind)
    }

    @Test
    fun layoutKeyIgnoresSmallSignalJitter() {
        fun heard(rssi: Int) = MeshGraph.build(you, emptyList(), listOf(MeshLink(you, relayB, rssi, 1, Mode.RESCUER)), emptyMap(), emptyList())
        assertEquals(heard(-61).layoutKey, heard(-64).layoutKey)
        assertTrue(heard(-61).layoutKey != heard(-85).layoutKey)
    }

    @Test
    fun retiredIdleNodeIsOmittedEvenWhenReferencedByStaleLinks() {
        val retired = item(stranger, sos = false, mode = Mode.IDLE)
        val g = MeshGraph.build(
            you,
            listOf(item(victimD, sos = true), retired),
            listOf(MeshLink(you, stranger, -65, 100, Mode.RESCUER), MeshLink(victimD, stranger, -70, 100, Mode.SOS)),
            receivedFrom = mapOf(stranger to relayB),
            peers = emptyList(),
        )
        assertNull("retired IDLE node must not linger as a relay", g.node(stranger))
        assertTrue(g.edges.none { it.a == stranger || it.b == stranger })
    }

    private fun item(id: NodeId, sos: Boolean = false, name: String? = null, mode: Mode = if (sos) Mode.SOS else Mode.RELAY) = VictimItem(
        nodeId = id, createdAt = if (sos) 1 else 0, recordVersion = 1, isSos = sos, score = 0, basePriority = 0,
        tags = emptyList(), profile = name?.let { ProfileV1.builder().displayName(it).build() }, hasProfile = name != null,
        floor = null, dhDm = 0, position = null, accuracyM = null, distanceM = null, bearingDeg = null, battery = 50,
        mode = mode, minutesSinceTrigger = 0, via = null, downloaded = false, lastRssi = null,
        autoRelay = false, observedAt = 0, minutesSinceUpdate = 0,
    )
}
