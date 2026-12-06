package app.rubblemesh.node

import app.rubblemesh.ble.AdvInterval
import app.rubblemesh.ble.BeaconSighting
import app.rubblemesh.ble.ScanProfile
import app.rubblemesh.crypto.Ed25519Signer
import app.rubblemesh.crypto.Ed25519Verifier
import app.rubblemesh.data.CapturedPosition
import app.rubblemesh.data.InMemoryOwnStateStore
import app.rubblemesh.data.NodeStore
import app.rubblemesh.mesh.FakeSiren
import app.rubblemesh.protocol.Beacon
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.Neighbour
import app.rubblemesh.protocol.NodeId
import app.rubblemesh.protocol.ProfileV1
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NodeRulesTest {
    private var now = 1_764_939_000L
    private val signer = Ed25519Signer.generate()
    private val store = NodeStore(Ed25519Verifier, Ed25519Signer.generate().publicKey)
    private val own = InMemoryOwnStateStore()
    private val siren = FakeSiren()
    private val controller = ModeController(own, store, signer.nodeId, siren, nowSeconds = { now })

    @Test
    fun sosStartsASessionOnceAndCancelReturnsToIdle() {
        assertTrue(controller.onSos())
        assertEquals(Mode.SOS, controller.mode)
        assertEquals(now, own.state.value.createdAt)
        assertFalse("second tap does not restart the session", controller.onSos())

        controller.onCancel()
        assertEquals(Mode.IDLE, controller.mode)
        assertEquals(0L, own.state.value.createdAt)
    }

    @Test
    fun cancelAfterTheFiveSecondWindowIsIgnored() {
        controller.onSos()
        now += ModeController.CANCEL_WINDOW_S
        assertTrue("last second of the window still cancels", controller.onCancel())
        assertEquals(Mode.IDLE, controller.mode)

        controller.onSos()
        now += ModeController.CANCEL_WINDOW_S + 1
        assertFalse("a stray tap later must not end a live SOS", controller.onCancel())
        assertEquals(Mode.SOS, controller.mode)
    }

    @Test
    fun relayOnlyFromIdleAndRescuedStopsTheSiren() {
        controller.onSos()
        controller.onRelay()
        assertEquals("cannot switch an SOS phone to relay", Mode.SOS, controller.mode)
        controller.onRescued()
        assertEquals(Mode.IDLE, controller.mode)
        assertEquals(1, siren.stops)
        controller.onRelay()
        assertEquals(Mode.RELAY, controller.mode)
    }

    @Test
    fun lateFixFromAnOldSessionIsIgnored() {
        controller.onSos()
        val oldSession = own.state.value.createdAt
        controller.onCancel()
        now += 10
        controller.onSos()
        controller.onPositionCaptured(CapturedPosition(52.0, 21.0, 10, false), oldSession)
        assertNull(own.state.value.position)
        controller.onPositionCaptured(CapturedPosition(52.0, 21.0, 10, false), own.state.value.createdAt)
        assertEquals(52.0, own.state.value.position!!.lat, 0.0)
    }

    @Test
    fun beaconOnlyNeedsTheOwnRecordFirst() {
        controller.onSos()
        controller.evaluateBeaconOnly()
        assertEquals("no own record published yet", Mode.SOS, controller.mode)
    }

    @Test
    fun radioPlanFollowsTheModeTable() {
        assertNull(RadioPlan.of(Mode.IDLE, false, null).advertise)
        val sos = RadioPlan.of(Mode.SOS, false, null)
        assertEquals(AdvInterval.SLOW, sos.advertise)
        assertEquals(ScanProfile.LOW_POWER, sos.scan!!.profile)
        assertTrue(sos.mesh)
        assertEquals("finder needs fast samples from an SOS phone", AdvInterval.FAST, RadioPlan.of(Mode.SOS, true, null).advertise)
        assertEquals(AdvInterval.FAST, RadioPlan.of(Mode.RELAY, true, null).advertise)
        assertEquals(AdvInterval.SLOW, RadioPlan.of(Mode.RELAY, false, null).advertise)
        assertEquals("rescuer seen in the mesh speeds the beacon up", AdvInterval.FAST, RadioPlan.of(Mode.SOS, false, null, rescuerInMesh = true).advertise)
        val meshOnly = RadioPlan.of(Mode.BEACON_ONLY, false, null, rescuerInMesh = true)
        assertEquals(AdvInterval.FAST, meshOnly.advertise)
        assertFalse("a rescuer in the mesh must not keep BEACON_ONLY's mesh on", meshOnly.mesh)

        val quiet = RadioPlan.of(Mode.BEACON_ONLY, false, null)
        assertFalse(quiet.mesh)
        assertEquals(AdvInterval.SLOW, quiet.advertise)
        val boosted = RadioPlan.of(Mode.BEACON_ONLY, true, null)
        assertTrue("mesh back on while a rescuer is near", boosted.mesh)
        assertEquals(AdvInterval.FAST, boosted.advertise)

        val target = NodeId.fromHex("0102030405a6")
        assertEquals(ScanProfile.BALANCED, RadioPlan.of(Mode.RESCUER, false, null).scan!!.profile)
        val finder = RadioPlan.of(Mode.RESCUER, false, target).scan!!
        assertEquals(ScanProfile.LOW_LATENCY, finder.profile)
        assertEquals(target, finder.target)
    }

    @Test
    fun floorIsUsedOnlyNearHome() {
        val profile = ProfileV1.builder().homeFloor(4).home(52_229_700, 21_012_200).build()
        assertEquals(4, BeaconFactory.floorFor(CapturedPosition(0.0, 0.0, 0, fromHome = true), profile))
        assertEquals(4, BeaconFactory.floorFor(CapturedPosition(52.2301, 21.0122, 12, false), profile))
        assertEquals(Beacon.FLOOR_UNKNOWN, BeaconFactory.floorFor(CapturedPosition(52.2400, 21.0122, 12, false), profile))
        assertEquals(Beacon.FLOOR_UNKNOWN, BeaconFactory.floorFor(null, profile))
        assertEquals(Beacon.FLOOR_UNKNOWN, BeaconFactory.floorFor(CapturedPosition(0.0, 0.0, 0, true), ProfileV1.builder().build()))
    }

    @Test
    fun autoRelayIsFlaggedInTheBeaconAndClearedOnSos() {
        assertTrue(controller.onRelay(auto = true))
        assertTrue(own.state.value.autoRelay)
        OwnRecordPublisher(signer, store).publish(own.state.value, null, null, 80, now)
        assertTrue(store.record(signer.nodeId)!!.record.beacon.isAutoRelay)

        controller.onSos()
        assertFalse(own.state.value.autoRelay)
        val beacon = BeaconFactory.build(signer.nodeId, own.state.value, null, 80, ByteArray(4), now, false)
        assertFalse(beacon.isAutoRelay)
    }

    @Test
    fun heightChangeJoinsAnSosStartedSoonAfterTheShaking() {
        controller.onHeightChange(-30, eventAt = now - 60)
        controller.onSos()
        assertEquals(-30, own.state.value.dhDm)
        assertEquals(-30, BeaconFactory.build(signer.nodeId, own.state.value, null, 80, ByteArray(4), now, false).dh)
    }

    @Test
    fun heightChangeArrivingDuringTheSessionIsAttached() {
        controller.onSos()
        controller.onHeightChange(-45, eventAt = now - 60)
        assertEquals(-45, own.state.value.dhDm)
    }

    @Test
    fun oldShakingDoesNotLabelALaterSos() {
        controller.onHeightChange(-30, eventAt = now - 3600)
        controller.onSos()
        assertEquals(0, own.state.value.dhDm)
    }

    @Test
    fun neighboursAreRecentStrongestFirstAndCapped() {
        val now = 100_000L
        val sightings = (1..10).associate { i ->
            val id = NodeId.fromHex("%012x".format(i))
            id to BeaconSighting(Beacon.builder(id, Mode.RELAY).build(), -50 - i, if (i == 1) now - 70_000 else now - 1_000, 0)
        }
        val picked = NeighbourSelector.select(sightings, nowElapsedMs = now)
        assertEquals(Neighbour.MAX_COUNT, picked.size)
        assertEquals("stale node 1 dropped, node 2 is the strongest", NodeId.fromHex("%012x".format(2)), picked.first().nodeId)
        assertEquals(picked.sortedByDescending { it.rssi }, picked)
    }

    @Test
    fun demoTopologyReportsOnlyAllowListedNeighbours() {
        val now = 100_000L
        val allowed = NodeId.fromHex("0000000000b1")
        val other = NodeId.fromHex("0000000000c1")
        val sightings = listOf(allowed, other).associateWith {
            BeaconSighting(Beacon.builder(it, Mode.RELAY).build(), -60, now - 1_000, 0)
        }
        assertEquals(listOf(allowed), NeighbourSelector.select(sightings, setOf(allowed), now).map { it.nodeId })
        assertEquals(2, NeighbourSelector.select(sightings, allowList = null, nowElapsedMs = now).size)
    }

    @Test
    fun publishedRecordCarriesNeighbours() {
        controller.onRelay()
        val heard = listOf(Neighbour(NodeId.fromHex("0102030405a6"), -61))
        OwnRecordPublisher(signer, store).publish(own.state.value, null, null, 80, now, heard)
        assertEquals(heard, store.record(signer.nodeId)!!.record.neighbours)
    }

    @Test
    fun relayRecordCarriesNoProfile() {
        controller.onRelay()
        OwnRecordPublisher(signer, store).publish(own.state.value, null, byteArrayOf(1, 2, 3), 80, now)
        val record = store.record(signer.nodeId)!!.record
        assertFalse(record.hasProfile)
        assertFalse(record.isSos)
        assertFalse(record.beacon.hasProfile)
    }

    @Test
    fun leavingSosRetiresTheRecordWithoutTheProfile() {
        val publisher = OwnRecordPublisher(signer, store)
        assertFalse("nothing published yet: nothing to retire", publisher.retire(80, now))

        controller.onSos()
        publisher.publish(own.state.value, null, byteArrayOf(1, 2, 3), 80, now)
        assertTrue(store.record(signer.nodeId)!!.record.isSos)

        controller.onCancel()
        assertTrue(publisher.retire(80, now))
        val record = store.record(signer.nodeId)!!.record
        assertFalse(record.isSos)
        assertFalse(record.hasProfile)
        assertEquals(Mode.IDLE, record.beacon.mode)
        assertFalse("already retired", publisher.retire(80, now))
    }
}
