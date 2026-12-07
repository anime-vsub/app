package git.shin.animevsub.utils

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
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

    @Volatile
    private var instance: CloudflareManager? = null

    fun getCurrentUserAgent(): String = instance?.currentUserAgent() ?: DEFAULT_USER_AGENT
  }

  init {
    instance = this
  }

  private val _bypassUrl = MutableStateFlow<String?>(null)
  val bypassUrl = _bypassUrl.asStateFlow()

  private var _userAgent = MutableStateFlow<String?>(null)
  val userAgent = _userAgent.asStateFlow()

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
    } catch (e: Exception) {
      // Cache is best-effort; playback works without it.
    }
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
    timeoutMs: Long = 30_000
  ): CapturedSegKeys = withContext(Dispatchers.Main) {
    val deferred = CompletableDeferred<String?>()
    val handler = Handler(Looper.getMainLooper())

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

    fun pollCapture() {
      if (deferred.isCompleted) return
      try {
        val js = "(function(){ if(!window.__playTries) window.__playTries=0;" +
          " if(window.__playTries<40){ window.__playTries++;" +
          " try{var q=document.querySelector('.jw-icon-display'); if(q) q.click();}catch(e){}" +
          " try{if(window.jwplayer){var p=jwplayer(); if(p&&p.play) p.play();}}catch(e){} }" +
          " var __ks=window.__capturedKeys?Object.keys(window.__capturedKeys):[];" +
          " if(__ks.length){ if(!window.__doneAt) window.__doneAt=Date.now(); if(Date.now()-window.__doneAt<3000) return ''; }" +
          " return __ks.length?JSON.stringify({k:window.__capturedKeys,o:window.__keyOrder||[]}):''; })()"
        webView.evaluateJavascript(js) { raw ->
          val value = unquoteJson(raw)?.trim().orEmpty()
          when {
            value.isNotEmpty() -> if (!deferred.isCompleted) deferred.complete(value)
            !deferred.isCompleted -> handler.postDelayed({ pollCapture() }, 700)
          }
        }
      } catch (e: Exception) {
        if (!deferred.isCompleted) deferred.complete(null)
      }
    }

    val hookJs = "if(!window.__hooksReady){window.__capturedKeys={}; window.__keyOrder=[]; window.__hooksReady=true;" +
      "(function(){var of=window.fetch; if(of){window.fetch=function(){var a=arguments;" +
      " var u=String(a[0]&&a[0].url?a[0].url:a[0]);" +
      " return of.apply(this,a).then(function(r){ try{" +
      " if(u.indexOf('seg-key')>=0 && !window.__capturedKeys[u]){ r.clone().arrayBuffer().then(function(b){ if(!window.__capturedKeys[u]){ window.__capturedKeys[u]=Array.from(new Uint8Array(b)); window.__keyOrder.push(u); } }); }" +
      " }catch(e){} return r; });};}" +
      "var oo=XMLHttpRequest.prototype.open, os=XMLHttpRequest.prototype.send;" +
      "XMLHttpRequest.prototype.open=function(m,u){this.__u=String(u); return oo.apply(this,arguments);};" +
      "XMLHttpRequest.prototype.send=function(b){ var self=this;" +
      " if(this.__u && this.__u.indexOf('seg-key')>=0 && !window.__capturedKeys[this.__u]){" +
      " this.addEventListener('load',function(){ try{ var r=self.response;" +
      " if(!window.__capturedKeys[self.__u]){ if(r instanceof ArrayBuffer){ window.__capturedKeys[self.__u]=Array.from(new Uint8Array(r)); } else if(r){ window.__capturedKeys[self.__u]=Array.from(new Uint8Array(r)); } window.__keyOrder.push(self.__u); } }" +
      " catch(e){} }); }" +
      " return os.apply(this,arguments);};})();}"

    webView.webViewClient = object : WebViewClient() {
      override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
        super.onPageStarted(view, url, favicon)
        view?.evaluateJavascript(hookJs) { }
      }

      override fun onPageFinished(view: WebView?, url: String?) {
        super.onPageFinished(view, url)
        view?.evaluateJavascript(hookJs) { }
      }
    }

    val timeoutRunnable = Runnable {
      if (!deferred.isCompleted) deferred.complete(null)
    }
    handler.postDelayed(timeoutRunnable, timeoutMs)
    webView.loadDataWithBaseURL(baseUrl, html, "text/html", "utf-8", null)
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
          val byId = mutableMapOf<String, ByteArray>()
          keys.keys().forEach { url ->
            val arr = keys.optJSONArray(url) ?: return@forEach
            val bytes = ByteArray(arr.length()) { arr.optInt(it).toByte() }
            val keyId = Regex("/seg-key/([A-Za-z0-9_-]+)").find(url)?.groupValues?.get(1)
            if (keyId != null) byId[keyId] = bytes
          }
          // JWPlayer key fetch order (= EXT-X-KEY order) as a fallback
          // when `seg-key` ids differ across sessions.
          val ordered = mutableListOf<ByteArray>()
          val orderArr = obj.optJSONArray("o")
          if (orderArr != null) {
            for (i in 0 until orderArr.length()) {
              val url = orderArr.optString(i)
              val keyId = Regex("/seg-key/([A-Za-z0-9_-]+)").find(url)?.groupValues?.get(1)
              val bytes = (keyId?.let { byId[it] }) ?: keys.optJSONArray(url)?.let { arr ->
                ByteArray(arr.length()) { arr.optInt(it).toByte() }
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
  }

  fun currentUserAgent(): String = _userAgent.value ?: DEFAULT_USER_AGENT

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
