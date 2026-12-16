package git.shin.animevsub.utils

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import git.shin.animevsub.data.remote.api_hidden.RustCore
import git.shin.animevsub.data.remote.api_hidden.decryptPlaylistBody
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import javax.inject.Inject
import javax.inject.Singleton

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
              view?.evaluateJavascript(
                "(function() { " +
                  // Hard edge blocks (error 1020) are not a JS challenge
                  // the page can pass headlessly; keep waiting so the
                  // attempt times out instead of falsely succeeding,
                  // then startBypass falls back to the visible dialog.
                  "return document.title.includes('Just a moment') || " +
                  "document.title.includes('Attention Required') || " +
                  "document.title.includes('Chờ một chút') || " +
                  "document.body.innerText.includes('xác minh bảo mật') || " +
                  "document.body.innerText.includes('cf-challenge') || " +
                  "document.body.innerText.includes('ray-id') || " +
                  "document.body.innerText.includes('you have been blocked') || " +
                  "document.body.innerText.includes('Error code: 1020') || " +
                  "document.querySelector('.captcha-placeholder') !== null;" +
                  "})()"
              ) { result ->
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
    val challengeCheckJs = "(function() { " +
      "return document.title.includes('Just a moment') || " +
      "document.title.includes('Attention Required') || " +
      "document.title.includes('Chờ một chút') || " +
      "document.body.innerText.includes('xác minh bảo mật') || " +
      "document.body.innerText.includes('cf-challenge') || " +
      "document.body.innerText.includes('ray-id') || " +
      "document.body.innerText.includes('you have been blocked') || " +
      "document.body.innerText.includes('Error code: 1020') || " +
      "document.querySelector('.captcha-placeholder') !== null;" +
      "})()"
    val harvestJs = "(function(){try{return JSON.stringify(" +
      "[document.documentElement.outerHTML, window._avsPv||'', window._avsSk||'', window._avsKw||''])}catch(e){return ''}})()"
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
            deferred.complete(parseRenderedPlayer(result))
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
   * Chạy một đoạn JS trong WebView headless (trang about:blank) và trả về
   * kết quả dạng chuỗi.
   *
   * Dùng để tính các giá trị mà server chỉ chịu nhận khi do JS của trình duyệt
   * sinh ra, ví dụ `pv` (proof-of-view) của player googleapiscdn: server nhúng
   * một script inline tính `window._avsPv` từ DOM, ta chỉ cần chạy lại script đó.
   */
  suspend fun evaluateJs(script: String, timeoutMs: Long = 8000): String? = withContext(Dispatchers.Main) {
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
          view?.evaluateJavascript(script) { raw ->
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
   * with a real viewport, then read `window._avsPv` produced by the
   * page's own script.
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

    // Poll ngay từ đầu thay vì chờ onPageFinished: load event của
    // trang player có thể bị giữ bởi subresource chậm, trong khi
    // _avsPv đã được script inline gán đồng bộ trong lúc parse.
    fun pollPv() {
      if (deferred.isCompleted) return
      try {
        val js = "(function(){var p=window._avsPv||''; return p?JSON.stringify([p,window._avsSk||'']):''})()"
        webView.evaluateJavascript(js) { raw ->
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
   * Load trang player thật vào WebView, móc fetch/XHR để chụp các
   * response `seg-key` khi JWPlayer tự tải key lúc phát (bấm play
   * bằng JS), trả về danh sách AES key theo đúng thứ tự JWPlayer
   * tải (khớp thứ tự các dòng EXT-X-KEY trong playlist).
   *
   * Seg-key only accepts requests from the player's own loader
   * (init.js attaches a per-session X-Seg-Proof); manual fetches from
   * OkHttp/WebView get a 403 empty response. The key itself is
   * deterministic per file + key group (identical across sessions), so
   * capturing from a JWPlayer session and using it for the OkHttp
   * playlist is enough.
   */
  suspend fun captureSegKeysOnRenderedPage(
    html: String,
    baseUrl: String?,
    playerUrl: String? = null,
    expectedKeys: Int = 0,
    timeoutMs: Long = 60_000
  ): CapturedSegKeys = withContext(Dispatchers.Main) {
    val deferred = CompletableDeferred<String?>()
    val handler = Handler(Looper.getMainLooper())

    WebView.setWebContentsDebuggingEnabled(false)
    val webView = WebView(context).apply {
      settings.javaScriptEnabled = true
      settings.domStorageEnabled = true
      // The captured JWPlayer session must be allowed to start
      // playback and fetch encrypted segments without a real tap.
      settings.mediaPlaybackRequiresUserGesture = false
      // The player page embeds multi-megabyte poster/artwork images
      // that the capture flow never uses. Skipping image loads keeps
      // the shared WebView HTTP cache from growing on every capture.
      settings.blockNetworkImage = true
      // Each capture spins up a fresh WebView whose player scripts
      // write new V8 code-cache entries (~1-2 MB) on every episode.
      // Disabling cache reads/writes for this short-lived capture
      // WebView keeps storage flat without clearing the shared
      // WebView cache that normal browsing/challenge pages reuse.
      settings.cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
    }
    CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
    val widthSpec = android.view.View.MeasureSpec.makeMeasureSpec(1280, android.view.View.MeasureSpec.EXACTLY)
    val heightSpec = android.view.View.MeasureSpec.makeMeasureSpec(720, android.view.View.MeasureSpec.EXACTLY)
    webView.measure(widthSpec, heightSpec)
    webView.layout(0, 0, 1280, 720)

    val hookJs = "if(!window.__hooksReady){window.__capturedKeys={}; window.__keyOrder=[]; window.__segProofs={}; window.__playlistSeen=0; window.__hooksReady=true;" +
      "(function(){var of=window.fetch; if(of){window.fetch=function(){var a=arguments;" +
      " var u=String((a[0]&&a[0].url)||a[0]);" +
      " try{var hdrs=(a[1]&&a[1].headers)||(a[0]&&a[0].headers); if(hdrs){var pv=null,ce=null;" +
      " if(hdrs.get){pv=hdrs.get('X-Seg-Proof'); ce=hdrs.get('X-Client-Env');} else if(Array.isArray(hdrs)){for(var i=0;i<hdrs.length;i++){var hn=String(hdrs[i][0]).toLowerCase(); if(hn==='x-seg-proof') pv=hdrs[i][1]; if(hn==='x-client-env') ce=hdrs[i][1];}}" +
      " else {for(var k in hdrs){var hn2=k.toLowerCase(); if(hn2==='x-seg-proof') pv=hdrs[k]; if(hn2==='x-client-env') ce=hdrs[k];}}" +
      " if(pv) window.__segProofs[u]=String(pv); if(ce) window.__segEnv=String(ce);} }catch(e){}" +
      " if(u.indexOf('playlist')>=0){ window.__playlistSeen++; if(!window.__playlistUrl) window.__playlistUrl=u; }" +
      " return of.apply(this,a).then(function(r){ try{" +
      " if(u.indexOf('playlist')>=0){ try{var __ce=r.headers&&r.headers.get('x-client-env'); if(__ce) window.__segEnv=__ce;}catch(e){} }" +
      " if(u.indexOf('seg-key')>=0 && !window.__capturedKeys[u]){ r.clone().arrayBuffer().then(function(b){ if(!window.__capturedKeys[u]){ window.__capturedKeys[u]=Array.from(new Uint8Array(b)); window.__keyOrder.push(u); } }); }" +
      " }catch(e){} return r; });};}" +
      "var oo=XMLHttpRequest.prototype.open, os=XMLHttpRequest.prototype.send, osh=XMLHttpRequest.prototype.setRequestHeader;" +
      "XMLHttpRequest.prototype.open=function(m,u){this.__u=String(u); this.__ph=null; return oo.apply(this,arguments);};" +
      "XMLHttpRequest.prototype.setRequestHeader=function(n,v){try{this.__ph=this.__ph||{}; this.__ph[String(n).toLowerCase()]=String(v);}catch(e){} return osh.apply(this,arguments);};" +
      "XMLHttpRequest.prototype.send=function(b){ var self=this;" +
      " if(this.__u && this.__u.indexOf('playlist')>=0){ window.__playlistSeen++; if(!window.__playlistUrl) window.__playlistUrl=this.__u; }" +
      " if(this.__u && this.__u.indexOf('seg-key')>=0 && this.__ph){ if(this.__ph['x-seg-proof']) window.__segProofs[this.__u]=this.__ph['x-seg-proof']; if(this.__ph['x-client-env']) window.__segEnv=this.__ph['x-client-env']; }" +
      " if(this.__u && this.__u.indexOf('seg-key')>=0 && !window.__capturedKeys[this.__u]){" +
      " this.addEventListener('load',function(){ try{ var r=self.response;" +
      " if(!window.__capturedKeys[self.__u]){ if(r instanceof ArrayBuffer){ window.__capturedKeys[self.__u]=Array.from(new Uint8Array(r)); } else if(r){ window.__capturedKeys[self.__u]=Array.from(new Uint8Array(r)); } window.__keyOrder.push(self.__u); } }" +
      " catch(e){} }); }" +
      " return os.apply(this,arguments);};})();}"

    val blockPlayerMedia = java.util.concurrent.atomic.AtomicBoolean(true)
    fun markDirectFailed(reason: String) {
      Log.w("AvsCore", "capture direct unavailable: $reason")
      blockPlayerMedia.set(false)
      webView.evaluateJavascript(
        "(function(){var f=document.querySelector('iframe');var w=window;" +
          "try{if(f&&f.contentWindow)w=f.contentWindow;}catch(e){}" +
          "if(w){w.__dpFailed=true;}})()"
      ) { }
    }

    // The frame fetched the raw (enveloped) playlist of its own live
    // session; decrypt it with avs-core, then hand the seg-key URIs
    // (with proofs computed from the frame's _avsKw and its
    // X-Client-Env fingerprint) back to the frame. Fetching the keys
    // there keeps cookies/session and avoids seeking JWPlayer through
    // the whole timeline.
    fun handleDirectPlaylist(json: String) {
      try {
        val obj = org.json.JSONObject(json)
        val body = obj.optString("body")
        val kw = obj.optString("kw").ifEmpty { null }
        val envHash = obj.optString("envHash").ifEmpty { null }
        if (envHash != null) updateClientEnv(envHash)
        val origin = obj.optString("origin").ifEmpty { baseUrl ?: "" }
        val decrypted = decryptPlaylistBody(
          body = body,
          envelopeHeader = obj.optString("env").ifEmpty { null },
          edgeTag = obj.optString("stag").ifEmpty { null },
          cacheNode = obj.optString("etag").ifEmpty { null },
          requestTrace = obj.optString("trace").ifEmpty { null },
          proxyDigest = obj.optString("digest").ifEmpty { null },
          harden = obj.optBoolean("harden"),
          origin = origin
        )
        val uris = Regex("""#EXT-X-KEY:[^\n]*URI="([^"]+)"""")
          .findAll(decrypted)
          .map { it.groupValues[1] }
          .filter { RustCore.segKeyId(it) != null }
          .toList()
        Log.w(
          "AvsCore",
          "capture dp body=${body.length} env=${obj.optString("env").isNotEmpty()} " +
            "harden=${obj.optBoolean("harden")} kw=${kw?.take(6)} envHash=${envHash?.take(6)} " +
            "uris=${uris.size}"
        )

        if (kw == null || uris.isEmpty()) {
          markDirectFailed("kw=${kw != null} uris=${uris.size}")
          return
        }
        val list = org.json.JSONArray()
        val random = java.security.SecureRandom()
        val kwBytes = kw.toByteArray(Charsets.US_ASCII)
        for (uri in uris) {
          val segId = RustCore.segKeyId(uri) ?: continue
          val nonce = ByteArray(16).also { random.nextBytes(it) }
          val proof = RustCore.makeSegProof(kwBytes, segId, nonce)
          list.put(
            org.json.JSONObject()
              .put("u", uri)
              .put("p", proof)
              .put("e", envHash ?: "")
          )
        }
        Log.w("AvsCore", "capture dp fetch list=${list.length()}")
        webView.evaluateJavascript(
          "(function(){var f=document.querySelector('iframe');var w=window;" +
            "try{if(f&&f.contentWindow)w=f.contentWindow;}catch(e){}" +
            "if(w){w.__directFetchList=$list;}})()"
        ) { }
      } catch (e: Exception) {
        Log.w("AvsCore", "capture dp parse failed", e)
        markDirectFailed("parse")
      }
    }

    // Poll the player frame (same-origin iframe when live capture
    // is used, otherwise the top document), install the network
    // hooks there, keep pressing play, and report diagnostics.
    fun pollCapture() {
      if (deferred.isCompleted) return
      try {
        val hookJson = org.json.JSONObject.quote(hookJs)
        val js = "(function(){ var __fr=document.querySelector('iframe');" +
          " var w=window; try{ if(__fr&&__fr.contentWindow) w=__fr.contentWindow; }catch(e){}" +
          " try{ if(w&&!w.__hooksReady){ w.eval($hookJson); } }catch(e){}" +
          " if(!w.__playTries) w.__playTries=0;" +
          " try{if(w.document.readyState==='complete'&&!w.__readyAt) w.__readyAt=Date.now();}catch(e){}" +
          " var __playlistUrl='';" +
          " try{var __pp0=w.jwplayer&&w.jwplayer(); if(__pp0&&__pp0.getPlaylist){var __pl0=__pp0.getPlaylist(); if(__pl0&&__pl0[0]&&__pl0[0].sources&&__pl0[0].sources[0]&&__pl0[0].sources[0].file) __playlistUrl=__pl0[0].sources[0].file;}}catch(e){}" +
          " if(!__playlistUrl){ try{__playlistUrl=w.__playlistUrl||'';}catch(e){} }" +
          " if(!__playlistUrl){ try{var __es=w.performance.getEntriesByType('resource'); for(var __i=__es.length-1;__i>=0;__i--){ if(__es[__i].name.indexOf('/playlist/')>=0){ __playlistUrl=__es[__i].name; break; } } }catch(e){} }" +
          " var __env=''; try{__env=(w.__segEnv||(w._avsProbe&&w._avsProbe.envHash)||'');}catch(e){}" +
          " var __directActive=w.__dpStarted&&!w.__dpFailed;" +
          " var __idleWait=Date.now()-(w.__readyAt||Date.now());" +
          " if(w.__playTries<60&&!w.__directFetching&&!w.__directDone&&!__directActive&&(__idleWait>2500||w.__dpFailed)){ w.__playTries++;" +
          " try{var q=w.document.querySelector('.jw-icon-display'); if(q) q.click();}catch(e){}" +
          " try{if(w.jwplayer){var p=w.jwplayer(); if(p&&p.play) p.play();}}catch(e){} }" +
          " if(w.__directFetching||w.__directDone||__directActive){" +
          "   try{if(w.jwplayer){var __pz=w.jwplayer(); if(__pz&&__pz.pause) __pz.pause();}}catch(e){}" +
          "   try{var __vz=w.document.querySelector('video'); if(__vz&&!__vz.paused) __vz.pause();}catch(e){} }" +
          // Direct playlist fetch: as soon as the player page exposes
          // kw and its playlist URL, fetch this session's raw playlist
          // plus envelope headers from the frame itself. Kotlin
          // decrypts the envelope and hands the seg-key URIs back via
          // __directFetchList, so even the first key is fetched here
          // and JWPlayer never needs to play or download segments.
          " if(!w.__dpStarted&&!w.__dpFailed&&w._avsKw&&__playlistUrl){" +
          "   w.__dpStarted=true; w.__dpAt=Date.now();" +
          "   (function(){ try{ var __src=__playlistUrl;" +
          "     if(!__src){ w.__dpFailed=true; return; }" +
          "     w.fetch(__src,{credentials:'include'}).then(function(r){ var __h={}; ['x-envelope','x-edge-tag','x-cache-node','x-request-trace','x-proxy-digest','x-client-env'].forEach(function(n){ try{__h[n]=r.headers.get(n)||'';}catch(e){} });" +
          "       return r.text().then(function(t){ var __eh=''; try{__eh=(w.__segEnv||(w._avsProbe&&w._avsProbe.envHash)||__h['x-client-env']||''); if(__eh) w.__segEnv=__eh;}catch(e){}" +
          "         w.__dp={body:t.slice(0,1200000),env:__h['x-envelope']||'',stag:__h['x-edge-tag']||'',etag:__h['x-cache-node']||'',trace:__h['x-request-trace']||'',digest:__h['x-proxy-digest']||'',harden:!!w._avsCryptoHarden,kw:w._avsKw||'',origin:w.location.origin||'',envHash:__eh}; });" +
          "     }).catch(function(){ w.__dpFailed=true; });" +
          "   }catch(e){ w.__dpFailed=true; } })();" +
          " }" +
          " if(w.__directFetchList&&!w.__directFetching&&w.__directFetchList.length){" +
          "   w.__directFetching=true; w.__playlistOrder=[];" +
          "   (function(){ var __list=w.__directFetchList, __idx=0, __fails=0;" +
          "     function __next(){" +
          "       if(__idx>=__list.length){ w.__directFails=__fails; w.__directDone=true; w.__dpFailed=true; return; }" +
          "       var __it=__list[__idx++]; var __u; try{ __u=new URL(__it.u, w.location.href).href; }catch(e){ __u=String(__it.u); }" +
          "       w.__playlistOrder.push(__u);" +
          "       if(w.__capturedKeys[__u]){ __next(); return; }" +
          "       var __hd={'X-Avs-Direct':'1'}; if(__it.p){ __hd['X-Seg-Proof']=__it.p; w.__segProofs[__u]=__it.p; }" +
          "       if(__it.e){ __hd['X-Client-Env']=__it.e; }" +
          "       w.fetch(__u,{headers:__hd,credentials:'include'}).then(function(r){ if(!r.ok){ __fails++; return null; } return r.arrayBuffer(); })" +
          "         .then(function(b){ if(b&&b.byteLength>0){ if(!w.__capturedKeys[__u]){ w.__capturedKeys[__u]=Array.from(new Uint8Array(b)); if(w.__keyOrder.indexOf(__u)<0) w.__keyOrder.push(__u); } } else if(b===null||b.byteLength===0){ __fails++; } })" +
          "         .catch(function(){ __fails++; }).then(__next);" +
          "     }" +
          "     __next();" +
          "   })();" +
          " }" +
          " if(!w.__polls) w.__polls=0; w.__polls++;" +
          " if(w.__dp&&!w.__dpHandled){ w.__dpHandled=true; return 'DP:'+JSON.stringify(w.__dp); }" +
          " var __ks=w.__capturedKeys?Object.keys(w.__capturedKeys):[];" +
          " if(__ks.length!==w.__lastKeyCount){ w.__lastKeyCount=__ks.length; w.__lastKeyAt=Date.now(); }" +
          " var __expected=$expectedKeys;" +
          " if(__ks.length>0){" +
          "   var __enough=__expected>0&&__ks.length>=__expected;" +
          "   var __settled=Date.now()-(w.__lastKeyAt||0)>(__enough&&w.__directDone?1000:2200);" +
          "   if(__settled&&(__enough||w.__polls>55||(__expected===0&&w.__polls>4)))" +
          "     return JSON.stringify({k:w.__capturedKeys,o:w.__keyOrder||[],pl:w.__playlistOrder||[],p:w.__segProofs||{},kw:w._avsKw||''});" +
          " }" +
          " var __directBusy=w.__dpStarted&&!w.__dpFailed&&(Date.now()-(w.__dpAt||0)<15000);" +
          " if(__expected>0&&__ks.length<__expected&&w.__polls%3===0&&!__directBusy){" +
          "   try{var __pp=w.jwplayer&&w.jwplayer(); if(__pp&&__pp.getDuration&&__pp.seek){var __d=__pp.getDuration();" +
          "   if(__d>0){var __frac=(((w.__polls/3)%10)+0.5)/10; __pp.seek(Math.min(__d-1,Math.max(0,__d*__frac)));}}}catch(e){}" +
          " }" +
          " var __v=null; try{__v=w.document.querySelector('video');}catch(e){}" +
          " var __js=''; try{if(w.jwplayer){var __p=w.jwplayer(); if(__p&&__p.getState) __js=__p.getState();}}catch(e){}" +
          " var __href=''; try{__href=w.location.href;}catch(e){__href='x-origin';}" +
          " var __title='',__drs='',__body='',__ns=0;" +
          " try{__title=w.document.title; __drs=w.document.readyState; __ns=w.document.querySelectorAll('script').length;" +
          "__body=((w.document.body&&w.document.body.innerText)||'').replace(/\\s+/g,' ').slice(0,80);}catch(e){}" +
          " return 'DIAG fr='+(__fr?1:0)+' hooks='+(w.__hooksReady?1:0)+' rs='+(__v?__v.readyState:-1)+' paused='+(__v?__v.paused:'')+" +
          "' jw='+__js+' pl='+(w.__playlistSeen||0)+' keys='+__ks.length+' dp='+(w.__dpStarted?(w.__dpFailed?2:1):0)+' df='+(w.__directFails||0)+' tries='+(w.__playTries||0)+' kw='+((w._avsKw||'').slice(0,6))+' env='+(__env||'').slice(0,6)+' plu='+(__playlistUrl?1:0)+" +
          "' title='+__title+' drs='+__drs+' ns='+__ns+' body=['+__body+'] href='+__href.slice(0,60)+" +
          "' ua='+(((w.navigator&&w.navigator.userAgent)||'').slice(0,50)); })()"
        webView.evaluateJavascript(js) { raw ->
          val value = unquoteJson(raw)?.trim().orEmpty()
          when {
            value.startsWith("DP:") -> {
              Log.w("AvsCore", "capture dp payload=${value.length}")
              handleDirectPlaylist(value.removePrefix("DP:"))
              if (!deferred.isCompleted) handler.postDelayed({ pollCapture() }, 120)
            }
            value.startsWith("DIAG") -> {
              Log.w("AvsCore", "capture $value")
              if (!deferred.isCompleted) handler.postDelayed({ pollCapture() }, 700)
            }
            value.isNotEmpty() -> if (!deferred.isCompleted) deferred.complete(value)
            !deferred.isCompleted -> handler.postDelayed({ pollCapture() }, 700)
          }
        }
      } catch (e: Exception) {
        if (!deferred.isCompleted) deferred.complete(null)
      }
    }

    var blockedMedia = 0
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
        // The capture flow only needs the player scripts and the
        // playlist/key endpoints. The player page embeds multi-megabyte
        // artwork images and ad/analytics scripts (the ad script URL
        // gets a fresh timestamp query on every load), which would
        // otherwise pile up in the WebView HTTP/code cache and grow app
        // storage on every capture. Drop them before they hit the
        // network or disk cache.
        val headers = request?.requestHeaders.orEmpty()
        val accept = headers.entries.firstOrNull {
          it.key.equals("Accept", ignoreCase = true)
        }?.value.orEmpty()
        val dest = headers.entries.firstOrNull {
          it.key.equals("Sec-Fetch-Dest", ignoreCase = true)
        }?.value.orEmpty()
        val host = runCatching { java.net.URL(u).host }.getOrDefault("").lowercase()
        val isImage = accept.startsWith("image/") ||
          dest.equals("image", ignoreCase = true) ||
          host.endsWith("googleusercontent.com") ||
          Regex("\\.(png|jpe?g|webp|gif|avif|svg)(\\?|$)", RegexOption.IGNORE_CASE).containsMatchIn(u)
        val isAdOrAnalytics = listOf(
          "googlesyndication.com",
          "googleadservices.com",
          "doubleclick.net",
          "google-analytics.com",
          "googletagmanager.com",
          "cloudflareinsights.com"
        ).any { host == it || host.endsWith(".$it") }
        if (isImage || isAdOrAnalytics) {
          if (blockedResources < 5) {
            blockedResources++
            Log.w("AvsCore", "capture blocked resource url=${u.take(80)}")
          }
          return blockedResponse(u)
        }
        // JWPlayer/hls.js only needs the playlist for the live session
        // now; block every media segment so the capture WebView never
        // downloads video chunks (or grows its HTTP cache with them).
        // Seg-keys are tiny and fetched directly by our JS flow.
        if (blockPlayerMedia.get() && (u.contains("/hls/") || u.contains(".ts?") || u.endsWith(".ts"))) {
          if (blockedMedia < 3) {
            blockedMedia++
            Log.w("AvsCore", "capture blocked media url=${u.take(80)}")
          }
          return blockedResponse(u)
        }
        return null
      }

      override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
        super.onPageStarted(view, url, favicon)
        Log.w("AvsCore", "capture pageStarted url=${url?.take(80)}")
        view?.evaluateJavascript(hookJs) { }
      }

      override fun onPageFinished(view: WebView?, url: String?) {
        super.onPageFinished(view, url)
        Log.w("AvsCore", "capture pageFinished url=${url?.take(80)}")
        view?.evaluateJavascript(hookJs) { }
      }

      override fun onReceivedError(
        view: WebView?,
        request: WebResourceRequest?,
        error: android.webkit.WebResourceError?
      ) {
        super.onReceivedError(view, request, error)
        // Requests deliberately blocked above surface as ERR_FAILED;
        // they are expected, so keep them out of the log.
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

    val timeoutRunnable = Runnable {
      if (!deferred.isCompleted) {
        Log.w("AvsCore", "capture timed out with no seg keys (playerUrl=${!playerUrl.isNullOrBlank()})")
        deferred.complete(null)
      }
    }
    handler.postDelayed(timeoutRunnable, timeoutMs)
    // Load the live player when available: the static HTML copy was
    // fetched headlessly and may carry a degraded session whose
    // seg-key requests the edge rejects even inside a real WebView.
    // The player only serves full sessions to iframe embeds, so host
    // it in an iframe inside a data page whose base URL is the
    // player's own origin: the frame is then same-origin and the
    // poll above can drive JWPlayer and read its network hooks.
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
    pollCapture()

    try {
      val result = deferred.await()
      if (result.isNullOrEmpty()) {
        CapturedSegKeys.EMPTY
      } else {
        val obj = org.json.JSONObject(result)
        val keys = obj.optJSONObject("k")
        if (keys == null) {
          CapturedSegKeys.EMPTY
        } else {
          // Captured bodies are raw network responses: with the key
          // wrap arm active they are 17-byte wrapped keys. Unwrap
          // them here using the runtime kw and the proof recorded
          // for the same request so callers only see 16-byte keys.
          val proofs = obj.optJSONObject("p")
          val capturedKw = obj.optString("kw").ifEmpty { null }
          Log.w(
            "AvsCore",
            "capture parsed urls=${keys.length()} kw=${capturedKw?.take(6)} proofs=${proofs?.length() ?: 0}"
          )
          fun normalize(url: String, raw: ByteArray): ByteArray {
            if (raw.size != 17 || raw[0] != 1.toByte()) return raw
            val proof = proofs?.optString(url).takeUnless { it.isNullOrBlank() }
            val segId = RustCore.segKeyId(url)
            val unwrapped = if (capturedKw != null && proof != null && segId != null) {
              RustCore.unwrapSegKey(
                capturedKw.toByteArray(Charsets.US_ASCII),
                segId,
                proof.substringBefore('.'),
                raw
              )
            } else {
              null
            }
            Log.w("AvsCore", "capture unwrap seg=${segId?.take(8)} ok=${unwrapped != null}")
            return unwrapped ?: raw
          }
          val byId = mutableMapOf<String, ByteArray>()
          val byUrl = mutableMapOf<String, ByteArray>()
          keys.keys().forEach { url ->
            val arr = keys.optJSONArray(url) ?: return@forEach
            val raw = ByteArray(arr.length()) { arr.optInt(it).toByte() }
            val bytes = normalize(url, raw)
            Log.w("AvsCore", "capture key urlSeg=${RustCore.segKeyId(url)?.take(8)} rawLen=${raw.size} len=${bytes.size}")
            byUrl[url] = bytes
            val keyId = Regex("/seg-key/([A-Za-z0-9_-]+)").find(url)?.groupValues?.get(1)
            if (keyId != null) byId[keyId] = bytes
          }
          // Prefer the rendered playlist's EXT-X-KEY order when the
          // direct in-frame fetch produced it, then fall back to
          // JWPlayer's fetch order. Keys are matched by URL/seg-key id
          // (ids differ across sessions, so callers match by index).
          val ordered = mutableListOf<ByteArray>()
          val plArr = obj.optJSONArray("pl")
          val orderArr = if (plArr != null && plArr.length() > 0) plArr else obj.optJSONArray("o")
          if (orderArr != null) {
            for (i in 0 until orderArr.length()) {
              val url = orderArr.optString(i)
              val keyId = Regex("/seg-key/([A-Za-z0-9_-]+)").find(url)?.groupValues?.get(1)
              val bytes = byUrl[url] ?: (keyId?.let { byId[it] }) ?: keys.optJSONArray(url)?.let { arr ->
                normalize(url, ByteArray(arr.length()) { arr.optInt(it).toByte() })
              }
              if (bytes != null) ordered.add(bytes)
            }
          }
          CapturedSegKeys(byId = byId, ordered = ordered)
        }
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      CapturedSegKeys.EMPTY
    } finally {
      handler.removeCallbacks(timeoutRunnable)
      webView.stopLoading()
      webView.destroy()
    }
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

    if (isCloudflareChallenge(response, peekBody)) {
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

  private fun isCloudflareChallenge(response: Response, body: String): Boolean {
    val isHtml = response.header("content-type")?.contains("text/html") == true
    // Hard edge blocks (403/503/429 served by Cloudflare with an HTML
    // error page, often error 1020) lack the classic challenge markers.
    // Treat them as challenges so the WebView bypass gets a chance to
    // clear them; non-HTML error responses (e.g. API 403s) are left alone.
    val isEdgeBlock = response.code in setOf(403, 429, 503) &&
      isHtml &&
      response.header("cf-ray") != null
    val hasCfHeaders =
      response.code in 403..503 && (body.contains("cf-challenge") || body.contains("ray-id", ignoreCase = true) || response.header("cf-mitigated") == "challenge")
    val lowerBody = body.lowercase()
    val hasKeywords = lowerBody.contains("<title>just a moment...</title>") ||
      lowerBody.contains("attention required") ||
      lowerBody.contains("you have been blocked") ||
      lowerBody.contains("error code: 1020") ||
      lowerBody.contains("xác minh an toàn") ||
      lowerBody.contains("xác minh bảo mật") ||
      // Safe Verification
      lowerBody.contains("cf-browser-verification") ||
      lowerBody.contains("lỗi server") ||
      lowerBody.contains("xác minh khu vực")

    // Detection for empty title with JS redirect (Anti-bot JS challenge)
    val isJsRedirect = isHtml && body.contains("<title></title>")

    return isEdgeBlock || hasCfHeaders || hasKeywords || isJsRedirect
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
