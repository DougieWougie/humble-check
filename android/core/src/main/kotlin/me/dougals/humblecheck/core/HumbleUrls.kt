package me.dougals.humblecheck.core

import java.net.URI

object HumbleUrls {
  private val HOSTS = setOf("humblebundle.com", "www.humblebundle.com")

  fun isHumbleUrl(url: String): Boolean {
    val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
    return uri.scheme.equals("https", ignoreCase = true) &&
      uri.userInfo == null &&
      uri.host?.lowercase() in HOSTS
  }
}
