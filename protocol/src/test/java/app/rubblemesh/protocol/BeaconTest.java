package app.rubblemesh.protocol;

import static app.rubblemesh.protocol.Fixtures.NODE_A;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class BeaconTest {

    @Test
    void roundTripsWithNegativeFieldsAndUnknownFloor() {
        Beacon beacon = Fixtures.sampleBeacon(NODE_A);
        byte[] bytes = beacon.encode();
        assertEquals(Beacon.SIZE, bytes.length);

        Beacon back = Beacon.decode(bytes);
        assertEquals(NODE_A, back.getNodeId());
        assertEquals(Mode.SOS, back.getMode());
        assertEquals(41, back.getBattery());
        assertEquals(-59, back.getTxPower1m());
        assertEquals(-1234, back.getDx());
        assertEquals(5678, back.getDy());
        assertEquals(-128, back.getFloor());
        assertEquals(-62, back.getDh());
        assertEquals(25, back.getAccuracy());
        assertEquals(17, back.getMinutesSinceTrigger());
        assertTrue(back.isPositionValid());
        assertTrue(back.getHasProfile());
        assertArrayEquals(bytes, back.encode());
    }

    @Test
    void autoRelayFlagRoundTrips() {
        Beacon auto = Beacon.builder(NODE_A, Mode.RELAY).autoRelay(true).build();
        assertEquals(0x04, auto.encode()[26]);
        assertTrue(Beacon.decode(auto.encode()).isAutoRelay());
        assertTrue(auto.snapshot().isAutoRelay(), "snapshot keeps the flag");
        assertFalse(Beacon.decode(Fixtures.sampleBeacon(NODE_A).encode()).isAutoRelay());
    }

    @Test
    void modeFilterMatchesAnySosNodeAndNothingElse() {
        byte[] prefix = Beacon.modeFilterPrefix(Mode.SOS);
        byte[] mask = Beacon.modeFilterMask();
        assertEquals(10, prefix.length);
        assertTrue(matches(Fixtures.sampleBeacon(NODE_A).encode(), prefix, mask));
        assertTrue(matches(Fixtures.sampleBeacon(Fixtures.NODE_B).encode(), prefix, mask));
        assertFalse(matches(Beacon.builder(NODE_A, Mode.RELAY).build().encode(), prefix, mask));
    }

    private static boolean matches(byte[] payload, byte[] prefix, byte[] mask) {
        for (int i = 0; i < prefix.length; i++) if ((payload[i] & mask[i]) != (prefix[i] & mask[i])) return false;
        return true;
    }

    @Test
    void isLittleEndian() {
        byte[] bytes = Beacon.builder(NODE_A, Mode.RELAY).position(0x0102, 0, 0, false).build().encode();
        assertEquals(0x02, bytes[12]);
        assertEquals(0x01, bytes[13]);
    }

    @Test
    void minutesSinceTriggerSaturates() {
        long now = 2_000_000_000L;
        assertEquals(0, Beacon.minutesSince(0, now));
        assertEquals(0, Beacon.minutesSince(now + 600, now));
        assertEquals(10, Beacon.minutesSince(now - 600, now));
        assertEquals(0xFFFF, Beacon.minutesSince(now - 100L * 24 * 3600, now));

        Beacon beacon = Beacon.builder(NODE_A, Mode.SOS).minutesSinceTrigger(1_000_000).build();
        assertEquals(0xFFFF, Beacon.decode(beacon.encode()).getMinutesSinceTrigger());
    }

    @Test
    void snapshotZeroesVolatileFields() {
        Beacon snap = Fixtures.sampleBeacon(NODE_A).snapshot();
        assertEquals(0, snap.getMinutesSinceTrigger());
        assertArrayEquals(new byte[4], snap.getDataHash());
        assertEquals(41, snap.getBattery());
    }

    @Test
    void rejectsForeignOrMalformedPayloads() {
        byte[] bytes = Fixtures.sampleBeacon(NODE_A).encode();
        byte[] badMagic = bytes.clone();
        badMagic[0] = 0;
        assertThrows(MalformedException.class, () -> Beacon.decode(badMagic));
        byte[] badMode = bytes.clone();
        badMode[9] = 9;
        assertThrows(MalformedException.class, () -> Beacon.decode(badMode));
        assertThrows(MalformedException.class, () -> Beacon.decode(new byte[26]));
    }

    @Test
    void filterPrefixesMatchPayloadStart() {
        byte[] bytes = Fixtures.sampleBeacon(NODE_A).encode();
        byte[] prefix = Beacon.filterPrefix(NODE_A);
        assertEquals(9, prefix.length);
        for (int i = 0; i < prefix.length; i++) assertEquals(bytes[i], prefix[i]);
        assertFalse(Beacon.filterPrefix().length != 3);
    }
}
