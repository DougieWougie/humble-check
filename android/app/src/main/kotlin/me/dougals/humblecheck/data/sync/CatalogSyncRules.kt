package me.dougals.humblecheck.data.sync

import java.io.FileNotFoundException
import java.io.IOException

class CatalogHttpException(val code: Int) : IOException("HTTP $code downloading catalog from server")

enum class SyncSource { WEBDAV, FILE }

/** The source to refresh in the background: whichever was synced last, if still configured. */
internal fun autoSyncSource(lastSource: String?, hasWebDav: Boolean, hasFile: Boolean): SyncSource? =
  when {
    hasFile && lastSource?.startsWith("File") == true -> SyncSource.FILE
    hasWebDav -> SyncSource.WEBDAV
    hasFile -> SyncSource.FILE
    else -> null
  }

/** Whether retrying could help: network and server trouble, not bad credentials or bad data. */
internal fun isTransient(error: Throwable): Boolean =
  when (error) {
    is CatalogHttpException -> error.code >= 500 || error.code == 408 || error.code == 429
    is FileNotFoundException -> false
    else -> error is IOException
  }
