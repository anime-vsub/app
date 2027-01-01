package git.shin.animevsub.utils

import android.content.Context
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebExtension
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Headless GeckoSession wrapper used by [CloudflareManager]'s capture paths.
 *
 * It wires the bundled capture extension, tracks the per-frame native ports
 * opened by `avs-bridge-iso.js`, and implements JS evaluation through the
 * MAIN-world bridge (`avs-bridge-main.js`) because GeckoSession has no public
 * Java `evaluateJavascript` API.
 */
internal class GeckoHeadlessSession(
  context: Context,
  private val userAgent: String,
  private val tag: String = "AvsCore",
  private val onText: ((String) -> Unit)? = null
) {
  private val appContext = context.applicationContext
  private val runtime by lazy { GeckoRuntimeProvider.get(appContext) }
  private val closed = AtomicBoolean(false)
  private val ports = ConcurrentHashMap<String, PortInfo>()
  private val pending = ConcurrentHashMap<String, PendingEval>()
  private var session: GeckoSession? = null
  private var extensionReady = false

  private var pageStopDeferred = CompletableDeferred<Boolean>()

  private class PendingEval(val deferred: CompletableDeferred<String?>)

  private class PortInfo(val port: WebExtension.Port, url: String?) {
    @Volatile
    var pageUrl: String? = url

    @Volatile
    var top: Boolean? = null
  }

  private fun hostOf(url: String?): String? {
    val raw = url ?: return null
    return runCatching { URL(raw).host }.getOrNull()
  }

  private fun isLoopback(url: String?): Boolean = (url ?: "").startsWith("http://127.0.0.1")

  private val messageDelegate = object : WebExtension.MessageDelegate {
    override fun onConnect(port: WebExtension.Port) {
      if (closed.get()) return
      val key = System.identityHashCode(port).toString()
      val info = PortInfo(port, port.sender.url)
      ports[key] = info
      port.setDelegate(object : WebExtension.PortDelegate {
        override fun onPortMessage(message: Any, port: WebExtension.Port) {
          val obj = when (message) {
            is JSONObject -> message
            is Map<*, *> -> runCatching { JSONObject(message) }.getOrNull()
            is String -> runCatching { JSONObject(message) }.getOrNull()
            else -> null
          } ?: return
          if (obj.optString("type") == "hello") {
            info.top = obj.optBoolean("top", false)
            val href = obj.optString("href")
            if (href.isNotEmpty()) info.pageUrl = href
          }
        }

        override fun onDisconnect(port: WebExtension.Port) {
          ports.remove(key)
        }
      })
    }

    override fun onMessage(
      nativeApp: String,
      message: Any,
      sender: WebExtension.MessageSender
    ): GeckoResult<Any>? {
      if (closed.get()) return null
      val obj = message as? JSONObject ?: return null
      if (obj.optString("type") == "evalResult") {
        val id = obj.optString("id")
        val pendingEval = pending.remove(id) ?: return null
        val ok = obj.optBoolean("ok", false)
        val error = obj.optString("error")
        if (!ok || error.isNotEmpty()) {
          Log.w(tag, "gecko eval error: ${error.take(300)}")
        }
        val value = if (ok) {
          if (obj.isNull("value")) null else obj.optString("value")
        } else {
          null
        }
        pendingEval.deferred.complete(value)
        return null
      }
      if (obj.optString("type") == "text") {
        val text = obj.optString("text")
        if (text.isNotEmpty()) onText?.invoke(text)
      }
      return null
    }
  }

  fun start(onReady: (Boolean) -> Unit) {
    val builder = GeckoSessionSettings.Builder()
      .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_DESKTOP)
      .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_DESKTOP)
      .allowJavascript(true)
      .useTrackingProtection(false)
      .suspendMediaWhenInactive(false)
    if (userAgent.isNotBlank()) builder.userAgentOverride(userAgent)
    val geckoSession = GeckoSession(builder.build())
    session = geckoSession
    geckoSession.permissionDelegate = GeckoPermissions.permissive
    geckoSession.navigationDelegate = object : GeckoSession.NavigationDelegate {
      override fun onLocationChange(
        session: GeckoSession,
        url: String?,
        perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
        hasUserGesture: Boolean
      ) {
        if (url != null) Log.w(tag, "gecko page location ${url.take(100)}")
      }
    }
    geckoSession.progressDelegate = object : GeckoSession.ProgressDelegate {
      override fun onPageStart(session: GeckoSession, url: String) {
        Log.w(tag, "gecko page start ${url.take(100)}")
      }

      override fun onPageStop(session: GeckoSession, success: Boolean) {
        Log.w(tag, "gecko page stop success=$success")
        pageStopDeferred.complete(success)
      }
    }
    geckoSession.contentDelegate = object : GeckoSession.ContentDelegate {
      override fun onCrash(session: GeckoSession) {
        Log.w(tag, "gecko content process crashed")
      }
    }
    geckoSession.open(runtime)
    GeckoCaptureExtension.ensure(runtime) { ext ->
      if (closed.get()) {
        onReady(false)
        return@ensure
      }
      extensionReady = ext != null
      if (ext != null) {
        geckoSession.webExtensionController.setMessageDelegate(ext, messageDelegate, "avs")
      } else {
        Log.w(tag, "gecko capture extension unavailable")
      }
      onReady(extensionReady)
    }
  }

  fun loadUri(url: String) {
    if (closed.get()) return
    pageStopDeferred = CompletableDeferred()
    session?.load(GeckoSession.Loader().uri(url))
  }

  suspend fun awaitPageStop(timeoutMs: Long): Boolean = withTimeoutOrNull(timeoutMs) { pageStopDeferred.await() } ?: false

  suspend fun eval(
    script: String,
    timeoutMs: Long = 2500,
    preferHost: String? = null,
    topFrame: Boolean = false,
    waitForPortMs: Long = 0
  ): String? {
    if (closed.get()) return null
    val activePort = awaitPort(preferHost, topFrame, waitForPortMs) ?: return null
    return evalOnPort(activePort, script, timeoutMs)
  }

  /**
   * Resolve the target port first, then let the caller build the script.
   * [buildScript] receives whether the script must descend into the wrapper's
   * player iframe: when the port already belongs to the player frame on
   * [preferHost], the script runs directly in that frame and must not descend
   * into any nested iframe the player page may have.
   */
  suspend fun evalAdaptive(
    timeoutMs: Long = 2500,
    preferHost: String? = null,
    topFrame: Boolean = false,
    waitForPortMs: Long = 0,
    buildScript: (useIframe: Boolean) -> String?
  ): String? {
    if (closed.get()) return null
    val activePort = awaitPort(preferHost, topFrame, waitForPortMs) ?: return null
    val inHostFrame = preferHost != null &&
      activePort.top != true &&
      !isLoopback(activePort.pageUrl) &&
      hostOf(activePort.pageUrl) == preferHost
    val script = buildScript(preferHost != null && !inHostFrame) ?: return null
    return evalOnPort(activePort, script, timeoutMs)
  }

  private suspend fun awaitPort(
    preferHost: String?,
    topFrame: Boolean,
    waitForPortMs: Long
  ): PortInfo? {
    var port = selectPort(preferHost, topFrame)
    if (port == null && waitForPortMs > 0) {
      val deadline = SystemClock.uptimeMillis() + waitForPortMs
      while (port == null && !closed.get() && SystemClock.uptimeMillis() < deadline) {
        delay(100)
        port = selectPort(preferHost, topFrame)
      }
    }
    return port
  }

  private suspend fun evalOnPort(
    activePort: PortInfo,
    script: String,
    timeoutMs: Long
  ): String? {
    val id = UUID.randomUUID().toString()
    val deferred = CompletableDeferred<String?>()
    pending[id] = PendingEval(deferred)
    try {
      activePort.port.postMessage(
        JSONObject()
          .put("type", "cmd")
          .put("cmd", "eval")
          .put("id", id)
          .put("arg", script)
      )
    } catch (e: Exception) {
      pending.remove(id)
      Log.w(tag, "gecko eval post failed: ${e.message}")
      return null
    }
    return try {
      withTimeoutOrNull(timeoutMs) { deferred.await() }
    } finally {
      pending.remove(id)
    }
  }

  private fun selectPort(preferHost: String?, topFrame: Boolean = false): PortInfo? {
    val list = ports.values.toList()
    if (list.isEmpty()) return null
    if (topFrame) {
      list.firstOrNull { it.top == true }?.let { return it }
      list.firstOrNull { it.top == null && isLoopback(it.pageUrl) }?.let { return it }
    }
    if (preferHost != null) {
      list.firstOrNull { info ->
        info.top == false && hostOf(info.pageUrl) == preferHost && !isLoopback(info.pageUrl)
      }?.let { return it }
      list.firstOrNull { info ->
        hostOf(info.pageUrl) == preferHost && !isLoopback(info.pageUrl)
      }?.let { return it }
    }
    list.firstOrNull { info -> info.top == false && !isLoopback(info.pageUrl) }?.let { return it }
    list.firstOrNull { info -> info.top == true }?.let { return it }
    return list.firstOrNull()
  }

  fun close() {
    if (!closed.compareAndSet(false, true)) return
    pending.values.forEach { it.deferred.complete(null) }
    pending.clear()
    ports.clear()
    pageStopDeferred.complete(false)
    runCatching { session?.close() }
    session = null
  }
}
