package app.rubblemesh.crypto

import android.content.Context
import androidx.core.util.AtomicFile
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.hybrid.HybridConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException

/**
 * Local AEAD key (SPEC §3): a Tink AES256_GCM keyset whose master key lives in the Android Keystore.
 * Everything private on this phone (node signing key, owner profile, rescuer bundle) is stored through
 * [writeEncrypted]/[readEncrypted] in app-private files.
 */
class LocalKeys(context: Context) {
    private val dir: File = context.filesDir
    private val aead: Aead

    init {
        registerTink()
        aead = AndroidKeysetManager.Builder()
            .withSharedPref(context, KEYSET_NAME, PREFS_NAME)
            .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
            .withMasterKeyUri(MASTER_KEY_URI)
            .build()
            .keysetHandle
            .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }

    /** [name] doubles as associated data, so a file cannot be swapped for another one. */
    fun writeEncrypted(name: String, plaintext: ByteArray) {
        val file = AtomicFile(File(dir, name))
        val out = file.startWrite()
        try {
            out.write(aead.encrypt(plaintext, name.toByteArray()))
            file.finishWrite(out)
        } catch (e: IOException) {
            file.failWrite(out)
            throw e
        }
    }

    /** @return null when the file does not exist or cannot be decrypted (e.g. Keystore was reset). */
    fun readEncrypted(name: String): ByteArray? {
        val file = File(dir, name)
        if (!file.exists()) return null
        return try {
            aead.decrypt(AtomicFile(file).readFully(), name.toByteArray())
        } catch (e: GeneralSecurityException) {
            null
        }
    }

    fun delete(name: String) {
        AtomicFile(File(dir, name)).delete()
    }

    companion object {
        private const val KEYSET_NAME = "local_keyset"
        private const val PREFS_NAME = "rm_crypto"
        private const val MASTER_KEY_URI = "android-keystore://rm_local_master"

        @Volatile
        private var registered = false

        /** Registers the Tink primitives we use; idempotent. */
        fun registerTink() {
            if (registered) return
            AeadConfig.register()
            HybridConfig.register()
            registered = true
        }
    }
}
