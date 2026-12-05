package app.rubblemesh.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

class RecordAndCommandTest {
    private final Fixtures.Ed25519 nodeKey = new Fixtures.Ed25519();
    private final NodeId nodeId = NodeId.fromPublicKey(nodeKey.rawPublicKey());

    private NodeRecord signedRecord(byte[] ciphertext) {
        NodeRecord unsigned = NodeRecord.unsigned(1_764_939_512_345L, 1_764_939_000L,
                Fixtures.sampleBeacon(nodeId), nodeKey.rawPublicKey(), ciphertext);
        return unsigned.withSignature(nodeKey.sign(unsigned.signedBytes()));
    }

    @Test
    void profileRoundTrips() {
        ProfileV1 p = Fixtures.sampleProfile();
        ProfileV1 back = ProfileV1.decode(p.encode());
        assertArrayEquals(p.encode(), back.encode());
        assertEquals("Anna Nowak", back.getDisplayName());
        assertTrue(back.hasFlag(ProfileV1.MED_INSULIN));
        assertEquals(3, back.getHomeFloor());
    }

    @Test
    void profileTruncatesLongTextOnCharacterBoundary() {
        String longName = "Ż".repeat(40); // 80 bytes in UTF-8
        ProfileV1 p = ProfileV1.builder().displayName(longName).build();
        assertEquals(24, p.getDisplayName().length());
        assertEquals(p.getDisplayName(), ProfileV1.decode(p.encode()).getDisplayName());
    }

    @Test
    void recordRoundTripsAndValidates() {
        NodeRecord record = signedRecord(new byte[] {1, 2, 3});
        byte[] bytes = record.encode();
        assertEquals(NodeRecord.HEADER_SIZE + 3 + 1 + 64, bytes.length);

        NodeRecord back = NodeRecord.decode(bytes);
        assertTrue(back.isValid(nodeKey));
        assertArrayEquals(bytes, back.encode());
        assertEquals(0, back.getBeacon().getMinutesSinceTrigger(), "snapshot must zero minutes");
        assertArrayEquals(new byte[4], back.getBeacon().getDataHash(), "snapshot must zero dataHash");
    }

    @Test
    void neighboursRoundTripAndAreSigned() {
        List<Neighbour> heard = List.of(new Neighbour(Fixtures.NODE_A, -61), new Neighbour(Fixtures.NODE_B, -200));
        NodeRecord unsigned = NodeRecord.unsigned(1, 0, Fixtures.sampleBeacon(nodeId), nodeKey.rawPublicKey(),
                new byte[0], heard);
        byte[] bytes = unsigned.withSignature(nodeKey.sign(unsigned.signedBytes())).encode();
        assertEquals(NodeRecord.HEADER_SIZE + 1 + 2 * Neighbour.SIZE + 64, bytes.length);

        NodeRecord back = NodeRecord.decode(bytes);
        assertTrue(back.isValid(nodeKey));
        assertEquals(Fixtures.NODE_A, back.getNeighbours().get(0).getNodeId());
        assertEquals(-61, back.getNeighbours().get(0).getRssi());
        assertEquals(-128, back.getNeighbours().get(1).getRssi(), "RSSI is clamped to i8");

        byte[] tampered = bytes.clone();
        tampered[NodeRecord.HEADER_SIZE + 1 + NodeId.SIZE] ^= 0x01; // first neighbour's RSSI
        assertFalse(NodeRecord.decode(tampered).isValid(nodeKey), "neighbours are covered by the signature");
    }

    @Test
    void recordRejectsTooManyNeighbours() {
        List<Neighbour> nine = new ArrayList<>(Collections.nCopies(Neighbour.MAX_COUNT + 1, new Neighbour(Fixtures.NODE_A, -70)));
        assertThrows(IllegalArgumentException.class, () -> NodeRecord.unsigned(1, 0, Fixtures.sampleBeacon(nodeId),
                nodeKey.rawPublicKey(), new byte[0], nine));
        byte[] bytes = signedRecord(new byte[0]).encode();
        bytes[NodeRecord.HEADER_SIZE] = (byte) (Neighbour.MAX_COUNT + 1);
        assertThrows(MalformedException.class, () -> NodeRecord.decode(bytes));
    }

    @Test
    void recordWithTamperedByteFailsValidation() {
        byte[] bytes = signedRecord(new byte[] {1, 2, 3}).encode();
        for (int i : new int[] {10, 30, 84, bytes.length - 1}) {
            byte[] tampered = bytes.clone();
            tampered[i] ^= 0x01;
            assertFalse(NodeRecord.decode(tampered).isValid(nodeKey), "tampered byte " + i);
        }
    }

    @Test
    void recordWithForeignKeyFailsValidation() {
        Fixtures.Ed25519 other = new Fixtures.Ed25519();
        NodeRecord unsigned = NodeRecord.unsigned(1, 0, Fixtures.sampleBeacon(nodeId), nodeKey.rawPublicKey(), new byte[0]);
        NodeRecord signedByOther = unsigned.withSignature(other.sign(unsigned.signedBytes()));
        assertFalse(NodeRecord.decode(signedByOther.encode()).isValid(nodeKey));
    }

    @Test
    void recordRejectsOversizedCiphertext() {
        assertThrows(IllegalArgumentException.class, () -> signedRecord(new byte[Protocol.MAX_CIPHERTEXT + 1]));
        byte[] bytes = signedRecord(new byte[0]).encode();
        bytes[82] = (byte) 0xFF;
        bytes[83] = (byte) 0x7F;
        assertThrows(MalformedException.class, () -> NodeRecord.decode(bytes));
    }

    @Test
    void commandRoundTripsAndChecksSignatureAndBinding() {
        Fixtures.Ed25519 commandKey = new Fixtures.Ed25519();
        Command unsigned = Command.unsigned(CommandId.of(new byte[] {1, 2, 3, 4, 5, 6, 7, 8}), Command.Kind.DOWNLOADED,
                nodeId, 1_764_939_000L, 1_764_939_600L, Fixtures.NODE_B);
        Command cmd = unsigned.withSignature(commandKey.sign(unsigned.signedBytes()));
        byte[] bytes = cmd.encode();
        assertEquals(Command.SIZE, bytes.length);

        Command back = Command.decode(bytes);
        assertTrue(back.isValid(commandKey, commandKey.rawPublicKey()));
        assertFalse(back.isValid(commandKey, nodeKey.rawPublicKey()));
        assertTrue(back.targets(nodeId, 1_764_939_000L));
        assertFalse(back.targets(nodeId, 1_764_939_001L), "other SOS session must be ignored");

        byte[] tampered = bytes.clone();
        tampered[9] = 2; // DOWNLOADED -> RING
        assertFalse(Command.decode(tampered).isValid(commandKey, commandKey.rawPublicKey()));
    }

    @Test
    void recordWithTamperedBeaconFlagsOrBatteryFailsValidation() {
        Beacon fullBattery = Fixtures.sampleBeacon(nodeId).toBuilder().battery(100).build();
        NodeRecord unsigned = NodeRecord.unsigned(1_764_939_512_345L, 1_764_939_000L,
                fullBattery, nodeKey.rawPublicKey(), new byte[0]);
        byte[] bytes = unsigned.withSignature(nodeKey.sign(unsigned.signedBytes())).encode();

        byte[] tamperedFlags = bytes.clone();
        tamperedFlags[23 + 26] ^= (byte) 0x80; // reserved flag bit in embedded beacon
        assertFalse(NodeRecord.decode(tamperedFlags).isValid(nodeKey));

        byte[] tamperedBattery = bytes.clone();
        tamperedBattery[23 + 10] = (byte) 0xFF; // battery > 100 in embedded beacon
        assertFalse(NodeRecord.decode(tamperedBattery).isValid(nodeKey));
    }

    @Test
    void decodersRejectNullAndOverflowingSlice() {
        assertThrows(MalformedException.class, () -> NodeRecord.decode(null));
        assertThrows(MalformedException.class, () -> Command.decode(null));
        assertThrows(MalformedException.class, () -> ProfileV1.decode(null));
        assertThrows(MalformedException.class, () -> GossipFrame.decode(null));
        assertThrows(MalformedException.class, () -> new LeReader(new byte[4], Integer.MAX_VALUE - 1, 2));
    }
}
