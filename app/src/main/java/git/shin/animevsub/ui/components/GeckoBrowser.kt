package git.shin.animevsub.ui.components

import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import git.shin.animevsub.utils.GeckoRuntimeProvider
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import git.shin.animevsub.utils.GeckoPermissions

/**
 * Small embedded GeckoView used for trailer players and other simple web
 * embeds. The session owns its Gecko profile, so cookies and storage match
 * the rest of the app.
 */
@Composable
fun GeckoBrowser(
  url: String,
  modifier: Modifier = Modifier
) {
  var geckoView by remember { mutableStateOf<GeckoView?>(null) }
  var session by remember { mutableStateOf<GeckoSession?>(null) }

  DisposableEffect(url) {
    onDispose {
      geckoView?.releaseSession()
      session?.close()
      geckoView = null
      session = null
    }
  }

  key(url) {
    AndroidView(
      modifier = modifier,
      factory = { context ->
        val runtime = GeckoRuntimeProvider.get(context)
        val settings = GeckoSessionSettings.Builder()
          .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_DESKTOP)
          .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_DESKTOP)
          .allowJavascript(true)
          .useTrackingProtection(false)
          .suspendMediaWhenInactive(false)
          .build()
        val geckoSession = GeckoSession(settings)
        geckoSession.permissionDelegate = GeckoPermissions.permissive
        val view = GeckoView(context).apply {
          layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
          )
        }
        geckoSession.open(runtime)
        view.setSession(geckoSession)
        geckoSession.load(GeckoSession.Loader().uri(url))
        session = geckoSession
        geckoView = view
        view
      }
    )
  }
}
