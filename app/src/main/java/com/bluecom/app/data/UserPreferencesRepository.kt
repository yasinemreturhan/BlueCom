package com.bluecom.app.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.bluecom.audio.NoiseReduction
import com.bluecom.media.AudioProfile
import com.bluecom.transport.LocalIdentity
import com.bluecom.transport.TransportPreference
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

private val Context.userPreferences by preferencesDataStore(name = "user_preferences")

data class AppSettings(
    val audioProfile: AudioProfile,
    val transport: TransportPreference,
    val relayEnabled: Boolean,
    val noiseReduction: NoiseReduction,
)

/**
 * Local identity only: a random node id generated on first use and a user-chosen display name.
 * No account, phone number or other personal data is collected.
 */
@Singleton
class UserPreferencesRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val store get() = context.userPreferences

    val displayName: Flow<String> = store.data.map { prefs ->
        prefs[DISPLAY_NAME] ?: prefs[NODE_ID]?.let(::defaultName).orEmpty()
    }

    suspend fun identity(): LocalIdentity {
        var prefs = store.data.first()
        if (prefs[NODE_ID] == null) {
            prefs = store.edit { if (it[NODE_ID] == null) it[NODE_ID] = newNodeId() }
        }
        val nodeId = prefs[NODE_ID]!!
        return LocalIdentity(nodeId, prefs[DISPLAY_NAME] ?: defaultName(nodeId))
    }

    suspend fun setDisplayName(name: String) {
        val trimmed = name.trim().take(MAX_NAME_CHARS)
        store.edit { if (trimmed.isEmpty()) it.remove(DISPLAY_NAME) else it[DISPLAY_NAME] = trimmed }
    }

    val settings: Flow<AppSettings> = store.data.map { prefs ->
        AppSettings(
            audioProfile = prefs[AUDIO_PROFILE]?.let { AudioProfile.fromId(it) } ?: AudioProfile.BALANCED,
            transport = prefs[TRANSPORT]?.let { name -> TransportPreference.entries.firstOrNull { it.name == name } }
                ?: TransportPreference.AUTO,
            relayEnabled = prefs[RELAY_ENABLED] ?: true,
            noiseReduction = prefs[NOISE_REDUCTION]?.let { n -> NoiseReduction.entries.firstOrNull { it.name == n } }
                ?: NoiseReduction.STRONG,
        )
    }

    suspend fun setAudioProfile(profile: AudioProfile) = store.edit { it[AUDIO_PROFILE] = profile.id }
    suspend fun setTransport(preference: TransportPreference) = store.edit { it[TRANSPORT] = preference.name }
    suspend fun setRelayEnabled(enabled: Boolean) = store.edit { it[RELAY_ENABLED] = enabled }
    suspend fun setNoiseReduction(mode: NoiseReduction) = store.edit { it[NOISE_REDUCTION] = mode.name }

    private fun newNodeId(): Long {
        val random = SecureRandom()
        var id: Long
        do id = random.nextLong() while (id == 0L)
        return id
    }

    private fun defaultName(nodeId: Long) = "BlueCom-" + (nodeId and 0xFFFF).toString(16).uppercase().padStart(4, '0')

    private companion object {
        val NODE_ID = longPreferencesKey("node_id")
        val DISPLAY_NAME = stringPreferencesKey("display_name")
        val AUDIO_PROFILE = intPreferencesKey("audio_profile")
        val TRANSPORT = stringPreferencesKey("transport")
        val RELAY_ENABLED = booleanPreferencesKey("relay_enabled")
        val NOISE_REDUCTION = stringPreferencesKey("noise_reduction")
        const val MAX_NAME_CHARS = 32
    }
}
