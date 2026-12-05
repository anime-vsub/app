package git.shin.animevsub.utils

import android.os.Handler
import android.os.Looper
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
                  "return document.title.includes('Just a moment') || " +
                  "document.body.innerText.includes('cf-challenge') || " +
                  "document.body.innerText.includes('ray-id') || " +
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
    val hasCfHeaders =
      response.code in 403..503 && (body.contains("cf-challenge") || body.contains("ray-id") || response.header("cf-mitigated") == "challenge")
    val hasKeywords = body.contains("<title>Just a moment...</title>") ||
      body.contains("Xác Minh An Toàn") ||
      // Safe Verification
      body.contains("cf-browser-verification") ||
      body.contains("Lỗi Server") ||
      body.contains("Xác minh khu vực")

    // Detection for empty title with JS redirect (Anti-bot JS challenge)
    val isJsRedirect = (response.header("content-type")?.contains("text/html") == true) && body.contains("<title></title>")

    return hasCfHeaders || hasKeywords || isJsRedirect
  }
}
