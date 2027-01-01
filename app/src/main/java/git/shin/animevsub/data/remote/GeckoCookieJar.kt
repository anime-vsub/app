package git.shin.animevsub.data.remote

import git.shin.animevsub.utils.GeckoCookieStore
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

/** OkHttp cookie jar backed by the GeckoView cookie store. */
class GeckoCookieJar : CookieJar {
  override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
    GeckoCookieStore.save(url, cookies)
  }

  override fun loadForRequest(url: HttpUrl): List<Cookie> = GeckoCookieStore.loadForUrl(url)
}
