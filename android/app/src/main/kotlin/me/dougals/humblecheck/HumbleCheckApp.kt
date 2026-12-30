package me.dougals.humblecheck

import android.app.Application
import kotlinx.coroutines.channels.Channel
import me.dougals.humblecheck.data.HumbleCheckRepository
import me.dougals.humblecheck.data.db.HumbleCheckDatabase
import me.dougals.humblecheck.data.sync.HumbleHttpClient
import me.dougals.humblecheck.data.sync.SyncPreferences

class HumbleCheckApp : Application() {
  val messages = Channel<UiMessage>(Channel.BUFFERED)

  lateinit var database: HumbleCheckDatabase
    private set
  lateinit var syncPreferences: SyncPreferences
    private set
  lateinit var repository: HumbleCheckRepository
    private set

  override fun onCreate() {
    super.onCreate()
    database = HumbleCheckDatabase.getInstance(this)
    syncPreferences = SyncPreferences(this)
    repository =
      HumbleCheckRepository(
        context = this,
        dao = database.dao(),
        syncPreferences = syncPreferences,
        httpClient = HumbleHttpClient(),
      )
  }
}
