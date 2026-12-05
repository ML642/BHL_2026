package app.rubblemesh.data

import android.content.Context
import androidx.core.content.edit
import app.rubblemesh.crypto.BundledKeys
import app.rubblemesh.crypto.LocalKeys
import app.rubblemesh.protocol.MalformedException
import app.rubblemesh.protocol.NodeId
import app.rubblemesh.protocol.ProfileV1
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Owner profile (SPEC §6.2):
 * - owner copy: ProfileV1 bytes encrypted with the local AEAD key, so the owner can edit it;
 * - shared copy: HPKE ciphertext for rescuers, recomputed on every save; it goes into the node record.
 * Profile fields are never logged.
 */
class ProfileRepository(
    context: Context,
    private val localKeys: LocalKeys,
    private val bundledKeys: BundledKeys,
    private val nodeId: NodeId,
) {
    private val prefs = context.getSharedPreferences("profile_meta", Context.MODE_PRIVATE)

    private val _profile = MutableStateFlow(loadOwnerCopy())
    val profile: StateFlow<ProfileV1?> = _profile.asStateFlow()

    private val _sharedCiphertext = MutableStateFlow(localKeys.readEncrypted(SHARED_FILE))
    /** Rescuer-only ciphertext of the profile, or null before the first save. */
    val sharedCiphertext: StateFlow<ByteArray?> = _sharedCiphertext.asStateFlow()

    /** Unix ms when the user gave explicit consent to store health data (RODO/GDPR art. 9). */
    val consentAt: Long get() = prefs.getLong(KEY_CONSENT_AT, 0)

    fun save(profile: ProfileV1, consentGivenAt: Long) {
        require(consentGivenAt > 0) { "consent required" }
        val shared = bundledKeys.encryptProfile(profile, nodeId)
        localKeys.writeEncrypted(OWNER_FILE, profile.encode())
        localKeys.writeEncrypted(SHARED_FILE, shared)
        prefs.edit { putLong(KEY_CONSENT_AT, consentGivenAt) }
        _profile.value = profile
        _sharedCiphertext.value = shared
    }

    private fun loadOwnerCopy(): ProfileV1? = localKeys.readEncrypted(OWNER_FILE)?.let {
        try {
            ProfileV1.decode(it)
        } catch (e: MalformedException) {
            null
        }
    }

    private companion object {
        const val OWNER_FILE = "profile_owner.bin"
        const val SHARED_FILE = "profile_shared.bin"
        const val KEY_CONSENT_AT = "consent_at"
    }
}
