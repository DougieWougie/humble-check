package me.dougals.humblecheck.data.sync

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import org.junit.Assert.assertEquals
import org.junit.Test

class HumbleSessionMigrationTest {
  @Test
  fun a_stored_cookie_becomes_a_signed_in_flag_and_is_deleted() {
    val prefs =
      mutablePreferencesOf(
        stringPreferencesKey("humble_cookie_enc") to "secret",
        stringPreferencesKey("humble_user_agent") to "agent",
      )

    migrateHumbleSession(prefs)

    assertEquals(mutablePreferencesOf(booleanPreferencesKey("humble_signed_in") to true).asMap(), prefs.asMap())
  }
}
