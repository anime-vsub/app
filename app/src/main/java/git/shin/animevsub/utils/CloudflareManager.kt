package git.shin.animevsub.utils

import android.os.Handler
import android.util.Base64
import android.os.Looper
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import git.shin.animevsub.data.remote.api_hidden.RustCore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

@Singleton
class CloudflareManager @Inject constructor(
  @param:dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context
) {
  companion object {
    const val DEFAULT_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/146.0.0.0 Safari/537.36"

    /** Decrypted-playlist cache lifetime: 60 days. */
    const val PLAYLIST_CACHE_TTL_MS: Long = 60L * 24 * 60 * 60 * 1000

    private const val PREFS_NAME = "avs_cf_session"
    private const val KEY_UA = "user_agent"
    private const val KEY_CLIENT_ENV = "client_env"

    @Volatile
    private var instance: CloudflareManager? = null

    fun getCurrentUserAgent(): String = instance?.currentUserAgent() ?: DEFAULT_USER_AGENT
  }

  private val _bypassUrl = MutableStateFlow<String?>(null)
  val bypassUrl = _bypassUrl.asStateFlow()

  private var _userAgent = MutableStateFlow<String?>(null)
  val userAgent = _userAgent.asStateFlow()

  @Volatile
  private var clientEnvCache: String? = null

  init {
    instance = this
    // Restore the persisted platform user agent so an existing
    // cf_clearance cookie stays valid across process restarts.
    // Clearance cookies are bound to the user agent (and IP) they
    // were issued to, so losing the agent in memory would force
    // a fresh interactive bypass on the next capture.
    runCatching {
      val saved = context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
        .getString(KEY_UA, null)
      if (!saved.isNullOrBlank()) _userAgent.value = saved
    }
  }

  /**
   * Build a self-contained evaluateJavascript wrapper that runs the shared
   * capture agent against the rendered player frame (same-origin iframe if
   * present, otherwise the top document), initializes it with the shared
   * profile, and returns the result of [call].
   */
  private fun buildAgentCallScript(call: String, useIframe: Boolean = false): String? {
    val profile = RustCore.captureProfile() ?: return null
    val agent = RustCore.captureAgentScript() ?: return null
    // Register the shared agent factory in the top-level document once.
    // For live capture the provider globals and fetch session live in
    // the rendered player iframe; create the same agent against that
    // window and dispatch the action there. Keeping the factory in the
    // top document avoids eval and page CSP restrictions inside the
    // player frame.
    val target = if (useIframe) {
      "var w=window;" +
        "try{var __fr=document.querySelector('iframe');" +
        "if(__fr&&__fr.contentWindow){w=__fr.contentWindow;" +
        "if(!w.__avsPageAgent&&typeof window.__avsCreatePageAgent==='function'){window.__avsCreatePageAgent(w);}" +
        "if(!w.__avsPageAgent&&w.__avsPageAgentInstance){w.__avsPageAgent=w.__avsPageAgentInstance;}}}catch(e){}"
    } else {
      "var w=window;"
    }
    return "(function(){" +
      "try{if(!window.__avsCreatePageAgent){$agent}}catch(e){return JSON.stringify({__error:String(e)});}" +
      target +
      "try{w.__avsProfile=$profile;" +
      "if(w.__avsPageAgent&&w.__avsPageAgent.init)w.__avsPageAgent.init({profile:w.__avsProfile});}" +
      "catch(e){return JSON.stringify({__error:String(e)});}" +
      "try{$call}catch(e){return JSON.stringify({__error:String(e)});}})()"
  }

  private suspend fun evalWebView(webView: WebView, script: String, timeoutMs: Long = 2500): String? = withTimeoutOrNull(timeoutMs) {
    suspendCancellableCoroutine<String?> { continuation ->
      try {
        webView.evaluateJavascript(script) { raw ->
          if (continuation.isActive) continuation.resume(unquoteJson(raw))
        }
      } catch (e: Exception) {
        if (continuation.isActive) continuation.resume(null)
      }
    }
  }

  private val mutex = Mutex()
  private var currentDeferred: CompletableDeferred<Boolean>? = null

  suspend fun startBypass(url: String): Boolean {
    // Try headless first
    if (tryHeadlessBypass(url)) {
      return true
    }

    // Fallback to dialog if headless fails
    val deferred = mutex.withLock {
      if (_bypassUrl.value != null) {
        currentDeferred
      } else {
        val newDeferred = CompletableDeferred<Boolean>()
        currentDeferred = newDeferred
        _bypassUrl.value = url
        newDeferred
      }
    } ?: return false

    return try {
      deferred.await()
    } finally {
      // Always release shared bypass state, including cancellation/timeouts,
      // otherwise later requests await a deferred that nobody will complete.
      withContext(NonCancellable) {
        mutex.withLock {
          if (currentDeferred == deferred) {
            if (!deferred.isCompleted) deferred.complete(false)
            _bypassUrl.value = null
            currentDeferred = null
          }
        }
      }
    }
  }

  private suspend fun tryHeadlessBypass(url: String): Boolean = withContext(Dispatchers.Main) {
    val checkJs = buildAgentCallScript(
      "var __r=w.__avsPageAgent.probeMarkers({profile:w.__avsProfile}); " +
        "return Boolean(__r&&__r.challenge);"
    ) ?: return@withContext false
    val deferred = CompletableDeferred<Boolean>()
    val handler = Handler(Looper.getMainLooper())

    // Player mới có lớp chống DevTools: WebView debuggable (mặc định
    // ở debug build) khiến init.js đánh dấu phiên bất hợp lệ và
    // seg-key từ chối. Tắt debugging cho mọi WebView headless.
    WebView.setWebContentsDebuggingEnabled(false)
    val webView = WebView(context).apply {
      settings.javaScriptEnabled = true
      settings.domStorageEnabled = true
      settings.userAgentString = currentUserAgent()
      // updateUserAgent(settings.userAgentString)

      webViewClient = object : WebViewClient() {
        private var checkJob: Runnable? = null

        override fun onPageFinished(view: WebView?, url: String?) {
          super.onPageFinished(view, url)
          scheduleCheck(view)
        }

        private fun scheduleCheck(view: WebView?) {
          checkJob?.let { handler.removeCallbacks(it) }
          val runnable = object : Runnable {
            override fun run() {
              // Shared profile markers also cover hard edge blocks (error
              // 1020): keep waiting so the attempt times out instead of
              // falsely succeeding, then startBypass falls back to the
              // visible dialog.
              view?.evaluateJavascript(checkJs) { result ->
                if (result == "false") {
                  deferred.complete(true)
                } else {
                  // Still challenging, wait more or it might be stuck
                  handler.postDelayed(this, 2000)
                }
              }
            }
          }
          checkJob = runnable
          handler.postDelayed(runnable, 2000)
        }

        override fun shouldOverrideUrlLoading(
          view: WebView?,
          request: WebResourceRequest?
        ): Boolean = false
      }
    }

    webView.loadUrl(url)

    // Timeout for headless
    handler.postDelayed({
      if (!deferred.isCompleted) {
        deferred.complete(false)
      }
    }, 15000)

    val result = try {
      deferred.await()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      print(e)
      false
    } finally {
      webView.stopLoading()
      webView.destroy()
    }
    result
  }

  /**
   * Load [url] in a headless WebView and harvest the rendered
   * document plus the player's pv/sk/kw globals. Last-resort
   * fallback for the player page fetch: when neither the
   * impersonating client nor OkHttp can get past the edge (403),
   * a real rendered page still can, mirroring the desktop
   * extension's tab harvest. Returns null on timeout/challenge.
   */
  suspend fun loadRenderedPlayer(url: String): RenderedPlayer? = withContext(Dispatchers.Main) {
    val deferred = CompletableDeferred<RenderedPlayer?>()
    val handler = Handler(Looper.getMainLooper())
    WebView.setWebContentsDebuggingEnabled(false)
    val challengeCheckJs = buildAgentCallScript(
      "var __r=w.__avsPageAgent.probeMarkers({profile:w.__avsProfile}); " +
        "return Boolean(__r&&__r.challenge);"
    ) ?: return@withContext null
    val harvestJs = buildAgentCallScript(
      "var __s=w.__avsPageAgent.readSession({profile:w.__avsProfile});" +
        "var __html='';try{__html=w.document.documentElement.outerHTML;}catch(e){}" +
        "return JSON.stringify([__html,__s.pv||'',__s.sk||'',__s.kw||'']);"
    ) ?: return@withContext null
    val webView = WebView(context).apply {
      settings.javaScriptEnabled = true
      settings.domStorageEnabled = true
      settings.userAgentString = currentUserAgent()
      webViewClient = object : WebViewClient() {
        private var checkJob: Runnable? = null

        override fun onPageFinished(view: WebView?, finishedUrl: String?) {
          super.onPageFinished(view, finishedUrl)
          scheduleCheck(view)
        }

        private fun scheduleCheck(view: WebView?) {
          checkJob?.let { handler.removeCallbacks(it) }
          val runnable = object : Runnable {
            override fun run() {
              view?.evaluateJavascript(challengeCheckJs) { result ->
                if (result == "false") {
                  harvest(view)
                } else {
                  handler.postDelayed(this, 2000)
                }
              }
            }
          }
          checkJob = runnable
          handler.postDelayed(runnable, 2000)
        }

        private fun harvest(view: WebView?) {
          view?.evaluateJavascript(harvestJs) { result ->
            deferred.complete(parseRenderedPlayer(unquoteJson(result)))
          } ?: deferred.complete(null)
        }
      }
    }

    webView.loadUrl(url)

    handler.postDelayed({
      if (!deferred.isCompleted) {
        Log.w("AvsCore", "loadRenderedPlayer timed out (challenge persists) for $url")
        deferred.complete(null)
      }
    }, 45000)

    try {
      deferred.await()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      null
    } finally {
      webView.stopLoading()
      webView.destroy()
    }
  }

  private fun parseRenderedPlayer(result: String?): RenderedPlayer? {
    if (result.isNullOrBlank() || result == "null") return null
    return try {
      val arr = org.json.JSONArray(result)
      val html = arr.optString(0)
      if (html.isEmpty()) {
        null
      } else {
        RenderedPlayer(
          html = html,
          pv = arr.optString(1).ifEmpty { null },
          sk = arr.optString(2).ifEmpty { null },
          kw = arr.optString(3).ifEmpty { null }
        )
      }
    } catch (e: Exception) {
      null
    }
  }

  fun onBypassCompleted(url: String) {
    print(url)
    currentDeferred?.complete(true)
  }

  /**
   * Run the player's inline pv script in a headless blank WebView and read
   * the resulting pv/sk globals through the shared capture agent profile.
   */
  suspend fun evaluatePvScript(script: String, timeoutMs: Long = 8000): String? = withContext(Dispatchers.Main) {
    val runJs = buildAgentCallScript(
      "(function(){try{$script}catch(e){};" +
        "var __s=w.__avsPageAgent.readSession({profile:w.__avsProfile});" +
        "return JSON.stringify([__s.pv||'',__s.sk||'']);})()"
    ) ?: return@withContext null
    val deferred = CompletableDeferred<String?>()
    val handler = Handler(Looper.getMainLooper())

    // Player mới có lớp chống DevTools: WebView debuggable (mặc định
    // ở debug build) khiến init.js đánh dấu phiên bất hợp lệ và
    // seg-key từ chối. Tắt debugging cho mọi WebView headless.
    WebView.setWebContentsDebuggingEnabled(false)
    val webView = WebView(context).apply {
      settings.javaScriptEnabled = true
      settings.domStorageEnabled = true
      settings.userAgentString = currentUserAgent()

      webViewClient = object : WebViewClient() {
        override fun onPageFinished(view: WebView?, url: String?) {
          super.onPageFinished(view, url)
          view?.evaluateJavascript(runJs) { raw ->
            if (!deferred.isCompleted) deferred.complete(unquoteJson(raw))
          }
        }
      }
    }

    val timeoutRunnable = Runnable {
      if (!deferred.isCompleted) deferred.complete(null)
    }
    handler.postDelayed(timeoutRunnable, timeoutMs)
    webView.loadDataWithBaseURL(null, "<html><body></body></html>", "text/html", "utf-8", null)

    val result = try {
      deferred.await()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      null
    } finally {
      handler.removeCallbacks(timeoutRunnable)
      webView.stopLoading()
      webView.destroy()
    }
    result
  }

  /**
   * Load the full player HTML into a headless WebView, measure/layout
   * with a real viewport, then read the pv global produced by the
   * page's own script through the shared capture profile.
   *
   * Newer player variants derive `pv` from real layout metrics
   * (offsetLeft, offsetHeight, …), so it's only correct when the script
   * runs on a rendered page — a blank page yields offset 0 (even when
   * just evaluating JS into it) and the server returns "Invalid
   * session". The WebView is laid out manually at 1280x720 because a
   * WebView not attached to the view hierarchy has no layout.
   *
   * @return JSON of form `["pv","sk"]` returned by JS (not format-validated), or null.
   */
  suspend fun evaluatePvOnRenderedPage(
    html: String,
    baseUrl: String?,
    timeoutMs: Long = 12_000
  ): String? = withContext(Dispatchers.Main) {
    val deferred = CompletableDeferred<String?>()
    val handler = Handler(Looper.getMainLooper())

    // Player mới có lớp chống DevTools: WebView debuggable (mặc định
    // ở debug build) khiến init.js đánh dấu phiên bất hợp lệ và
    // seg-key từ chối. Tắt debugging cho mọi WebView headless.
    WebView.setWebContentsDebuggingEnabled(false)
    val webView = WebView(context).apply {
      settings.javaScriptEnabled = true
      settings.domStorageEnabled = true
      settings.userAgentString = currentUserAgent()
    }
    val widthSpec = android.view.View.MeasureSpec.makeMeasureSpec(1280, android.view.View.MeasureSpec.EXACTLY)
    val heightSpec = android.view.View.MeasureSpec.makeMeasureSpec(720, android.view.View.MeasureSpec.EXACTLY)
    webView.measure(widthSpec, heightSpec)
    webView.layout(0, 0, 1280, 720)

    val pvJs = buildAgentCallScript(
      "var __s=w.__avsPageAgent.readSession({profile:w.__avsProfile});" +
        "return __s.pv?JSON.stringify([__s.pv,__s.sk||'']):'';"
    ) ?: return@withContext null

    // Poll ngay từ đầu thay vì chờ onPageFinished: load event của
    // trang player có thể bị giữ bởi subresource chậm, trong khi
    // pv đã được script inline gán đồng bộ trong lúc parse.
    fun pollPv() {
      if (deferred.isCompleted) return
      try {
        webView.evaluateJavascript(pvJs) { raw ->
          val value = unquoteJson(raw)?.trim().orEmpty()
          when {
            value.isNotEmpty() -> if (!deferred.isCompleted) deferred.complete(value)
            !deferred.isCompleted -> handler.postDelayed({ pollPv() }, 500)
          }
        }
      } catch (e: Exception) {
        if (!deferred.isCompleted) deferred.complete(null)
      }
    }

    val timeoutRunnable = Runnable {
      if (!deferred.isCompleted) deferred.complete(null)
    }
    handler.postDelayed(timeoutRunnable, timeoutMs)
    webView.loadDataWithBaseURL(baseUrl, html, "text/html", "utf-8", null)
    pollPv()

    try {
      deferred.await()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      null
    } finally {
      handler.removeCallbacks(timeoutRunnable)
      webView.stopLoading()
      webView.destroy()
    }
  }

  /**
   * Ghi AES key seg-key ra file cache và trả đường dẫn tuyệt đối,
   * để playlist rewrite `EXT-X-KEY` sang `file://` cho ExoPlayer.
   */
  fun segKeyFilePath(keyBytes: ByteArray, fileId: String): String {
    val safeId = fileId.replace(Regex("[^0-9a-zA-Z_-]"), "_")
    val file = java.io.File(context.cacheDir, "avs-seg-key-$safeId.bin")
    file.writeBytes(keyBytes)
    return file.absolutePath
  }

  /**
   * AES key captured earlier for a file, by key-group position in the
   * playlist (0-based). The `seg-key` id changes per session/token so
   * it can't key the cache; the key itself is stable per file + key
   * group, so position is the stable key. Reuses the
   * `avs-seg-key-<fileId>-<index>.bin` file written by [segKeyFilePath].
   */
  fun cachedSegKeyByIndex(fileId: String, index: Int): ByteArray? {
    val file = segKeyFileByIndex(fileId, index)
    if (!file.exists() || file.length() != 16L) return null
    return file.readBytes()
  }

  /** Persist an AES key by key-group position so later plays need no re-capture. */
  fun cacheSegKeyByIndex(fileId: String, index: Int, keyBytes: ByteArray) {
    if (keyBytes.size != 16) return
    segKeyFileByIndex(fileId, index).writeBytes(keyBytes)
  }

  /**
   * Drop every cached seg-key for [fileId]. Used when playback decodes to
   * garbage: the keys were captured from a rejected (degraded) session, so
   * keeping them would keep producing unplayable segments.
   */
  fun clearSegKeys(fileId: String) {
    val safeId = fileId.replace(Regex("[^0-9a-zA-Z_-]"), "_")
    context.cacheDir.listFiles { file ->
      file.isFile && file.name.startsWith("avs-seg-key-$safeId-")
    }?.forEach { runCatching { it.delete() } }
  }

  private fun segKeyFileByIndex(fileId: String, index: Int): java.io.File {
    val safeId = "$fileId-$index".replace(Regex("[^0-9a-zA-Z_-]"), "_")
    return java.io.File(context.cacheDir, "avs-seg-key-$safeId.bin")
  }

  /**
   * Decrypted playlist (seg-key URIs still original) cached per
   * player file id, so later plays skip the player fetch, pv
   * evaluation and envelope decryption entirely. Segment
   * placeholder URLs in the cached text decrypt locally, and
   * seg-keys resolve from the per-index cache above.
   */
  fun cachedPlaylist(fileId: String): String? {
    val file = playlistCacheFile(fileId)
    if (!file.exists() || file.length() == 0L) return null
    // Entries live for 60 days; an expired seg-key token inside a
    // cached playlist self-invalidates on use (key resolution
    // fails, entry dropped, full flow reruns).
    if (System.currentTimeMillis() - file.lastModified() > PLAYLIST_CACHE_TTL_MS) {
      file.delete()
      return null
    }
    return try {
      file.readText(Charsets.UTF_8)
    } catch (e: Exception) {
      null
    }
  }

  /** Persist the decrypted playlist text for [fileId]. */
  fun cachePlaylist(fileId: String, content: String) {
    try {
      playlistCacheFile(fileId).writeText(content, Charsets.UTF_8)
      pruneExpiredPlaylistCache()
    } catch (e: Exception) {
      // Cache is best-effort; playback works without it.
    }
  }

  /** Delete playlist cache entries older than the 60-day TTL. */
  private fun pruneExpiredPlaylistCache() {
    val now = System.currentTimeMillis()
    context.cacheDir.listFiles { file ->
      file.isFile &&
        file.name.startsWith("avs-playlist-") &&
        now - file.lastModified() > PLAYLIST_CACHE_TTL_MS
    }?.forEach { runCatching { it.delete() } }
  }

  /** Drop the cached decrypted playlist for [fileId]. */
  fun deleteCachedPlaylist(fileId: String) {
    playlistCacheFile(fileId).delete()
  }

  private fun playlistCacheFile(fileId: String): java.io.File {
    val safeId = fileId.replace(Regex("[^0-9a-zA-Z_-]"), "_")
    return java.io.File(context.cacheDir, "avs-playlist-$safeId.m3u8")
  }

  /**
   * Drive the shared capture agent in a rendered player WebView: capture
   * the live playlist in the rendered session, decrypt it with avs-core,
   * then fetch the seg-key groups through the same page agent. Kotlin only
   * manages the WebView transport and timeout; provider globals, headers,
   * URL patterns and blocking rules come from the shared capture profile.
   */
  suspend fun captureSegKeysOnRenderedPage(
    html: String,
    baseUrl: String?,
    playerUrl: String? = null,
    expectedKeys: Int = 0,
    timeoutMs: Long = 60_000
  ): CapturedSegKeys = withContext(Dispatchers.Main) {
    val profileJson = RustCore.captureProfile()
    val agentScript = RustCore.captureAgentScript()
    if (profileJson.isNullOrBlank() || agentScript.isNullOrBlank()) {
      Log.w("AvsCore", "capture unavailable: shared capture profile/agent locked")
      return@withContext CapturedSegKeys.EMPTY
    }

    WebView.setWebContentsDebuggingEnabled(false)
    val webView = WebView(context).apply {
      settings.javaScriptEnabled = true
      settings.domStorageEnabled = true
      // The captured player session must be allowed to start playback and
      // discover its playlist without a real tap.
      settings.mediaPlaybackRequiresUserGesture = false
      // Skip images and use a fresh cache for this short-lived capture
      // WebView so repeated captures do not grow storage.
      settings.blockNetworkImage = true
      settings.cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
    }
    CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
    val widthSpec = android.view.View.MeasureSpec.makeMeasureSpec(1280, android.view.View.MeasureSpec.EXACTLY)
    val heightSpec = android.view.View.MeasureSpec.makeMeasureSpec(720, android.view.View.MeasureSpec.EXACTLY)
    webView.measure(widthSpec, heightSpec)
    webView.layout(0, 0, 1280, 720)

    var blockedResources = 0
    val blockedUrls = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    fun blockedResponse(url: String): WebResourceResponse {
      if (blockedUrls.size > 300) blockedUrls.clear()
      blockedUrls.add(url)
      return WebResourceResponse(
        "text/plain",
        "utf-8",
        403,
        "Blocked",
        mapOf("Cache-Control" to "no-store"),
        ByteArray(0).inputStream()
      )
    }
    webView.webViewClient = object : WebViewClient() {
      override fun shouldInterceptRequest(
        view: WebView?,
        request: WebResourceRequest?
      ): WebResourceResponse? {
        val u = request?.url?.toString() ?: return null
        val headers = request?.requestHeaders.orEmpty()
        val accept = headers.entries.firstOrNull {
          it.key.equals("Accept", ignoreCase = true)
        }?.value.orEmpty()
        val dest = headers.entries.firstOrNull {
          it.key.equals("Sec-Fetch-Dest", ignoreCase = true)
        }?.value.orEmpty()
        if (RustCore.captureShouldBlock(u, accept, dest)) {
          if (blockedResources < 5) {
            blockedResources++
            Log.w("AvsCore", "capture blocked resource url=${u.take(80)}")
          }
          return blockedResponse(u)
        }
        return null
      }

      override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
        super.onPageStarted(view, url, favicon)
        Log.w("AvsCore", "capture pageStarted url=${url?.take(80)}")
      }

      override fun onPageFinished(view: WebView?, url: String?) {
        super.onPageFinished(view, url)
        Log.w("AvsCore", "capture pageFinished url=${url?.take(80)}")
      }

      override fun onReceivedError(
        view: WebView?,
        request: WebResourceRequest?,
        error: android.webkit.WebResourceError?
      ) {
        super.onReceivedError(view, request, error)
        // Requests deliberately blocked above surface as ERR_FAILED; they
        // are expected, so keep them out of the log.
        val u = request?.url?.toString().orEmpty()
        if (blockedUrls.remove(u)) return
        Log.w(
          "AvsCore",
          "capture neterr main=${request?.isForMainFrame} url=$u " +
            "code=${error?.errorCode} desc=${error?.description}"
        )
      }

      override fun onReceivedHttpError(
        view: WebView?,
        request: WebResourceRequest?,
        errorResponse: android.webkit.WebResourceResponse?
      ) {
        super.onReceivedHttpError(view, request, errorResponse)
        Log.w(
          "AvsCore",
          "capture httperr main=${request?.isForMainFrame} url=${request?.url} " +
            "status=${errorResponse?.statusCode}"
        )
      }
    }

    if (!playerUrl.isNullOrBlank()) {
      // The player host answers embedded navigations from a fresh
      // WebView profile with a Cloudflare challenge page, which a
      // headless WebView cannot solve. Obtain a cf_clearance cookie
      // for the player host first (headless attempt, then the
      // visible bypass dialog), and navigate with the same user
      // agent the clearance was issued to.
      // A stored clearance only helps when it was issued to the
      // same user agent this navigation will use, so always run
      // the bypass with the platform WebView user agent first.
      val platformUa = try {
        val probe = WebView(context)
        val ua = probe.settings.userAgentString
        probe.destroy()
        ua
      } catch (e: Exception) {
        null
      }
      if (!platformUa.isNullOrBlank()) updateUserAgent(platformUa)
      Log.w("AvsCore", "capture running bypass ua=${currentUserAgent().take(50)}")
      startBypass(playerUrl)
      Log.w(
        "AvsCore",
        "capture bypass done cookie=${CookieManager.getInstance().getCookie(playerUrl)?.contains("cf_clearance")}"
      )
      // Persist the clearance cookie to the WebView store on disk
      // so the session survives an app restart.
      CookieManager.getInstance().flush()
      webView.settings.userAgentString = currentUserAgent()
      val safeUrl = playerUrl.replace("&", "&amp;").replace("\"", "%22")
      val hostPage = "<html><head><meta name=\"viewport\" content=\"width=device-width\"></head>" +
        "<body style=\"margin:0;background:#000\">" +
        "<iframe id=\"avs-frame\" src=\"$safeUrl\" " +
        "style=\"position:fixed;left:0;top:0;width:1280px;height:720px;border:0\" allowfullscreen></iframe>" +
        "</body></html>"
      val base = runCatching {
        val u = java.net.URL(playerUrl)
        val port = if (u.port > 0 && u.port != u.defaultPort) ":${u.port}" else ""
        "${u.protocol}://${u.host}$port/"
      }.getOrDefault(baseUrl)
      Log.w("AvsCore", "capture loading player iframe base=$base")
      webView.loadDataWithBaseURL(base, hostPage, "text/html", "utf-8", null)
    } else {
      webView.loadDataWithBaseURL(baseUrl, html, "text/html", "utf-8", null)
    }

    val deadline = android.os.SystemClock.uptimeMillis() + timeoutMs
    var fetchStarted = false
    var slots: List<git.shin.animevsub.data.remote.api_hidden.PlaylistKeySlotData> = emptyList()
    var proofs: List<String> = emptyList()
    var kwBytesForUnwrap = ByteArray(0)
    var lastDiag = ""
    var captured = CapturedSegKeys.EMPTY
    try {
      var playlistPayload: JSONObject? = null
      var fetchResultsDone = false
      while (android.os.SystemClock.uptimeMillis() < deadline && !fetchResultsDone) {
        if (playlistPayload == null) {
          val call = "var __r=w.__avsPageAgent.capturePlaylist({profile:w.__avsProfile, timeoutMs:$timeoutMs});" +
            "return JSON.stringify(__r||{});"
          val js = buildAgentCallScript(call, useIframe = true) ?: break
          val raw = evalWebView(webView, js, 2500)
          val obj = raw?.takeIf { it.isNotBlank() }?.let { runCatching { JSONObject(it) }.getOrNull() }
          if (obj == null) {
            delay(700)
            continue
          }
          if (obj.has("__error")) {
            Log.w("AvsCore", "capture agent error ${obj.optString("__error")}")
            delay(700)
            continue
          }
          if (obj.has("error")) {
            Log.w("AvsCore", "capture playlist failed: ${obj.optString("error")}")
            break
          }
          val pl = obj.optJSONObject("playlist")
          if (pl != null) {
            playlistPayload = pl
          } else {
            val diag = obj.optJSONObject("diag")
            val text = if (diag != null) diag.toString().take(300) else obj.toString().take(300)
            if (text != lastDiag) {
              lastDiag = text
              Log.w("AvsCore", "capture waiting $text")
            }
            delay(500)
            continue
          }
        }
        if (!fetchStarted) {
          val pl = playlistPayload ?: break
          val body = pl.optString("body")
          val headers = linkedMapOf<String, String>()
          pl.optJSONObject("headers")?.let { headerObj ->
            val keys = headerObj.keys()
            while (keys.hasNext()) {
              val key = keys.next()
              headers[key] = headerObj.optString(key)
            }
          }
          val kw = pl.optString("kw").ifEmpty { null }
          val envHash = pl.optString("envHash").ifEmpty { null }
          val origin = pl.optString("origin").ifEmpty { baseUrl ?: "" }
          val harden = pl.optBoolean("harden")
          val hardenShadow = pl.optBoolean("hardenShadow")
          if (envHash != null) updateClientEnv(envHash)
          Log.w(
            "AvsCore",
            "capture playlist body=${body.length} kw=${kw?.take(6)} " +
              "env=${envHash?.take(6)} harden=$harden"
          )
          if (kw == null) {
            Log.w("AvsCore", "capture missing kw")
            break
          }
          val decrypted = try {
            RustCore.decryptPlaylistFromHeaders(body, headers, harden, hardenShadow, origin)
          } catch (e: Exception) {
            Log.w("AvsCore", "capture decrypt failed", e)
            break
          }
          slots = RustCore.playlistKeySlots(decrypted)
          if (slots.isEmpty()) {
            Log.w("AvsCore", "capture no seg-key slots")
            break
          }
          val random = java.security.SecureRandom()
          kwBytesForUnwrap = kw.toByteArray(Charsets.US_ASCII)
          val items = JSONArray()
          proofs = slots.map { slot ->
            val nonce = ByteArray(16).also { random.nextBytes(it) }
            val proof = RustCore.makeSegProof(kwBytesForUnwrap, slot.segId, nonce)
            items.put(
              JSONObject()
                .put("url", slot.uri)
                .put("proof", proof)
                .put("env", envHash ?: "")
            )
            proof
          }
          val fetchCall = "w.__avsFetchResult=null;" +
            "w.__avsPageAgent.fetchResources({profile:w.__avsProfile, expectedKw:${JSONObject.quote(kw)}, items:$items})" +
            ".then(function(r){w.__avsFetchResult=r;})" +
            ".catch(function(e){w.__avsFetchResult={ok:false,error:String(e)};});return 'started';"
          val fetchJs = buildAgentCallScript(fetchCall, useIframe = true) ?: break
          evalWebView(webView, fetchJs, 2500)
          fetchStarted = true
          delay(200)
          continue
        }
        if (fetchStarted) {
          val pollCall = "return JSON.stringify(w.__avsFetchResult || {pending:true});"
          val pollJs = buildAgentCallScript(pollCall, useIframe = true) ?: break
          val raw = evalWebView(webView, pollJs, 2500)
          val obj = raw?.takeIf { it.isNotBlank() }?.let { runCatching { JSONObject(it) }.getOrNull() }
          if (obj != null && !obj.has("pending")) {
            if (obj.has("__error")) {
              Log.w("AvsCore", "capture fetch agent error ${obj.optString("__error")}")
              delay(500)
              continue
            }
            if (!obj.optBoolean("ok", false)) {
              Log.w("AvsCore", "capture fetch failed: ${obj.optString("error")}")
              break
            }
            val resources = obj.optJSONArray("resources")
            val byId = mutableMapOf<String, ByteArray>()
            val ordered = mutableListOf<ByteArray>()
            if (resources != null) {
              for (i in 0 until resources.length()) {
                val res = resources.optJSONObject(i) ?: continue
                val slot = slots.getOrNull(i) ?: continue
                if (!res.optBoolean("ok", false)) {
                  Log.w("AvsCore", "capture key failed idx=${slot.index} status=${res.optInt("status")}")
                  continue
                }
                val b64 = res.optString("data")
                if (b64.isEmpty()) continue
                val rawKey = Base64.decode(b64, Base64.DEFAULT)
                val proof = proofs.getOrNull(i) ?: ""
                val key = RustCore.unwrapSegKey(
                  kwBytesForUnwrap,
                  slot.segId,
                  proof.substringBefore('.'),
                  rawKey
                )
                if (key != null && key.size == 16) {
                  byId[slot.segId] = key
                  ordered.add(key)
                } else {
                  Log.w(
                    "AvsCore",
                    "capture unwrap failed idx=${slot.index} seg=${slot.segId.take(8)} len=${rawKey.size}"
                  )
                }
              }
            }
            captured = CapturedSegKeys(byId = byId, ordered = ordered)
            fetchResultsDone = true
          }
        }
        delay(500)
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w("AvsCore", "capture failed", e)
      captured = CapturedSegKeys.EMPTY
    } finally {
      webView.stopLoading()
      webView.destroy()
    }
    Log.w("AvsCore", "capture done byId=${captured.byId.size} ordered=${captured.ordered.size} expected=$expectedKeys")
    captured
  }

  /** evaluateJavascript trả về chuỗi JSON (có dấu ngoặc kép) → bóc ra. */
  private fun unquoteJson(raw: String?): String? {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty() || text == "null" || text == "undefined") return null
    if (text.length >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
      val inner = text.substring(1, text.length - 1)
      val sb = StringBuilder(inner.length)
      var index = 0
      while (index < inner.length) {
        val ch = inner[index]
        if (ch == '\\' && index + 1 < inner.length) {
          when (val next = inner[index + 1]) {
            'n' -> { sb.append('\n'); index += 2 }
            't' -> { sb.append('\t'); index += 2 }
            'r' -> { sb.append('\r'); index += 2 }
            'u' -> {
              val hex = inner.substring(index + 2, minOf(index + 6, inner.length))
              sb.append(hex.toIntOrNull(16)?.toChar() ?: ' ')
              index += 6
            }

            else -> { sb.append(next); index += 2 }
          }
        } else {
          sb.append(ch)
          index++
        }
      }
      return sb.toString()
    }
    return text
  }

  fun updateUserAgent(ua: String) {
    _userAgent.value = ua
    // Persist alongside the WebView cookie jar so the rendered
    // session (clearance cookie + agent) survives process death.
    runCatching {
      context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
        .edit().putString(KEY_UA, ua).apply()
    }
  }

  fun currentUserAgent(): String = _userAgent.value ?: DEFAULT_USER_AGENT

  /**
   * Fingerprint hash (`_avsProbe.envHash`) of the current rendered
   * WebView environment. Persisted across process restarts so HTTP
   * requests and rendered sessions keep carrying the same
   * environment fingerprint.
   */
  fun updateClientEnv(envHash: String) {
    if (envHash.isBlank()) return
    clientEnvCache = envHash
    runCatching {
      context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
        .edit().putString(KEY_CLIENT_ENV, envHash).apply()
    }
  }

  fun currentClientEnv(): String? {
    val saved = clientEnvCache
    if (!saved.isNullOrBlank()) return saved
    val restored = runCatching {
      context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
        .getString(KEY_CLIENT_ENV, null)
    }.getOrNull()
    if (!restored.isNullOrBlank()) clientEnvCache = restored
    return restored?.takeIf { it.isNotBlank() }
  }

  fun cancelBypass() {
    currentDeferred?.complete(false)
  }

  suspend fun clearCookies(url: String) = withContext(Dispatchers.Main) {
    val cookieManager = CookieManager.getInstance()
    val cookieString = cookieManager.getCookie(url)
    if (cookieString != null) {
      val cookies = cookieString.split(";")
      for (cookie in cookies) {
        val cookieName = cookie.split("=").firstOrNull()?.trim() ?: continue
        cookieManager.setCookie(url, "$cookieName=; Expires=Thu, 01 Jan 1970 00:00:00 GMT")
      }
      cookieManager.flush()
    }
  }

  suspend fun fetch(
    client: OkHttpClient,
    request: Request,
    retryCount: Int = 0
  ): Response = withContext(Dispatchers.IO) {
    val response = client.newCall(request).await()

    // Check for Cloudflare Challenge by peeking the body to avoid consuming the original stream
    val peekBody = response.peekBody(1024 * 100).string() // Check within the first 100KB

    val responseHeaders = response.headers.names().associate { name ->
      name.lowercase() to (response.header(name) ?: "")
    }
    val classification = RustCore.classifyResponse(response.code, responseHeaders, peekBody)
    if (classification != "ok") {
      if (retryCount < 1) {
        response.close()
        if (startBypass(request.url.toString())) {
          val newRequest = request.newBuilder()
            .header("User-Agent", currentUserAgent())
            .build()
          return@withContext fetch(client, newRequest, retryCount + 1)
        }
      }
    }

    response
  }
}

/** Rendered player page harvested from a headless WebView. */
data class RenderedPlayer(
  val html: String,
  val pv: String?,
  val sk: String?,
  val kw: String?
)

/** Result of capturing seg-key keys from a JWPlayer session. */
data class CapturedSegKeys(
  /** key by `seg-key` id */
  val byId: Map<String, ByteArray> = emptyMap(),
  /** key by JWPlayer fetch order (matches EXT-X-KEY order in the playlist) */
  val ordered: List<ByteArray> = emptyList()
) {
  companion object { val EMPTY = CapturedSegKeys() }
}
