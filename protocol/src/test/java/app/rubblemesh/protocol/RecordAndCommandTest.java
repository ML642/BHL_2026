package app.rubblemesh.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
        assertEquals(NodeRecord.HEADER_SIZE + 3 + 64, bytes.length);

        NodeRecord back = NodeRecord.decode(bytes);
        assertTrue(back.isValid(nodeKey));
        assertArrayEquals(bytes, back.encode());
        assertEquals(0, back.getBeacon().getMinutesSinceTrigger(), "snapshot must zero minutes");
        assertArrayEquals(new byte[4], back.getBeacon().getDataHash(), "snapshot must zero dataHash");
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
}
