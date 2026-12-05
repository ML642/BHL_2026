package app.rubblemesh.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Golden vectors: fixed inputs must encode to the exact hex in {@code vectors.json}
 * (mirrored in {@code docs/test-vectors.md}). A failure prints the full actual JSON for review.
 */
class VectorsTest {
    /** Fixed, fake key material: the protocol does not verify signatures, so any 32/64 bytes will do. */
    static final byte[] PUBLIC_KEY = filled(32, 0x11);
    static final byte[] SIGNATURE = filled(64, 0x22);
    static final NodeId NODE = NodeId.fromPublicKey(PUBLIC_KEY);
    static final CommandId COMMAND_ID = CommandId.of(Bytes.fromHex("0102030405060708"));

    static Map<String, String> actualVectors() {
        Map<String, String> v = new LinkedHashMap<>();
        Beacon beacon = Fixtures.sampleBeacon(NODE);
        v.put("nodeId_from_pubkey_0x11", NODE.getHex());
        v.put("beacon_sos", Bytes.toHex(beacon.encode()));
        v.put("beacon_relay_minimal", Bytes.toHex(Beacon.builder(NODE, Mode.RELAY).build().encode()));
        v.put("beacon_relay_auto", Bytes.toHex(Beacon.builder(NODE, Mode.RELAY).autoRelay(true).build().encode()));
        v.put("profile", Bytes.toHex(Fixtures.sampleProfile().encode()));
        v.put("record", Bytes.toHex(NodeRecord.unsigned(1_764_939_512_345L, 1_764_939_000L, beacon, PUBLIC_KEY,
                new byte[] {(byte) 0xaa, (byte) 0xbb}).withSignature(SIGNATURE).encode()));
        v.put("record_with_neighbours", Bytes.toHex(NodeRecord.unsigned(1_764_939_512_345L, 0L,
                Beacon.builder(NODE, Mode.RELAY).build(), PUBLIC_KEY, new byte[0],
                Arrays.asList(new Neighbour(Fixtures.NODE_A, -61), new Neighbour(Fixtures.NODE_B, -87)))
                .withSignature(SIGNATURE).encode()));
        v.put("command_downloaded", Bytes.toHex(Command.unsigned(COMMAND_ID, Command.Kind.DOWNLOADED, NODE,
                1_764_939_000L, 1_764_939_600L, Fixtures.NODE_B).withSignature(SIGNATURE).encode()));
        v.put("endpoint_info", Bytes.toHex(new EndpointInfo(NODE, Mode.RELAY).encode()));
        v.put("frame_hello", Bytes.toHex(new GossipFrame.Hello(Protocol.VERSION, NODE, Mode.SOS).encode()));
        v.put("frame_inventory", Bytes.toHex(new GossipFrame.Inventory(
                Arrays.asList(new InventoryEntry(NODE, 1_764_939_512_345L)), Arrays.asList(COMMAND_ID)).encode()));
        v.put("data_hash", Bytes.toHex(DataHash.compute(
                Arrays.asList(new InventoryEntry(NODE, 1_764_939_512_345L)), Arrays.asList(COMMAND_ID))));
        v.put("data_hash_empty", Bytes.toHex(DataHash.compute(Arrays.asList(), Arrays.asList())));
        Position.Offset warsaw = Position.encode(52.2297, 21.0122);
        v.put("position_52.2297_21.0122", warsaw.dx + "," + warsaw.dy);
        Position.Offset gdansk = Position.encode(54.3520, 18.6466);
        v.put("position_54.3520_18.6466", gdansk.dx + "," + gdansk.dy);
        return v;
    }

    @Test
    void encodingsMatchGoldenVectors() throws IOException {
        Map<String, String> expected = readVectors();
        Map<String, String> actual = actualVectors();
        assertEquals(expected, actual, "golden vectors changed; actual JSON:\n" + toJson(actual));
    }

    private static Map<String, String> readVectors() throws IOException {
        try (InputStream in = VectorsTest.class.getResourceAsStream("/vectors.json")) {
            assertNotNull(in, "vectors.json missing");
            String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            Map<String, String> out = new LinkedHashMap<>();
            Matcher m = Pattern.compile("\"([^\"]+)\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
            while (m.find()) out.put(m.group(1), m.group(2));
            return out;
        }
    }

    private static String toJson(Map<String, String> map) {
        StringBuilder sb = new StringBuilder("{\n");
        int i = 0;
        for (Map.Entry<String, String> e : map.entrySet()) {
            sb.append("  \"").append(e.getKey()).append("\": \"").append(e.getValue()).append('"');
            sb.append(++i < map.size() ? ",\n" : "\n");
        }
        return sb.append("}\n").toString();
    }

    private static byte[] filled(int size, int value) {
        byte[] b = new byte[size];
        Arrays.fill(b, (byte) value);
        return b;
    }
}
