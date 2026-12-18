package com.example.data.prefs

import android.content.Context
import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID
import kotlin.math.abs

private val Context.waveLinkDataStore: DataStore<Preferences> by preferencesDataStore(name = "wavelink_prefs")

data class UserProfile(
    val deviceId: String,
    val displayName: String,
    val avatarHue: Int,
    val rogerBeepEnabled: Boolean,
    val defaultSpeakerCall: Boolean
)

class UserPreferences(private val context: Context) {

    private object Keys {
        val DEVICE_ID = stringPreferencesKey("device_id")
        val DISPLAY_NAME = stringPreferencesKey("display_name")
        val AVATAR_HUE = intPreferencesKey("avatar_hue")
        val ROGER_BEEP = booleanPreferencesKey("roger_beep")
        val DEFAULT_SPEAKER_CALL = booleanPreferencesKey("default_speaker_call")
    }

    val profileFlow: Flow<UserProfile> = context.waveLinkDataStore.data.map { prefs ->
        val id = prefs[Keys.DEVICE_ID] ?: generateDeviceId()
        val defaultName = Build.MODEL?.take(18)?.ifBlank { "Phone" } ?: "Phone"
        UserProfile(
            deviceId = id,
            displayName = prefs[Keys.DISPLAY_NAME] ?: defaultName,
            avatarHue = prefs[Keys.AVATAR_HUE] ?: (abs(id.hashCode()) % 360),
            rogerBeepEnabled = prefs[Keys.ROGER_BEEP] ?: true,
            defaultSpeakerCall = prefs[Keys.DEFAULT_SPEAKER_CALL] ?: false
        )
    }

    suspend fun ensureInitialized(): UserProfile {
        val current = context.waveLinkDataStore.data.first()
        if (current[Keys.DEVICE_ID] == null) {
            val id = generateDeviceId()
            val defaultName = Build.MODEL?.take(18)?.ifBlank { "Phone" } ?: "Phone"
            val hue = abs(id.hashCode()) % 360
            context.waveLinkDataStore.edit { prefs ->
                prefs[Keys.DEVICE_ID] = id
                prefs[Keys.DISPLAY_NAME] = defaultName
                prefs[Keys.AVATAR_HUE] = hue
                prefs[Keys.ROGER_BEEP] = true
                prefs[Keys.DEFAULT_SPEAKER_CALL] = false
            }
        }
        return profileFlow.first()
    }

    suspend fun updateDisplayName(name: String) {
        val cleaned = name.trim().take(24)
        if (cleaned.isNotEmpty()) {
            context.waveLinkDataStore.edit { prefs ->
                prefs[Keys.DISPLAY_NAME] = cleaned
            }
        }
    }

    suspend fun updateRogerBeep(enabled: Boolean) {
        context.waveLinkDataStore.edit { prefs ->
            prefs[Keys.ROGER_BEEP] = enabled
        }
    }

    suspend fun updateDefaultSpeakerCall(enabled: Boolean) {
        context.waveLinkDataStore.edit { prefs ->
            prefs[Keys.DEFAULT_SPEAKER_CALL] = enabled
        }
    }

    private fun generateDeviceId(): String {
        return UUID.randomUUID().toString().replace("-", "").take(12).uppercase()
    }
}
