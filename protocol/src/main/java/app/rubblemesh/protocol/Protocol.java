package app.rubblemesh.protocol;

import java.nio.charset.StandardCharsets;

/** Protocol-wide constants (SPEC §4, §7, §8, §9). Bump {@link #VERSION} on any wire-format change. */
public final class Protocol {
    public static final int VERSION = 2;

    /** "RM": first two bytes of the beacon payload and of the Nearby endpointInfo. */
    public static final byte MAGIC_0 = 0x52;
    public static final byte MAGIC_1 = 0x4D;

    /** BLE manufacturer id used for the beacon (test id, see SPEC D2). */
    public static final int COMPANY_ID = 0xFFFF;

    public static final String SERVICE_ID = "app.rubblemesh.v1";

    public static final int NODE_ID_SIZE = 6;
    public static final int COMMAND_ID_SIZE = 8;
    public static final int PUBLIC_KEY_SIZE = 32;
    public static final int SIGNATURE_SIZE = 64;
    public static final int DATA_HASH_SIZE = 4;

    public static final int MAX_CIPHERTEXT = 1024;
    public static final int MAX_FRAME_BYTES = 30_000;
    public static final int MAX_RECORDS = 500;
    public static final int MAX_COMMANDS = 1000;

    private static final byte[] PROFILE_CONTEXT_PREFIX = "RM1".getBytes(StandardCharsets.US_ASCII);

    private Protocol() {
    }

    /** HPKE context info binding a profile ciphertext to its node: {@code "RM1" ‖ nodeId} (SPEC §6.2). */
    public static byte[] profileContextInfo(NodeId nodeId) {
        byte[] id = nodeId.toBytes();
        byte[] out = new byte[PROFILE_CONTEXT_PREFIX.length + id.length];
        System.arraycopy(PROFILE_CONTEXT_PREFIX, 0, out, 0, PROFILE_CONTEXT_PREFIX.length);
        System.arraycopy(id, 0, out, PROFILE_CONTEXT_PREFIX.length, id.length);
        return out;
    }
}
