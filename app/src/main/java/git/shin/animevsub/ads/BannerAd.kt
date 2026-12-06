package git.shin.animevsub.ads

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import git.shin.animevsub.BuildConfig

/**
 * Anchored adaptive banner ad. The caller gates visibility on the
 * ads-enabled preference (Developer Options). The unit id comes from
 * [BuildConfig.ADMOB_BANNER_UNIT_ID]: Google test id in debug builds,
 * production banner unit in release builds.
 */
@Composable
fun BannerAd(modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val widthDp = LocalConfiguration.current.screenWidthDp
  val adView = remember(widthDp) {
    AdView(context).apply {
      setAdSize(AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(context, widthDp))
      adUnitId = BuildConfig.ADMOB_BANNER_UNIT_ID
      loadAd(AdRequest.Builder().build())
    }
  }
  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_PAUSE -> adView.pause()
        Lifecycle.Event.ON_RESUME -> adView.resume()
        else -> Unit
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
      adView.destroy()
    }
  }
  AndroidView(factory = { adView }, modifier = modifier)
}
