package git.shin.animevsub.utils

import android.os.Handler
import android.util.Base64
import android.os.Looper
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebSettings
import android.webkit.WebViewClient
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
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

/** One coherent browser identity (UA, client hints, WebView metadata). */
data class BrowserProfile(
  val id: String,
  val userAgent: String,
  val platform: String,
  val mobile: Boolean,
  val brands: List<BrowserBrand>,
  val fullVersion: String,
  val platformVersion: String,
  val architecture: String = "",
  val model: String = ""
) {
  val secChUa: String
    get() = brands.joinToString(", ") { "\"${it.brand}\";v=\"${it.major}\"" }

  val secChUaMobile: String
    get() = if (mobile) "?1" else "?0"

  val secChUaPlatform: String
    get() = "\"$platform\""

  fun clientHints(): Map<String, String> = linkedMapOf(
    "sec-ch-ua" to secChUa,
    "sec-ch-ua-mobile" to secChUaMobile,
    "sec-ch-ua-platform" to secChUaPlatform
  )
}

data class BrowserBrand(val brand: String, val major: String, val fullVersion: String)

@Singleton
class CloudflareManager @Inject constructor(
  @param:dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context
) {
  companion object {
    private fun brandsFor(version: String) = listOf(
      BrowserBrand("Not-A.Brand", "99", "99.0.0.0"),
      BrowserBrand("Google Chrome", version, "$version.0.0.0"),
      BrowserBrand("Chromium", version, "$version.0.0.0")
    )

    private fun desktopProfile(platform: String, version: String): BrowserProfile {
      val (uaPlatform, platformVersion, osToken) = when (platform) {
        "Windows" -> Triple(
          "Windows NT 10.0; Win64; x64",
          "10.0.0",
          "Windows"
        )
        "macOS" -> Triple(
          "Macintosh; Intel Mac OS X 10_15_7",
          "10.15.7",
          "macOS"
        )
        else -> Triple(
          "X11; Linux x86_64",
          "6.8.0",
          "Linux"
        )
      }
      return BrowserProfile(
        id = "${platform.lowercase()}-chrome-$version",
        userAgent = "Mozilla/5.0 ($uaPlatform) AppleWebKit/537.36 " +
          "(KHTML, like Gecko) Chrome/$version.0.0.0 Safari/537.36",
        platform = osToken,
        mobile = false,
        brands = brandsFor(version),
        fullVersion = "$version.0.0.0",
        platformVersion = platformVersion,
        architecture = "x86"
      )
    }

    /**
     * Fresh desktop identities tried in rotation order. The edge marks
     * each WebView profile/UA environment after a few sessions and then
     * answers seg-keys with static decoys, so the app wipes the WebView
     * profile and switches to the next unused UA whenever validation
     * rejects a session.
     */
    val PROFILES: List<BrowserProfile> = listOf(
      desktopProfile("Windows", "158"),
      desktopProfile("macOS", "158"),
      desktopProfile("Linux", "158"),
      desktopProfile("Windows", "157"),
      desktopProfile("macOS", "157"),
      desktopProfile("Linux", "157"),
      desktopProfile("Windows", "156"),
      desktopProfile("macOS", "156"),
      desktopProfile("Linux", "156")
    )

    val DEFAULT_USER_AGENT: String get() = PROFILES[0].userAgent

    /** Decrypted-playlist cache lifetime: 60 days. */
    const val PLAYLIST_CACHE_TTL_MS: Long = 60L * 24 * 60 * 60 * 1000

    private const val PREFS_NAME = "avs_cf_session"
    private const val KEY_UA = "user_agent"
    private const val KEY_CLIENT_ENV = "client_env"
    private const val KEY_UA_PROFILE = "ua_profile"
    private const val KEY_PROFILE_INDEX = "profile_index"
    private const val UA_PROFILE_VERSION = 4

    @Volatile
    private var instance: CloudflareManager? = null

    fun getCurrentUserAgent(): String = instance?.currentUserAgent() ?: DEFAULT_USER_AGENT

    fun profileForUserAgent(ua: String?): BrowserProfile? = PROFILES.firstOrNull { it.userAgent == ua }

    /**
     * Apply the selected browser identity and matching
     * `navigator.userAgentData` metadata to a WebView. Android WebView
     * otherwise advertises the "Android WebView" brand and mobile
     * hints, which makes the player edge answer every seg-key request
     * with a static decoy body even when the proof is valid.
     */
    fun applyChromeUserAgent(context: android.content.Context, settings: WebSettings, ua: String) {
      val profile = profileForUserAgent(ua) ?: PROFILES[0]
      settings.userAgentString = profile.userAgent
      val brandList = profile.brands.map { brand ->
        UserAgentMetadata.BrandVersion.Builder()
          .setBrand(brand.brand)
          .setMajorVersion(brand.major)
          .setFullVersion(brand.fullVersion)
          .build()
      }
      val metadataBuilder = UserAgentMetadata.Builder()
        .setBrandVersionList(brandList)
        .setFullVersion(profile.fullVersion)
        .setMobile(profile.mobile)
        .setPlatform(profile.platform)
        .setPlatformVersion(profile.platformVersion)
        .setArchitecture(profile.architecture)
      if (profile.model.isNotEmpty()) metadataBuilder.setModel(profile.model)
      runCatching { WebSettingsCompat.setUserAgentMetadata(settings, metadataBuilder.build()) }
    }
  }

  private val _bypassUrl = MutableStateFlow<String?>(null)
  val bypassUrl = _bypassUrl.asStateFlow()

  private var _userAgent = MutableStateFlow<String?>(null)
  val userAgent = _userAgent.asStateFlow()

  @Volatile
  private var clientEnvCache: String? = null

  init {
    instance = this
    // Restore the persisted browser profile so a clearance cookie and
    // rendered session stay coherent across process restarts.
    runCatching {
      val prefs = context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
      val profileChanged = prefs.getInt(KEY_UA_PROFILE, 1) != UA_PROFILE_VERSION
      var index = if (profileChanged) 0 else prefs.getInt(KEY_PROFILE_INDEX, 0)
      if (index !in PROFILES.indices) index = 0
      profileIndex = index
      _userAgent.value = PROFILES[index].userAgent
      prefs.edit()
        .putInt(KEY_UA_PROFILE, UA_PROFILE_VERSION)
        .putInt(KEY_PROFILE_INDEX, index)
        .putString(KEY_UA, PROFILES[index].userAgent)
        .apply()
      if (profileChanged) {
        prefs.edit().remove(KEY_CLIENT_ENV).apply()
        // Clearance cookies and WebView storage are bound to the old
        // User-Agent/profile, so drop all of them together with the
        // cached environment fingerprint.
        Handler(Looper.getMainLooper()).post {
          clearWebViewStorage()
        }
      }
    }
  }

  @Volatile
  private var profileIndex: Int = 0

  fun currentProfile(): BrowserProfile = PROFILES[profileIndex.coerceIn(PROFILES.indices)]

  fun clientHintsForUserAgent(ua: String? = null): Map<String, String> = (profileForUserAgent(ua ?: currentProfile().userAgent) ?: currentProfile()).clientHints()

  /**
   * Shared visibility/focus/layout shim injected at document start into
   * every headless WebView. The provider edge only serves the playlist
   * when the player reports a visible, focused document with a non-zero
   * layout, which an uncomposed WebView never does.
   */
  private val visibilityShim: String? by lazy {
    runCatching {
      context.assets.open("avs-visibility-shim.js").bufferedReader().use { it.readText() }
    }.getOrNull()
  }

  /**
   * Media capture hook injected at document start so it wraps the page's
   * MediaSource/SourceBuffer before hls.js creates them. The hook tees the
   * decrypted chunks the page itself appends after its own key handling.
   */
  private val mediaCaptureShim: String? by lazy {
    runCatching {
      context.assets.open("avs-media-capture.js").bufferedReader().use { it.readText() }
    }.getOrNull()
  }

  /**
   * postMessage bridge for a cross-origin player iframe: the wrapper on the
   * site origin cannot reach into the frame document, so the frame reports
   * its media state and accepts play/seek commands over the message channel.
   */
  private val frameControlShim: String? by lazy {
    runCatching {
      context.assets.open("avs-frame-control.js").bufferedReader().use { it.readText() }
    }.getOrNull()
  }

  internal fun installFrameControlShim(webView: WebView) {
    val shim = frameControlShim ?: return
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
    runCatching { WebViewCompat.addDocumentStartJavaScript(webView, shim, setOf("*")) }
  }

  /**
   * Console guard injected at document start so the page's anti-debug
   * script cannot trap object getters/toString or measure slow WebView
   * console table formatting.
   */
  private val consoleGuardShim: String? by lazy {
    runCatching {
      context.assets.open("avs-console-guard.js").bufferedReader().use { it.readText() }
    }.getOrNull()
  }

  /**
   * Register the visibility shim as a document-start script so it runs
   * before the player loader and cannot be observed by page-level checks.
   */
  internal fun installVisibilityShim(webView: WebView) {
    val shim = visibilityShim ?: return
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
    runCatching { WebViewCompat.addDocumentStartJavaScript(webView, shim, setOf("*")) }
  }

  /** Register the anti-debug console guard before any page script runs. */
  internal fun installConsoleGuard(webView: WebView) {
    val shim = consoleGuardShim ?: return
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
    runCatching { WebViewCompat.addDocumentStartJavaScript(webView, shim, setOf("*")) }
  }

  /** Register the MSE capture hook in every frame of [webView]. */
  internal fun installMediaCaptureShim(webView: WebView) {
    val shim = mediaCaptureShim ?: return
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
    runCatching { WebViewCompat.addDocumentStartJavaScript(webView, shim, setOf("*")) }
  }

  /**
   * Build a self-contained evaluateJavascript wrapper that runs the shared
   * capture agent against the rendered player frame (same-origin iframe if
   * present, otherwise the top document), initializes it with the shared
   * profile, and returns the result of [call].
   */
  internal fun buildAgentCallScript(call: String, useIframe: Boolean = false): String? {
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

  internal suspend fun evalWebView(webView: WebView, script: String, timeoutMs: Long = 2500): String? = withTimeoutOrNull(timeoutMs) {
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
    return showBypassDialog(url)
  }

  /**
   * Skip the headless attempt and show the interactive WebView immediately.
   * Used when a hidden capture iframe reports a Cloudflare challenge that
   * requires the user to solve a captcha.
   */
  suspend fun startVisibleBypass(url: String): Boolean = showBypassDialog(url)

  private suspend fun showBypassDialog(url: String): Boolean {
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
      applyChromeUserAgent(context, settings, currentUserAgent())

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

    // The player document renders inside a same-origin wrapper without a
    // cf_clearance cookie; do not send the user through a visible bypass
    // dialog unless the rendered document actually shows a challenge.
    val playerHost = runCatching { java.net.URL(url).host }.getOrNull()

    val probeJs = buildAgentCallScript(
      // The player document exposes its globals in the frame that hosts it,
      // and `loadUrl` renders it top-level where the edge answers
      // "Video chỉ có thể phát trong iframe". Read the embedded frame when
      // the wrapper page is driving the render.
      "var __w=w;try{if(w.__avsFrame&&w.__avsFrame.contentWindow)__w=w.__avsFrame.contentWindow;}catch(e){}" +
        "var __r=null;try{__r=__w.__avsPageAgent.probeMarkers({profile:__w.__avsProfile});}catch(e){}" +
        "var __kw='';try{__kw=String(__w._avsKw||'');}catch(e){}" +
        "return JSON.stringify({" +
        "challenge:Boolean(__r&&__r.challenge)," +
        "agent:!!__w.__avsPageAgent," +
        "kw:__kw," +
        "ready:String(__w.document.readyState)});"
    ) ?: return@withContext null
    val harvestJs = buildAgentCallScript(
      "var __w=w;try{if(w.__avsFrame&&w.__avsFrame.contentWindow)__w=w.__avsFrame.contentWindow;}catch(e){}" +
        "var __s={};try{__s=__w.__avsPageAgent.readSession({profile:__w.__avsProfile})||{};}catch(e){}" +
        "var __kw=__s.kw||'';try{if(!__kw)__kw=String(__w._avsKw||'');}catch(e){}" +
        "var __kt=__s.kwT||'';try{if(!__kt)__kt=__w._avsKwT||'';}catch(e){}" +
        "var __html='';try{__html=__w.document.documentElement.outerHTML;}catch(e){}" +
        "return JSON.stringify([__html,__s.pv||'',__s.sk||'',__kw,__kt]);"
    ) ?: return@withContext null

    val anchorUrl = playerHost?.let { "https://$it/__avs_anchor__" }
    val wrapperHtml = if (anchorUrl != null) {
      "<!doctype html><html><head><meta charset=\"utf-8\">" +
        "<style>html,body{margin:0;height:100%;background:#000}" +
        "iframe{border:0;width:100%;height:100%}</style></head><body>" +
        "<iframe id=\"avsFrame\" allow=\"autoplay; fullscreen\" " +
        "src=\"" + url.replace("\"", "&quot;") + "\"></iframe>" +
        "<script>window.__avsFrame=document.getElementById('avsFrame');</script>" +
        "</body></html>"
    } else {
      null
    }
    val webView = WebView(context).apply {
      settings.javaScriptEnabled = true
      settings.domStorageEnabled = true
      settings.mediaPlaybackRequiresUserGesture = false
      applyChromeUserAgent(context, settings, currentUserAgent())
      CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
      installVisibilityShim(this)
      webChromeClient = object : WebChromeClient() {
        override fun onConsoleMessage(msg: ConsoleMessage?): Boolean {
          val text = msg?.message().orEmpty()
          if (text.startsWith("AVSDBG ")) {
            Log.w("AvsCore", text.take(1400))
          }
          return true
        }
      }
      webViewClient = object : WebViewClient() {
        override fun shouldInterceptRequest(
          view: WebView?,
          request: WebResourceRequest?
        ): WebResourceResponse? {
          val u = request?.url?.toString() ?: return null
          if (anchorUrl != null && request.isForMainFrame && u == anchorUrl && wrapperHtml != null) {
            return WebResourceResponse(
              "text/html",
              "utf-8",
              200,
              "OK",
              mapOf("Cache-Control" to "no-store"),
              wrapperHtml.toByteArray(Charsets.UTF_8).inputStream()
            )
          }
          return null
        }

        override fun onPageFinished(view: WebView?, finishedUrl: String?) {
          super.onPageFinished(view, finishedUrl)
          Log.w("AvsCore", "rendered player pageFinished url=${finishedUrl?.take(80)}")
          scheduleCheck(view)
        }

        override fun onReceivedHttpError(
          view: WebView?,
          request: WebResourceRequest?,
          errorResponse: WebResourceResponse?
        ) {
          super.onReceivedHttpError(view, request, errorResponse)
          val u = request?.url?.toString().orEmpty()
          if (u.contains("/player/")) {
            Log.w(
              "AvsCore",
              "rendered player httpError url=${u.take(90)} code=${errorResponse?.statusCode}"
            )
          }
        }

        private fun scheduleCheck(view: WebView?) {
          if (view == null || deferred.isCompleted) return
          // Poll until the interstitial is gone. A missing agent must not
          // stall the loop forever: when the agent failed to install the
          // page is still readable directly, so harvest it instead.
          val runnable = object : Runnable {
            override fun run() {
              val target = view ?: return
              if (deferred.isCompleted) return
              target.evaluateJavascript(probeJs) { raw ->
                if (deferred.isCompleted) return@evaluateJavascript
                val state = runCatching { JSONObject(unquoteJson(raw)) }.getOrNull()
                val challenge = state?.optBoolean("challenge") ?: true
                val agentReady = state?.optBoolean("agent") ?: false
                val hasKw = state?.optString("kw").orEmpty().isNotEmpty()
                if (!challenge) {
                  harvest(target)
                } else if (!agentReady && hasKw) {
                  // No challenge detected and the raw global is present.
                  harvest(target)
                } else {
                  handler.postDelayed(this, 1500)
                }
              }
            }
          }
          handler.postDelayed(runnable, 1500)
        }

        private fun harvest(view: WebView?) {
          val target = view ?: run { deferred.complete(null); return }
          target.evaluateJavascript(harvestJs) { result ->
            val parsed = parseRenderedPlayer(unquoteJson(result), currentUserAgent()) // normalized UA
            if (parsed == null) {
              // One retry: the page may still be assembling the loader.
              handler.postDelayed({
                if (!deferred.isCompleted) deferred.complete(null)
              }, 2500)
            } else if (!deferred.isCompleted) {
              deferred.complete(parsed)
            } else {
              // A late harvest after the timeout: keep the WebView alive
              // no longer than needed.
            }
          }
        }
      }
    }

    // The edge refuses a top-level navigation with "Video chỉ có thể phát
    // trong iframe" (403): the player document only renders when it is
    // embedded. Serve a tiny anchor document from the player's own origin
    // (intercepted locally) and embed the real player in an iframe, which
    // satisfies both the embed check and the origin's cookie policy so
    // cf_clearance is attached to the frame's requests.
    if (anchorUrl != null) {
      webView.loadUrl(anchorUrl)
    } else {
      webView.loadUrl(url)
    }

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
      // Drop queued polls before tearing the WebView down, otherwise the
      // pending runnables call into a destroyed instance.
      handler.removeCallbacksAndMessages(null)
      webView.stopLoading()
      webView.destroy()
    }
  }

  private fun parseRenderedPlayer(result: String?, userAgent: String?): RenderedPlayer? {
    if (result.isNullOrBlank() || result == "null") return null
    return try {
      val arr = org.json.JSONArray(result)
      val html = arr.optString(0)
      if (html.isEmpty()) {
        null
      } else {
        // The live `_avsKwT = [serverEpoch, Date.now()]` pair lets the
        // seg-key proof derive the same time token the page loader uses
        // instead of approximating the page load clock from HTML fetch time.
        val kwTArray = arr.optJSONArray(4)
        val kwT = kwTArray?.optLong(0)?.takeIf { it > 0 }
        val kwTLoadMs = kwTArray?.optLong(1)?.takeIf { it > 0 }
        RenderedPlayer(
          html = html,
          pv = arr.optString(1).ifEmpty { null },
          sk = arr.optString(2).ifEmpty { null },
          kw = arr.optString(3).ifEmpty { null },
          userAgent = userAgent?.ifBlank { null },
          kwT = kwT,
          kwTLoadMs = kwTLoadMs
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
      applyChromeUserAgent(context, settings, currentUserAgent())
      installVisibilityShim(this)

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
      applyChromeUserAgent(context, settings, currentUserAgent())
      installVisibilityShim(this)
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
  /** Parse the live page's _avsKwT = [serverEpoch, loadMs] value. */
  private fun parseKwT(raw: Any?): Pair<Long?, Long?> {
    var value = raw
    if (value is String) {
      value = runCatching { JSONArray(value) }.getOrNull()
    }
    if (value is JSONArray) {
      val epoch = value.optLong(0, 0L).takeIf { it > 0 }
      val load = value.optLong(1, 0L).takeIf { it > 0 }
      return epoch to load
    }
    return null to null
  }

  /**
   * Open a persistent hidden player page and return a live capture session
   * whose locally exposed HLS playlist streams the decrypted fMP4 chunks the
   * page itself appends to MSE.
   */
  @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
  suspend fun startLiveCapture(
    playerUrl: String,
    baseUrl: String?
  ): LiveMediaCapture = LiveMediaCapture.start(context, this, playerUrl, baseUrl)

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
      applyChromeUserAgent(context, settings, currentUserAgent())
      // The captured player session must be allowed to start playback and
      // discover its playlist without a real tap.
      settings.mediaPlaybackRequiresUserGesture = false
      // Skip images and use a fresh cache for this short-lived capture
      // WebView so repeated captures do not grow storage.
      settings.blockNetworkImage = false
      settings.cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
      installVisibilityShim(this)
      installMediaCaptureShim(this)
      webChromeClient = object : WebChromeClient() {
        override fun onConsoleMessage(msg: ConsoleMessage?): Boolean {
          val text = msg?.message().orEmpty()
          if (text.startsWith("AVS_MSE ")) {
            Log.w("AvsCore", text.take(600))
          }
          return true
        }
      }
    }
    CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
    val widthSpec = android.view.View.MeasureSpec.makeMeasureSpec(1280, android.view.View.MeasureSpec.EXACTLY)
    val heightSpec = android.view.View.MeasureSpec.makeMeasureSpec(720, android.view.View.MeasureSpec.EXACTLY)
    webView.measure(widthSpec, heightSpec)
    webView.layout(0, 0, 1280, 720)

    val capturePlayerHost = playerUrl?.let { runCatching { java.net.URL(it).host }.getOrNull() }
    val captureAnchorUrl = capturePlayerHost?.let { "https://$it/__avs_anchor__" }
    val captureWrapperHtml = if (captureAnchorUrl != null && playerUrl != null) {
      val safeUrl = playerUrl.replace("&", "&amp;").replace("\"", "%22")
      "<html><head><meta name=\"viewport\" content=\"width=device-width\"></head>" +
        "<body style=\"margin:0;background:#000\">" +
        "<iframe id=\"avs-frame\" src=\"$safeUrl\" " +
        "style=\"position:fixed;left:0;top:0;width:1280px;height:720px;border:0\" allowfullscreen></iframe>" +
        "</body></html>"
    } else {
      null
    }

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
        if (captureAnchorUrl != null &&
          request?.isForMainFrame == true &&
          u == captureAnchorUrl &&
          captureWrapperHtml != null
        ) {
          return WebResourceResponse(
            "text/html",
            "utf-8",
            200,
            "OK",
            mapOf("Cache-Control" to "no-store"),
            captureWrapperHtml.toByteArray(Charsets.UTF_8).inputStream()
          )
        }
        val headers = request?.requestHeaders.orEmpty()
        val accept = headers.entries.firstOrNull {
          it.key.equals("Accept", ignoreCase = true)
        }?.value.orEmpty()
        val dest = headers.entries.firstOrNull {
          it.key.equals("Sec-Fetch-Dest", ignoreCase = true)
        }?.value.orEmpty()
        if (u.contains("/seg-key/") || u.contains("/playlist/")) {
          val summary = headers.entries
            .filterNot { it.key.equals("cookie", ignoreCase = true) }
            .joinToString("; ") { "${it.key}=${it.value.take(120)}" }
          Log.w(
            "AvsCore",
            "capture req ${if (u.contains("/seg-key/")) "seg" else "pl"} " +
              "cookie=${headers.keys.any { it.equals("Cookie", true) }} $summary"
          )
        }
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
      // Navigate straight to the local same-origin wrapper: the player
      // iframe renders without a cf_clearance cookie, so requesting the
      // host clearance here only pops a needless bypass dialog.
      val anchor = captureAnchorUrl
      if (anchor != null) {
        Log.w("AvsCore", "capture loading player iframe anchor=$anchor")
        webView.loadUrl(anchor)
      } else {
        webView.loadDataWithBaseURL(baseUrl, html, "text/html", "utf-8", null)
      }
    } else {
      webView.loadDataWithBaseURL(baseUrl, html, "text/html", "utf-8", null)
    }

    val deadline = android.os.SystemClock.uptimeMillis() + timeoutMs
    var fetchStarted = false
    var captureProcessed = false
    var diagStarted = false
    var diagFinished = false
    var diagDeadline = 0L
    var slots: List<git.shin.animevsub.data.remote.api_hidden.PlaylistKeySlotData> = emptyList()
    var decryptedPlaylist: String? = null
    var lastDiag = ""
    var captureError: String? = null
    var captured = CapturedSegKeys.EMPTY
    var proofData: List<git.shin.animevsub.data.remote.api_hidden.SegProofData> = emptyList()
    var kwBytes = ByteArray(0)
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
            captureError = obj.optString("error").takeIf { it.isNotBlank() }
            Log.w("AvsCore", "capture playlist failed: $captureError")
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
          decryptedPlaylist = decrypted
          if (slots.isEmpty()) {
            Log.w("AvsCore", "capture no seg-key slots")
            break
          }
          val envProbe = evalWebView(
            webView,
            "JSON.stringify({ua:navigator.userAgent,plat:navigator.platform," +
              "uad:navigator.userAgentData?{brands:navigator.userAgentData.brands," +
              "platform:navigator.userAgentData.platform,mobile:navigator.userAgentData.mobile}:null," +
              "mtp:navigator.maxTouchPoints,wd:navigator.webdriver,ch:typeof window.chrome," +
              "vendor:navigator.vendor,screen:[screen.width,screen.height,devicePixelRatio]," +
              "lang:navigator.language,cores:navigator.hardwareConcurrency})",
            2500
          )
          Log.w("AvsCore", "capture env $envProbe")
          // Compute proofs from the captured session kw, exactly like the
          // desktop extension: page XHR hooks transform responses using
          // their own state and can hand back static decoy keys, whereas
          // an explicit proof lets us verify and unwrap the raw response.
          kwBytes = kw.toByteArray(Charsets.US_ASCII)
          val (serverEpoch, loadMs) = parseKwT(pl.opt("kwT"))
          Log.w(
            "AvsCore",
            "DIAG kwT epoch=$serverEpoch load=$loadMs now=${System.currentTimeMillis()} " +
              "raw=${pl.opt("kwT").toString().take(80)}"
          )
          proofData = slots.map { slot ->
            val nonce = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
            RustCore.makeSegProof(
              kwBytes,
              slot.segId,
              nonce,
              serverEpoch,
              loadMs ?: System.currentTimeMillis()
            )
          }
          Log.w(
            "AvsCore",
            "DIAG proof0 b3=${proofData.firstOrNull()?.b3} " +
              "half1Len=${proofData.firstOrNull()?.half1?.length} segIdLen=${slots.firstOrNull()?.segId?.length}"
          )
          val envForKeys = envHash ?: currentClientEnv()
          val items = JSONArray()
          slots.forEachIndexed { index, slot ->
            val item = JSONObject().put("url", slot.uri)
            val proof = proofData.getOrNull(index)
            if (proof != null && proof.proof.isNotEmpty()) item.put("proof", proof.proof)
            if (!envForKeys.isNullOrBlank()) item.put("env", envForKeys)
            items.put(item)
          }
          val expectedKwJs = JSONObject.quote(kw)
          val fetchCall = "w.__avsFetchResult=null;" +
            "w.__avsPageAgent.fetchResources({profile:w.__avsProfile," +
            "expectedKw:$expectedKwJs, items:$items})" +
            ".then(function(r){w.__avsFetchResult=r;})" +
            ".catch(function(e){w.__avsFetchResult={ok:false,error:String(e)};});return 'started';"
          val fetchJs = buildAgentCallScript(fetchCall, useIframe = true) ?: break
          evalWebView(webView, fetchJs, 2500)
          fetchStarted = true
          delay(200)
          continue
        }
        if (fetchStarted && !captureProcessed) {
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
            val rawBodies = mutableListOf<ByteArray>()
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
                val rawBody = Base64.decode(b64, Base64.DEFAULT)
                rawBodies.add(rawBody)
                val proof = proofData.getOrNull(i)
                val key = if (proof != null && proof.proof.isNotEmpty()) {
                  RustCore.unwrapSegKey(
                    kwBytes,
                    slot.segId,
                    proof.half1,
                    proof.b3,
                    rawBody
                  )
                } else {
                  rawBody.takeIf { it.size == 16 }
                }
                val rawHash = java.security.MessageDigest.getInstance("SHA-256")
                  .digest(rawBody).take(6).joinToString("") { "%02x".format(it) }
                Log.w(
                  "AvsCore",
                  "DIAG capture key idx=${slot.index} rawLen=${rawBody.size} rawHash=$rawHash " +
                    "tag=${rawBody.firstOrNull()?.toInt()?.and(0xff)} " +
                    "key=${key?.take(4)?.joinToString("") { "%02x".format(it) }}"
                )
                if (key != null && key.size == 16) {
                  byId[slot.segId] = key
                  ordered.add(key)
                } else {
                  Log.w(
                    "AvsCore",
                    "capture key invalid idx=${slot.index} seg=${slot.segId.take(8)} len=${rawBody.size}"
                  )
                }
              }
            }
            Log.w(
              "AvsCore",
              "DIAG raw bodies=${rawBodies.size} allSame=" +
                (rawBodies.size > 1 && rawBodies.all { it.contentEquals(rawBodies.first()) })
            )
            captured = CapturedSegKeys(byId = byId, ordered = ordered, playlist = decryptedPlaylist)
            captureProcessed = true
            val firstSlot = slots.firstOrNull()
            if (firstSlot != null) {
              val quotedUrl = JSONObject.quote(firstSlot.uri)
              val diagCall = "w.__avsDiagXhr=null;w.__avsDiagDirect=null;" +
                "w.__avsPageAgent.fetchViaPageXhr({profile:w.__avsProfile," +
                "items:[{url:$quotedUrl}]})" +
                ".then(function(r){w.__avsDiagXhr=r;})" +
                ".catch(function(e){w.__avsDiagXhr={ok:false,error:String(e)};});" +
                "w.__avsPageAgent.fetchResources({profile:w.__avsProfile," +
                "items:[{url:$quotedUrl}]})" +
                ".then(function(r){w.__avsDiagDirect=r;})" +
                ".catch(function(e){w.__avsDiagDirect={ok:false,error:String(e)};});" +
                "return 'started';"
              val diagJs = buildAgentCallScript(diagCall, useIframe = true)
              if (diagJs != null) evalWebView(webView, diagJs, 2500)
              diagStarted = true
              diagDeadline = android.os.SystemClock.uptimeMillis() + 8_000
            } else {
              diagFinished = true
              fetchResultsDone = true
            }
          }
        } else if (fetchStarted && captureProcessed && diagStarted && !diagFinished) {
          val diagPoll = "return JSON.stringify({xhr:w.__avsDiagXhr||null,direct:w.__avsDiagDirect||null});"
          val diagPollJs = buildAgentCallScript(diagPoll, useIframe = true)
          val raw = if (diagPollJs != null) evalWebView(webView, diagPollJs, 2500) else null
          val obj = raw?.takeIf { it.isNotBlank() }?.let { runCatching { JSONObject(it) }.getOrNull() }
          val xhrObj = obj?.optJSONObject("xhr")
          val directObj = obj?.optJSONObject("direct")
          if ((xhrObj != null && directObj != null) ||
            android.os.SystemClock.uptimeMillis() >= diagDeadline
          ) {
            if (xhrObj != null) {
              val res0 = xhrObj.optJSONArray("resources")?.optJSONObject(0)
              val bytes = res0?.optString("data")?.takeIf { it.isNotEmpty() }
                ?.let { Base64.decode(it, Base64.DEFAULT) }
              Log.w(
                "AvsCore",
                "DIAG pageXhr ok=${xhrObj.optBoolean("ok")} status=${res0?.optInt("status")} " +
                  "len=${bytes?.size} head=${bytes?.take(4)?.joinToString("") { "%02x".format(it) }} " +
                  "err=${xhrObj.optString("error").take(60)}"
              )
            } else {
              Log.w("AvsCore", "DIAG pageXhr pending/error")
            }
            if (directObj != null) {
              val res0 = directObj.optJSONArray("resources")?.optJSONObject(0)
              val bytes = res0?.optString("data")?.takeIf { it.isNotEmpty() }
                ?.let { Base64.decode(it, Base64.DEFAULT) }
              val hash = bytes?.let {
                java.security.MessageDigest.getInstance("SHA-256")
                  .digest(it).take(6).joinToString("") { b -> "%02x".format(b) }
              }
              Log.w(
                "AvsCore",
                "DIAG direct ok=${directObj.optBoolean("ok")} status=${res0?.optInt("status")} " +
                  "len=${bytes?.size} tag=${bytes?.firstOrNull()?.toInt()?.and(0xff)} hash=$hash " +
                  "err=${directObj.optString("error").take(60)}"
              )
            } else {
              Log.w("AvsCore", "DIAG direct pending/error")
            }
            diagFinished = true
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
    if (captured.error == null && captureError != null) {
      captured = captured.copy(error = captureError)
    }
    Log.w(
      "AvsCore",
      "capture done byId=${captured.byId.size} ordered=${captured.ordered.size} " +
        "playlist=${!captured.playlist.isNullOrEmpty()} expected=$expectedKeys" +
        (captured.error?.let { " error=$it" } ?: "")
    )
    captured
  }

  /** evaluateJavascript trả về chuỗi JSON (có dấu ngoặc kép) → bóc ra. */
  internal fun unquoteJson(raw: String?): String? {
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

  /**
   * The player edge answers WebView and Android Chrome profiles with a
   * static decoy seg-key body. Only a selected desktop profile is used,
   * and [updateUserAgent] never downgrades it back to the platform
   * WebView agent (that agent is one of the rejected identities).
   */
  fun updateUserAgent(ua: String) {
    val matched = PROFILES.indexOfFirst { it.userAgent == ua }
    if (matched < 0) return
    profileIndex = matched
    _userAgent.value = PROFILES[matched].userAgent
    runCatching {
      context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
        .edit()
        .putInt(KEY_PROFILE_INDEX, matched)
        .putString(KEY_UA, PROFILES[matched].userAgent)
        .apply()
    }
  }

  fun currentUserAgent(): String = currentProfile().userAgent

  /**
   * Delete all state that makes up the WebView browser profile:
   * cookies, DOM storage, IndexedDB/WebSQL, service-worker storage,
   * form/auth data, HTTP cache and the cached environment hash.
   */
  private fun clearWebViewStorage() {
    runCatching {
      CookieManager.getInstance().removeAllCookies(null)
      CookieManager.getInstance().removeSessionCookies(null)
      CookieManager.getInstance().flush()
    }
    runCatching {
      android.webkit.WebStorage.getInstance().deleteAllData()
    }
    runCatching {
      val db = android.webkit.WebViewDatabase.getInstance(context)
      db.clearFormData()
      db.clearHttpAuthUsernamePassword()
      db.clearUsernamePassword()
    }
  }

  private suspend fun wipeWebViewProfile() {
    withTimeoutOrNull(2_000) {
      suspendCancellableCoroutine<Unit> { continuation ->
        runCatching {
          CookieManager.getInstance().removeAllCookies {
            if (continuation.isActive) continuation.resume(Unit)
          }
        }.onFailure {
          if (continuation.isActive) continuation.resume(Unit)
        }
      }
    }
    clearWebViewStorage()
    runCatching {
      val probe = WebView(context)
      probe.clearCache(true)
      probe.clearHistory()
      probe.clearFormData()
      probe.destroy()
    }
    clearWebViewStorage()
  }

  /**
   * Switch to the next fresh browser profile, wipe the WebView profile
   * (cookies, storage, cache) and persist the new User-Agent so the
   * blocked identity is not reused on the next request.
   */
  suspend fun rotateProfile(reason: String): BrowserProfile = withContext(Dispatchers.Main) {
    val next = (profileIndex + 1) % PROFILES.size
    profileIndex = next
    val profile = PROFILES[next]
    _userAgent.value = profile.userAgent
    clientEnvCache = null
    runCatching {
      context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
        .edit()
        .putInt(KEY_PROFILE_INDEX, next)
        .putString(KEY_UA, profile.userAgent)
        .remove(KEY_CLIENT_ENV)
        .apply()
    }
    wipeWebViewProfile()
    Log.w("AvsCore", "rotated browser profile to ${profile.id} reason=$reason")
    profile
  }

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
  val kw: String?,
  /** User-Agent the page was rendered with; seg-key proofs are bound to it. */
  val userAgent: String?,
  /** Server epoch seconds from the live `_avsKwT[0]`. */
  val kwT: Long? = null,
  /** Page-load `Date.now()` from the live `_avsKwT[1]`. */
  val kwTLoadMs: Long? = null
)

/** Result of capturing seg-key keys from a JWPlayer session. */
data class CapturedSegKeys(
  /** key by `seg-key` id */
  val byId: Map<String, ByteArray> = emptyMap(),
  /** key by JWPlayer fetch order (matches EXT-X-KEY order in the playlist) */
  val ordered: List<ByteArray> = emptyList(),
  /** decrypted playlist text as captured from the live page session */
  val playlist: String? = null,
  /** capture failure reason reported by the page agent or transport */
  val error: String? = null
) {
  companion object { val EMPTY = CapturedSegKeys() }
}
