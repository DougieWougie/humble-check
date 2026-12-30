package me.dougals.humblecheck.data.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.first
import me.dougals.humblecheck.HumbleCheckApp

class CatalogSyncWorker(
  appContext: Context,
  params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

  override suspend fun doWork(): Result {
    val app = applicationContext as? HumbleCheckApp ?: return Result.failure()
    val settings = app.syncPreferences.settings.first()
    val source =
      autoSyncSource(
        settings.lastSyncSource,
        hasWebDav = settings.webDavUrl.isNotBlank(),
        hasFile = !settings.safUri.isNullOrBlank(),
      ) ?: return Result.success()
    return try {
      when (source) {
        SyncSource.WEBDAV -> app.repository.syncFromWebDav()
        SyncSource.FILE -> app.repository.syncFromSavedSafFile()
      }
      Result.success()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      // Keep the last source, so the next run picks the same one.
      app.syncPreferences.recordSyncResult(
        source = settings.lastSyncSource.orEmpty(),
        message = "Auto-sync failed: ${e.message ?: e.javaClass.simpleName}",
      )
      if (isTransient(e) && runAttemptCount < MAX_RETRIES) Result.retry() else Result.failure()
    }
  }

  companion object {
    private const val MAX_RETRIES = 3
    private const val WORK_NAME = "humblecheck_periodic_catalog_sync"

    fun schedule(context: Context, enabled: Boolean) {
      val wm = WorkManager.getInstance(context)
      if (!enabled) {
        wm.cancelUniqueWork(WORK_NAME)
        return
      }
      val constraints =
        Constraints.Builder()
          .setRequiredNetworkType(NetworkType.UNMETERED)
          .build()
      val request =
        PeriodicWorkRequestBuilder<CatalogSyncWorker>(24, TimeUnit.HOURS)
          .setConstraints(constraints)
          .build()
      wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }
  }
}
