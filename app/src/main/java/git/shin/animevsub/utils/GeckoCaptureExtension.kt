package git.shin.animevsub.utils

import android.util.Log
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension

/**
 * Installs the bundled capture WebExtension (document-start bridge, MSE hook
 * and the header-stripping background script) exactly once per process and
 * hands it to every GeckoSession that needs it.
 */
object GeckoCaptureExtension {
  const val ID = "avs-capture@animevsub"
  private const val ASSET_PATH = "resource://android/assets/avs-gecko/"
  private const val TAG = "AvsCore"

  /**
   * The bundled content scripts are injected into every Gecko tab, but they
   * only arm themselves when the document (or its referrer) carries this
   * capture marker. Capture sessions add the marker to the wrapper/player
   * URLs as a fragment (or query for the wrapper override) so normal browsing,
   * login and trailer embeds are left untouched.
   */
  fun markCaptureFragment(url: String, marker: String): String {
    if (url.contains(Regex("[?#&]avs_capture="))) return url
    val separator = if (url.contains('#')) "&" else "#"
    return "$url${separator}avs_capture=$marker"
  }

  fun markCaptureQuery(url: String, marker: String): String {
    if (url.contains(Regex("[?#&]avs_capture="))) return url
    val separator = if (url.contains('?')) "&" else "?"
    return "$url${separator}avs_capture=$marker"
  }

  @Volatile
  private var installed: WebExtension? = null

  private var pending = false
  private val waiters = ArrayList<(WebExtension?) -> Unit>()

  fun ensure(runtime: GeckoRuntime, callback: (WebExtension?) -> Unit) {
    installed?.let {
      callback(it)
      return
    }
    synchronized(this) {
      waiters.add(callback)
      if (pending) return
      pending = true
    }
    runtime.webExtensionController.ensureBuiltIn(ASSET_PATH, ID).accept(
      { ext ->
        installed = ext
        pending = false
        runCatching { ext?.setMessageDelegate(GeckoCookieStore.bridgeDelegate, "avs_cookies") }
          .onFailure { Log.w(TAG, "cookie bridge delegate failed: ${it.message}") }
        deliver(ext)
      },
      { err ->
        Log.w(TAG, "gecko extension install failed: ${err?.message}")
        pending = false
        deliver(null)
      }
    )
  }

  private fun deliver(ext: WebExtension?) {
    val list = synchronized(this) {
      ArrayList(waiters).also { waiters.clear() }
    }
    list.forEach { cb -> runCatching { cb(ext) } }
  }
}
