package git.shin.animevsub.ads

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.appopen.AppOpenAd
import git.shin.animevsub.BuildConfig
import git.shin.animevsub.R
import git.shin.animevsub.data.local.PreferencesManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.net.HttpURLConnection
import java.net.URL
import java.lang.ref.WeakReference
import java.util.concurrent.TimeUnit

/**
 * App-open welcome ad shown once per cold start, full screen (video or
 * static). If the ad is not ready within [LOAD_TIMEOUT_MS] the app
 * proceeds without showing it.
 *
 * The ad unit id comes from [BuildConfig.ADMOB_APP_OPEN_UNIT_ID]:
 * Google test id in debug builds, production id in release builds
 * (paired with the manifest APPLICATION_ID placeholder).
 */
object AppOpenAdManager {

  private const val LOAD_TIMEOUT_MS = 10_000L
  private const val RETRY_INTERVAL_MS = 500L
  private val AD_EXPIRY_MS = TimeUnit.HOURS.toMillis(4)

  @Volatile private var appOpenAd: AppOpenAd? = null

  @Volatile private var isLoadingAd = false

  @Volatile private var isShowingAd = false

  @Volatile private var shownThisProcess = false

  @Volatile private var loadTimeMs = 0L

  @Volatile private var initialized = false

  @Volatile private var adBlockDialogShown = false

  @Volatile private var adBlockCheckInProgress = false

  private var currentActivityRef: WeakReference<Activity>? = null

  /** Master switch from Developer Options; when false no ad is loaded or shown. */
  @Volatile var adsEnabled = true

  fun initialize(context: Context) {
    if (initialized) return
    initialized = true
    val appContext = context.applicationContext
    Thread {
      adsEnabled = runCatching {
        runBlocking { PreferencesManager(appContext).adsEnabled.first() }
      }.getOrDefault(true)
      MobileAds.initialize(appContext)
      Handler(Looper.getMainLooper()).post { loadAd(appContext) }
    }.start()
  }

  fun showAdIfAvailable(activity: Activity) {
    currentActivityRef = WeakReference(activity)
    if (!adsEnabled || shownThisProcess || isShowingAd || activity.isFinishing) return
    if (isAdAvailable()) {
      show(activity)
      return
    }
    loadAd(activity)
    val deadline = System.currentTimeMillis() + LOAD_TIMEOUT_MS
    val handler = Handler(Looper.getMainLooper())
    lateinit var retry: Runnable
    retry = Runnable {
      if (shownThisProcess || isShowingAd || activity.isFinishing) return@Runnable
      if (isAdAvailable()) {
        show(activity)
        return@Runnable
      }
      if (!isLoadingAd) {
        loadAd(activity)
      }
      if (System.currentTimeMillis() < deadline) {
        handler.postDelayed(retry, RETRY_INTERVAL_MS)
      }
    }
    handler.postDelayed(retry, RETRY_INTERVAL_MS)
  }

  private fun isAdAvailable(): Boolean {
    appOpenAd ?: return false
    return System.currentTimeMillis() - loadTimeMs < AD_EXPIRY_MS
  }

  private fun loadAd(context: Context) {
    if (!adsEnabled || isLoadingAd || isAdAvailable()) return
    isLoadingAd = true
    AppOpenAd.load(
      context,
      BuildConfig.ADMOB_APP_OPEN_UNIT_ID,
      AdRequest.Builder().build(),
      object : AppOpenAd.AppOpenAdLoadCallback() {
        override fun onAdLoaded(ad: AppOpenAd) {
          appOpenAd = ad
          loadTimeMs = System.currentTimeMillis()
          isLoadingAd = false
        }

        override fun onAdFailedToLoad(error: LoadAdError) {
          isLoadingAd = false
          checkNetworkAndMaybeShowAdBlockDialog()
        }
      }
    )
  }

  private fun show(activity: Activity) {
    val ad = appOpenAd ?: return
    shownThisProcess = true
    ad.fullScreenContentCallback = object : FullScreenContentCallback() {
      override fun onAdShowedFullScreenContent() {
        isShowingAd = true
      }

      override fun onAdDismissedFullScreenContent() {
        appOpenAd = null
        isShowingAd = false
      }

      override fun onAdFailedToShowFullScreenContent(error: AdError) {
        appOpenAd = null
        isShowingAd = false
      }
    }
    ad.show(activity)
  }

  /**
   * When an ad fails to load but the network itself works (example.com
   * reachable), an ad blocker or ad-blocking Private DNS is likely
   * intercepting the request: ask the user to disable it. Shown once
   * per process; silently skipped when offline or ads are disabled.
   */
  private fun checkNetworkAndMaybeShowAdBlockDialog() {
    // Debug builds are used for development; the blocker hint is noise there.
    if (BuildConfig.DEBUG) return
    if (!adsEnabled || adBlockDialogShown || adBlockCheckInProgress) return
    adBlockCheckInProgress = true
    Thread {
      val online = isExampleReachable()
      adBlockCheckInProgress = false
      if (!online || !adsEnabled || adBlockDialogShown) return@Thread
      val activity = currentActivityRef?.get() ?: return@Thread
      if (activity.isFinishing || activity.isDestroyed) return@Thread
      activity.runOnUiThread {
        if (!adsEnabled || adBlockDialogShown || activity.isFinishing || activity.isDestroyed) {
          return@runOnUiThread
        }
        adBlockDialogShown = true
        AlertDialog.Builder(activity)
          .setTitle(R.string.ads_blocked_title)
          .setMessage(R.string.ads_blocked_message)
          .setPositiveButton(android.R.string.ok, null)
          .show()
      }
    }.start()
  }

  private fun isExampleReachable(): Boolean = try {
    val conn = (URL("https://example.com/").openConnection() as HttpURLConnection).apply {
      instanceFollowRedirects = true
      connectTimeout = 3000
      readTimeout = 3000
      requestMethod = "GET"
      setRequestProperty("User-Agent", "Mozilla/5.0")
    }
    val code = conn.responseCode
    conn.disconnect()
    code in 200..399
  } catch (e: Exception) {
    false
  }
}
