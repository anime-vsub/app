package git.shin.animevsub.utils

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.hls.DefaultHlsDataSourceFactory
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistTracker
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistTracker
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import git.shin.animevsub.data.remote.api_hidden.RustCore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.URL
import java.net.UnknownHostException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Long-lived hidden WebView session that keeps the provider's own player page
 * alive and records everything that page hands to its media elements.
 *
 * The page owns the protected pipeline: it fetches the playlist and seg-keys,
 * proves the session, unwraps the keys and appends media into MSE SourceBuffers
 * (or a plain src). This class never decrypts anything. It groups the reported
 * SourceBuffer append calls per track, writes them to cache files and exposes a
 * local HLS source that Media3 plays back.
 */
@UnstableApi
class LiveMediaCapture private constructor(
  private val context: Context,
  private val cloudflare: CloudflareManager,
  private val playerUrl: String,
  private val baseUrl: String?
) {
  companion object {
    private const val TAG = "AvsCore"
    private const val SESSION_PREFIX = "live_capture_"
    private const val DEFAULT_DURATION = 6.0
    private const val TRACK_GRACE_MS = 6_000L
    private const val STARTUP_SETTLE_MS = 1_200L
    private const val PLAYLIST_STUCK_COEFFICIENT = 1.0e9
    private const val STALL_NUDGE_MS = 8_000L
    private const val MAX_CHALLENGE_ATTEMPTS = 2
    private val SINGLE_RANGE_WITH_START = Regex("""bytes=\d+-\d*""")

    private fun parseContentRangeStart(value: String?): Long? {
      if (value == null || !value.startsWith("bytes ")) return null
      return value.substringAfter("bytes ").substringBefore('-').toLongOrNull()
    }

    private val sessions = ConcurrentHashMap<String, LiveMediaCapture>()

    @Volatile
    private var currentSession: LiveMediaCapture? = null

    fun find(sessionId: String?): LiveMediaCapture? = sessionId?.takeIf { it.isNotBlank() }?.let { sessions[it] }

    fun findFromUri(uri: String?): LiveMediaCapture? {
      if (uri.isNullOrBlank()) return null
      val id = runCatching { Uri.parse(uri).host }.getOrNull()
      return find(id)
    }

    suspend fun start(
      context: Context,
      cloudflare: CloudflareManager,
      playerUrl: String,
      baseUrl: String?
    ): LiveMediaCapture = withContext(Dispatchers.Main) {
      currentSession?.release()
      val session = LiveMediaCapture(context, cloudflare, playerUrl, baseUrl)
      currentSession = session
      session.open()
      session
    }

    private fun isMediaRequest(url: String, accept: String, dest: String): Boolean {
      val lower = url.lowercase(Locale.US)
      if (lower.contains("/hls/") || lower.contains("/chunks/")) return true
      if (Regex("""\.(?:ts|m4s|mp4|m4a|aac|mp3)(?:\?|#|$)""").containsMatchIn(lower)) return true
      val host = runCatching { Uri.parse(url).host?.lowercase(Locale.US) }.getOrNull().orEmpty()
      if (host == "googleusercontent.com" || host.endsWith(".googleusercontent.com")) {
        val imageAccept = accept.trimStart().lowercase(Locale.US).startsWith("image/")
        val imageDest = dest.equals("image", ignoreCase = true)
        if (imageAccept || imageDest) return false
        if (Regex("""\.(?:png|jpe?g|webp|gif|avif|svg)(?:\?|#|$)""").containsMatchIn(lower)) {
          return false
        }
        return true
      }
      return false
    }

    private val URL_IN_TEXT = Regex("""https?:(?:\\?/){2}(?:[^\s"'<>\\]|\\/)+""")
    private val KEY_ID_PATH = Regex("""/seg-key/[^/?#]+""")
    private val HLS_ID_PATH = Regex("""/hls/[0-9a-fA-F]{16,}\.ts""")
    private val CHUNK_ID_PATH = Regex("""/chunks/[^/?#]+""")

    private fun maskPath(path: String): String = CHUNK_ID_PATH.replace(
      HLS_ID_PATH.replace(
        KEY_ID_PATH.replace(path, "/seg-key/<id>"),
        "/hls/<id>.ts"
      ),
      "/chunks/<id>"
    )

    /** Keep only scheme, host and masked path; never log query or fragment values. */
    private fun sanitizeUrl(raw: String?): String {
      val s = raw?.trim()?.replace("\\/", "/").orEmpty()
      if (s.isEmpty()) return ""
      if (s.startsWith("data:", ignoreCase = true)) {
        return s.substringBefore(",") + ",len=${s.length}"
      }
      if (s.startsWith("blob:", ignoreCase = true)) return "blob:"
      return runCatching {
        val uri = Uri.parse(s)
        val scheme = uri.scheme
        val host = uri.host
        if (scheme.isNullOrBlank() || host.isNullOrBlank()) {
          maskPath(s.substringBefore("?").substringBefore("#")).take(160)
        } else if (host.lowercase(Locale.US).let { it == "googleusercontent.com" || it.endsWith(".googleusercontent.com") }) {
          "$scheme://$host/<id>"
        } else {
          "$scheme://$host${maskPath(uri.path.orEmpty())}".take(160)
        }
      }.getOrElse {
        maskPath(s.substringBefore("?").substringBefore("#")).take(120)
      }
    }

    private fun sanitizeText(text: String?): String = URL_IN_TEXT.replace(text.orEmpty()) { sanitizeUrl(it.value) }

    private fun extensionFor(mime: String): String {
      val m = mime.lowercase(Locale.US)
      return when {
        m.contains("mp2t") -> "ts"
        m.contains("audio/mpeg") || m.contains("audio/mp3") -> "mp3"
        m.contains("mp4") || m.contains("m4s") -> "m4s"
        m.contains("webm") -> "webm"
        else -> "bin"
      }
    }
  }

  /** One capture track: a single SourceBuffer (or a direct src stream). */
  private class Track(val index: Int) {
    @Volatile
    var mime: String = ""

    @Volatile
    var initFile: File? = null

    @Volatile
    var initBytes: Long = 0L

    val entries = ArrayList<TrackEntry>()
    var bytes: Long = 0L

    fun isVideo(): Boolean = mime.lowercase(Locale.US).contains("video")
    fun isAudio(): Boolean = mime.lowercase(Locale.US).contains("audio")

    fun ext(): String = when {
      mime.contains("mp2t", ignoreCase = true) -> "ts"
      mime.contains("audio/mpeg", ignoreCase = true) -> "mp3"
      mime.contains("webm", ignoreCase = true) -> "webm"
      mime.contains("mp4", ignoreCase = true) -> "m4s"
      else -> "m4s"
    }
  }

  private class TrackEntry(
    val name: String,
    val file: File,
    val startSec: Double?
  )

  /** Immutable view of the capture state handed to the Media3 data source. */
  private class Snapshot(
    val playlistBody: String,
    val audioPlaylistBody: String?,
    val videoPlaylistBody: String?,
    val files: Map<String, File>,
    val seekHints: Map<String, Double>,
    val placeholders: Map<String, Double>
  )

  val sessionId: String = UUID.randomUUID().toString().replace("-", "")
  val playlistUri: String get() = "avs-capture://$sessionId/playlist.m3u8"

  private val workDir = File(context.cacheDir, "$SESSION_PREFIX$sessionId").apply { mkdirs() }
  private val writer = Executors.newSingleThreadExecutor { runnable ->
    Thread(runnable, "avs-live-writer").apply { isDaemon = true }
  }
  private val mainHandler = Handler(Looper.getMainLooper())
  private val lock = Object()
  private val closed = AtomicBoolean(false)
  private val requestedSeeks = ConcurrentHashMap<Double, Long>()

  private val tracks = LinkedHashMap<Int, Track>()
  private val mutedRegions = ConcurrentHashMap<Int, HashSet<Int>>()

  @Volatile
  private var snapshot: Snapshot? = null

  @Volatile
  private var firstChunkAt = 0L

  @Volatile
  private var bothTracksReadyAt = 0L

  @Volatile
  private var lastElementSummary = ""

  /** Last time the page handed us a media chunk; drives stall recovery. */
  @Volatile
  private var lastChunkAt = 0L

  @Volatile
  private var lastNudgeAt = 0L

  @Volatile
  private var nudgeCount = 0

  /** Latest element state reported by the page, used by the stall check. */
  @Volatile
  private var elementReady = -1

  @Volatile
  private var elementTime = 0.0

  /** Full duration reported by the provider's own video element. */
  @Volatile
  private var elementDurationSec = -1.0

  /** Exact per-segment EXTINF durations parsed from the provider's playlist. */
  @Volatile
  private var timelineDurations: DoubleArray? = null

  @Volatile
  private var elementWaiting = false

  @Volatile
  private var pageReportedError: String? = null

  @Volatile
  private var totalBytes: Long = 0L

  @Volatile
  private var viewAttached = false

  @Volatile
  private var pollStarted = false

  private var pollCount = 0
  private var lastPollLogAt = 0L
  private val mediaRequestCount = AtomicLong(0L)
  private val segmentLogCount = AtomicLong(0L)
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val playerHost = runCatching { URL(playerUrl).host }.getOrNull()
  private val playerPath = runCatching { Uri.parse(playerUrl).path }.getOrNull()

  @Volatile
  private var challengeHandling = false

  @Volatile
  private var challengeDismissed = false

  @Volatile
  private var lastChallengeAt = 0L

  private var challengeAttempts = 0

  private val webView: WebView = createWebView()

  /** Bootstrap client used only for DNS-over-HTTPS lookups. */
  private val dohClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
      .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
      .readTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
      .retryOnConnectionFailure(true)
      .build()
  }

  private val segmentDns = object : Dns {
    private val cache = ConcurrentHashMap<String, List<InetAddress>>()

    override fun lookup(hostname: String): List<InetAddress> {
      cache[hostname]?.takeIf { it.isNotEmpty() }?.let { return it }
      val system = runCatching { Dns.SYSTEM.lookup(hostname) }.getOrNull()
      if (!system.isNullOrEmpty()) {
        cache[hostname] = system
        return system
      }
      val resolved = resolveViaDoh(hostname)
      if (resolved.isNotEmpty()) {
        cache[hostname] = resolved
        Log.w(TAG, "live dns doh $hostname -> ${resolved.joinToString(",") { it.hostAddress.orEmpty() }}")
        return resolved
      }
      Log.w(TAG, "live dns failed $hostname")
      throw UnknownHostException(hostname)
    }
  }

  private fun resolveViaDoh(hostname: String): List<InetAddress> {
    val encoded = Uri.encode(hostname)
    val endpoints = listOf(
      "https://dns.google/resolve?name=$encoded&type=A",
      "https://cloudflare-dns.com/dns-query?name=$encoded&type=A"
    )
    for (endpoint in endpoints) {
      val resolved = runCatching {
        val request = Request.Builder()
          .url(endpoint)
          .header("Accept", "application/dns-json")
          .get()
          .build()
        dohClient.newCall(request).execute().use { response ->
          if (!response.isSuccessful) {
            Log.w(TAG, "live dns doh http=${response.code} host=${Uri.parse(endpoint).host}")
            return@use emptyList()
          }
          val body = JSONObject(response.body?.string().orEmpty())
          val answers = body.optJSONArray("Answer") ?: return@use emptyList()
          val list = ArrayList<InetAddress>()
          for (i in 0 until answers.length()) {
            val item = answers.optJSONObject(i) ?: continue
            if (item.optInt("type") != 1) continue
            val ip = item.optString("data")
            if (ip.isNotBlank()) {
              runCatching { list.add(InetAddress.getByName(ip)) }
            }
          }
          list
        }
      }.onFailure {
        Log.w(TAG, "live dns doh err=${it.javaClass.simpleName}:${it.message} host=$hostname")
      }.getOrNull().orEmpty()
      if (resolved.isNotEmpty()) return resolved
    }
    return emptyList()
  }

  /** Shared client for retrying segment fetches the WebView itself dropped. */
  private val segmentClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
      .dns(segmentDns)
      .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
      .readTimeout(45, java.util.concurrent.TimeUnit.SECONDS)
      .retryOnConnectionFailure(true)
      .build()
  }

  /**
   * Fetch a media segment through OkHttp with retries.
   *
   * The WebView's own network stack intermittently fails these fetches with
   * net::ERR_FAILED (QUIC/connection resets on the Google CDN). hls.js then
   * rebuilds its MediaSource and stops requesting fragments, so playback
   * drains and stalls. Retrying here keeps the page's pipeline alive.
   */
  private fun fetchSegmentWithRetry(
    url: String,
    headers: Map<String, String>,
    attempts: Int = 4
  ): WebResourceResponse? {
    var lastError: Exception? = null
    val startedAt = SystemClock.uptimeMillis()
    for (attempt in 1..attempts) {
      try {
        val builder = Request.Builder().url(url).get()
        headers.forEach { (name, value) ->
          if (!name.equals("Host", true) && !name.equals("Content-Length", true)) {
            runCatching { builder.header(name, value) }
          }
        }
        segmentClient.newCall(builder.build()).execute().use { response ->
          val body = response.body?.bytes() ?: ByteArray(0)
          if (!response.isSuccessful || body.isEmpty()) {
            lastError = IOException("HTTP ${response.code} len=${body.size}")
            if (segmentLogCount.getAndIncrement() < 40) {
              Log.w(
                TAG,
                "live proxy attempt=$attempt code=${response.code} len=${body.size} " +
                  "ms=${SystemClock.uptimeMillis() - startedAt} url=${sanitizeUrl(url)}"
              )
            }
            return@use
          }
          if (segmentLogCount.getAndIncrement() < 40) {
            val range = headers.entries.firstOrNull {
              it.key.equals("Range", ignoreCase = true)
            }?.value.orEmpty()
            Log.w(
              TAG,
              "live proxy ok code=${response.code} len=${body.size} " +
                "ms=${SystemClock.uptimeMillis() - startedAt} range=${range.take(40)} " +
                "url=${sanitizeUrl(url)}"
            )
          }
          val responseHeaders = linkedMapOf(
            "content-type" to (response.header("content-type") ?: "application/octet-stream"),
            "cache-control" to "no-store",
            "access-control-allow-origin" to "*",
            "access-control-allow-headers" to "*"
          )
          response.header("content-range")?.let { responseHeaders["content-range"] = it }
          response.header("accept-ranges")?.let { responseHeaders["accept-ranges"] = it }
          val rawStream = ByteArrayInputStream(body)
          val outHeaders = linkedMapOf(
            "content-type" to responseHeaders["content-type"],
            "cache-control" to "no-store",
            "access-control-allow-origin" to "*",
            "access-control-allow-headers" to "*",
            "access-control-expose-headers" to "Content-Length, Content-Range",
            "content-length" to body.size.toString()
          )
          response.header("content-range")?.let { outHeaders["content-range"] = it }
          response.header("accept-ranges")?.let { outHeaders["accept-ranges"] = it }
          return WebResourceResponse(
            responseHeaders["content-type"],
            null,
            response.code,
            if (response.code == 206) "Partial Content" else "OK",
            outHeaders,
            rawStream
          )
        }
      } catch (e: Exception) {
        lastError = e
        if (segmentLogCount.getAndIncrement() < 40) {
          Log.w(
            TAG,
            "live proxy attempt=$attempt err=${e.javaClass.simpleName}:${e.message} " +
              "ms=${SystemClock.uptimeMillis() - startedAt} url=${sanitizeUrl(url)}"
          )
        }
      }
      if (attempt < attempts) {
        runCatching { Thread.sleep(300L * attempt) }
      }
    }
    Log.w(TAG, "live segment retry exhausted ${sanitizeUrl(url).take(80)} ${lastError?.message}")
    return null
  }

  val view: WebView get() = webView

  /** Real episode page to open in Chrome when the embedded WebView is blocked. */
  val watchUrl: String = runCatching {
    Uri.parse(playerUrl).getQueryParameter("nextUrl")
  }.getOrNull()?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
    ?: baseUrl?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
    ?: playerUrl

  private fun isPlayerDocumentUrl(raw: String): Boolean {
    val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return false
    val expectedHost = playerHost ?: return false
    if (!uri.host.equals(expectedHost, ignoreCase = true)) return false
    val path = uri.path.orEmpty()
    val expectedPath = playerPath.orEmpty()
    if (expectedPath.isNotEmpty() && path == expectedPath) return true
    return path.contains("/player/")
  }

  /**
   * A Cloudflare challenge in the hidden iframe cannot be solved in the
   * background: it needs a real visible WebView for the interactive captcha.
   * Surface the existing bypass dialog, then reload the capture wrapper with
   * the resulting clearance cookie.
   */
  private fun onChallengeDetected(source: String) {
    if (closed.get() || challengeDismissed || challengeHandling) return
    val now = SystemClock.uptimeMillis()
    if (now - lastChallengeAt < 4_000L) return
    lastChallengeAt = now
    if (challengeAttempts >= MAX_CHALLENGE_ATTEMPTS) {
      Log.w(TAG, "live challenge retries exhausted source=$source")
      challengeDismissed = true
      if (pageReportedError == null) pageReportedError = "Cloudflare challenge"
      return
    }
    challengeAttempts++
    challengeHandling = true
    Log.w(TAG, "live challenge detected source=$source url=${sanitizeUrl(playerUrl)} -> visible bypass")
    scope.launch {
      val solved = runCatching { cloudflare.startVisibleBypass(playerUrl) }.getOrDefault(false)
      if (closed.get()) {
        challengeHandling = false
        return@launch
      }
      if (solved) {
        Log.w(TAG, "live challenge solved; reloading capture page")
        runCatching { CookieManager.getInstance().flush() }
        runCatching { webView.reload() }
      } else {
        Log.w(TAG, "live challenge bypass cancelled or failed")
        challengeDismissed = true
        if (pageReportedError == null) pageReportedError = "Cloudflare challenge"
      }
      challengeHandling = false
    }
  }

  private fun createWebView(): WebView {
    val host = runCatching { URL(playerUrl).host }.getOrNull()
      ?: throw IllegalStateException("Invalid player URL host")
    // The wrapper must sit on the site origin, not the player host. The
    // provider edge binds the session to the embedding page: a wrapper on
    // the player host makes every segment fetch fail (ERR_FAILED) and the
    // player silently falls back to an audio-only SourceBuffer.
    val wrapperHost = runCatching { URL(baseUrl.orEmpty()).host }.getOrNull()
      ?.takeIf { it.isNotBlank() } ?: host
    // Serve the wrapper at the real page path embedded in the player URL
    // (nextUrl) so the provider edge sees the same Referer it expects from
    // the site. The wrapper is still local HTML; the real site page is never
    // loaded. Using a synthetic /__avs_anchor__ path makes the edge fall back
    // to an audio-only stream on some sessions.
    val nextPath = runCatching {
      Uri.parse(playerUrl).getQueryParameter("nextUrl")
    }.getOrNull()
      ?.let { runCatching { URL(it) }.getOrNull() }
      ?.takeIf { it.host.equals(wrapperHost, ignoreCase = true) }
      ?.let { url ->
        val path = url.path.orEmpty().ifEmpty { "/" }
        val query = url.query?.let { "?$it" }.orEmpty()
        if (path.startsWith("/__avs")) null else path + query
      }
    val anchorUrl = "https://$wrapperHost" + (nextPath ?: "/__avs_anchor__")

    // The provider's init script rejects debuggable WebView sessions and
    // returns unusable seg-keys, so always disable WebView debugging.
    WebView.setWebContentsDebuggingEnabled(false)
    val wv = WebView(context)
    wv.settings.javaScriptEnabled = true
    wv.settings.domStorageEnabled = true
    wv.settings.mediaPlaybackRequiresUserGesture = false
    wv.settings.blockNetworkImage = false
    wv.settings.cacheMode = WebSettings.LOAD_DEFAULT
    applyAndroidChromeUserAgent(context, wv.settings)

    if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
      val origins = setOf(
        "https://$host",
        "http://$host",
        "https://$wrapperHost",
        "http://$wrapperHost"
      )
      runCatching {
        WebViewCompat.addWebMessageListener(
          wv,
          "avsCapture",
          origins,
          object : WebViewCompat.WebMessageListener {
            override fun onPostMessage(
              view: WebView,
              message: WebMessageCompat,
              sourceOrigin: Uri,
              isMainFrame: Boolean,
              replyProxy: JavaScriptReplyProxy
            ) {
              handleWebMessage(view, message)
            }
          }
        )
      }.onFailure { Log.w(TAG, "live addWebMessageListener failed: ${it.message}") }
    } else {
      Log.w(TAG, "live WEB_MESSAGE_LISTENER unsupported")
    }
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER)) {
      Log.w(TAG, "live WEB_MESSAGE_ARRAY_BUFFER unsupported")
    }
    Log.w(TAG, "live web message listener installed")

    wv.webChromeClient = object : WebChromeClient() {
      override fun onConsoleMessage(msg: ConsoleMessage?): Boolean {
        val text = msg?.message().orEmpty()
        if (text.startsWith("AVS_MSE ") || text.startsWith("AVS_LIVE ")) {
          Log.w(TAG, sanitizeText(text).take(700))
        } else if (msg?.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
          Log.w(
            TAG,
            "live console ${sanitizeUrl(msg.sourceId()).take(80)}:${msg.lineNumber()} " +
              sanitizeText(text).take(300)
          )
        }
        return true
      }
    }
    CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)

    val safeUrl = playerUrl.replace("&", "&amp;").replace("\"", "%22")
    // The iframe is cross-origin now, so the wrapper cannot touch its
    // document. It keeps the last state the frame posted and relays
    // commands back with postMessage (see avs-frame-control.js).
    val wrapperScript =
      "<script>" +
        "window.__avsFrameState=null;window.__avsMsgCount=0;" +
        "window.addEventListener('message',function(ev){" +
        "var d=ev&&ev.data;if(d&&d.__avsState){window.__avsFrameState=d.__avsState;window.__avsMsgCount++;}" +
        "});" +
        "window.__avsCmd=function(cmd,arg){" +
        "var f=document.getElementById('avs-frame');" +
        "if(f&&f.contentWindow)f.contentWindow.postMessage({__avsCmd:cmd,arg:arg},'*');" +
        "};" +
        "window.__avsBridgeReply=function(s){" +
        "var f=document.getElementById('avs-frame');" +
        "if(f&&f.contentWindow)f.contentWindow.postMessage({__avsBridgeReply:s},'*');" +
        "};" +
        "</script>"
    val wrapperHtml =
      "<html><head><meta name=\"viewport\" content=\"width=device-width\">$wrapperScript</head>" +
        "<body style=\"margin:0;background:#000\">" +
        "<iframe id=\"avs-frame\" src=\"$safeUrl\" allow=\"autoplay; fullscreen\" " +
        "style=\"position:fixed;left:0;top:0;width:100%;height:100%;border:0\" allowfullscreen></iframe>" +
        "</body></html>"

    val blockedUrls = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    var blockedLogged = 0
    wv.webViewClient = object : WebViewClient() {
      override fun shouldInterceptRequest(
        view: WebView?,
        request: WebResourceRequest?
      ): WebResourceResponse? {
        val u = request?.url?.toString() ?: return null
        if (request.isForMainFrame && u == anchorUrl) {
          return WebResourceResponse(
            "text/html",
            "utf-8",
            200,
            "OK",
            mapOf("Cache-Control" to "no-store"),
            wrapperHtml.toByteArray(Charsets.UTF_8).inputStream()
          )
        }
        val headers = request.requestHeaders.orEmpty()
        val accept = headers.entries.firstOrNull {
          it.key.equals("Accept", ignoreCase = true)
        }?.value.orEmpty()
        val dest = headers.entries.firstOrNull {
          it.key.equals("Sec-Fetch-Dest", ignoreCase = true)
        }?.value.orEmpty()
        val lowerU = u.lowercase(Locale.US)
        val isPlayerHost = runCatching { Uri.parse(u).host == host }.getOrDefault(false)
        val interesting = lowerU.contains("/playlist/") ||
          lowerU.contains("/seg-key/") ||
          lowerU.contains("/hls/") ||
          lowerU.contains("/chunks/") ||
          lowerU.contains("/sw.js") ||
          lowerU.contains(".m3u8") ||
          lowerU.contains(".ts") ||
          lowerU.contains("/player/") ||
          (isPlayerHost && !lowerU.contains("/static/"))
        if (interesting) {
          if (mediaRequestCount.getAndIncrement() < 120) {
            Log.w(
              TAG,
              "live req ${request?.method} ${sanitizeUrl(u)} dest=${dest.take(20)} " +
                "accept=${accept.take(24)} cookie=${headers.keys.any { it.equals("Cookie", true) }}"
            )
          }
        }
        return null
      }

      override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
        super.onPageStarted(view, url, favicon)
        Log.w(TAG, "live pageStarted ${sanitizeUrl(url).take(120)}")
      }

      override fun onPageFinished(view: WebView?, url: String?) {
        super.onPageFinished(view, url)
        Log.w(TAG, "live pageFinished ${sanitizeUrl(url).take(120)}")
      }

      override fun onReceivedError(
        view: WebView?,
        request: WebResourceRequest?,
        error: android.webkit.WebResourceError?
      ) {
        super.onReceivedError(view, request, error)
        val u = request?.url?.toString().orEmpty()
        if (blockedUrls.remove(u)) return
        Log.w(
          TAG,
          "live neterr main=${request?.isForMainFrame} url=${sanitizeUrl(u).take(120)} " +
            "code=${error?.errorCode} desc=${sanitizeText(error?.description?.toString()).take(160)}"
        )
        if (isPlayerDocumentUrl(u)) {
          onChallengeDetected("neterr:${error?.errorCode}")
        }
      }

      override fun onReceivedHttpError(
        view: WebView?,
        request: WebResourceRequest?,
        errorResponse: WebResourceResponse?
      ) {
        super.onReceivedHttpError(view, request, errorResponse)
        val u = request?.url?.toString().orEmpty()
        if (blockedUrls.remove(u)) return
        Log.w(
          TAG,
          "live httperr main=${request?.isForMainFrame} url=${sanitizeUrl(u).take(130)} " +
            "status=${errorResponse?.statusCode}"
        )
        val status = errorResponse?.statusCode ?: 0
        if (isPlayerDocumentUrl(u) &&
          (status == 401 || status == 403 || status == 429 || status == 503)
        ) {
          onChallengeDetected("http:$status")
        }
      }
    }

    val widthSpec = android.view.View.MeasureSpec.makeMeasureSpec(1280, android.view.View.MeasureSpec.EXACTLY)
    val heightSpec = android.view.View.MeasureSpec.makeMeasureSpec(720, android.view.View.MeasureSpec.EXACTLY)
    wv.measure(widthSpec, heightSpec)
    wv.layout(0, 0, 1280, 720)
    wv.loadUrl(anchorUrl)
    return wv
  }

  private fun open() {
    workDir.mkdirs()
    sessions[sessionId] = this
    Log.w(TAG, "live session=$sessionId created host=${runCatching { URL(playerUrl).host }.getOrNull()}")
  }

  fun onViewAttached() {
    viewAttached = true
    startPolling()
    ensurePlaying()
  }

  fun detachView() {
    val parent = webView.parent as? ViewGroup
    parent?.removeView(webView)
  }

  private fun startPolling() {
    if (pollStarted) return
    pollStarted = true
    val runnable = object : Runnable {
      override fun run() {
        if (closed.get()) return
        pollState()
        mainHandler.postDelayed(this, 1500L)
      }
    }
    mainHandler.postDelayed(runnable, 700L)
  }

  private fun evalControl(js: String, callback: ((String?) -> Unit)? = null) {
    if (closed.get()) return
    mainHandler.post {
      if (closed.get()) return@post
      runCatching {
        webView.evaluateJavascript(js) { raw -> callback?.invoke(cloudflare.unquoteJson(raw)) }
      }
    }
  }

  fun ensurePlaying() {
    if (closed.get()) return
    evalControl("window.__avsCmd&&window.__avsCmd('play');'ok'")
  }
  private fun pollState() {
    if (closed.get()) return
    pollCount++
    evalControl(
      "JSON.stringify({s:window.__avsFrameState||null,cmd:typeof window.__avsCmd," +
        "msgs:window.__avsMsgCount||0,ctl:!!window.__avsFrameControlInstalled})"
    ) { result ->
      if (closed.get()) return@evalControl
      val now = SystemClock.uptimeMillis()
      if (pollCount <= 6 || now - lastPollLogAt >= 10_000L) {
        lastPollLogAt = now
        Log.w(
          TAG,
          "live state tracks=${tracks.size} bytes=$totalBytes " + sanitizeText(result).take(400)
        )
      }
      // Nudge the frame to play whenever it reports a paused, ready element.
      val parsed = runCatching { JSONObject(result ?: "{}") }.getOrNull()
      val video = parsed?.optJSONObject("s")?.optJSONObject("video")
      if (video != null && video.optBoolean("paused", true) && video.optInt("ready", 0) > 0) {
        ensurePlaying()
      }
      // The page's own hls.js stops requesting fragments after a failed
      // segment fetch, and timers inside the hidden frame are throttled, so
      // the stall is detected here from the last reported element state and
      // nudged with a seek to make it load again.
      if (elementWaiting && lastChunkAt > 0L) {
        val sinceChunk = now - lastChunkAt
        if (sinceChunk > STALL_NUDGE_MS && now - lastNudgeAt > STALL_NUDGE_MS) {
          lastNudgeAt = now
          nudgeCount++
          Log.w(TAG, "live stall nudge=$nudgeCount pos=$elementTime sinceChunk=$sinceChunk")
          evalControl("window.__avsCmd&&window.__avsCmd('seek',$elementTime);'nudge'")
        }
      }
    }
  }

  /** Ask the page to move playback to [startSec] so it appends that region. */
  private fun requestSeek(startSec: Double) {
    val now = SystemClock.uptimeMillis()
    val last = requestedSeeks[startSec]
    if (last != null && now - last < 2500L) return
    requestedSeeks[startSec] = now
    Log.w(TAG, "live seek page target=$startSec")
    evalControl("window.__avsCmd&&window.__avsCmd('seek',$startSec);'seek'")
  }

  private fun handleWebMessage(view: WebView, message: WebMessageCompat) {
    if (message.type == WebMessageCompat.TYPE_STRING) {
      val text = message.data.orEmpty()
      if (text.startsWith("AVS_FETCH ")) {
        handleSegmentBridge(view, text.removePrefix("AVS_FETCH "))
      } else {
        text.takeIf { it.isNotEmpty() }?.let { handleReport(it) }
      }
      return
    }
    if (message.type != WebMessageCompat.TYPE_ARRAY_BUFFER) return
    val bytes = message.arrayBuffer ?: return
    if (bytes.isEmpty()) return
    if ((bytes[0].toInt() and 0xff) == '{'.code) {
      handleReport(String(bytes, Charsets.UTF_8))
      return
    }
    if (bytes.size < 5) return
    try {
      val headLen = (bytes[0].toInt() and 0xff) or
        ((bytes[1].toInt() and 0xff) shl 8) or
        ((bytes[2].toInt() and 0xff) shl 16) or
        ((bytes[3].toInt() and 0xff) shl 24)
      if (headLen <= 0 || 4 + headLen > bytes.size) return
      val head = String(bytes, 4, headLen, Charsets.US_ASCII)
      val meta = JSONObject(head)
      val payload = if (4 + headLen == bytes.size) {
        ByteArray(0)
      } else {
        bytes.copyOfRange(4 + headLen, bytes.size)
      }
      writer.execute { onChunk(meta, payload) }
    } catch (e: Exception) {
      Log.w(TAG, "live message parse failed: ${e.message}")
    }
  }

  private fun deliverBridgeMessage(view: WebView, msg: String) {
    runCatching {
      val quoted = JSONObject.quote(msg)
      val js =
        "(function(){var f=document.getElementById('avs-frame');" +
          "if(!f||!f.contentWindow)return 'noframe';" +
          "f.contentWindow.postMessage({__avsBridgeReply:$quoted},'*');return 'sent';})()"
      view.evaluateJavascript(js, null)
    }.onFailure {
      Log.w(TAG, "live bridge deliver failed: ${it.javaClass.simpleName}:${it.message}")
    }
  }

  /**
   * Fetch a protected segment on behalf of the player page. The page's own
   * network stack cannot deliver byte-range 206 bodies through
   * shouldInterceptRequest (Chromium applies Range a second time), so the
   * shim asks Kotlin for the bytes and resolves its XHR locally.
   */
  private fun handleSegmentBridge(view: WebView, payload: String) {
    scope.launch(Dispatchers.IO) {
      var id = ""
      try {
        val obj = JSONObject(payload)
        id = obj.optString("id")
        val url = obj.optString("url")
        val headers = linkedMapOf<String, String>()
        val hn = obj.optJSONObject("headers")
        if (hn != null) {
          val it = hn.keys()
          while (it.hasNext()) {
            val key = it.next()
            headers[key] = hn.optString(key)
          }
        }
        val range = headers.entries.firstOrNull {
          it.key.equals("Range", ignoreCase = true)
        }?.value.orEmpty()
        val startedAt = SystemClock.uptimeMillis()
        val result = fetchSegmentRaw(url, headers)
        val encoded = Base64.encodeToString(result.fourth, Base64.NO_WRAP)
        if (segmentLogCount.getAndIncrement() < 40) {
          Log.w(
            TAG,
            "live bridge ok code=${result.first} len=${result.fourth.size} " +
              "ms=${SystemClock.uptimeMillis() - startedAt} range=${range.take(40)} " +
              "url=${sanitizeUrl(url)}"
          )
        }
        val chunkSize = 200_000
        val total = (encoded.length + chunkSize - 1) / chunkSize
        for (i in 0 until total) {
          val from = i * chunkSize
          val to = minOf(encoded.length, from + chunkSize)
          val out = JSONObject()
            .put("id", id)
            .put("ok", true)
            .put("seq", i)
            .put("total", total)
            .put("status", result.first)
            .put("contentType", result.second)
            .put("contentRange", result.third)
            .put("body", encoded.substring(from, to))
          val msg = "AVS_FETCH_RESULT " + out
          mainHandler.post {
            deliverBridgeMessage(view, msg)
          }
        }
      } catch (e: Exception) {
        if (segmentLogCount.getAndIncrement() < 40) {
          Log.w(
            TAG,
            "live bridge err=${e.javaClass.simpleName}:${e.message} url=${sanitizeUrl(payload)}"
          )
        }
        val out = JSONObject()
          .put("id", id)
          .put("ok", false)
          .put("error", e.message ?: e.javaClass.simpleName)
        val msg = "AVS_FETCH_RESULT " + out
        mainHandler.post { deliverBridgeMessage(view, msg) }
      }
    }
  }

  private fun fetchSegmentRaw(
    url: String,
    headers: Map<String, String>
  ): Quadruple<Int, String, String, ByteArray> {
    var lastError: Exception? = null
    for (attempt in 1..4) {
      try {
        val builder = Request.Builder().url(url).get()
        headers.forEach { (name, value) ->
          if (!name.equals("Host", true) && !name.equals("Content-Length", true)) {
            runCatching { builder.header(name, value) }
          }
        }
        segmentClient.newCall(builder.build()).execute().use { response ->
          val body = response.body?.bytes() ?: ByteArray(0)
          if (!response.isSuccessful || body.isEmpty()) {
            lastError = IOException("HTTP ${response.code} len=${body.size}")
          } else {
            return Quadruple(
              response.code,
              response.header("content-type") ?: "application/octet-stream",
              response.header("content-range").orEmpty(),
              body
            )
          }
        }
      } catch (e: Exception) {
        lastError = e
      }
      if (attempt < 4) runCatching { Thread.sleep(300L * attempt) }
    }
    throw lastError ?: IOException("segment fetch failed")
  }

  private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

  /** Element/MediaSource lifecycle reports from the page (no media bytes). */
  private fun handleReport(raw: String) {
    try {
      val obj = JSONObject(raw)
      val kind = obj.optString("kind")
      // The page wraps every report as {kind, report:{...}}.
      val payload = obj.optJSONObject("report") ?: obj
      when (kind) {
        "element" -> {
          val el = payload.optJSONObject("element") ?: payload
          elementReady = el.optInt("ready", -1)
          elementTime = el.optDouble("time", 0.0)
          val reportedDuration = el.optDouble("dur", -1.0)
          if (reportedDuration.isFinite() && reportedDuration > 0.0) {
            val changed = kotlin.math.abs(reportedDuration - elementDurationSec) > 0.5
            elementDurationSec = reportedDuration
            if (changed) {
              Log.w(TAG, "live duration full=$reportedDuration")
            }
          }
          elementWaiting = el.optString("why") == "waiting" || elementReady < 3
          val text = buildString {
            append("tag=").append(el.optString("tag"))
            append(" why=").append(el.optString("why"))
            append(" ready=").append(el.optInt("ready"))
            append(" net=").append(el.optInt("net"))
            append(" time=").append(el.optDouble("time", 0.0))
            append(" dur=").append(el.optDouble("dur", -1.0))
            append(" wh=").append(el.optString("wh"))
            append(" src=").append(sanitizeUrl(el.optString("src")))
            val err = el.optString("err")
            if (err.isNotEmpty()) append(" err=").append(err.take(120))
            if (el.optInt("plays") > 0) append(" plays=").append(el.optInt("plays"))
            if (el.optInt("seeks") > 0) append(" seeks=").append(el.optInt("seeks"))
          }
          if (text != lastElementSummary) {
            lastElementSummary = text
            Log.w(TAG, "live element ${sanitizeText(text).take(420)}")
          }
        }
        "dom" -> Log.w(
          TAG,
          "live page dom media=${payload.optInt("media")} captureStream=${payload.optBoolean("captureStream")}"
        )
        "challenge" -> {
          Log.w(
            TAG,
            "live challenge report title=${sanitizeText(payload.optString("title")).take(100)} " +
              "marker=${payload.optString("marker").take(80)}"
          )
          onChallengeDetected("frame")
        }
        "sourceopen" -> Log.w(
          TAG,
          "live sourceopen ready=${payload.optString("ready")} duration=${payload.optDouble("duration", 0.0)}"
        )
        "timeline" -> {
          val arr = payload.optJSONArray("durations")
          if (arr != null && arr.length() >= 2) {
            val durations = DoubleArray(arr.length())
            var total = 0.0
            for (i in 0 until arr.length()) {
              val d = arr.optDouble(i, 0.0)
              durations[i] = if (d.isFinite() && d > 0.0) d else DEFAULT_DURATION
              total += durations[i]
            }
            timelineDurations = durations
            Log.w(
              TAG,
              "live timeline segments=${durations.size} total=" +
                String.format(Locale.US, "%.3f", total) +
                " first=" + durations.take(4).joinToString(",") {
                  String.format(Locale.US, "%.3f", it)
                }
            )
            writer.execute {
              publishSnapshot()
              synchronized(lock) { lock.notifyAll() }
            }
          }
        }
      }
    } catch (e: Exception) {
      Log.w(TAG, "live report parse failed: ${e.message}")
    }
  }

  private fun trackFor(index: Int, mime: String): Track {
    val track = tracks.getOrPut(index) { Track(index) }
    if (track.mime.isEmpty() && mime.isNotEmpty()) track.mime = mime
    return track
  }

  private fun onChunk(meta: JSONObject, payload: ByteArray) {
    if (closed.get()) return
    try {
      val kind = meta.optString("kind")
      val trackIndex = meta.optInt("track", 0)
      val mime = meta.optString("mime")
      val track = trackFor(trackIndex, mime)
      when (kind) {
        "init" -> {
          val ext = track.ext()
          val target = File(workDir, "t${track.index}-init.$ext")
          writeAtomically(target, payload)
          track.initFile = target
          track.initBytes = payload.size.toLong()
          totalBytes += payload.size
          Log.w(
            TAG,
            "live init track=${track.index} len=${payload.size} mime=${mime.take(48)} ext=$ext"
          )
        }
        "media", "ts" -> {
          val startSec = if (meta.has("startSec") && !meta.isNull("startSec")) {
            meta.optDouble("startSec", Double.NaN).takeIf { !it.isNaN() }
          } else {
            null
          }
          val ext = track.ext()
          val seq = track.entries.size
          val name = "t${track.index}-s$seq.$ext"
          val target = File(workDir, name)
          writeAtomically(target, payload)
          track.entries.add(TrackEntry(name, target, startSec))
          track.bytes += payload.size
          totalBytes += payload.size
          lastChunkAt = SystemClock.uptimeMillis()
          if (firstChunkAt == 0L) firstChunkAt = SystemClock.uptimeMillis()
          if (track.entries.size <= 6 || track.entries.size % 20 == 0) {
            Log.w(
              TAG,
              "live chunk track=${track.index} seq=$seq len=${payload.size} kind=$kind " +
                "start=${startSec?.let { String.format(Locale.US, "%.3f", it) } ?: "?"} " +
                "mime=${mime.take(40)}"
            )
          }
        }
        else -> Log.w(TAG, "live ignored chunk kind=$kind len=${payload.size}")
      }
      publishSnapshot()
      synchronized(lock) { lock.notifyAll() }
    } catch (e: Exception) {
      Log.w(TAG, "live write failed: ${e.message}")
    }
  }

  /** Rebuild the immutable capture snapshot the data source reads. */
  private fun publishSnapshot() {
    val ordered = tracks.values.filter { it.entries.isNotEmpty() || it.initFile != null }
    if (ordered.isEmpty()) return
    // Do not hand ExoPlayer a playlist until the track layout is settled.
    // Publishing right after the first init (audio only, no segments) makes
    // the HLS tracker parse a media playlist, and the later master playlist
    // can no longer replace it, so playback stalls at STATE_BUFFERING.
    val hasMedia = ordered.any { it.entries.isNotEmpty() }
    if (!hasMedia) return
    val videoCandidate = ordered.firstOrNull { it.isVideo() }
    val audioCandidate = ordered.firstOrNull { it.isAudio() && it !== videoCandidate }
    // Publish as soon as both tracks have real media: the old 6s grace after
    // the first chunk added 6s to every startup even though the layout was
    // already complete. Keep the grace only as a fallback for one-track pages.
    val now = SystemClock.uptimeMillis()
    val videoReady = videoCandidate?.entries?.isNotEmpty() == true
    val audioReady = audioCandidate?.entries?.isNotEmpty() == true
    val bothReady = videoReady && audioReady
    if (bothReady && bothTracksReadyAt == 0L) bothTracksReadyAt = now
    val bothHaveTwo = videoCandidate != null &&
      audioCandidate != null &&
      videoCandidate.entries.size >= 2 &&
      audioCandidate.entries.size >= 2
    // Start playback soon after both tracks have media, but keep a short
    // settle window so the first snapshot has some runway instead of causing
    // immediate placeholder seeks on the hidden page.
    val settled = (bothReady && (bothHaveTwo || now - bothTracksReadyAt >= STARTUP_SETTLE_MS)) ||
      (firstChunkAt != 0L && now - firstChunkAt >= TRACK_GRACE_MS)
    if (!settled) return
    val files = HashMap<String, File>()
    val hints = HashMap<String, Double>()
    val placeholders = HashMap<String, Double>()
    val playlists = ordered.associateWith { track ->
      buildMediaPlaylist(track, files, hints, placeholders)
    }
    val videoTrack = videoCandidate
    val audioTrack = audioCandidate
    val built: Snapshot = if (videoTrack != null && audioTrack != null) {
      val master = buildString {
        append("#EXTM3U\n")
        append("#EXT-X-VERSION:7\n")
        append("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"main\",DEFAULT=YES,")
        append("AUTOSELECT=YES,URI=\"audio.m3u8\"\n")
        append("#EXT-X-STREAM-INF:BANDWIDTH=").append(maxOf(1_000_000, videoTrack.bytes * 8 / 100))
        append(",AUDIO=\"aud\"\n")
        append("video.m3u8\n")
      }
      Snapshot(
        playlistBody = master,
        audioPlaylistBody = playlists[audioTrack],
        videoPlaylistBody = playlists[videoTrack],
        files = files,
        seekHints = hints,
        placeholders = placeholders
      )
    } else {
      val single = ordered.maxByOrNull { it.bytes } ?: ordered.first()
      Snapshot(
        playlistBody = playlists[single].orEmpty(),
        audioPlaylistBody = null,
        videoPlaylistBody = null,
        files = files,
        seekHints = hints,
        placeholders = placeholders
      )
    }
    snapshot = built
  }

  /** Median segment duration derived from tfdt starts. */
  private fun segmentPace(track: Track): Double {
    val entries = track.entries
    val diffs = ArrayList<Double>()
    for (i in 0 until entries.size - 1) {
      val a = entries[i].startSec
      val b = entries[i + 1].startSec
      if (a != null && b != null) {
        val d = b - a
        if (d > 0.05 && d < 120.0) diffs.add(d)
      }
    }
    return diffs.sorted().getOrNull(diffs.size / 2) ?: DEFAULT_DURATION
  }

  /**
   * Build an exact full-length playlist. When the page's own media playlist
   * was captured, its EXTINF timeline defines one slot per real segment;
   * captured chunks are matched to slots by their tfdt start and future slots
   * are placeholders whose URL makes the hidden page seek there on demand.
   * Otherwise fall back to a uniform grid derived from captured tfdt starts.
   */
  private fun buildMediaPlaylist(
    track: Track,
    files: MutableMap<String, File>,
    hints: MutableMap<String, Double>,
    placeholders: MutableMap<String, Double>
  ): String {
    val entries = track.entries
    val ext = track.ext()
    val init = track.initFile
    val timeline = timelineDurations
    if (timeline != null && timeline.isNotEmpty()) {
      val starts = DoubleArray(timeline.size)
      var acc = 0.0
      var maxDur = 0.0
      for (i in timeline.indices) {
        starts[i] = acc
        acc += timeline[i]
        if (timeline[i] > maxDur) maxDur = timeline[i]
      }
      val slotEntries = arrayOfNulls<TrackEntry>(timeline.size)
      entries.forEach { entry ->
        val start = entry.startSec?.takeIf { it.isFinite() && it >= 0.0 } ?: return@forEach
        var lo = 0
        var hi = starts.size - 1
        while (lo < hi) {
          val mid = (lo + hi) ushr 1
          if (starts[mid] < start) lo = mid + 1 else hi = mid
        }
        var best = lo
        if (lo > 0 &&
          kotlin.math.abs(starts[lo - 1] - start) < kotlin.math.abs(starts[lo] - start)
        ) {
          best = lo - 1
        }
        val tolerance = minOf(0.6, timeline[best] * 0.45).coerceAtLeast(0.15)
        if (kotlin.math.abs(starts[best] - start) <= tolerance) {
          slotEntries[best] = entry
        }
      }
      // MP3/MPEG-TS appends have no tfdt, so map the remaining entries to the
      // earliest unfilled timeline slots in append order. Without this the
      // audio track stayed entirely placeholder and ExoPlayer never started.
      var nextSlot = 0
      entries.forEach { entry ->
        if (entry.startSec?.takeIf { it.isFinite() && it >= 0.0 } != null) return@forEach
        while (nextSlot < slotEntries.size && slotEntries[nextSlot] != null) nextSlot++
        if (nextSlot >= slotEntries.size) return@forEach
        slotEntries[nextSlot] = entry
        nextSlot++
      }
      val target = ceil(maxDur).toInt().coerceAtLeast(1)
      return buildString {
        append("#EXTM3U\n")
        append("#EXT-X-VERSION:7\n")
        append("#EXT-X-TARGETDURATION:").append(target).append("\n")
        append("#EXT-X-MEDIA-SEQUENCE:0\n")
        append("#EXT-X-PLAYLIST-TYPE:VOD\n")
        if (init != null && ext != "ts" && ext != "mp3") {
          append("#EXT-X-MAP:URI=\"").append(init.name).append("\"\n")
          files[init.name] = init
        }
        for (slot in timeline.indices) {
          val name = "t${track.index}-seg$slot.$ext"
          append("#EXTINF:")
          append(String.format(Locale.US, "%.3f", timeline[slot]))
          append(",\n")
          append(name).append("\n")
          val match = slotEntries[slot]
          if (match != null) {
            files[name] = match.file
            hints[name] = starts[slot]
          } else {
            placeholders[name] = starts[slot]
          }
        }
        append("#EXT-X-ENDLIST\n")
      }
    }

    // Fallback before the provider playlist text arrives.
    val pace = segmentPace(track)
    val target = ceil(pace).toInt().coerceAtLeast(1)
    val captured = ArrayList<Pair<Double, TrackEntry>>()
    var lastStart = 0.0
    entries.forEachIndexed { index, entry ->
      val start = entry.startSec?.takeIf { it.isFinite() && it >= 0.0 }
        ?: if (index == 0) 0.0 else lastStart + pace
      lastStart = start
      captured.add(start to entry)
    }
    captured.sortBy { it.first }
    val lastCapturedEnd = captured.maxOfOrNull { it.first }?.plus(pace) ?: 0.0
    val reported = elementDurationSec
    val totalDuration = if (reported.isFinite() && reported > 0.0) {
      reported
    } else {
      lastCapturedEnd
    }
    val slotCount = if (captured.isEmpty()) {
      0
    } else {
      ceil(totalDuration / pace).toInt().coerceAtLeast(1)
    }
    return buildString {
      append("#EXTM3U\n")
      append("#EXT-X-VERSION:7\n")
      append("#EXT-X-TARGETDURATION:").append(target).append("\n")
      append("#EXT-X-MEDIA-SEQUENCE:0\n")
      append("#EXT-X-PLAYLIST-TYPE:EVENT\n")
      append("#EXT-X-START:TIME-OFFSET=0,PRECISE=YES\n")
      if (init != null && ext != "ts" && ext != "mp3") {
        append("#EXT-X-MAP:URI=\"").append(init.name).append("\"\n")
        files[init.name] = init
      }
      var hintIndex = 0
      for (slot in 0 until slotCount) {
        val slotStart = slot * pace
        while (hintIndex < captured.size && captured[hintIndex].first < slotStart - pace / 2.0) {
          hintIndex++
        }
        val match = captured.getOrNull(hintIndex)?.takeIf {
          kotlin.math.abs(it.first - slotStart) <= pace * 0.55
        }
        val slotEnd = minOf(totalDuration, slotStart + pace)
        val slotDuration = (slotEnd - slotStart).coerceAtLeast(0.1)
        val name = "t${track.index}-seg$slot.$ext"
        append("#EXTINF:").append(String.format(Locale.US, "%.3f", if (match != null) pace else slotDuration))
        append(",\n")
        append(name).append("\n")
        if (match != null) {
          files[name] = match.second.file
          hints[name] = match.first
        } else {
          placeholders[name] = slotStart
        }
      }
    }
  }

  private fun writeAtomically(target: File, payload: ByteArray) {
    val tmp = File(target.parentFile, target.name + ".tmp")
    tmp.outputStream().use { out ->
      out.write(payload)
      out.flush()
    }
    if (target.exists()) target.delete()
    if (!tmp.renameTo(target)) {
      target.outputStream().use { out -> out.write(payload) }
      tmp.delete()
    }
  }

  fun release() {
    if (!closed.compareAndSet(false, true)) return
    sessions.remove(sessionId)
    if (currentSession === this) currentSession = null
    synchronized(lock) { lock.notifyAll() }
    scope.cancel()
    writer.shutdownNow()
    mainHandler.post {
      runCatching { webView.stopLoading() }
      runCatching { detachView() }
      runCatching { webView.destroy() }
    }
    val chunks = tracks.values.sumOf { it.entries.size }
    Log.w(TAG, "live session=$sessionId released tracks=${tracks.size} chunks=$chunks bytes=$totalBytes")
  }

  @UnstableApi
  fun dataSourceFactory(): DataSource.Factory = DataSource.Factory {
    LiveCaptureDataSource(this)
  }

  /**
   * HLS source for the locally rebuilt playlist.
   *
   * The captured playlists are EVENT playlists without `#EXT-X-ENDLIST`: they
   * grow as the page appends more segments. ExoPlayer's default tracker
   * declares such a playlist stuck once it stops changing for three target
   * durations and fails the source with PlaylistStuckException, so the stuck
   * coefficient is raised far above any real gap between segments.
   */
  @UnstableApi
  fun hlsMediaSource(uri: String = playlistUri): HlsMediaSource {
    val trackerFactory = HlsPlaylistTracker.Factory { dataSourceFactory, loadErrorHandlingPolicy, playlistParserFactory, cmcdConfiguration, downloadExecutorSupplier ->
      DefaultHlsPlaylistTracker(
        dataSourceFactory,
        loadErrorHandlingPolicy,
        playlistParserFactory,
        cmcdConfiguration,
        PLAYLIST_STUCK_COEFFICIENT,
        downloadExecutorSupplier
      )
    }
    return HlsMediaSource.Factory(DefaultHlsDataSourceFactory(dataSourceFactory()))
      .setPlaylistTrackerFactory(trackerFactory)
      .createMediaSource(MediaItem.fromUri(uri))
  }

  /** Blocks until the page produced something usable or the session dies. */
  private fun awaitFirstChunk(timeoutMs: Long): Snapshot? {
    val deadline = SystemClock.uptimeMillis() + timeoutMs
    while (SystemClock.uptimeMillis() < deadline) {
      if (closed.get()) return null
      // publishSnapshot only publishes once the track layout is settled
      // (both tracks have media, or the single-track grace expired), so use
      // it immediately instead of waiting another TRACK_GRACE_MS.
      val current = snapshot
      if (current != null) return current
      synchronized(lock) {
        try {
          lock.wait(200L)
        } catch (e: InterruptedException) {
          Thread.currentThread().interrupt()
          return null
        }
      }
    }
    return snapshot
  }

  @UnstableApi
  private class LiveCaptureDataSource(
    private val session: LiveMediaCapture
  ) : DataSource {
    private var stream: InputStream? = null
    private var uri: Uri? = null
    private var currentSpec: DataSpec? = null
    private var bytesRemaining: Long = LENGTH_UNSET
    private var listener: TransferListener? = null

    private companion object {
      private const val LENGTH_UNSET = -1L
      private const val PLAYLIST_TIMEOUT_MS = 90_000L
      private const val CHUNK_TIMEOUT_MS = 90_000L
    }

    override fun addTransferListener(transferListener: TransferListener) {
      listener = transferListener
    }

    override fun open(dataSpec: DataSpec): Long {
      uri = dataSpec.uri
      val name = dataSpec.uri.lastPathSegment.orEmpty()
      val input: InputStream
      val length: Long
      val snapshot = session.awaitFirstChunk(PLAYLIST_TIMEOUT_MS)
        ?: throw IOException("live capture produced no media (${session.pageReportedError ?: "no data"})")
      when {
        name == "playlist.m3u8" || name == "video.m3u8" || name == "audio.m3u8" -> {
          Log.w(
            TAG,
            "live ds playlist=$name len=${snapshot.playlistBody.length} tracks=${session.tracks.size} " +
              "full=${session.elementDurationSec}"
          )
          val body = when (name) {
            "video.m3u8" -> snapshot.videoPlaylistBody
            "audio.m3u8" -> snapshot.audioPlaylistBody
            else -> snapshot.playlistBody
          } ?: throw IOException("live capture has no $name")
          val bytes = body.toByteArray(Charsets.UTF_8)
          input = ByteArrayInputStream(bytes)
          length = bytes.size.toLong()
        }
        else -> {
          var file = snapshot.files[name]
          var requested = false
          val deadline = SystemClock.uptimeMillis() + CHUNK_TIMEOUT_MS
          if (file == null) {
            snapshot.placeholders[name]?.let {
              Log.w(TAG, "live ds placeholder=$name target=$it")
              requested = true
              session.requestSeek(it)
            }
          }
          while (file == null || !file.exists()) {
            if (session.closed.get()) throw IOException("live capture closed")
            if (SystemClock.uptimeMillis() >= deadline) {
              throw IOException("live capture timeout for $name")
            }
            Thread.sleep(150L)
            val fresh = session.snapshot
            if (fresh != null) {
              file = fresh.files[name]
              if (file == null && !requested) {
                fresh.placeholders[name]?.let {
                  requested = true
                  session.requestSeek(it)
                }
              }
            }
          }
          if (requested) {
            Log.w(TAG, "live ds placeholder ready=$name len=${file.length()}")
          }
          input = FileInputStream(file)
          length = file.length()
        }
      }
      val position = dataSpec.position.coerceAtLeast(0L)
      if (position > 0L) skipFully(input, position)
      stream = input
      bytesRemaining = when {
        dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
        else -> (length - position).coerceAtLeast(0L)
      }
      currentSpec = dataSpec
      listener?.onTransferInitializing(this, dataSpec, false)
      listener?.onTransferStart(this, dataSpec, false)
      return bytesRemaining
    }

    private fun skipFully(input: InputStream, count: Long) {
      var remaining = count
      while (remaining > 0) {
        val skipped = input.skip(remaining)
        if (skipped <= 0) {
          if (input.read() < 0) break
          remaining--
        } else {
          remaining -= skipped
        }
      }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
      if (length == 0) return 0
      if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
      val toRead = if (bytesRemaining == LENGTH_UNSET) {
        length
      } else {
        minOf(length.toLong(), bytesRemaining).toInt()
      }
      val read = stream?.read(buffer, offset, toRead) ?: C.RESULT_END_OF_INPUT
      if (read > 0) {
        if (bytesRemaining != LENGTH_UNSET) bytesRemaining -= read
        currentSpec?.let { listener?.onBytesTransferred(this, it, false, read) }
      }
      return if (read < 0) C.RESULT_END_OF_INPUT else read
    }

    override fun getUri(): Uri? = uri

    override fun close() {
      runCatching { stream?.close() }
      stream = null
      currentSpec?.let { listener?.onTransferEnd(this, it, false) }
      currentSpec = null
      uri = null
    }

    override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()
  }
}

/**
 * Android WebView skips to the requested Range start again when reading an
 * intercepted 206 response body. Prefix the already-sliced body so the
 * WebView's skip consumes only this prefix and reads return the real bytes.
 */
private class SkippedPrefixInputStream(
  prefixLength: Long,
  private val body: InputStream
) : InputStream() {
  private var prefixRemaining = prefixLength

  override fun available(): Int {
    val total = prefixRemaining + body.available()
    if (total > Int.MAX_VALUE) return 0
    return total.toInt()
  }

  override fun skip(n: Long): Long {
    if (n <= 0) return 0
    if (prefixRemaining == 0L) return body.skip(n)
    val skipped = minOf(n, prefixRemaining, Int.MAX_VALUE.toLong())
    prefixRemaining -= skipped
    return skipped
  }

  override fun read(): Int = body.read()

  override fun read(b: ByteArray, off: Int, len: Int): Int = body.read(b, off, len)

  override fun close() {
    body.close()
  }
}

private fun applyAndroidChromeUserAgent(context: Context, settings: WebSettings) {
  val pm = context.packageManager
  val chromeVersion = runCatching {
    @Suppress("DEPRECATION")
    pm.getPackageInfo("com.android.chrome", 0).versionName
  }.getOrNull()
  val webViewVersion = WebViewCompat.getCurrentWebViewPackage(context)?.versionName
  val full = listOfNotNull(chromeVersion, webViewVersion).firstOrNull { it.count { ch -> ch == '.' } >= 3 } ?: "159.0.8154.112"
  val major = full.substringBefore('.').takeIf { it.isNotEmpty() && it.all(Char::isDigit) } ?: "159"
  settings.userAgentString =
    "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"
  val brands = listOf(
    Triple("Google Chrome", major, full),
    Triple("Not/A)Brand", "8", "8.0.0.0"),
    Triple("Chromium", major, full)
  ).map { (brand, brandMajor, brandFull) ->
    UserAgentMetadata.BrandVersion.Builder()
      .setBrand(brand)
      .setMajorVersion(brandMajor)
      .setFullVersion(brandFull)
      .build()
  }
  val meta = UserAgentMetadata.Builder()
    .setBrandVersionList(brands)
    .setFullVersion(full)
    .setMobile(false)
    .setPlatform("Android")
    .setPlatformVersion(android.os.Build.VERSION.RELEASE + ".0.0")
    .setArchitecture("")
    .setModel(android.os.Build.MODEL)
    .build()
  runCatching { WebSettingsCompat.setUserAgentMetadata(settings, meta) }
}
