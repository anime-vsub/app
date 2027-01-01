package git.shin.animevsub

import android.app.Application
import android.os.Build
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.disk.DiskCache
import dagger.hilt.android.HiltAndroidApp
import git.shin.animevsub.ads.AppOpenAdManager
import git.shin.animevsub.utils.GeckoCookieStore
import git.shin.animevsub.data.remote.GeckoCookieJar
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Inject

@HiltAndroidApp
class AnimeVsubApp :
  Application(),
  ImageLoaderFactory,
  Configuration.Provider {

  companion object {
    var instance: AnimeVsubApp? = null
      private set
  }

  @Inject
  lateinit var workerFactory: HiltWorkerFactory

  override fun onCreate() {
    super.onCreate()
    instance = this
    GeckoCookieStore.init(this)
    AppIntegrityChecker.checkIntegrity(this)
    AppOpenAdManager.initialize(this)
  }

  override val workManagerConfiguration: Configuration
    get() = Configuration.Builder()
      .setWorkerFactory(workerFactory)
      .build()

  override fun newImageLoader(): ImageLoader {
    // Coil's default disk cache is sized as a percentage of free
    // storage (often gigabytes), so browsing posters grows app data
    // very quickly. Keep an LRU cap instead; artwork still benefits
    // from caching across screens.
    val imageDiskCache = DiskCache.Builder()
      .directory(cacheDir.resolve("image_cache"))
      .maxSizeBytes(32L * 1024 * 1024)
      .build()
    return ImageLoader.Builder(this)
      .diskCache(imageDiskCache)
      .okHttpClient {
        OkHttpClient.Builder()
          .cookieJar(GeckoCookieJar())
          .connectTimeout(30, TimeUnit.SECONDS)
          .readTimeout(30, TimeUnit.SECONDS)
          .writeTimeout(30, TimeUnit.SECONDS)
          .followRedirects(true)
          .followSslRedirects(true)
          .build()
      }
      .components {
        if (Build.VERSION.SDK_INT >= 28) {
          add(ImageDecoderDecoder.Factory())
        } else {
          add(GifDecoder.Factory())
        }
      }
      .build()
  }
}
