package app.rubblemesh.hq.profiles;

/**
 * A victim's profile exactly as the record carries it (SPEC §6.2, §13.7): HPKE ciphertext, base64. HQ has no key to
 * open it; only a browser that loaded the rescuer key bundle can.
 */
public record VictimProfile(String nodeId, long recordVersion, String ciphertext) {
}
