package app.rubblemesh.crypto

import android.content.Context
import app.rubblemesh.protocol.NodeId
import app.rubblemesh.protocol.ProfileV1
import app.rubblemesh.protocol.Protocol
import com.google.crypto.tink.HybridEncrypt
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.TinkJsonProtoKeysetFormat
import java.util.Base64

/**
 * Public keys built into the APK from keys/public (SPEC §3): the rescue HPKE public key, used to encrypt
 * profiles, and the rescue command public key, used to verify commands.
 */
class BundledKeys(context: Context) {
    val commandPublicKey: ByteArray
    private val hpkePublicJson: String
    private val hybridEncrypt: HybridEncrypt

    init {
        LocalKeys.registerTink()
        val assets = context.assets
        hpkePublicJson = assets.open(HPKE_PUBLIC).use { String(it.readBytes()) }
        commandPublicKey = assets.open(COMMAND_PUBLIC).use { Base64.getDecoder().decode(String(it.readBytes()).trim()) }
        require(commandPublicKey.size == Protocol.PUBLIC_KEY_SIZE) { "bad $COMMAND_PUBLIC" }
        hybridEncrypt = TinkJsonProtoKeysetFormat.parseKeysetWithoutSecret(hpkePublicJson, RegistryConfiguration.get())
            .getPrimitive(RegistryConfiguration.get(), HybridEncrypt::class.java)
    }

    /** Shared copy of the profile: only a rescuer bundle can open it, and only for this [nodeId] (SPEC §6.2). */
    fun encryptProfile(profile: ProfileV1, nodeId: NodeId): ByteArray =
        hybridEncrypt.encrypt(profile.encode(), Protocol.profileContextInfo(nodeId))

    companion object {
        const val HPKE_PUBLIC = "hpke_public.json"
        const val COMMAND_PUBLIC = "command_public.b64"
    }
}
