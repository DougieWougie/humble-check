package me.dougals.humblecheck.data.sync

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.syncDataStore by preferencesDataStore(name = "sync_settings")

data class SyncSettings(
  val safUri: String? = null,
  val safDisplayName: String? = null,
  val webDavUrl: String = "",
  val webDavUsername: String = "",
  val hasWebDavPassword: Boolean = false,
  val autoSyncWifi: Boolean = false,
  val lastSyncEpochMs: Long? = null,
  val lastSyncSource: String? = null,
  val lastSyncMessage: String? = null,
  val hasHumbleSession: Boolean = false,
  val humbleUserAgent: String? = null,
  val humbleLastSyncEpochMs: Long? = null,
  val humbleLastSyncMessage: String? = null,
)

class SyncPreferences(private val context: Context) {
  private object Keys {
    val SAF_URI = stringPreferencesKey("saf_uri")
    val SAF_DISPLAY_NAME = stringPreferencesKey("saf_display_name")
    val WEBDAV_URL = stringPreferencesKey("webdav_url")
    val WEBDAV_USERNAME = stringPreferencesKey("webdav_username")
    val WEBDAV_PASSWORD_ENC = stringPreferencesKey("webdav_password_enc")
    val AUTO_SYNC_WIFI = booleanPreferencesKey("auto_sync_wifi")
    val LAST_SYNC_MS = longPreferencesKey("last_sync_ms")
    val LAST_SYNC_SOURCE = stringPreferencesKey("last_sync_source")
    val LAST_SYNC_MESSAGE = stringPreferencesKey("last_sync_message")
    val HUMBLE_COOKIE_ENC = stringPreferencesKey("humble_cookie_enc")
    val HUMBLE_USER_AGENT = stringPreferencesKey("humble_user_agent")
    val HUMBLE_LAST_SYNC_MS = longPreferencesKey("humble_last_sync_ms")
    val HUMBLE_LAST_SYNC_MESSAGE = stringPreferencesKey("humble_last_sync_message")
  }

  val settings: Flow<SyncSettings> =
    context.syncDataStore.data.map { prefs ->
      SyncSettings(
        safUri = prefs[Keys.SAF_URI],
        safDisplayName = prefs[Keys.SAF_DISPLAY_NAME],
        webDavUrl = prefs[Keys.WEBDAV_URL].orEmpty(),
        webDavUsername = prefs[Keys.WEBDAV_USERNAME].orEmpty(),
        hasWebDavPassword = !prefs[Keys.WEBDAV_PASSWORD_ENC].isNullOrEmpty(),
        autoSyncWifi = prefs[Keys.AUTO_SYNC_WIFI] ?: false,
        lastSyncEpochMs = prefs[Keys.LAST_SYNC_MS],
        lastSyncSource = prefs[Keys.LAST_SYNC_SOURCE],
        lastSyncMessage = prefs[Keys.LAST_SYNC_MESSAGE],
        hasHumbleSession = !prefs[Keys.HUMBLE_COOKIE_ENC].isNullOrEmpty(),
        humbleUserAgent = prefs[Keys.HUMBLE_USER_AGENT],
        humbleLastSyncEpochMs = prefs[Keys.HUMBLE_LAST_SYNC_MS],
        humbleLastSyncMessage = prefs[Keys.HUMBLE_LAST_SYNC_MESSAGE],
      )
    }

  suspend fun getWebDavPassword(): String {
    val enc = context.syncDataStore.data.first()[Keys.WEBDAV_PASSWORD_ENC].orEmpty()
    return KeystoreCipher.decrypt(enc)
  }

  suspend fun getHumbleCookie(): String {
    val enc = context.syncDataStore.data.first()[Keys.HUMBLE_COOKIE_ENC].orEmpty()
    return KeystoreCipher.decrypt(enc)
  }

  suspend fun saveSafSource(uri: String, displayName: String?) {
    context.syncDataStore.edit { prefs ->
      prefs[Keys.SAF_URI] = uri
      if (displayName != null) {
        prefs[Keys.SAF_DISPLAY_NAME] = displayName
      } else {
        prefs.remove(Keys.SAF_DISPLAY_NAME)
      }
    }
  }

  suspend fun saveWebDavConfig(url: String, username: String, password: String?) {
    context.syncDataStore.edit { prefs ->
      prefs[Keys.WEBDAV_URL] = url.trim()
      prefs[Keys.WEBDAV_USERNAME] = username.trim()
      if (password != null) {
        if (password.isEmpty()) {
          prefs.remove(Keys.WEBDAV_PASSWORD_ENC)
        } else {
          prefs[Keys.WEBDAV_PASSWORD_ENC] = KeystoreCipher.encrypt(password)
        }
      }
    }
  }

  suspend fun saveHumbleSession(cookieHeader: String, userAgent: String?) {
    context.syncDataStore.edit { prefs ->
      if (cookieHeader.isBlank()) {
        prefs.remove(Keys.HUMBLE_COOKIE_ENC)
      } else {
        prefs[Keys.HUMBLE_COOKIE_ENC] = KeystoreCipher.encrypt(cookieHeader)
      }
      if (!userAgent.isNullOrBlank()) {
        prefs[Keys.HUMBLE_USER_AGENT] = userAgent
      }
    }
  }

  suspend fun clearHumbleSession() {
    context.syncDataStore.edit { prefs ->
      prefs.remove(Keys.HUMBLE_COOKIE_ENC)
      prefs.remove(Keys.HUMBLE_USER_AGENT)
    }
  }

  suspend fun setAutoSyncWifi(enabled: Boolean) {
    context.syncDataStore.edit { prefs ->
      prefs[Keys.AUTO_SYNC_WIFI] = enabled
    }
  }

  suspend fun recordSyncResult(source: String, message: String) {
    context.syncDataStore.edit { prefs ->
      prefs[Keys.LAST_SYNC_MS] = System.currentTimeMillis()
      prefs[Keys.LAST_SYNC_SOURCE] = source
      prefs[Keys.LAST_SYNC_MESSAGE] = message
    }
  }

  suspend fun recordHumbleSyncResult(message: String) {
    context.syncDataStore.edit { prefs ->
      prefs[Keys.HUMBLE_LAST_SYNC_MS] = System.currentTimeMillis()
      prefs[Keys.HUMBLE_LAST_SYNC_MESSAGE] = message
    }
  }
}
