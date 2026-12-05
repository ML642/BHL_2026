package app.rubblemesh.protocol;

/**
 * Ed25519 verification, supplied by each platform (Tink on Android and backend), because this module has no
 * crypto dependency (SPEC §17).
 */
public interface SignatureVerifier {
    /** @return true only for a valid 64-byte Ed25519 signature by the raw 32-byte {@code publicKey}. */
    boolean verify(byte[] publicKey, byte[] message, byte[] signature);
}
