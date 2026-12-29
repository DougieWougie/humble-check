package me.dougals.humblecheck.ui.humble

import android.annotation.SuppressLint
import android.util.Log
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.util.Collections
import kotlinx.coroutines.launch
import me.dougals.humblecheck.HumbleCheckApp
import me.dougals.humblecheck.data.HumbleCheckRepository

private const val HUMBLE_ORIGIN = "https://www.humblebundle.com"
// /home/library redirects unauthenticated users to auth.humblebundle.com (Ory Kratos)
// and returns directly to /home/library once sign-in completes.
private const val HUMBLE_LIBRARY_URL = "https://www.humblebundle.com/home/library"

private val INSTALL_FETCH_HOOK_JS =
  """
  (function() {
    if (window.__hcHooked) return;
    window.__hcHooked = true;
    window.__hcCapturedPayloads = [];
    window.__hcLibraryAction = null;

    function snapshotHeaders(h) {
      const out = {};
      if (!h) return out;
      if (typeof h.forEach === "function") {
        h.forEach((v, k) => { out[k] = v; });
      } else if (Array.isArray(h)) {
        for (const pair of h) { if (pair && pair.length >= 2) out[pair[0]] = pair[1]; }
      } else if (typeof h === "object") {
        for (const [k, v] of Object.entries(h)) { out[k] = String(v); }
      }
      return out;
    }

    const origFetch = window.fetch;
    window.fetch = async function(...args) {
      let reqUrl = "";
      let reqInit = args[1] || null;
      try {
        reqUrl = typeof args[0] === "string" ? args[0] : (args[0] && args[0].url) || "";
        if (reqInit && reqInit.body instanceof FormData && reqUrl.includes("/home/library")) {
          const hdrs = snapshotHeaders(reqInit.headers);
          const entries = Array.from(reqInit.body.entries()).map(([k, v]) => [k, typeof v === "string" ? v : ""]);
          if (entries.some(([k]) => k.endsWith("page") || k.endsWith("limit"))) {
            window.__hcLibraryAction = {
              url: reqUrl,
              method: reqInit.method || "POST",
              headers: hdrs,
              entries
            };
          }
        }
      } catch (_) {}

      const resp = await origFetch.apply(this, args);
      try {
        const ct = (resp.headers && resp.headers.get("content-type")) || "";
        if (ct.includes("json") || ct.includes("text/x-component")) {
          const clone = resp.clone();
          clone.text().then(body => {
            if (body && body.length > 20 && body.length < 10000000) {
              window.__hcCapturedPayloads.push({ url: reqUrl, ct, body });
              if (window.__hcLibraryAction && reqUrl.includes("/home/library") && window.HumbleBridge && window.HumbleBridge.onLibraryReady) {
                window.HumbleBridge.onLibraryReady();
              }
            }
          }).catch(() => {});
        }
      } catch (_) {}
      return resp;
    };
  })();
  """
    .trimIndent()

private val SYNC_LIBRARY_JS =
  """
  (async function() {
    const EBOOK_PLATS = new Set(["ebook","epub","pdf","mobi","prc","azw","azw3","cbz","cbr","djvu","kobo","kindle"]);
    const NON_EBOOK_PLATS = new Set(["audio","audiobook","video","music","windows","mac","linux","android","asmjs","ios","steam","epic","gog","origin","uplay","battlenet","unitywasm","comedy","image"]);
    const NON_EBOOK_KEY_SUFFIX = /_(android|soundtrack|audio|mp3|flac|wav|windows|win|mac|osx|linux|video|software|steam|ost|apk|game)$/i;
    const EBOOK_FORMAT_RE = /\b(ebook|epub|pdf|mobi|prc|azw3?|cbz|cbr|djvu|kindle|kobo)\b/i;
    const SPECIFIC_FORMAT_RE = /\b(epub|pdf|mobi|azw3|azw|prc|cbz|cbr|djvu)\b/gi;
    const EBOOK_EXT_RE = /\.(epub|pdf|mobi|prc|azw3?|cbz|cbr|djvu)(\b|\?|#|${'$'})/i;
    const FORMAT_ORDER = ["EPUB","PDF","MOBI","AZW3","AZW","PRC","CBZ","CBR","DJVU"];

    function addFormatsFromText(text, formatSet) {
      if (!text) return;
      const s = String(text);
      const extMatch = s.match(new RegExp(EBOOK_EXT_RE.source, "gi"));
      if (extMatch) {
        for (const m of extMatch) {
          const clean = m.replace(/^\./, "").replace(/[^a-z0-9].*$/i, "").toUpperCase();
          if (FORMAT_ORDER.includes(clean)) formatSet.add(clean);
        }
      }
      const tokMatches = s.match(SPECIFIC_FORMAT_RE);
      if (tokMatches) {
        for (const m of tokMatches) {
          formatSet.add(m.toUpperCase());
        }
      }
    }

    function sortFormats(formatSet) {
      return Array.from(formatSet).sort((a, b) => {
        const ia = FORMAT_ORDER.indexOf(a);
        const ib = FORMAT_ORDER.indexOf(b);
        return (ia < 0 ? 999 : ia) - (ib < 0 ? 999 : ib);
      });
    }

    function cleanRscValue(v) {
      if (typeof v !== "string") return null;
      const s = v.trim();
      if (!s) return null;
      if (s.startsWith("${'$'}D")) return s.slice(2);
      if (s.startsWith("${'$'}")) return null;
      return s;
    }

    // Parse Next.js RSC flight payload ("<hexId>:<json>") and resolve "$<hexId>" references
    function parseRscPayload(text) {
      const byId = Object.create(null);
      const roots = [];
      for (const line of text.split("\n")) {
        const idx = line.indexOf(":");
        if (idx <= 0) continue;
        const id = line.slice(0, idx).trim();
        const rest = line.slice(idx + 1).trim();
        if (!rest) continue;
        if (rest.startsWith("{") || rest.startsWith("[")) {
          try {
            const parsed = JSON.parse(rest);
            byId[id] = parsed;
            roots.push(parsed);
          } catch (_) {}
        }
      }
      const memo = new Map();
      function resolve(val, depth) {
        if (depth > 18 || val === null || val === undefined) return val;
        if (typeof val === "string") {
          if (val.startsWith("$") && val.length > 1) {
            const refId = val.slice(1);
            if (Object.prototype.hasOwnProperty.call(byId, refId)) {
              if (memo.has(refId)) return memo.get(refId);
              const res = resolve(byId[refId], depth + 1);
              memo.set(refId, res);
              return res;
            }
          }
          return val;
        }
        if (Array.isArray(val)) {
          return val.map(v => resolve(v, depth + 1));
        }
        if (typeof val === "object") {
          const out = {};
          for (const [k, v] of Object.entries(val)) {
            out[k] = resolve(v, depth + 1);
          }
          return out;
        }
        return val;
      }
      // Prefer the chunk that contains `results` & `pagination`
      for (const r of roots) {
        if (r && typeof r === "object" && Array.isArray(r.results)) {
          return [resolve(r, 0)];
        }
      }
      return roots.map(r => resolve(r, 0));
    }

    function flattenDownloads(obj) {
      const out = [];
      const top = Array.isArray(obj.downloads) ? obj.downloads
                : (obj.entitlements && Array.isArray(obj.entitlements.downloads)) ? obj.entitlements.downloads
                : [];
      for (const entry of top) {
        if (!entry || typeof entry !== "object") continue;
        if (Array.isArray(entry.downloads) && entry.downloads.length > 0) {
          for (const nested of entry.downloads) {
            if (nested && typeof nested === "object") out.push(nested);
          }
        } else {
          out.push(entry);
        }
      }
      return out;
    }

    function collectItemPlatforms(obj) {
      const plats = new Set();
      if (Array.isArray(obj.platforms)) {
        for (const p of obj.platforms) {
          const sp = String(p || "").toLowerCase().trim();
          if (sp) plats.add(sp);
        }
      }
      for (const dl of flattenDownloads(obj)) {
        const dp = String(dl.platform || dl.platformName || dl.operatingSystem || "").toLowerCase().trim();
        if (dp) plats.add(dp);
      }
      return Array.from(plats);
    }

    function findEbookDownloadInfo(obj) {
      if (!obj || typeof obj !== "object") return null;
      const dls = flattenDownloads(obj);
      const bundleLabel = (cleanRscValue(obj.subTitle) || cleanRscValue(obj.collection) || "").toLowerCase();
      let matched = false;
      let firstKey = null;
      let firstDate = null;
      const formatSet = new Set();

      for (const dl of dls) {
        const dp = String(dl.platform || dl.platformName || dl.operatingSystem || "").toLowerCase().trim();
        const dlKey = cleanRscValue(dl.key) || cleanRscValue(dl.downloadIdentifier);
        const dlDate = cleanRscValue(dl.createdAt) || cleanRscValue(dl.updatedAt);
        if (dlKey && NON_EBOOK_KEY_SUFFIX.test(dlKey)) continue;
        if (dp && NON_EBOOK_PLATS.has(dp)) continue;

        let dlMatched = false;
        if (EBOOK_PLATS.has(dp) || EBOOK_FORMAT_RE.test(dp)) {
          dlMatched = true;
          addFormatsFromText(dp, formatSet);
        }

        const structs = dl.downloadStruct || dl.download_struct || dl.files || dl.formats || [];
        if (Array.isArray(structs)) {
          for (const s of structs) {
            if (!s || typeof s !== "object") continue;
            const nm = String(s.name || s.format || s.fileType || s.extension || "");
            if (EBOOK_FORMAT_RE.test(nm)) {
              dlMatched = true;
              addFormatsFromText(nm, formatSet);
            }
            const fileCandidate = String(s.filename || (typeof s.url === "string" ? s.url : (s.url && s.url.web)) || "");
            if (EBOOK_EXT_RE.test(fileCandidate)) {
              dlMatched = true;
              addFormatsFromText(fileCandidate, formatSet);
            }
          }
        }
        // Check signedUrls filenames/extensions if present
        if (dl.signedUrls && typeof dl.signedUrls === "object") {
          for (const u of Object.values(dl.signedUrls)) {
            const su = String(u || "");
            if (EBOOK_EXT_RE.test(su)) {
              dlMatched = true;
              addFormatsFromText(su, formatSet);
            }
          }
        }
        // Fallback when list view omits downloadStruct: accept generic/other items explicitly from a Book/Ebook/Comic/Manga bundle
        if (
          !dlMatched &&
          (!dp || dp === "other" || dp === "drm-free") &&
          (bundleLabel.includes("book bundle") || bundleLabel.includes("ebook") || bundleLabel.includes("comic") || bundleLabel.includes("manga"))
        ) {
          dlMatched = true;
        }
        if (dlMatched) {
          matched = true;
          if (!firstKey && dlKey) firstKey = dlKey;
          if (!firstDate && dlDate) firstDate = dlDate;
        }
      }
      // Fallback / enrichment: check top-level obj.platforms array
      if (Array.isArray(obj.platforms)) {
        for (const p of obj.platforms) {
          const sp = String(p || "");
          if (EBOOK_FORMAT_RE.test(sp)) {
            matched = true;
            addFormatsFromText(sp, formatSet);
          }
        }
      }
      if (!matched) return null;
      return {
        key: firstKey || cleanRscValue(obj.contentId) || cleanRscValue(obj.id),
        date: firstDate || cleanRscValue(obj.releaseDate) || cleanRscValue(obj.created),
        formats: sortFormats(formatSet),
      };
    }

    function recordSkipped(stats, title, item) {
      stats.skipped++;
      const plats = item ? collectItemPlatforms(item) : [];
      for (const p of plats) {
        stats.skippedPlatforms[p] = (stats.skippedPlatforms[p] || 0) + 1;
      }
      if (stats.sampleSkipped.length < 5) {
        stats.sampleSkipped.push({
          title: title || null,
          platforms: plats,
          bundleName: item ? (cleanRscValue(item.subTitle) || cleanRscValue(item.collection) || null) : null
        });
      }
    }

    function extractFromLibraryResponse(parsedRoots, out, seen, stats) {
      const stack = [...parsedRoots];
      const visited = new Set();
      while (stack.length) {
        const cur = stack.pop();
        if (!cur || typeof cur !== "object" || visited.has(cur)) continue;
        visited.add(cur);
        if (Array.isArray(cur)) {
          for (const v of cur) stack.push(v);
          continue;
        }
        if (cur.pagination && typeof cur.pagination === "object") {
          for (const pk of ["page", "totalPages", "totalDocs", "totalCount", "hasNextPage"]) {
            if (cur.pagination[pk] !== undefined && cur.pagination[pk] !== null) {
              stats.pagination[pk] = cur.pagination[pk];
            }
          }
        }
        if (Array.isArray(cur.results)) {
          for (const item of cur.results) {
            if (!item || typeof item !== "object") continue;
            const title = cleanRscValue(item.title) || cleanRscValue(item.human_name);
            if (!title || title.toLowerCase() === "no content") {
              recordSkipped(stats, title, item);
              continue;
            }
            // Strictly require ebook download evidence -- skip games, mobile APKs, soundtracks, software
            const ebookInfo = findEbookDownloadInfo(item);
            if (ebookInfo) {
              const key = ebookInfo.key || cleanRscValue(item.contentId) || cleanRscValue(item.id) || title;
              if (key === "less_than_initial" || NON_EBOOK_KEY_SUFFIX.test(key)) {
                recordSkipped(stats, title, item);
                continue;
              }
              const dedupe = title.toLowerCase() + "|" + key;
              const existingIdx = seen.get(dedupe);
              if (existingIdx === undefined) {
                seen.set(dedupe, out.length);
                const bundleName = cleanRscValue(item.subTitle) || cleanRscValue(item.collection) || null;
                const author = cleanRscValue(item.developer) || cleanRscValue(item.publisher) || (item.payee && cleanRscValue(item.payee.human_name)) || null;
                const pubDate = ebookInfo.date || cleanRscValue(item.releaseDate) || cleanRscValue(item.created) || null;
                out.push({ title, machineName: key, author, pubDate, bundleName, formats: ebookInfo.formats || [] });
              } else if (ebookInfo.formats && ebookInfo.formats.length > 0) {
                const merged = new Set([...(out[existingIdx].formats || []), ...ebookInfo.formats]);
                out[existingIdx].formats = sortFormats(merged);
              }
            } else {
              recordSkipped(stats, title, item);
            }
          }
          continue;
        }
        for (const v of Object.values(cur)) {
          if (v && typeof v === "object") stack.push(v);
        }
      }
    }

    function getActionLimit(action) {
      let limitVal = 50;
      if (!action) return limitVal;
      for (const [k, v] of action.entries) {
        if (k.endsWith("limit")) {
          const parsed = parseInt(v, 10);
          if (!isNaN(parsed) && parsed > 0) limitVal = parsed;
        }
      }
      return limitVal;
    }

    function computeTotalPages(pagination, limitVal) {
      const explicit = parseInt(pagination.totalPages || "", 10);
      if (!isNaN(explicit) && explicit > 0) return explicit;
      const totalDocs = parseInt(pagination.totalDocs || pagination.totalCount || "", 10);
      if (!isNaN(totalDocs) && totalDocs > 0 && limitVal > 0) {
        return Math.ceil(totalDocs / limitVal);
      }
      return null;
    }

    async function callLibraryAction(action, pageNum, platformFilter) {
      const fd = new FormData();
      let prefix = "";
      let limitVal = 50;
      let origPage = null;
      let origCursor = null;
      for (const [k, v] of action.entries) {
        if (k.endsWith("page")) {
          prefix = k.slice(0, k.length - 4);
          const p = parseInt(v, 10);
          if (!isNaN(p)) origPage = p;
        }
        if (k.endsWith("limit")) {
          const parsed = parseInt(v, 10);
          if (!isNaN(parsed) && parsed > 0) limitVal = parsed;
        }
        if (k.endsWith("cursor")) {
          const c = parseInt(v, 10);
          if (!isNaN(c)) origCursor = c;
        }
      }
      const oneIndexedCursor = origCursor !== null && origPage !== null && origPage > 0 && origCursor === limitVal * origPage;
      for (const [k, v] of action.entries) {
        // Always strip existing platform[] filters so unfiltered calls truly fetch all platforms
        if (k === prefix + "platform[]") continue;
        if (k === prefix + "page") {
          fd.append(k, String(pageNum));
        } else if (k === prefix + "cursor") {
          const nextCursor = oneIndexedCursor ? (limitVal * pageNum) : (limitVal * (pageNum - 1));
          fd.append(k, String(nextCursor));
        } else if (k === prefix + "requestId") {
          fd.append(k, String(2000 + pageNum));
        } else {
          fd.append(k, v);
        }
      }
      if (platformFilter) {
        fd.append(prefix + "platform[]", platformFilter);
      }
      const headers = {};
      for (const [k, v] of Object.entries(action.headers || {})) {
        if (k.toLowerCase() !== "content-type") headers[k] = v;
      }
      const resp = await fetch(action.url || "/home/library", {
        method: action.method || "POST",
        credentials: "include",
        headers,
        body: fd
      });
      if (!resp.ok) return null;
      const body = await resp.text();
      const ct = (resp.headers && resp.headers.get("content-type")) || "";
      return ct.includes("json") ? [JSON.parse(body)] : parseRscPayload(body);
    }

    try {
      HumbleBridge.onProgress("Checking Humble session...");
      const statusResp = await fetch("/api/auth/session-status", { credentials: "include" }).catch(() => null);
      if (statusResp && statusResp.ok) {
        const st = await statusResp.json().catch(() => null);
        if (st && st.authenticated === false) {
          HumbleBridge.onError("Not signed in yet — finish logging in first, then tap Sync Now.");
          return;
        }
      }

      const books = [];
      const seen = new Map();
      const stats = { skipped: 0, skippedPlatforms: {}, pagination: {}, sampleSkipped: [] };
      const action = window.__hcLibraryAction;
      const limitVal = getActionLimit(action);
      let mode = "captured_only";
      let scannedPages = 1;

      // 1. Extract captured unfiltered /home/library payloads first to read pagination metadata
      if (Array.isArray(window.__hcCapturedPayloads)) {
        for (const cap of window.__hcCapturedPayloads) {
          if (cap.url && cap.url.includes("/home/library")) {
            const roots = cap.ct && cap.ct.includes("json") ? [JSON.parse(cap.body)] : parseRscPayload(cap.body);
            extractFromLibraryResponse(roots, books, seen, stats);
          }
        }
      }
      const unfilteredTotalPages = computeTotalPages(stats.pagination, limitVal);

      if (action && (unfilteredTotalPages === null || unfilteredTotalPages <= 40)) {
        // 2a. Exhaustive unfiltered scan so no format (ebook/epub/pdf/mobi/prc/cbz/cbr/other) is missed
        mode = "unfiltered_scan";
        let page = 1;
        let maxPages = unfilteredTotalPages || 1;
        let sawKnownTotal = unfilteredTotalPages !== null;
        while (page <= Math.min(maxPages, 100)) {
          HumbleBridge.onProgress(
            "Scanning library page " + page + (sawKnownTotal ? " / " + maxPages : "") + " (" + books.length + " ebooks found)..."
          );
          stats.pagination = {};
          const pageRoots = await callLibraryAction(action, page, null).catch(() => null);
          if (!pageRoots) break;
          extractFromLibraryResponse(pageRoots, books, seen, stats);
          const discoveredTotal = computeTotalPages(stats.pagination, limitVal);
          if (discoveredTotal !== null && discoveredTotal > maxPages) {
            maxPages = discoveredTotal;
            sawKnownTotal = true;
          }
          if (stats.pagination.hasNextPage === true && page >= maxPages && page < 100) {
            maxPages = page + 1;
          }
          page++;
        }
        scannedPages = Math.max(page - 1, 1);
      } else if (action) {
        // 2b. Large library (>40 pages): iterate through all ebook platform filters
        mode = "platform_filters";
        const filters = ["ebook", "epub", "pdf", "mobi", "cbz", "cbr"];
        let totalFetchedPages = 0;
        for (const pf of filters) {
          stats.pagination = {};
          const beforeCount = books.length;
          HumbleBridge.onProgress("Querying Humble " + pf + " items (page 1)...");
          const firstPage = await callLibraryAction(action, 1, pf).catch(() => null);
          if (!firstPage) continue;
          totalFetchedPages++;
          extractFromLibraryResponse(firstPage, books, seen, stats);
          const filterTotalPages = computeTotalPages(stats.pagination, limitVal) || 1;
          const yielded = books.length > beforeCount;
          const narrowed = filterTotalPages < unfilteredTotalPages;
          if (yielded && narrowed && filterTotalPages > 1) {
            const capPages = Math.min(filterTotalPages, 100);
            for (let p = 2; p <= capPages; p++) {
              HumbleBridge.onProgress(
                "Syncing " + pf + " page " + p + " / " + capPages + " (" + books.length + " ebooks found)..."
              );
              const nextPage = await callLibraryAction(action, p, pf).catch(() => null);
              if (!nextPage) break;
              totalFetchedPages++;
              extractFromLibraryResponse(nextPage, books, seen, stats);
            }
          }
        }
        scannedPages = Math.max(totalFetchedPages, 1);
      }

      HumbleBridge.onLog(JSON.stringify({
        mode,
        unfilteredTotalPages,
        scannedPages,
        booksFound: books.length,
        skipped: stats.skipped,
        skippedPlatforms: stats.skippedPlatforms,
        sampleSkipped: stats.sampleSkipped,
        hasAction: !!action
      }));

      if (books.length > 0) {
        HumbleBridge.onBatch(JSON.stringify({
          extractedBooks: books,
          ordersScanned: scannedPages,
          skippedNonEbooks: stats.skipped
        }));
        HumbleBridge.onComplete();
        return;
      }

      HumbleBridge.onError(
        "No ebooks found in your Humble library. Debug: " + JSON.stringify({
          mode,
          hasAction: !!action,
          unfilteredTotalPages,
          skipped: stats.skipped,
          skippedPlatforms: stats.skippedPlatforms,
          sampleSkipped: stats.sampleSkipped
        })
      );
    } catch (e) {
      HumbleBridge.onError(String(e));
    }
  })();
  """
    .trimIndent()

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun HumbleLoginScreen(
  autoSync: Boolean = false,
  onBack: () -> Unit,
  onSynced: (HumbleCheckRepository.HumbleSyncSummary) -> Unit,
) {
  val context = LocalContext.current
  val app = context.applicationContext as HumbleCheckApp
  val scope = rememberCoroutineScope()

  var webViewRef by remember { mutableStateOf<WebView?>(null) }
  var cachedUserAgent by remember { mutableStateOf<String?>(null) }
  var pageLoading by remember { mutableStateOf(true) }
  var onLibraryPage by remember { mutableStateOf(false) }
  var isSyncing by remember { mutableStateOf(false) }
  var autoSyncStarted by remember { mutableStateOf(false) }
  var syncProgress by remember { mutableStateOf<String?>(null) }
  var syncError by remember { mutableStateOf<String?>(null) }

  val batchesBuffer = remember { Collections.synchronizedList(mutableListOf<String>()) }

  fun triggerSync(wv: WebView?) {
    if (wv == null || isSyncing) return
    batchesBuffer.clear()
    isSyncing = true
    syncError = null
    syncProgress = "Starting Humble library sync..."
    wv.evaluateJavascript(SYNC_LIBRARY_JS, null)
  }

  val bridge = remember {
    object {
      @JavascriptInterface
      fun onProgress(message: String) {
        scope.launch { syncProgress = message }
      }

      @JavascriptInterface
      fun onBatch(batchJson: String) {
        batchesBuffer.add(batchJson)
      }

      @JavascriptInterface
      fun onComplete() {
        val snapshot = synchronized(batchesBuffer) { batchesBuffer.toList() }
        val cookieHeader = CookieManager.getInstance().getCookie(HUMBLE_ORIGIN)
        val ua = cachedUserAgent
        scope.launch {
          syncProgress = "Saving ebooks to offline library..."
          runCatching {
              app.repository.saveHumbleSyncFromBatches(
                orderBatchesJson = snapshot,
                cookieHeader = cookieHeader,
                userAgent = ua,
              )
            }
            .onSuccess { summary ->
              isSyncing = false
              onSynced(summary)
            }
            .onFailure { err ->
              isSyncing = false
              syncProgress = null
              syncError = err.message ?: "Failed to save Humble library."
            }
        }
      }

      @JavascriptInterface
      fun onLibraryReady() {
        if (!autoSync) return
        scope.launch {
          if (!autoSyncStarted && !isSyncing && webViewRef != null) {
            autoSyncStarted = true
            triggerSync(webViewRef)
          }
        }
      }

      @JavascriptInterface
      fun onLog(message: String) {
        Log.d("HumbleSync", message)
      }

      @JavascriptInterface
      fun onError(message: String) {
        scope.launch {
          isSyncing = false
          syncProgress = null
          syncError = message
        }
      }
    }
  }

  DisposableEffect(Unit) {
    onDispose {
      webViewRef?.apply {
        removeJavascriptInterface("HumbleBridge")
        stopLoading()
        destroy()
      }
      webViewRef = null
    }
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text(if (autoSync) "Syncing Humble" else "Sign in to Humble") },
        navigationIcon = {
          IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
          }
        },
        actions = {
          if (onLibraryPage && !isSyncing) {
            TextButton(onClick = { triggerSync(webViewRef) }) {
              Icon(Icons.Filled.Sync, contentDescription = null)
              Text(" Sync Now")
            }
          }
        },
      )
    }
  ) { padding ->
    Box(modifier = Modifier.fillMaxSize().padding(padding)) {
      Column(modifier = Modifier.fillMaxSize()) {
        if (pageLoading && !isSyncing) {
          LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        if (onLibraryPage && syncError == null && !isSyncing) {
          Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
          ) {
            Column(modifier = Modifier.padding(12.dp)) {
              Text(
                text = "Once your Humble library finishes loading below, tap Sync Now to import all of your Humble ebooks.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
              )
            }
          }
        }

        if (syncError != null) {
          Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            modifier = Modifier.fillMaxWidth().padding(12.dp),
          ) {
            Column(modifier = Modifier.padding(12.dp)) {
              Text(
                text = syncError.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
              )
              Spacer(Modifier.height(6.dp))
              Button(onClick = { triggerSync(webViewRef) }) {
                Text("Retry Sync")
              }
            }
          }
        }

        AndroidView(
          modifier = Modifier.fillMaxWidth().weight(1f),
          factory = { ctx ->
            WebView(ctx).apply {
              CookieManager.getInstance().setAcceptCookie(true)
              CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
              settings.javaScriptEnabled = true
              settings.domStorageEnabled = true
              cachedUserAgent = settings.userAgentString
              addJavascriptInterface(bridge, "HumbleBridge")
              webChromeClient = WebChromeClient()
              webViewClient =
                object : WebViewClient() {
                  override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?,
                  ): Boolean = false

                  override fun onPageStarted(
                    view: WebView?,
                    url: String?,
                    favicon: android.graphics.Bitmap?,
                  ) {
                    pageLoading = true
                    view?.evaluateJavascript(INSTALL_FETCH_HOOK_JS, null)
                  }

                  override fun onPageFinished(view: WebView?, url: String?) {
                    pageLoading = false
                    val currentUrl = url.orEmpty()
                    view?.evaluateJavascript(INSTALL_FETCH_HOOK_JS, null)
                    onLibraryPage =
                      currentUrl.startsWith(HUMBLE_ORIGIN) &&
                        !currentUrl.contains("auth.humblebundle.com")
                  }
                }
              loadUrl(HUMBLE_LIBRARY_URL)
              webViewRef = this
            }
          },
        )
      }

      if (isSyncing) {
        Surface(
          color = MaterialTheme.colorScheme.scrim.copy(alpha = 0.6f),
          modifier = Modifier.fillMaxSize(),
        ) {
          Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize().padding(24.dp)) {
            Card(modifier = Modifier.fillMaxWidth()) {
              Column(
                modifier = Modifier.fillMaxWidth().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
              ) {
                CircularProgressIndicator()
                Text(
                  text = "Syncing Humble Ebooks",
                  style = MaterialTheme.typography.titleMedium,
                )
                Text(
                  text = syncProgress ?: "Reading your Humble purchases...",
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
          }
        }
      }
    }
  }
}
