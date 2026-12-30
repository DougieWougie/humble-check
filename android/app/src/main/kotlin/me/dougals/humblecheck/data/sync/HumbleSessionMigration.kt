package me.dougals.humblecheck.data.sync

import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey

internal val HUMBLE_SIGNED_IN = booleanPreferencesKey("humble_signed_in")

// Written by earlier versions. The WebView holds the real session; the app never read these back.
private val OLD_COOKIE = stringPreferencesKey("humble_cookie_enc")
private val OLD_USER_AGENT = stringPreferencesKey("humble_user_agent")

internal fun migrateHumbleSession(prefs: MutablePreferences) {
  if (!prefs[OLD_COOKIE].isNullOrEmpty()) prefs[HUMBLE_SIGNED_IN] = true
  prefs.remove(OLD_COOKIE)
  prefs.remove(OLD_USER_AGENT)
}

internal object HumbleSessionMigration : DataMigration<Preferences> {
  override suspend fun shouldMigrate(currentData: Preferences): Boolean =
    OLD_COOKIE in currentData || OLD_USER_AGENT in currentData

  override suspend fun migrate(currentData: Preferences): Preferences =
    currentData.toMutablePreferences().also(::migrateHumbleSession).toPreferences()

  override suspend fun cleanUp() = Unit
}
