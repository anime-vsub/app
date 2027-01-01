package git.shin.animevsub.utils

import android.content.Context
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import java.io.File

/**
 * Process-wide GeckoView runtime shared by the demo browser and the hidden
 * capture session. GeckoView only allows one runtime per process.
 *
 * The config file mirrors what the old WebView session relied on: allow all
 * cookies (including third-party, so the provider iframe's service worker and
 * storage are not partitioned), disable tracking protection that blocks the
 * player assets, and start playback without a user gesture.
 */
object GeckoRuntimeProvider {
  private const val PREFS = """prefs:
  network.cookie.cookieBehavior: 0
  network.cookie.cookieBehavior.pbmode: 0
  privacy.partition.network_state: false
  privacy.trackingprotection.enabled: false
  privacy.trackingprotection.socialtracking.enabled: false
  privacy.trackingprotection.fingerprinting.enabled: false
  privacy.trackingprotection.cryptomining.enabled: false
  privacy.trackingprotection.annotate_channels: false
  privacy.trackingprotection.pbmode.enabled: false
  media.autoplay.default: 0
  media.autoplay.block-webaudio: false
  media.autoplay.blocking_policy: 0
  dom.serviceWorkers.enabled: true
"""

  @Volatile
  private var runtime: GeckoRuntime? = null

  fun get(context: Context): GeckoRuntime = runtime ?: synchronized(this) {
    runtime ?: run {
      GeckoCookieStore.init(context)
      val config = File(context.applicationContext.filesDir, "geckoview-config.yaml")
      runCatching {
        if (!config.exists() || config.readText() != PREFS) {
          config.writeText(PREFS)
        }
      }
      GeckoRuntime.create(
        context.applicationContext,
        GeckoRuntimeSettings.Builder()
          .consoleOutput(true)
          .configFilePath(config.absolutePath)
          .build()
      )
    }.also { created ->
      runtime = created
      // Register the extension early so the cookie bridge background script
      // can connect and sync the app-side store before the first page loads.
      GeckoCaptureExtension.ensure(created) {}
    }
  }
}
