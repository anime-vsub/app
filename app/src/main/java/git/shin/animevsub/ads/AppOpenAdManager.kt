package git.shin.animevsub.ads

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import java.util.concurrent.TimeUnit

/**
 * Full-screen welcome ad shown once per cold start (video or static),
 * like an app-open ad. If the ad is not ready within [LOAD_TIMEOUT_MS]
 * the app proceeds without showing it.
 *
 * Uses Google's test ad unit for now; replace [AD_UNIT_ID] and the
 * manifest APPLICATION_ID with the production AdMob IDs before release.
 */
object AppOpenAdManager {

  // Google test interstitial ad unit id.
  private const val AD_UNIT_ID = "ca-app-pub-3940256099942544/1033173712"
  private const val LOAD_TIMEOUT_MS = 10_000L
  private const val RETRY_INTERVAL_MS = 500L
  private val AD_EXPIRY_MS = TimeUnit.HOURS.toMillis(1)

  @Volatile private var interstitialAd: InterstitialAd? = null

  @Volatile private var isLoadingAd = false

  @Volatile private var isShowingAd = false

  @Volatile private var shownThisProcess = false

  @Volatile private var loadTimeMs = 0L

  @Volatile private var initialized = false

  fun initialize(context: Context) {
    if (initialized) return
    initialized = true
    val appContext = context.applicationContext
    Thread {
      MobileAds.initialize(appContext)
      Handler(Looper.getMainLooper()).post { loadAd(appContext) }
    }.start()
  }

  fun showAdIfAvailable(activity: Activity) {
    if (shownThisProcess || isShowingAd || activity.isFinishing) return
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
    interstitialAd ?: return false
    return System.currentTimeMillis() - loadTimeMs < AD_EXPIRY_MS
  }

  private fun loadAd(context: Context) {
    if (isLoadingAd || isAdAvailable()) return
    isLoadingAd = true
    InterstitialAd.load(
      context,
      AD_UNIT_ID,
      AdRequest.Builder().build(),
      object : InterstitialAdLoadCallback() {
        override fun onAdLoaded(ad: InterstitialAd) {
          interstitialAd = ad
          loadTimeMs = System.currentTimeMillis()
          isLoadingAd = false
        }

        override fun onAdFailedToLoad(error: LoadAdError) {
          isLoadingAd = false
        }
      }
    )
  }

  private fun show(activity: Activity) {
    val ad = interstitialAd ?: return
    shownThisProcess = true
    ad.fullScreenContentCallback = object : FullScreenContentCallback() {
      override fun onAdShowedFullScreenContent() {
        isShowingAd = true
      }

      override fun onAdDismissedFullScreenContent() {
        interstitialAd = null
        isShowingAd = false
      }

      override fun onAdFailedToShowFullScreenContent(error: AdError) {
        interstitialAd = null
        isShowingAd = false
      }
    }
    ad.show(activity)
  }
}
