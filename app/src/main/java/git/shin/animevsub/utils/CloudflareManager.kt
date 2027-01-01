package git.shin.animevsub.utils

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.util.Log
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
import org.mozilla.geckoview.StorageController
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/** One coherent browser identity (UA, client hints, Gecko session metadata). */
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
    private val GECKO_PROFILE_CLEAR_FLAGS =
      StorageController.ClearFlags.COOKIES or
        StorageController.ClearFlags.DOM_STORAGES or
        StorageController.ClearFlags.SITE_DATA or
        StorageController.ClearFlags.AUTH_SESSIONS or
        StorageController.ClearFlags.SITE_SETTINGS or
        StorageController.ClearFlags.NETWORK_CACHE or
        StorageController.ClearFlags.IMAGE_CACHE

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
     * each Gecko profile/UA environment after a few sessions and then
     * answers seg-keys with static decoys, so the app wipes the Gecko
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

    /** Cold-start Gecko extension install can take several seconds. */
    private const val EXTENSION_READY_TIMEOUT_MS = 20_000L

    @Volatile
    private var instance: CloudflareManager? = null

    fun getCurrentUserAgent(): String = instance?.currentUserAgent() ?: DEFAULT_USER_AGENT

    fun profileForUserAgent(ua: String?): BrowserProfile? = PROFILES.firstOrNull { it.userAgent == ua }
  }

  private val _bypassUrl = MutableStateFlow<String?>(null)
  val bypassUrl = _bypassUrl.asStateFlow()

  private var _userAgent = MutableStateFlow<String?>(null)
  val userAgent = _userAgent.asStateFlow()

  @Volatile
  private var clientEnvCache: String? = null

  init {
    instance = this
    runCatching { GeckoCookieStore.init(context) }
    runCatching { RustCore.init(context) }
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
        // Clearance cookies and browser storage are bound to the old
        // User-Agent/profile, so drop all of them together with the
        // cached environment fingerprint.
        Handler(Looper.getMainLooper()).post {
          clearBrowserStorage()
        }
      }
    }
  }

  @Volatile
  private var profileIndex: Int = 0

  fun currentProfile(): BrowserProfile = PROFILES[profileIndex.coerceIn(PROFILES.indices)]

  fun clientHintsForUserAgent(ua: String? = null): Map<String, String> = (profileForUserAgent(ua ?: currentProfile().userAgent) ?: currentProfile()).clientHints()

  /**
   * Build a self-contained JS invocation that runs the shared capture agent
   * against the current document, initializes it with the shared profile, and
   * returns the result of [call]. The owner selects the target Gecko frame
   * (top document or player iframe) before evaluating the script.
   */
  internal fun buildAgentCallScript(call: String, useIframe: Boolean = false): String? {
    val profile = RustCore.captureProfile() ?: return null
    val agent = RustCore.captureAgentScript() ?: return null
    val target = if (useIframe) {
      "var w=window;" +
        "try{var __fr=document.querySelector('iframe');" +
        "if(__fr&&__fr.contentWindow){w=__fr.contentWindow;" +
        "if(!w.__avsPageAgent&&typeof window.__avsCreatePageAgent==='function'){window.__avsCreatePageAgent(w);}" +
        "if(!w.__avsPageAgent&&w.__avsPageAgentInstance){w.__avsPageAgent=w.__avsPageAgentInstance;}}}catch(e){}"
    } else {
      "var w=window;"
    }
    // The native capture agent bundled in libavs_core.so predates
    // `_avsKeyWrapArm` wiring in fetchViaPageXhr. Patch it on the live
    // window so seg-key XHRs get the loader's `X-Seg-Proof` header and
    // response unwrapping; without this the edge answers with decoy keys.
    val armPatch =
      "try{if(w.__avsPageAgent&&!w.__avsPageAgent.__avsArmPatched&&" +
        "typeof w._avsKeyWrapArm==='function'){" +
        "var __a=w.__avsPageAgent,__orig=__a.fetchViaPageXhr;" +
        "__a.__avsArmPatched=true;" +
        "if(typeof __orig==='function'){" +
        "__a.fetchViaPageXhr=function(spec){" +
        "var __X=w.XMLHttpRequest," +
        "__restore=function(){try{w.XMLHttpRequest=__X;}catch(e){}};" +
        "if(!__X)return __orig.call(__a,spec);" +
        "function __AX(){var x=new __X(),u='',o=x.open,s=x.send,h={},sh=x.setRequestHeader;" +
        "try{x.setRequestHeader=function(k,v){try{h[String(k)]=String(v).slice(0,90);}catch(e){}return sh.apply(x,arguments);};}catch(e){}" +
        "x.open=function(m,url){try{u=String(url||'');}catch(e){}return o.apply(x,arguments);};" +
        "x.send=function(){try{w.__avsArmCount=(w.__avsArmCount||0)+1;" +
        "if(u&&!x._avsKwArmed&&typeof w._avsKeyWrapArm==='function')" +
        "w._avsKeyWrapArm(x,u);w.__avsLastHeaders=h;}catch(e){w.__avsArmErr=String(e);}" +
        "return s.apply(x,arguments);};" +
        "return x;}" +
        "try{w.XMLHttpRequest=__AX;}catch(e){return __orig.call(__a,spec);}" +
        "var __p;try{__p=__orig.call(__a,spec);}catch(e){__restore();throw e;}" +
        "if(__p&&typeof __p.then==='function')return __p.then(" +
        "function(r){__restore();return r;},function(e){__restore();throw e;});" +
        "__restore();return __p;};}}}catch(e){}"
    return "(function(){" +
      "try{if(!window.__avsCreatePageAgent){$agent}}catch(e){return JSON.stringify({__error:String(e)});}" +
      target +
      "try{w.__avsProfile=$profile;" +
      "if(w.__avsPageAgent&&w.__avsPageAgent.init)w.__avsPageAgent.init({profile:w.__avsProfile});}" +
      "catch(e){return JSON.stringify({__error:String(e)});}" +
      armPatch +
      "try{$call}catch(e){return JSON.stringify({__error:String(e)});}})()"
  }

  private fun withBaseHref(html: String, baseUrl: String?): String {
    if (baseUrl.isNullOrBlank()) return html
    val href = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"
    val escaped = href.replace("&", "&amp;").replace("\"", "&quot;")
    val tag = "<base href=\"$escaped\">"
    val match = Regex("(?i)<head\\b[^>]*>").find(html) ?: return tag + html
    val insertAt = match.range.last + 1
    return html.substring(0, insertAt) + tag + html.substring(insertAt)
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
   * Skip the headless attempt and show the interactive Gecko browser immediately.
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
    val session = GeckoHeadlessSession(
      context,
      ""
    )
    try {
      val ready = CompletableDeferred<Boolean>()
      session.start { ok -> ready.complete(ok) }
      if (withTimeoutOrNull(EXTENSION_READY_TIMEOUT_MS) { ready.await() } != true) return@withContext false
      session.loadUri(GeckoCaptureExtension.markCaptureFragment(url, "bypass"))
      val deadline = SystemClock.uptimeMillis() + 15_000
      session.awaitPageStop(12_000)
      var result = false
      while (SystemClock.uptimeMillis() < deadline) {
        delay(2_000)
        if (SystemClock.uptimeMillis() >= deadline) break
        val raw = session.eval(checkJs, 2_500, topFrame = true)
        if (raw == "false") {
          result = true
          break
        }
      }
      result
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w("AvsCore", "headless bypass failed: ${e.message}")
      false
    } finally {
      session.close()
    }
  }

  /**
   * Load [url] in a headless Gecko session and harvest the rendered
   * document plus the player's pv/sk/kw globals. Last-resort
   * fallback for the player page fetch: when neither the
   * impersonating client nor OkHttp can get past the edge (403),
   * a real rendered page still can, mirroring the desktop
   * extension's tab harvest. Returns null on timeout/challenge.
   */
  suspend fun loadRenderedPlayer(url: String): RenderedPlayer? = withContext(Dispatchers.Main) {
    // The player document renders inside a local wrapper without a
    // cf_clearance cookie; do not send the user through a visible bypass
    // dialog unless the rendered document actually shows a challenge.
    val playerHost = runCatching { java.net.URL(url).host }.getOrNull()

    val anchorRequestUrl = playerHost?.let { "https://$it/__avs_anchor__" }
    val anchorLoadUrl = anchorRequestUrl?.let {
      GeckoCaptureExtension.markCaptureFragment(it, "render")
    }
    val framedUrl = GeckoCaptureExtension.markCaptureFragment(url, "render")
    val wrapperHtml = if (anchorRequestUrl != null) {
      "<!doctype html><html><head><meta charset=\"utf-8\">" +
        "<style>html,body{margin:0;height:100%;background:#000}" +
        "iframe{border:0;width:100%;height:100%}</style></head><body>" +
        "<iframe id=\"avsFrame\" allow=\"autoplay; fullscreen\" " +
        "src=\"" + framedUrl.replace("\"", "&quot;") + "\"></iframe>" +
        "<script>window.__avsFrame=document.getElementById('avsFrame');" +
        "window.__avsAnchorWrapper=true;</script>" +
        "</body></html>"
    } else {
      null
    }
    val probeCall =
      "var __w=w;try{if(w.__avsFrame&&w.__avsFrame.contentWindow)__w=w.__avsFrame.contentWindow;}catch(e){}" +
        "var __r=null;try{__r=__w.__avsPageAgent.probeMarkers({profile:__w.__avsProfile});}catch(e){}" +
        "var __kw='';try{__kw=String(__w._avsKw||'');}catch(e){}" +
        "return JSON.stringify({" +
        "challenge:Boolean(__r&&__r.challenge)," +
        "agent:!!__w.__avsPageAgent," +
        "kw:__kw," +
        "ready:String(__w.document.readyState)});"
    val harvestCall =
      "var __w=w;try{if(w.__avsFrame&&w.__avsFrame.contentWindow)__w=w.__avsFrame.contentWindow;}catch(e){}" +
        "var __s={};try{__s=__w.__avsPageAgent.readSession({profile:__w.__avsProfile})||{};}catch(e){}" +
        "var __kw=__s.kw||'';try{if(!__kw)__kw=String(__w._avsKw||'');}catch(e){}" +
        "var __kt=__s.kwT||'';try{if(!__kt)__kt=__w._avsKwT||'';}catch(e){}" +
        "var __html='';try{__html=__w.document.documentElement.outerHTML;}catch(e){}" +
        "var __ua='';try{__ua=String(__w.navigator.userAgent||'');}catch(e){}" +
        "return JSON.stringify([__html,__s.pv||'',__s.sk||'',__kw,__kt,__ua]);"

    var page: GeckoLocalHtmlPage? = null
    var overrideUrl: String? = null
    // Render with the active browser profile UA so the page's `_avsKw`
    // derives under the same UA/client hints we send on seg-key proofs.
    val session = GeckoHeadlessSession(context, currentUserAgent())
    try {
      val ready = CompletableDeferred<Boolean>()
      session.start { ok -> ready.complete(ok) }
      if (withTimeoutOrNull(EXTENSION_READY_TIMEOUT_MS) { ready.await() } != true) return@withContext null
      // The edge refuses a top-level navigation with "Video chỉ có thể phát
      // trong iframe" (403): the player document only renders when it is
      // embedded. Serve a tiny wrapper on the player origin via the extension
      // response override so the frame keeps the real origin, cookies and
      // Referer while the player document stays inside the iframe.
      if (anchorRequestUrl != null && anchorLoadUrl != null && wrapperHtml != null) {
        val installed = GeckoCookieStore.awaitPageOverride(anchorRequestUrl, wrapperHtml, 3_000L)
        if (installed) {
          overrideUrl = anchorRequestUrl
          session.loadUri(anchorLoadUrl)
        } else {
          val local = GeckoLocalHtmlPage(wrapperHtml)
          page = local
          session.loadUri(GeckoCaptureExtension.markCaptureQuery(local.url, "render"))
        }
      } else {
        session.loadUri(framedUrl)
      }

      val deadline = SystemClock.uptimeMillis() + 45_000
      var parsed: RenderedPlayer? = null
      delay(1_500)
      while (SystemClock.uptimeMillis() < deadline && parsed == null) {
        val raw = session.evalAdaptive(2_500, preferHost = playerHost) { useIframe ->
          buildAgentCallScript(probeCall, useIframe = useIframe)
        }
        val state = runCatching { JSONObject(unquoteJson(raw)) }.getOrNull()
        val challenge = state?.optBoolean("challenge") ?: true
        val agentReady = state?.optBoolean("agent") ?: false
        val hasKw = state?.optString("kw").orEmpty().isNotEmpty()
        if (!challenge || (!agentReady && hasKw)) {
          val result = session.evalAdaptive(2_500, preferHost = playerHost) { useIframe ->
            buildAgentCallScript(harvestCall, useIframe = useIframe)
          }
          val candidate = parseRenderedPlayer(unquoteJson(result), currentUserAgent())
          if (candidate != null) parsed = candidate else delay(1_500)
        } else {
          delay(1_500)
        }
      }
      if (parsed == null) {
        Log.w("AvsCore", "loadRenderedPlayer timed out (challenge persists) for $url")
      }
      parsed
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w("AvsCore", "loadRenderedPlayer failed: ${e.message}")
      null
    } finally {
      session.close()
      page?.close()
      overrideUrl?.let { GeckoCookieStore.clearPageOverride(it) }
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
        val renderedUa = arr.optString(5).ifBlank { userAgent.orEmpty() }.ifBlank { null }
        RenderedPlayer(
          html = html,
          pv = arr.optString(1).ifEmpty { null },
          sk = arr.optString(2).ifEmpty { null },
          kw = arr.optString(3).ifEmpty { null },
          userAgent = renderedUa,
          kwT = kwT,
          kwTLoadMs = kwTLoadMs
        )
      }
    } catch (e: Exception) {
      null
    }
  }

  fun onBypassCompleted(url: String) {
    currentDeferred?.complete(true)
  }

  /**
   * Run the player's inline pv script in a headless blank Gecko page and read
   * the resulting pv/sk globals through the shared capture agent profile.
   */
  suspend fun evaluatePvScript(script: String, timeoutMs: Long = 8000): String? = withContext(Dispatchers.Main) {
    val runJs = buildAgentCallScript(
      "try{$script}catch(e){};" +
        "var __s=w.__avsPageAgent.readSession({profile:w.__avsProfile});" +
        "return JSON.stringify([__s.pv||'',__s.sk||'']);"
    ) ?: return@withContext null
    val page = GeckoLocalHtmlPage("<html><body></body></html>")
    val session = GeckoHeadlessSession(context, currentUserAgent())
    try {
      val ready = CompletableDeferred<Boolean>()
      session.start { ok -> ready.complete(ok) }
      if (withTimeoutOrNull(EXTENSION_READY_TIMEOUT_MS) { ready.await() } != true) return@withContext null
      session.loadUri(GeckoCaptureExtension.markCaptureQuery(page.url, "pv"))
      val deadline = SystemClock.uptimeMillis() + timeoutMs
      if (!session.awaitPageStop(timeoutMs)) return@withContext null
      val remaining = (deadline - SystemClock.uptimeMillis()).coerceAtLeast(1_000)
      val raw = session.eval(
        runJs,
        remaining,
        topFrame = true,
        waitForPortMs = minOf(remaining, 2_000)
      )
      unquoteJson(raw)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w("AvsCore", "evaluatePvScript failed: ${e.message}")
      null
    } finally {
      session.close()
      page.close()
    }
  }

  /**
   * Load the full player HTML into a headless Gecko page, let Gecko lay it out
   * with a real viewport, then read the pv global produced by the page's own
   * script through the shared capture profile.
   *
   * Newer player variants derive `pv` from real layout metrics
   * (offsetLeft, offsetHeight, …), so it's only correct when the script
   * runs on a rendered page — a blank page yields offset 0 (even when
   * just evaluating JS into it) and the server returns "Invalid
   * session". A local loopback document gives Gecko a real layout viewport.
   *
   * @return JSON of form `["pv","sk"]` returned by JS (not format-validated), or null.
   */
  suspend fun evaluatePvOnRenderedPage(
    html: String,
    baseUrl: String?,
    timeoutMs: Long = 12_000
  ): String? = withContext(Dispatchers.Main) {
    val pvJs = buildAgentCallScript(
      "var __s=w.__avsPageAgent.readSession({profile:w.__avsProfile});" +
        "return __s.pv?JSON.stringify([__s.pv,__s.sk||'']):'';"
    ) ?: return@withContext null
    val page = GeckoLocalHtmlPage(withBaseHref(html, baseUrl))
    val session = GeckoHeadlessSession(context, currentUserAgent())
    try {
      val ready = CompletableDeferred<Boolean>()
      session.start { ok -> ready.complete(ok) }
      if (withTimeoutOrNull(EXTENSION_READY_TIMEOUT_MS) { ready.await() } != true) return@withContext null
      val deadline = SystemClock.uptimeMillis() + timeoutMs
      session.loadUri(GeckoCaptureExtension.markCaptureQuery(page.url, "pv"))
      // Poll right away instead of waiting for page load: the player's inline
      // script can set pv synchronously while a slow subresource keeps the
      // load event pending.
      var result: String? = null
      while (SystemClock.uptimeMillis() < deadline && result == null) {
        val raw = session.eval(pvJs, 2_500, topFrame = true)
        val value = unquoteJson(raw)?.trim().orEmpty()
        if (value.isNotEmpty()) {
          result = value
        } else {
          delay(500)
        }
      }
      result
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w("AvsCore", "evaluatePvOnRenderedPage failed: ${e.message}")
      null
    } finally {
      session.close()
      page.close()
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
   * Drive the shared capture agent in a rendered player Gecko session: capture
   * the live playlist in the rendered session, decrypt it with avs-core,
   * then fetch the seg-key groups through the same page agent. Kotlin only
   * manages the Gecko transport and timeout; provider globals, headers,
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
    if (RustCore.captureProfile().isNullOrBlank() || RustCore.captureAgentScript().isNullOrBlank()) {
      Log.w("AvsCore", "capture unavailable: shared capture profile/agent locked")
      return@withContext CapturedSegKeys.EMPTY
    }

    val capturePlayerHost = playerUrl?.let { runCatching { java.net.URL(it).host }.getOrNull() }
    val baseHtml = withBaseHref(html, baseUrl)
    val captureAnchorUrl = if (capturePlayerHost != null && playerUrl != null) {
      "https://$capturePlayerHost/__avs_anchor__?avs_capture=1"
    } else {
      null
    }
    val captureWrapperHtml = if (captureAnchorUrl != null && playerUrl != null) {
      val safeUrl = playerUrl.replace("&", "&amp;").replace("\"", "%22")
      val markedUrl = if (safeUrl.contains("#")) {
        "$safeUrl&avs_capture=1"
      } else {
        "$safeUrl#avs_capture=1"
      }
      "<html><head><meta name=\"viewport\" content=\"width=device-width\"></head>" +
        "<body style=\"margin:0;background:#000\">" +
        "<iframe id=\"avs-frame\" src=\"$markedUrl\" " +
        "style=\"position:fixed;left:0;top:0;width:1280px;height:720px;border:0\" allowfullscreen></iframe>" +
        "<script>window.__avsAnchorWrapper=true;</script>" +
        "</body></html>"
    } else {
      null
    }
    var page: GeckoLocalHtmlPage? = null
    var overrideUrl: String? = null
    val session = GeckoHeadlessSession(
      context,
      "",
      onText = { text ->
        if (text.startsWith("AVS_MSE ")) Log.w("AvsCore", text.take(600))
      }
    )
    suspend fun evalCapture(script: String, evalTimeoutMs: Long = 2_500): String? = session.eval(
      script,
      evalTimeoutMs,
      preferHost = capturePlayerHost,
      topFrame = capturePlayerHost == null
    )
    suspend fun evalCaptureCall(call: String, evalTimeoutMs: Long = 2_500): String? = session.evalAdaptive(
      evalTimeoutMs,
      preferHost = capturePlayerHost,
      topFrame = capturePlayerHost == null
    ) { useIframe -> buildAgentCallScript(call, useIframe = useIframe) }
    val ready = CompletableDeferred<Boolean>()
    session.start { ok -> ready.complete(ok) }
    val started = withTimeoutOrNull(EXTENSION_READY_TIMEOUT_MS) { ready.await() } == true
    if (started) {
      // Load the wrapper on the player origin if the extension can intercept
      // the response; otherwise fall back to loopback HTML. The query marker
      // tells the extension background to enable capture resource filtering
      // for this Gecko tab only.
      var loadedUrl: String? = null
      if (captureAnchorUrl != null && captureWrapperHtml != null) {
        val installed = GeckoCookieStore.awaitPageOverride(captureAnchorUrl, captureWrapperHtml, 3_000L)
        if (installed) {
          overrideUrl = captureAnchorUrl
          loadedUrl = captureAnchorUrl
        } else {
          page = GeckoLocalHtmlPage(captureWrapperHtml)
          loadedUrl = page?.url + "?avs_capture=1"
        }
      } else {
        page = GeckoLocalHtmlPage(baseHtml)
        loadedUrl = page?.url + "?avs_capture=1"
      }
      if (loadedUrl != null) {
        Log.w("AvsCore", "capture loading player iframe url=$loadedUrl")
        session.loadUri(loadedUrl)
      }
    }
    val deadline = if (started) SystemClock.uptimeMillis() + timeoutMs else 0L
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
          val raw = evalCaptureCall(call, 2500)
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
          val envProbe = evalCapture(
            "JSON.stringify({ua:navigator.userAgent,plat:navigator.platform," +
              "uad:navigator.userAgentData?{brands:navigator.userAgentData.brands," +
              "platform:navigator.userAgentData.platform,mobile:navigator.userAgentData.mobile}:null," +
              "mtp:navigator.maxTouchPoints,wd:navigator.webdriver,ch:typeof window.chrome," +
              "vendor:navigator.vendor,screen:[screen.width,screen.height,devicePixelRatio]," +
              "lang:navigator.language,cores:navigator.hardwareConcurrency," +
              "arm:typeof window._avsKeyWrapArm,kwT:typeof window._avsKwT," +
              "keys:Object.keys(window).filter(function(k){return k.indexOf('_avs')===0;})," +
              "armCount:window.__avsArmCount||0,armErr:window.__avsArmErr||''," +
              "lastHeaders:window.__avsLastHeaders||null})",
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
          val items = JSONArray()
          slots.forEach { slot ->
            items.put(JSONObject().put("url", slot.uri))
          }
          val envJs = JSONObject.quote(envHash ?: "")
          // Fetch seg-keys from the player frame and arm each XHR with the
          // loader's own `_avsKeyWrapArm`, exactly like `_inlinePlaylistKeys`:
          // it attaches `X-Seg-Proof` and unwraps the 17-byte wrapped key.
          val fetchCall = "w.__avsKeysResult=null;w.__avsKeysProgress=0;" +
            "(function(){" +
            "var items=$items,out=[],i=0,env=$envJs;" +
            "function next(){" +
            "if(i>=items.length){w.__avsKeysResult={ok:true,resources:out};return;}" +
            "var item=items[i],idx=i++;" +
            "try{" +
            "var x=new w.XMLHttpRequest();" +
            "x.open('GET',item.url,true);" +
            "var h={},sh=x.setRequestHeader;" +
            "try{x.setRequestHeader=function(k,v){try{h[String(k)]=String(v);}catch(e){}" +
            "return sh.apply(x,arguments);};}catch(e){}" +
            "var armed=false,armErr='';" +
            "try{if(typeof w._avsKeyWrapArm==='function'){w._avsKeyWrapArm(x,item.url);armed=true;}}" +
            "catch(e){armErr=String(e);}" +
            "var ev=(w._avsProbe&&w._avsProbe.envHash)||env||'';" +
            "if(ev)x.setRequestHeader('X-Client-Env',ev);" +
            "var proof=h['X-Seg-Proof']||h['x-seg-proof']||'';" +
            "x.responseType='arraybuffer';" +
            "function done(ok,status,err){" +
            "out.push({ok:ok,status:status,error:err||'',url:item.url,armed:armed," +
            "armErr:armErr,proofLen:proof.length,proof:proof.slice(0,40)," +
            "envLen:String(ev).length,headers:h});" +
            "w.__avsKeysProgress=out.length;next();" +
            "}" +
            "x.onload=function(){try{" +
            "if(!x.response||typeof x.response.byteLength!=='number'){done(false,x.status,'no-buffer');return;}" +
            "var bytes=new Uint8Array(x.response),bin='';" +
            "for(var j=0;j<bytes.length;j+=32768)bin+=String.fromCharCode.apply(null,bytes.subarray(j,j+32768));" +
            "out.push({ok:x.status>=200&&x.status<300,status:x.status,error:'',url:item.url," +
            "armed:armed,armErr:armErr,proofLen:proof.length,proof:proof.slice(0,40)," +
            "envLen:String(ev).length,headers:h,data:w.btoa(bin)});" +
            "w.__avsKeysProgress=out.length;next();" +
            "}catch(e){done(false,x.status,String(e));}};" +
            "x.onerror=function(){done(false,x.status,'xhr-error');};" +
            "x.onabort=function(){done(false,x.status,'xhr-abort');};" +
            "x.send();" +
            "}catch(e){out.push({ok:false,error:String(e),url:item.url});" +
            "w.__avsKeysProgress=out.length;next();}" +
            "}" +
            "next();" +
            "})();return 'started';"
          evalCaptureCall(fetchCall, 2500)
          fetchStarted = true
          delay(200)
          continue
        }
        if (fetchStarted && !captureProcessed) {
          val pollCall = "return JSON.stringify(w.__avsKeysResult || " +
            "{pending:true,progress:(w.__avsKeysProgress||0)});"
          val raw = evalCaptureCall(pollCall, 2500)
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
                Log.w(
                  "AvsCore",
                  "DIAG capture arm idx=${slot.index} armed=${res.optBoolean("armed")} " +
                    "proofLen=${res.optInt("proofLen")} envLen=${res.optInt("envLen")} " +
                    "armErr=${res.optString("armErr").take(60)}"
                )
                val proof = proofData.getOrNull(i)
                val key = if (rawBody.size == 16) {
                  rawBody
                } else if (proof != null && proof.proof.isNotEmpty()) {
                  RustCore.unwrapSegKey(
                    kwBytes,
                    slot.segId,
                    proof.half1,
                    proof.b3,
                    rawBody
                  )
                } else {
                  null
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
              evalCaptureCall(diagCall, 2500)
              diagStarted = true
              diagDeadline = android.os.SystemClock.uptimeMillis() + 8_000
            } else {
              diagFinished = true
              fetchResultsDone = true
            }
          }
        } else if (fetchStarted && captureProcessed && diagStarted && !diagFinished) {
          val diagPoll = "return JSON.stringify({xhr:w.__avsDiagXhr||null,direct:w.__avsDiagDirect||null});"
          val raw = evalCaptureCall(diagPoll, 2500)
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
      session.close()
      page?.close()
      overrideUrl?.let { GeckoCookieStore.clearPageOverride(it) }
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

  fun saveDebugText(name: String, text: String) {
    runCatching { java.io.File(context.cacheDir, name).writeText(text) }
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
   * The player edge answers Gecko and Android Chrome profiles with a
   * static decoy seg-key body. Only a selected desktop profile is used,
   * and [updateUserAgent] never downgrades it back to the platform
   * default agent (that agent is one of the rejected identities).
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
   * Delete all state that makes up the browser profile: Gecko cookies,
   * DOM storage, service-worker storage, auth sessions, site data and
   * HTTP/image caches, plus the app-side cookie mirror.
   */
  private fun clearBrowserStorage() {
    runCatching { GeckoCookieStore.clearAll() }
    runCatching {
      GeckoRuntimeProvider.get(context)
        .storageController
        .clearData(GECKO_PROFILE_CLEAR_FLAGS)
    }.onFailure {
      Log.w("AvsCore", "gecko storage clear failed: ${it.message}")
    }
  }

  private suspend fun wipeBrowserProfile() {
    GeckoCookieStore.clearAll()
    withTimeoutOrNull(2_000) {
      suspendCancellableCoroutine<Unit> { continuation ->
        runCatching {
          GeckoRuntimeProvider.get(context)
            .storageController
            .clearData(GECKO_PROFILE_CLEAR_FLAGS)
            .accept(
              { if (continuation.isActive) continuation.resume(Unit) },
              { if (continuation.isActive) continuation.resume(Unit) }
            )
        }.onFailure {
          if (continuation.isActive) continuation.resume(Unit)
        }
      }
    }
  }

  /**
   * Switch to the next fresh browser profile, wipe the Gecko profile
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
    wipeBrowserProfile()
    Log.w("AvsCore", "rotated browser profile to ${profile.id} reason=$reason")
    profile
  }

  /**
   * Fingerprint hash (`_avsProbe.envHash`) of the current rendered
   * Gecko environment. Persisted across process restarts so HTTP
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

  suspend fun clearCookies(url: String) {
    GeckoCookieStore.clearForUrl(url)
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

/** Rendered player page harvested from a headless Gecko session. */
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
