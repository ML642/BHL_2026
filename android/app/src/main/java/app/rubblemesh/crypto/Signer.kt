package app.rubblemesh.crypto

import app.rubblemesh.protocol.NodeId
import app.rubblemesh.protocol.SignatureVerifier
import com.google.crypto.tink.subtle.Ed25519Sign
import com.google.crypto.tink.subtle.Ed25519Verify
import java.security.GeneralSecurityException

/** A node identity: Ed25519 key pair and the nodeId derived from it (SPEC §3). */
interface Signer {
    val publicKey: ByteArray
    val nodeId: NodeId
    fun sign(message: ByteArray): ByteArray
}

/** Raw Ed25519 (no Tink prefix) over a 32-byte seed. */
class Ed25519Signer(private val seed: ByteArray, override val publicKey: ByteArray) : Signer {
    private val signer = Ed25519Sign(seed)
    override val nodeId: NodeId = NodeId.fromPublicKey(publicKey)

    override fun sign(message: ByteArray): ByteArray = signer.sign(message)

    companion object {
        fun generate(): Ed25519Signer {
            val pair = Ed25519Sign.KeyPair.newKeyPair()
            return Ed25519Signer(pair.privateKey, pair.publicKey)
        }

        fun fromSeed(seed: ByteArray): Ed25519Signer =
            Ed25519Signer(seed, Ed25519Sign.KeyPair.newKeyPairFromSeed(seed).publicKey)
    }
}

/** Ed25519 verification for records and commands; used by every receiver before storing anything. */
object Ed25519Verifier : SignatureVerifier {
    override fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean = try {
        Ed25519Verify(publicKey).verify(signature, message)
        true
    } catch (e: GeneralSecurityException) {
        false
    } catch (e: IllegalArgumentException) {
        false
    }
}
