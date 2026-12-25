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
import kotlinx.coroutines.flow.first
import me.dougals.humblecheck.HumbleCheckApp

class CatalogSyncWorker(
  appContext: Context,
  params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

  override suspend fun doWork(): Result {
    val app = applicationContext as? HumbleCheckApp ?: return Result.failure()
    val settings = app.syncPreferences.settings.first()
    return try {
      when {
        settings.webDavUrl.isNotBlank() -> {
          app.repository.syncFromWebDav()
          Result.success()
        }
        !settings.safUri.isNullOrBlank() -> {
          app.repository.syncFromSavedSafFile()
          Result.success()
        }
        else -> Result.success()
      }
    } catch (_: Exception) {
      Result.retry()
    }
  }

  companion object {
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
