package app.rubblemesh.crypto

/**
 * This phone's node signing key: generated on first launch, private part stored encrypted with [LocalKeys]
 * (SPEC §3). The derived nodeId is the phone's identity on the mesh.
 */
object NodeKeys {
    private const val FILE = "node_key.bin"
    private const val SEED_SIZE = 32

    fun loadOrCreate(localKeys: LocalKeys): Signer {
        localKeys.readEncrypted(FILE)?.takeIf { it.size == SEED_SIZE }?.let { return Ed25519Signer.fromSeed(it) }
        val seed = java.security.SecureRandom().let { random -> ByteArray(SEED_SIZE).also(random::nextBytes) }
        localKeys.writeEncrypted(FILE, seed)
        return Ed25519Signer.fromSeed(seed)
    }
}
