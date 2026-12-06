package app.rubblemesh.mesh

import app.rubblemesh.protocol.Beacon
import app.rubblemesh.protocol.Command
import app.rubblemesh.protocol.GossipFrame
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.NodeRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Multi-hop scenarios from PLAN "InMemoryMesh" and SPEC §18, on simulated phones. */
class MeshScenariosTest {
    private val mesh = InMemoryMesh()
    private val a = mesh.node("A")
    private val b = mesh.node("B")
    private val c = mesh.node("C")
    private val d = mesh.node("D") // rescuer

    init {
        d.mode.onRescuerDuty(true)
    }

    @Test
    fun sosRecordReachesTheEndOfAChain() {
        mesh.chain(a, b, c, d)
        b.relay()
        c.relay()
        a.sos()

        assertTrue("A's record must reach D over 3 hops", d.has(a))
        assertEquals("D heard it from C", c.id, d.store.record(a.id)!!.receivedFrom)
        assertTrue(d.store.record(a.id)!!.record.isSos)
        assertTrue(d.has(b) && d.has(c))
    }

    @Test
    fun downloadedTravelsBackAndSwitchesVictimToBeaconOnly() {
        mesh.chain(a, b, c, d)
        b.relay()
        c.relay()
        a.sos()
        assertEquals(Mode.SOS, a.mode.mode)

        mesh.issue(Command.Kind.DOWNLOADED, target = a, by = d)

        assertTrue(a.store.isDownloaded(a.id, a.own.state.value.createdAt))
        assertEquals(Mode.BEACON_ONLY, a.mode.mode)
        assertEquals("relays keep relaying", Mode.RELAY, b.mode.mode)
    }

    @Test
    fun beaconOnlyWaitsUntilEveryHeldSosRecordIsDownloaded() {
        val e = mesh.node("E") // a second victim, deeper in the rubble, reachable only through A
        mesh.chain(e, a, b, d)
        e.sos()
        a.sos()
        assertTrue(a.has(e))

        mesh.issue(Command.Kind.DOWNLOADED, target = a, by = d)
        assertEquals("A still carries E's undownloaded SOS", Mode.SOS, a.mode.mode)

        mesh.issue(Command.Kind.DOWNLOADED, target = e, by = d)
        assertEquals(Mode.BEACON_ONLY, a.mode.mode)
        assertEquals(Mode.BEACON_ONLY, e.mode.mode)
    }

    @Test
    fun cancelledSosLeavesNoPhantomVictim() {
        val e = mesh.node("E") // false alarm, cancelled right away
        mesh.chain(e, a, b, d)
        e.sos()
        a.sos()
        assertTrue(d.store.record(e.id)!!.record.isSos)

        e.rescued()
        assertFalse("the rescuer sees E is no longer in SOS", d.store.record(e.id)!!.record.isSos)
        assertFalse(d.store.record(e.id)!!.record.hasProfile)

        mesh.issue(Command.Kind.DOWNLOADED, target = a, by = d)
        assertEquals("A does not wait for E's cancelled SOS", Mode.BEACON_ONLY, a.mode.mode)
    }

    @Test
    fun leavingNodeLearnsWhenAPeerHasItsFinalRecord() {
        mesh.link(a, b)
        a.sos()
        mesh.loseNextFrameSilently(a, b) // the link died unnoticed: the final record goes nowhere
        a.rescued()
        val finalVersion = a.store.record(a.id)!!.record.version
        assertTrue("not delivered yet", a.engine.ownRecordDelivered.value < finalVersion)

        mesh.unlink(a, b)
        mesh.link(a, b) // reconnect: the inventory exchange carries it
        assertFalse(b.store.record(a.id)!!.record.isSos)
        assertEquals(finalVersion, a.engine.ownRecordDelivered.value)
    }

    @Test
    fun forgedRecordDoesNotHideTheRealOneFromThatPeer() {
        mesh.link(a, b)
        val beacon = Beacon.builder(a.id, Mode.RELAY).build()
        val forged = NodeRecord.unsigned(Long.MAX_VALUE / 2, 0, beacon, a.signer.publicKey, ByteArray(0))
            .withSignature(ByteArray(64))
            .encode()
        a.engine.onFrame(b.id, GossipFrame.Records(listOf(forged)).encode())

        a.sos()
        assertTrue("A's real record still reaches B", b.has(a))
    }

    @Test
    fun storeAndForwardAcrossAGap() {
        a.sos()
        mesh.link(a, b)
        mesh.unlink(a, b)
        mesh.link(b, c)
        assertTrue("C gets A's record from B after A is gone", c.has(a))
        assertEquals(b.id, c.store.record(a.id)!!.receivedFrom)
    }

    @Test
    fun newerVersionReplacesOlderAcrossHops() {
        mesh.chain(a, b, c)
        a.relay()
        val first = c.store.record(a.id)!!.record.version
        mesh.nowMs += 60_000
        a.mode.onRescued()
        a.sos()
        val latest = c.store.record(a.id)!!.record
        assertTrue(latest.version > first)
        assertTrue(latest.isSos)
    }

    @Test
    fun duplicateEndpointDoesNotOpenASecondSession() {
        mesh.link(a, b)
        val counter = mesh.duplicateEndpoint(a, b)
        assertEquals("no HELLO/INVENTORY on the duplicate", 0, counter.count)
        assertEquals(1, a.engine.sessionInfo.size)
    }

    @Test
    fun tamperedRecordIsRejectedAndNotForwarded() {
        mesh.chain(b, c, d)
        val victim = mesh.node("X")
        victim.sos() // not linked: we only borrow its signed record bytes
        val bytes = victim.store.record(victim.id)!!.bytes.clone()
        bytes[30] = (bytes[30] + 1).toByte()

        c.engine.onFrame(b.id, GossipFrame.Records(listOf(bytes)).encode())
        mesh.run()

        assertNull(c.store.record(victim.id))
        assertNull(d.store.record(victim.id))
        assertEquals(1, c.store.stats.value.invalidRecords)
    }

    @Test
    fun forgedCommandIsRejected() {
        mesh.chain(a, b)
        a.sos()
        val forger = app.rubblemesh.crypto.Ed25519Signer.generate()
        val unsigned = Command.unsigned(
            app.rubblemesh.protocol.CommandId.random(java.security.SecureRandom()), Command.Kind.RING,
            a.id, a.own.state.value.createdAt, 0, b.id,
        )
        val forged = unsigned.withSignature(forger.sign(unsigned.signedBytes())).encode()
        a.engine.onFrame(b.id, GossipFrame.Commands(listOf(forged)).encode())
        assertEquals(0, a.siren.rings)
        assertEquals(1, a.store.stats.value.invalidCommands)
    }

    @Test
    fun meshConvergesAndThenStaysSilent() {
        val e = mesh.node("E")
        mesh.chain(a, b, c, d)
        mesh.link(b, e)
        mesh.link(e, c) // a loop in the topology: B–C–E
        b.relay()
        c.relay()
        e.relay()
        a.sos()
        mesh.issue(Command.Kind.DOWNLOADED, target = a, by = d)

        val hashes = mesh.nodes.map { it.store.dataHashHex.value }.toSet()
        assertEquals("all nodes hold the same data", 1, hashes.size)

        mesh.nodes.forEach { it.engine.pushAll() }
        assertEquals("nothing left to send once converged", 0, mesh.run())
    }

    @Test
    fun ringExecutesOnceAndOnlyForTheCurrentSession() {
        mesh.chain(a, b, d)
        a.sos()
        val session = a.own.state.value.createdAt

        mesh.issue(Command.Kind.RING, target = a, by = d, createdAt = session - 100)
        assertEquals("command for another SOS session is ignored", 0, a.siren.rings)

        val ring = mesh.issue(Command.Kind.RING, target = a, by = d)
        assertEquals(1, a.siren.rings)

        a.engine.onFrame(b.id, GossipFrame.Commands(listOf(ring.encode())).encode())
        assertEquals("a replay does not ring again", 1, a.siren.rings)

        mesh.issue(Command.Kind.RING_STOP, target = a, by = d)
        assertEquals(1, a.siren.stops)
    }

    @Test
    fun lostFrameIsRecoveredOnTheNextLink() {
        a.sos()
        mesh.loseNextFrameSilently(a, b) // HELLO lost without a report; INVENTORY still arrives
        mesh.link(a, b)
        assertTrue(b.has(a))

        mesh.unlink(a, b)
        mesh.nowMs += 1_000
        a.publishAndPush()
        assertFalse(b.store.record(a.id)!!.record.version == a.store.record(a.id)!!.record.version)
        mesh.link(a, b)
        assertEquals(a.store.record(a.id)!!.record.version, b.store.record(a.id)!!.record.version)
    }

    @Test
    fun reportedLostSosFrameIsSentAgainOnTheOpenLink() {
        mesh.link(a, b)
        b.relay()
        mesh.dropNextFrame(a, b) // the RECORDS frame with A's SOS fails
        a.sos()
        assertTrue("B gets A's SOS without a reconnect", b.has(a))
        assertTrue(b.store.record(a.id)!!.record.isSos)
    }

    @Test
    fun reportedLostCommandFrameIsSentAgain() {
        mesh.chain(a, b, d)
        a.sos()
        mesh.dropNextFrame(d, b) // the COMMANDS frame with RING fails on the first hop
        mesh.issue(Command.Kind.RING, target = a, by = d)
        assertEquals(1, a.siren.rings)
    }

    @Test
    fun linkThatKeepsLosingFramesStopsResending() {
        mesh.link(a, b)
        mesh.dropNextFrames(a, b, 1_000)
        a.sos() // run() fails if resending never stops
        assertFalse(b.has(a))

        mesh.dropNextFrames(a, b, 0)
        mesh.unlink(a, b)
        mesh.link(a, b)
        assertTrue("the next link delivers it", b.has(a))
    }

    @Test
    fun peerSendingGarbageIsDisconnected() {
        mesh.link(a, b)
        repeat(11) { a.engine.onFrame(b.id, byteArrayOf(0x7F)) }
        assertTrue(a.engine.sessionInfo.isEmpty())
        assertTrue(b.engine.sessionInfo.isEmpty())
    }

    @Test
    fun beaconOnlyNodeGoesBackToSosForANewUndownloadedRecord() {
        mesh.chain(a, b, d)
        a.sos()
        mesh.issue(Command.Kind.DOWNLOADED, target = a, by = d)
        assertEquals(Mode.BEACON_ONLY, a.mode.mode)

        val e = mesh.node("E") // a victim deeper in the rubble, heard while the rescuer is near (D14)
        mesh.link(e, a)
        e.sos()
        a.mode.evaluateBeaconOnly() // what NodeService does on every store change
        assertEquals("A must keep the mesh on to relay E", Mode.SOS, a.mode.mode)

        mesh.issue(Command.Kind.DOWNLOADED, target = e, by = d)
        assertEquals(Mode.BEACON_ONLY, a.mode.mode)
    }
}
