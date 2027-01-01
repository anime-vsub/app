package git.shin.animevsub.utils

import android.util.Log
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession

/**
 * Permissive permission handler shared by every GeckoSession (browser
 * surfaces, visible bypass and hidden capture). The provider pages ask for
 * autoplay and persistent-storage access and Cloudflare Turnstile requests
 * storage access; without a listener Gecko reports "No listener for
 * GeckoView:ContentPermission" and the page's media setup can stall.
 */
object GeckoPermissions {
  private const val TAG = "AvsCore"

  val permissive: GeckoSession.PermissionDelegate =
    object : GeckoSession.PermissionDelegate {
      override fun onContentPermissionRequest(
        session: GeckoSession,
        perm: GeckoSession.PermissionDelegate.ContentPermission
      ): GeckoResult<Int> {
        Log.d(TAG, "gecko permission allow type=${perm.permission} uri=${perm.uri.take(100)}")
        return GeckoResult.fromValue(
          GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
        )
      }

      override fun onAndroidPermissionsRequest(
        session: GeckoSession,
        permissions: Array<String>?,
        callback: GeckoSession.PermissionDelegate.Callback
      ) {
        callback.grant()
      }

      override fun onMediaPermissionRequest(
        session: GeckoSession,
        uri: String,
        video: Array<GeckoSession.PermissionDelegate.MediaSource>?,
        audio: Array<GeckoSession.PermissionDelegate.MediaSource>?,
        callback: GeckoSession.PermissionDelegate.MediaCallback
      ) {
        callback.grant(video?.firstOrNull(), audio?.firstOrNull())
      }
    }
}
