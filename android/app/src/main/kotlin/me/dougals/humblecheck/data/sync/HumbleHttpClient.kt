package me.dougals.humblecheck.data.sync

import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

class HumbleAuthException(message: String) : IOException(message)

class HumbleHttpClient {
  private val client: OkHttpClient =
    OkHttpClient.Builder()
      .connectTimeout(20, TimeUnit.SECONDS)
      .readTimeout(30, TimeUnit.SECONDS)
      .followRedirects(true)
      .build()

  suspend fun fetchHumbleBundleHtml(url: String): String =
    withContext(Dispatchers.IO) {
      val request =
        Request.Builder()
          .url(url.trim())
          .header("User-Agent", FIREFOX_UA)
          .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
          .build()
      client.newCall(request).execute().use { response ->
        if (!response.isSuccessful) {
          throw IOException("HTTP ${response.code} fetching bundle page")
        }
        response.body?.string() ?: throw IOException("Empty response body from Humble Bundle")
      }
    }

  suspend fun fetchHumbleUserOrderList(cookieHeader: String, userAgent: String? = null): String =
    withContext(Dispatchers.IO) {
      val request =
        Request.Builder()
          .url("https://www.humblebundle.com/api/v1/user/order")
          .header("Cookie", cookieHeader)
          .header("User-Agent", userAgent?.takeIf { it.isNotBlank() } ?: FIREFOX_UA)
          .header("Accept", "application/json")
          .header("X-Requested-With", "XMLHttpRequest")
          .build()
      client.newCall(request).execute().use { response ->
        when (response.code) {
          401, 403 ->
            throw HumbleAuthException(
              "Humble session expired or blocked (HTTP ${response.code}). Sign in again via WebView to refresh."
            )
          in 200..299 ->
            response.body?.string() ?: throw IOException("Empty order list response from Humble")
          else -> throw IOException("HTTP ${response.code} fetching Humble order list")
        }
      }
    }

  suspend fun fetchHumbleOrdersBatch(
    gamekeys: List<String>,
    cookieHeader: String,
    userAgent: String? = null,
  ): String =
    withContext(Dispatchers.IO) {
      val urlBuilder =
        "https://www.humblebundle.com/api/v1/orders"
          .toHttpUrl()
          .newBuilder()
          .addQueryParameter("all_tpkds", "true")
      for (gk in gamekeys) {
        urlBuilder.addQueryParameter("gamekeys", gk)
      }
      val request =
        Request.Builder()
          .url(urlBuilder.build())
          .header("Cookie", cookieHeader)
          .header("User-Agent", userAgent?.takeIf { it.isNotBlank() } ?: FIREFOX_UA)
          .header("Accept", "application/json")
          .header("X-Requested-With", "XMLHttpRequest")
          .build()
      client.newCall(request).execute().use { response ->
        when (response.code) {
          401, 403 ->
            throw HumbleAuthException(
              "Humble session expired or blocked (HTTP ${response.code}). Sign in again via WebView to refresh."
            )
          in 200..299 ->
            response.body?.string() ?: throw IOException("Empty orders batch response from Humble")
          else -> throw IOException("HTTP ${response.code} fetching Humble order details")
        }
      }
    }

  suspend fun <T> downloadCatalog(
    url: String,
    username: String,
    password: String,
    consumer: (InputStream) -> T,
  ): T =
    withContext(Dispatchers.IO) {
      val builder = Request.Builder().url(url.trim()).header("User-Agent", "HumbleCheck-Android/1.0")
      if (username.isNotBlank() || password.isNotBlank()) {
        builder.header("Authorization", Credentials.basic(username, password, Charsets.UTF_8))
      }
      client.newCall(builder.build()).execute().use { response ->
        if (!response.isSuccessful) {
          throw IOException("HTTP ${response.code} downloading catalog from server")
        }
        val body = response.body ?: throw IOException("Empty catalog response")
        consumer(body.byteStream())
      }
    }

  companion object {
    private const val FIREFOX_UA =
      "Mozilla/5.0 (X11; Linux x86_64; rv:129.0) Gecko/20100101 Firefox/129.0"
  }
}
