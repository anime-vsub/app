package git.shin.animevsub.utils

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Cookie
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.WebExtension

/**
 * App-side cookie store synchronised with GeckoView's cookie jar through the
 * bundled capture extension's `browser.cookies` API.
 *
 * GeckoView has no public Java cookie API, so the extension background script
 * is the source of truth. It pushes a snapshot plus every cookie change to the
 * app, while writes made by OkHttp (or the Rust impersonator) are replayed into
 * Gecko as set/remove commands. The store persists to disk so synchronous
 * OkHttp `loadForRequest` calls keep working before any Gecko session starts.
 */
object GeckoCookieStore {
  private const val TAG = "AvsCore"
  private const val PREFS = "gecko_cookie_store"
  private const val KEY_COOKIES = "cookies"
  private const val KEY_PENDING = "pending"

  private val lock = Any()
  private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

  private var prefs: SharedPreferences? = null
  private var initialized = false
  private val cookies = LinkedHashMap<String, Cookie>()
  private val pending = ArrayList<JSONObject>()
  private var port: WebExtension.Port? = null
  private var awaitingSnapshot = false
  private val activeOverrides = LinkedHashMap<String, String>()
  private val overrideWaiters = HashMap<String, MutableList<(Boolean) -> Unit>>()

  fun init(context: Context) {
    if (initialized) return
    synchronized(lock) {
      if (initialized) return
      val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
      prefs = p
      loadCookiesLocked(p)
      loadPendingLocked(p)
      initialized = true
    }
  }

  fun loadForUrl(url: HttpUrl): List<Cookie> {
    val now = System.currentTimeMillis()
    var expired = false
    val result = ArrayList<Cookie>()
    synchronized(lock) {
      val it = cookies.entries.iterator()
      while (it.hasNext()) {
        val entry = it.next()
        val cookie = entry.value
        if (cookie.expiresAt < now) {
          it.remove()
          expired = true
          continue
        }
        if (cookie.matches(url)) result.add(cookie)
      }
      if (expired) persistCookiesLocked()
    }
    // Longest path first, matching RFC 6265 ordering.
    result.sortByDescending { it.path.length }
    return result
  }

  fun save(url: HttpUrl, cookiesToSave: List<Cookie>) {
    if (cookiesToSave.isEmpty()) return
    val now = System.currentTimeMillis()
    for (cookie in cookiesToSave) {
      if (cookie.expiresAt < now) {
        removeCookie(cookie)
      } else {
        synchronized(lock) {
          this.cookies[keyOf(cookie)] = cookie
          persistCookiesLocked()
          pending.add(cookieOp("set", cookie))
          persistPendingLocked()
        }
        dispatchPending()
      }
    }
  }

  fun saveCookies(urlString: String, cookiesToSave: List<Cookie>) {
    val url = urlString.toHttpUrlOrNull() ?: return
    save(url, cookiesToSave)
  }

  /** Parse a single `Set-Cookie` value (without the `Set-Cookie:` prefix). */
  fun setCookieHeader(urlString: String, headerValue: String) {
    val url = urlString.toHttpUrlOrNull() ?: return
    val value = headerValue.trim()
    if (value.isEmpty()) return
    val parsed = runCatching { Cookie.parse(url, value) }.getOrNull()
    if (parsed != null) {
      save(url, listOf(parsed))
    } else {
      // Fall back to parsing a plain name=value pair with url defaults.
      val pair = value.substringBefore(';').trim()
      val fallback = runCatching { Cookie.parse(url, pair) }.getOrNull()
      if (fallback != null) save(url, listOf(fallback))
    }
  }

  fun getCookieHeader(urlString: String): String? {
    val url = urlString.toHttpUrlOrNull() ?: return null
    val matched = loadForUrl(url)
    if (matched.isEmpty()) return null
    return matched.joinToString("; ") { "${it.name}=${it.value}" }
  }

  fun removeCookie(cookie: Cookie) {
    val removed = synchronized(lock) {
      val existed = this.cookies.remove(keyOf(cookie)) != null
      if (existed) persistCookiesLocked()
      pending.add(cookieOp("remove", cookie))
      persistPendingLocked()
      existed
    }
    dispatchPending()
    if (!removed) Log.d(TAG, "cookie remove not in local store")
  }

  fun clearForUrl(urlString: String) {
    val url = urlString.toHttpUrlOrNull() ?: return
    val now = System.currentTimeMillis()
    synchronized(lock) {
      val removed = ArrayList<Cookie>()
      val it = cookies.entries.iterator()
      while (it.hasNext()) {
        val cookie = it.next().value
        if (cookie.expiresAt < now || cookie.matches(url)) {
          it.remove()
          removed.add(cookie)
        }
      }
      if (removed.isNotEmpty()) {
        persistCookiesLocked()
        for (cookie in removed) pending.add(cookieOp("remove", cookie))
        persistPendingLocked()
      }
    }
    dispatchPending()
  }

  fun clearAll() {
    synchronized(lock) {
      val hadCookies = cookies.isNotEmpty() || pending.isNotEmpty()
      cookies.clear()
      persistCookiesLocked()
      pending.clear()
      if (hadCookies) {
        pending.add(JSONObject().put("type", "clear"))
        persistPendingLocked()
      }
    }
    dispatchPending()
  }

  /** Copy the cookies visible to [oldUrl] onto [newUrl] as host-only cookies. */
  fun migrateCookies(oldUrl: String, newUrl: String) {
    val old = oldUrl.toHttpUrlOrNull() ?: return
    val new = newUrl.toHttpUrlOrNull() ?: return
    if (old.host == new.host) return
    val migrated = ArrayList<Cookie>()
    for (source in loadForUrl(old)) {
      val copied = runCatching {
        Cookie.Builder()
          .name(source.name)
          .value(source.value)
          .hostOnlyDomain(new.host)
          .path("/")
          .build()
      }.getOrNull() ?: continue
      migrated.add(copied)
    }
    if (migrated.isNotEmpty()) save(new, migrated)
  }

  // ---- Gecko background-script bridge -------------------------------------

  val bridgeDelegate: WebExtension.MessageDelegate = object : WebExtension.MessageDelegate {
    override fun onConnect(port: WebExtension.Port) {
      attachPort(port)
      port.setDelegate(object : WebExtension.PortDelegate {
        override fun onPortMessage(message: Any, port: WebExtension.Port) {
          onGeckoMessage(message)
        }

        override fun onDisconnect(port: WebExtension.Port) {
          detachPort(port)
        }
      })
    }

    override fun onMessage(
      nativeApp: String,
      message: Any,
      sender: WebExtension.MessageSender
    ): GeckoResult<Any>? {
      onGeckoMessage(message)
      return null
    }
  }

  private fun attachPort(newPort: WebExtension.Port) {
    synchronized(lock) {
      port = newPort
      awaitingSnapshot = true
    }
    runOnMain {
      try {
        newPort.postMessage(JSONObject().put("type", "sync"))
      } catch (e: Exception) {
        Log.w(TAG, "cookie bridge sync failed: ${e.message}")
        synchronized(lock) { if (port === newPort) port = null }
        return@runOnMain
      }
      val overrides = synchronized(lock) { ArrayList(activeOverrides.entries) }
      for ((url, html) in overrides) {
        postOverrideOnPort(newPort, url, html)
      }
      val proxyPort = CloudflareChallengeProxy.ensureStarted()
      if (proxyPort > 0) postChallengeProxyOnPort(newPort, proxyPort)
    }
  }

  private fun postChallengeProxyOnPort(p: WebExtension.Port, proxyPort: Int) {
    try {
      p.postMessage(JSONObject().put("type", "challengeProxy").put("port", proxyPort))
    } catch (e: Exception) {
      Log.w(TAG, "challenge proxy bridge post failed: ${e.message}")
      synchronized(lock) { if (port === p) port = null }
    }
  }

  private fun detachPort(oldPort: WebExtension.Port) {
    synchronized(lock) {
      if (port === oldPort) {
        port = null
        awaitingSnapshot = false
      }
    }
  }

  private fun onGeckoMessage(message: Any?) {
    val obj = toJson(message) ?: run {
      Log.w(TAG, "cookie bridge unparseable message ${message?.javaClass?.name}")
      return
    }
    when (obj.optString("type")) {
      "snapshot" -> onSnapshot(obj.optJSONArray("cookies") ?: JSONArray())
      "changed" -> onChanged(obj.optJSONObject("cookie"), obj.optBoolean("removed", false))
      "reply" -> {
        if (!obj.optBoolean("ok", true)) {
          Log.w(TAG, "cookie bridge rejected op: ${obj.optString("error")}")
        }
      }
      "pageOverrideAck" -> {
        onOverrideAck(obj.optString("url"), obj.optBoolean("ok", false))
      }
      "challengeProxyAck" -> {
        if (!obj.optBoolean("ok", false)) {
          Log.w(TAG, "challenge proxy bridge unavailable port=${obj.optInt("port")}")
        }
      }
      else -> Unit
    }
  }

  /**
   * Serve [html] instead of the network response for a single top-level
   * navigation to [url], keeping the URL's real origin (and therefore the
   * cookies, Referer and storage the provider edge expects). The request is
   * answered only after the background script installed the override.
   */
  suspend fun awaitPageOverride(url: String, html: String, timeoutMs: Long = 3_000L): Boolean {
    val deferred = CompletableDeferred<Boolean>()
    val waiter: (Boolean) -> Unit = { ok ->
      if (!deferred.isCompleted) deferred.complete(ok)
    }
    synchronized(lock) {
      activeOverrides[url] = html
      overrideWaiters.getOrPut(url) { ArrayList() }.add(waiter)
    }
    runOnMain {
      val p = synchronized(lock) { port } ?: return@runOnMain
      postOverrideOnPort(p, url, html)
    }
    val installed = try {
      withTimeoutOrNull(timeoutMs) { deferred.await() } ?: false
    } finally {
      synchronized(lock) {
        overrideWaiters[url]?.let { list ->
          list.remove(waiter)
          if (list.isEmpty()) overrideWaiters.remove(url)
        }
      }
    }
    if (!installed) {
      val shouldClear = synchronized(lock) {
        if (overrideWaiters[url].isNullOrEmpty()) {
          activeOverrides.remove(url)
          true
        } else {
          false
        }
      }
      if (shouldClear) clearPageOverride(url)
    }
    return installed
  }

  fun clearPageOverride(url: String) {
    synchronized(lock) { activeOverrides.remove(url) }
    runOnMain {
      val p = synchronized(lock) { port } ?: return@runOnMain
      try {
        p.postMessage(JSONObject().put("type", "pageOverrideClear").put("url", url))
      } catch (e: Exception) {
        Log.w(TAG, "page override clear failed: ${e.message}")
        synchronized(lock) { if (port === p) port = null }
      }
    }
  }

  private fun postOverrideOnPort(p: WebExtension.Port, url: String, html: String) {
    try {
      p.postMessage(
        JSONObject()
          .put("type", "pageOverride")
          .put("url", url)
          .put("html", html)
      )
    } catch (e: Exception) {
      Log.w(TAG, "page override post failed: ${e.message}")
      synchronized(lock) { if (port === p) port = null }
    }
  }

  private fun onOverrideAck(url: String, ok: Boolean) {
    val waiters = synchronized(lock) { overrideWaiters.remove(url) } ?: return
    waiters.forEach { waiter -> runCatching { waiter(ok) } }
  }

  private fun onSnapshot(array: JSONArray) {
    val now = System.currentTimeMillis()
    synchronized(lock) {
      cookies.clear()
      for (i in 0 until array.length()) {
        val cookie = cookieFromJson(array.optJSONObject(i) ?: continue) ?: continue
        if (cookie.expiresAt >= now) cookies[keyOf(cookie)] = cookie
      }
      // Re-apply any writes queued while the bridge was disconnected, then
      // let dispatchPending() replay them into Gecko.
      for (op in pending) applyOpToLocalLocked(op, now)
      removeExpiredLocked(now)
      awaitingSnapshot = false
      persistCookiesLocked()
    }
    dispatchPending()
  }

  private fun onChanged(cookieJson: JSONObject?, removed: Boolean) {
    val cookie = cookieFromJson(cookieJson) ?: return
    val now = System.currentTimeMillis()
    synchronized(lock) {
      if (removed || cookie.expiresAt < now) {
        cookies.remove(keyOf(cookie))
      } else {
        cookies[keyOf(cookie)] = cookie
      }
      persistCookiesLocked()
    }
  }

  private fun dispatchPending() {
    runOnMain {
      val batch: ArrayList<JSONObject>
      val p: WebExtension.Port?
      synchronized(lock) {
        if (awaitingSnapshot) return@runOnMain
        p = port ?: return@runOnMain
        if (pending.isEmpty()) return@runOnMain
        batch = ArrayList(pending)
        pending.clear()
        persistPendingLocked()
      }
      val active = p ?: return@runOnMain
      for (i in batch.indices) {
        try {
          active.postMessage(batch[i])
        } catch (e: Exception) {
          Log.w(TAG, "cookie bridge post failed: ${e.message}")
          synchronized(lock) {
            if (port === active) port = null
            for (j in i until batch.size) pending.add(0, batch[j])
            persistPendingLocked()
          }
          return@runOnMain
        }
      }
    }
  }

  private fun applyOpToLocalLocked(op: JSONObject, now: Long) {
    when (op.optString("type")) {
      "set" -> {
        val cookie = cookieFromJson(op.optJSONObject("cookie")) ?: return
        if (cookie.expiresAt >= now) cookies[keyOf(cookie)] = cookie else cookies.remove(keyOf(cookie))
      }
      "remove" -> {
        val cookie = cookieFromJson(op.optJSONObject("cookie")) ?: return
        cookies.remove(keyOf(cookie))
      }
      "clear" -> cookies.clear()
    }
  }

  private fun removeExpiredLocked(now: Long) {
    val it = cookies.entries.iterator()
    while (it.hasNext()) {
      if (it.next().value.expiresAt < now) it.remove()
    }
  }

  // ---- Serialization ------------------------------------------------------

  private fun keyOf(cookie: Cookie): String = "${cookie.domain.lowercase()}|${cookie.path}|${cookie.name}"

  private fun cookieOp(type: String, cookie: Cookie): JSONObject = JSONObject()
    .put("type", type)
    .put("url", geckoUrl(cookie))
    .put("name", cookie.name)
    .put("cookie", cookieToJson(cookie))

  private fun geckoUrl(cookie: Cookie): String {
    val scheme = if (cookie.secure) "https" else "http"
    val host = cookie.domain.trimStart('.')
    val path = cookie.path.ifBlank { "/" }
    return "$scheme://$host$path"
  }

  private fun cookieToJson(cookie: Cookie): JSONObject {
    val obj = JSONObject()
      .put("name", cookie.name)
      .put("value", cookie.value)
      .put("domain", cookie.domain.trimStart('.'))
      .put("path", cookie.path)
      .put("secure", cookie.secure)
      .put("httpOnly", cookie.httpOnly)
      .put("hostOnly", cookie.hostOnly)
      .put("session", !cookie.persistent)
    if (cookie.persistent) {
      obj.put("expirationDate", cookie.expiresAt / 1000.0)
    } else {
      obj.put("expirationDate", JSONObject.NULL)
    }
    obj.put("sameSite", cookie.sameSite ?: JSONObject.NULL)
    return obj
  }

  private fun cookieFromJson(obj: JSONObject?): Cookie? {
    if (obj == null) return null
    val name = obj.optString("name")
    val value = obj.optString("value")
    val domain = obj.optString("domain").trimStart('.')
    val path = obj.optString("path").ifBlank { "/" }
    if (name.isEmpty() || domain.isEmpty()) return null
    return runCatching {
      val builder = Cookie.Builder().name(name).value(value).path(path)
      if (obj.optBoolean("hostOnly", false)) {
        builder.hostOnlyDomain(domain)
      } else {
        builder.domain(domain)
      }
      if (obj.optBoolean("secure", false)) builder.secure()
      if (obj.optBoolean("httpOnly", false)) builder.httpOnly()
      if (!obj.optBoolean("session", false) &&
        obj.has("expirationDate") &&
        !obj.isNull("expirationDate")
      ) {
        val seconds = obj.optDouble("expirationDate", 0.0)
        if (seconds > 0.0) builder.expiresAt((seconds * 1000.0).toLong())
      }
      when (obj.optString("sameSite").lowercase()) {
        "strict" -> builder.sameSite("Strict")
        "lax" -> builder.sameSite("Lax")
        "none", "no_restriction" -> builder.sameSite("None")
      }
      builder.build()
    }.getOrNull()
  }

  private fun toJson(message: Any?): JSONObject? = when (message) {
    is JSONObject -> message
    is Map<*, *> -> runCatching { JSONObject(message) }.getOrNull()
    is String -> runCatching { JSONObject(message) }.getOrNull()
    else -> null
  }

  // ---- Persistence --------------------------------------------------------

  private fun loadCookiesLocked(p: SharedPreferences) {
    val raw = p.getString(KEY_COOKIES, null) ?: return
    runCatching {
      val array = JSONArray(raw)
      val now = System.currentTimeMillis()
      for (i in 0 until array.length()) {
        val cookie = cookieFromJson(array.optJSONObject(i)) ?: continue
        if (cookie.expiresAt >= now) cookies[keyOf(cookie)] = cookie
      }
    }.onFailure { Log.w(TAG, "cookie store load failed: ${it.message}") }
  }

  private fun loadPendingLocked(p: SharedPreferences) {
    val raw = p.getString(KEY_PENDING, null) ?: return
    runCatching {
      val array = JSONArray(raw)
      for (i in 0 until array.length()) {
        array.optJSONObject(i)?.let { pending.add(it) }
      }
    }.onFailure { Log.w(TAG, "cookie pending load failed: ${it.message}") }
  }

  private fun persistCookiesLocked() {
    val array = JSONArray()
    for (cookie in cookies.values) array.put(cookieToJson(cookie))
    prefs?.edit()?.putString(KEY_COOKIES, array.toString())?.apply()
  }

  private fun persistPendingLocked() {
    val array = JSONArray()
    for (op in pending) array.put(op)
    prefs?.edit()?.putString(KEY_PENDING, array.toString())?.apply()
  }

  private fun runOnMain(block: () -> Unit) {
    if (Looper.myLooper() == Looper.getMainLooper()) {
      block()
    } else {
      mainHandler.post(block)
    }
  }
}
