package app.rubblemesh.protocol;

import static app.rubblemesh.protocol.Fixtures.NODE_A;
import static app.rubblemesh.protocol.Fixtures.NODE_B;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

class GossipAndPriorityTest {
    private static final CommandId CMD_1 = CommandId.of(new byte[] {1, 0, 0, 0, 0, 0, 0, 0});
    private static final CommandId CMD_2 = CommandId.of(new byte[] {(byte) 0x80, 0, 0, 0, 0, 0, 0, 0});

    @Test
    void framesRoundTrip() {
        GossipFrame.Hello hello = (GossipFrame.Hello) GossipFrame.decode(new GossipFrame.Hello(1, NODE_A, Mode.RELAY).encode());
        assertEquals(NODE_A, hello.nodeId);
        assertEquals(Mode.RELAY, hello.mode);

        GossipFrame.Inventory inv = new GossipFrame.Inventory(
                Arrays.asList(new InventoryEntry(NODE_A, 5), new InventoryEntry(NODE_B, -1)), Arrays.asList(CMD_1, CMD_2));
        GossipFrame.Inventory back = (GossipFrame.Inventory) GossipFrame.decode(inv.encode());
        assertEquals(inv.records, back.records);
        assertEquals(inv.commands, back.commands);

        byte[] cmd = new byte[Command.SIZE];
        cmd[0] = 1;
        GossipFrame.Records records = new GossipFrame.Records(Arrays.asList(new byte[] {9, 9}, new byte[0]));
        GossipFrame.Records recBack = (GossipFrame.Records) GossipFrame.decode(records.encode());
        assertArrayEquals(new byte[] {9, 9}, recBack.records.get(0));
        assertEquals(0, recBack.records.get(1).length);

        GossipFrame.Commands cmds = (GossipFrame.Commands) GossipFrame.decode(
                new GossipFrame.Commands(Collections.singletonList(cmd)).encode());
        assertArrayEquals(cmd, cmds.commands.get(0));

        assertInstanceOf(GossipFrame.Done.class, GossipFrame.decode(new byte[] {5}));
        assertThrows(MalformedException.class, () -> GossipFrame.decode(new byte[] {9}));
        assertThrows(MalformedException.class, () -> GossipFrame.decode(new byte[] {5, 0}));
    }

    @Test
    void largeBatchesAreSplitIntoFramesUnder30k() {
        List<byte[]> records = new ArrayList<>();
        for (int i = 0; i < 100; i++) records.add(new byte[NodeRecord.MAX_SIZE]);
        List<GossipFrame.Records> frames = GossipFrame.recordFrames(records);
        assertTrue(frames.size() >= 4);
        int total = 0;
        for (GossipFrame.Records f : frames) {
            assertTrue(f.encode().length <= Protocol.MAX_FRAME_BYTES);
            total += f.records.size();
        }
        assertEquals(100, total);

        List<byte[]> commands = new ArrayList<>();
        for (int i = 0; i < 1000; i++) commands.add(new byte[Command.SIZE]);
        for (GossipFrame.Commands f : GossipFrame.commandFrames(commands)) {
            assertTrue(f.encode().length <= Protocol.MAX_FRAME_BYTES);
        }
    }

    @Test
    void dataHashIgnoresInputOrderAndSeesEveryChange() {
        byte[] h1 = DataHash.compute(Arrays.asList(new InventoryEntry(NODE_B, 2), new InventoryEntry(NODE_A, 1)),
                Arrays.asList(CMD_2, CMD_1));
        byte[] h2 = DataHash.compute(Arrays.asList(new InventoryEntry(NODE_A, 1), new InventoryEntry(NODE_B, 2)),
                Arrays.asList(CMD_1, CMD_2));
        assertArrayEquals(h1, h2);
        byte[] h3 = DataHash.compute(Arrays.asList(new InventoryEntry(NODE_A, 1), new InventoryEntry(NODE_B, 3)),
                Arrays.asList(CMD_1, CMD_2));
        assertFalse(Arrays.equals(h1, h3));
        assertEquals(4, h1.length);
    }

    @Test
    void nodeIdOrderIsUnsigned() {
        assertTrue(NODE_A.compareTo(NODE_B) < 0, "0x01.. must sort before 0xff..");
        assertTrue(CMD_1.compareTo(CMD_2) < 0);
        assertEquals("FF00", NODE_B.getShortId());
    }

    @Test
    void endpointInfoRoundTripsAndRejectsForeign() {
        EndpointInfo info = EndpointInfo.decodeOrNull(new EndpointInfo(NODE_A, Mode.RESCUER).encode());
        assertEquals(NODE_A, info.nodeId);
        assertEquals(Mode.RESCUER, info.mode);
        byte[] foreign = new EndpointInfo(NODE_A, Mode.SOS).encode();
        foreign[1] = 0;
        assertNull(EndpointInfo.decodeOrNull(foreign));
        assertNull(EndpointInfo.decodeOrNull(new byte[3]));
    }

    @Test
    void priorityFollowsTheSpecFormula() {
        ProfileV1 p = Fixtures.sampleProfile(); // child + born 1950 + insulin
        assertEquals(3 + 2 + 3, Priority.base(p, 2026));
        assertEquals(Arrays.asList(Tag.CHILD, Tag.ELDERLY, Tag.CRITICAL_MEDICATION, Tag.HEARING_IMPAIRED), Tag.of(p, 2026));

        long now = 1_000_000;
        assertEquals(8, Priority.score(8, now - 3599, now, 50));
        assertEquals(8 + 5 + 2, Priority.score(8, now - 5 * 3600, now, 19));
        assertEquals(8 + 72, Priority.score(8, now - 1000L * 3600, now, 50));
        assertEquals(8, Priority.score(8, now + 3600, now, 50), "a future createdAt (clock skew) adds nothing");

        ProfileV1 pregnant = ProfileV1.builder().birthYear(0).medFlags(ProfileV1.MED_PREGNANT).build();
        assertEquals(2, Priority.base(pregnant, 2026));
        ProfileV1 everything = ProfileV1.builder().children(1).birthYear(1950)
                .medFlags(ProfileV1.MED_INSULIN | ProfileV1.MED_PREGNANT).build();
        assertEquals(Priority.MAX_BASE, Priority.base(everything, 2026));
        assertTrue(Priority.compare(10, 5, 9, 1) < 0);
        assertTrue(Priority.compare(10, 1, 10, 5) < 0, "older trigger first on equal score");

        assertEquals(0, Priority.score(8, 0, now, 10), "retired/relay record has priority 0");
        assertEquals(8 + 72, Priority.score(8, Long.MIN_VALUE, now, 50), "negative createdAt saturates without overflow");
        assertEquals(0xFFFF, Beacon.minutesSince(Long.MIN_VALUE, now));
    }

    @Test
    void oversizedInventoryRejectsEncode() {
        List<InventoryEntry> many = new ArrayList<>();
        for (int i = 0; i < 2200; i++) many.add(new InventoryEntry(NODE_A, i));
        GossipFrame.Inventory inv = new GossipFrame.Inventory(many, Collections.emptyList());
        assertThrows(IllegalStateException.class, inv::encode);
    }
}
