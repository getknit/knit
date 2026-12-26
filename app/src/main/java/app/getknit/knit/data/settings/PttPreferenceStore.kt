package app.getknit.knit.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import app.getknit.knit.ptt.PttDeviceRef
import app.getknit.knit.ptt.PttMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Which conversation a note from the button goes to. Only a DM or a group: never a room, which is public. */
enum class PttTargetKind { DM, GROUP }

/** The conversation the button's notes go to: its id and what kind it is, so a send never has to guess. */
data class PttTarget(
    val id: String,
    val kind: PttTargetKind,
)

/**
 * The hardware push-to-talk button (GitHub #71), over the settings DataStore: the button the user paired, the
 * conversation its notes go to, and hold or toggle. Nothing here says the button is armed: arming lives only as long as
 * the service that holds the microphone, so a restart, a reboot or a restore never arms it.
 *
 * Every key starts `ptt_` ([SettingsKeys.PTT_PREFIX]), which no backup carries: the button's address and whom the user
 * talks to are this phone's, and a restore must not bring back a pin to someone since blocked or a group since left.
 * A stored value this build can't read reads as absent.
 */
class PttPreferenceStore(
    private val dataStore: DataStore<Preferences>,
) {
    /** The paired button, or null when none is. */
    val device: Flow<PttDeviceRef?> =
        dataStore.data.map { prefs ->
            val address = prefs[KEY_ADDRESS] ?: return@map null
            val profile = prefs[KEY_PROFILE] ?: return@map null
            PttDeviceRef(address, prefs[KEY_ADDRESS_TYPE], profile)
        }

    suspend fun setDevice(device: PttDeviceRef?) =
        dataStore.edit { prefs ->
            if (device == null) {
                prefs.remove(KEY_ADDRESS)
                prefs.remove(KEY_ADDRESS_TYPE)
                prefs.remove(KEY_PROFILE)
            } else {
                prefs[KEY_ADDRESS] = device.address
                prefs[KEY_PROFILE] = device.profile
                device.addressType?.let { prefs[KEY_ADDRESS_TYPE] = it } ?: prefs.remove(KEY_ADDRESS_TYPE)
            }
        }

    /** The conversation the button's notes go to, or null when none is pinned. */
    val target: Flow<PttTarget?> =
        dataStore.data.map { prefs ->
            val id = prefs[KEY_TARGET_ID] ?: return@map null
            val kind = PttTargetKind.entries.firstOrNull { it.name == prefs[KEY_TARGET_KIND] } ?: return@map null
            PttTarget(id, kind)
        }

    /** Pins [target], or none. Not without a button: a choice that lands after the button was forgotten is forgotten too. */
    suspend fun setTarget(target: PttTarget?) =
        dataStore.edit { prefs ->
            if (target == null) {
                prefs.unpin()
            } else if (prefs[KEY_ADDRESS] != null) {
                prefs[KEY_TARGET_ID] = target.id
                prefs[KEY_TARGET_KIND] = target.kind.name
            }
        }

    /** Unpins [target] if it is still the one pinned: a pin the user has just set in its place stays. */
    suspend fun unpin(target: PttTarget) =
        dataStore.edit { prefs ->
            if (prefs[KEY_TARGET_ID] == target.id && prefs[KEY_TARGET_KIND] == target.kind.name) prefs.unpin()
        }

    private fun MutablePreferences.unpin() {
        remove(KEY_TARGET_ID)
        remove(KEY_TARGET_KIND)
    }

    /** Hold (the default) or toggle, for buttons whose press arrives as a click. */
    val mode: Flow<PttMode> =
        dataStore.data.map { prefs -> PttMode.entries.firstOrNull { it.name == prefs[KEY_MODE] } ?: PttMode.HOLD }

    /** Not without a button either, as [setTarget]. */
    suspend fun setMode(mode: PttMode) = dataStore.edit { prefs -> if (prefs[KEY_ADDRESS] != null) prefs[KEY_MODE] = mode.name }

    /** Forgets the button and the conversation (sign-out, wipe, or the user unpairing it). */
    suspend fun clear() =
        dataStore.edit { prefs ->
            prefs
                .asMap()
                .keys
                .filter { it.name.startsWith(SettingsKeys.PTT_PREFIX) }
                .forEach { prefs.remove(it) }
        }

    internal companion object {
        val KEY_ADDRESS = stringPreferencesKey("ptt_device_address")
        val KEY_ADDRESS_TYPE = intPreferencesKey("ptt_device_address_type")
        val KEY_PROFILE = stringPreferencesKey("ptt_device_profile")
        val KEY_TARGET_ID = stringPreferencesKey("ptt_target_id")
        val KEY_TARGET_KIND = stringPreferencesKey("ptt_target_kind")
        val KEY_MODE = stringPreferencesKey("ptt_mode")
    }
}
