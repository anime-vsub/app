package git.shin.animevsub.ui.components.dialogs

import android.net.Uri
import android.util.Log
import android.view.ViewGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import git.shin.animevsub.R
import git.shin.animevsub.ui.theme.AccentMain
import git.shin.animevsub.ui.theme.DarkBackground
import git.shin.animevsub.ui.theme.TextGrey
import git.shin.animevsub.ui.theme.TextPrimary
import git.shin.animevsub.utils.GeckoCaptureExtension
import git.shin.animevsub.utils.GeckoCookieStore
import git.shin.animevsub.utils.GeckoLocalHtmlPage
import git.shin.animevsub.utils.GeckoPermissions
import git.shin.animevsub.utils.GeckoRuntimeProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloudflareBypassDialog(
  url: String,
  onResult: (String?) -> Unit,
  onDismiss: () -> Unit
) {
  val currentOnResult by rememberUpdatedState(onResult)
  var geckoView by remember { mutableStateOf<GeckoView?>(null) }
  var session by remember { mutableStateOf<GeckoSession?>(null) }
  var canGoBack by remember { mutableStateOf(false) }
  var canGoForward by remember { mutableStateOf(false) }
  var progress by remember { mutableIntStateOf(0) }
  var currentUrl by remember { mutableStateOf(url) }
  val loadingText = stringResource(R.string.loading)
  var pageTitle by remember { mutableStateOf(loadingText) }
  var pageLoaded by remember { mutableStateOf(false) }
  var completed by remember { mutableStateOf(false) }
  var sawChallenge by remember { mutableStateOf(false) }
  val expectedPlayerUrl = remember(url) {
    url.replace(Regex("#[^#]*avs_capture=[^#]*"), "").substringBefore("#")
  }
  val expectedHost = remember(expectedPlayerUrl) {
    runCatching { Uri.parse(expectedPlayerUrl).host }.getOrNull().orEmpty()
  }
  val expectedPath = remember(expectedPlayerUrl) {
    runCatching { Uri.parse(expectedPlayerUrl).path }.getOrNull().orEmpty()
  }
  val scope = rememberCoroutineScope()
  var localPage by remember { mutableStateOf<GeckoLocalHtmlPage?>(null) }
  var overrideUrl by remember { mutableStateOf<String?>(null) }

  LaunchedEffect(Unit) {
    while (!completed) {
      delay(400)
      if (!pageLoaded) continue
      val title = pageTitle.trim()
      if (title.isEmpty() || title == loadingText) continue
      if (title.contains("Solved 0x0000", ignoreCase = true)) {
        Log.w("AvsCore", "bypass solved marker title=$title")
        completed = true
        currentOnResult(currentUrl)
        break
      }
      if (isChallengeTitle(title)) continue
      // The probe is the primary completion signal; this title fallback
      // only covers simple pages that navigate straight past the challenge.
      Log.w("AvsCore", "bypass challenge cleared title=${title.take(80)}")
      completed = true
      currentOnResult(currentUrl)
      break
    }
  }

  DisposableEffect(Unit) {
    onDispose {
      overrideUrl?.let { GeckoCookieStore.clearPageOverride(it) }
      localPage?.close()
      geckoView?.releaseSession()
      session?.close()
    }
  }

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(
      usePlatformDefaultWidth = false,
      dismissOnBackPress = true,
      dismissOnClickOutside = false
    )
  ) {
    Surface(
      modifier = Modifier.fillMaxSize(),
      color = DarkBackground
    ) {
      Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
          Column {
            TopAppBar(
              modifier = Modifier.height(56.dp),
              title = {
                Column {
                  Text(
                    text = pageTitle,
                    color = TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                  )
                  Text(
                    text = currentUrl,
                    color = TextGrey,
                    fontSize = 10.sp,
                    maxLines = 1
                  )
                }
              },
              actions = {
                IconButton(onClick = {
                  val s = session ?: return@IconButton
                  if (progress < 100) s.stop() else s.reload()
                }) {
                  Icon(
                    imageVector = if (progress < 100) Icons.Default.Close else Icons.Default.Refresh,
                    contentDescription = if (progress < 100) {
                      stringResource(R.string.stop)
                    } else {
                      stringResource(R.string.reload)
                    },
                    tint = TextPrimary,
                    modifier = Modifier.size(20.dp)
                  )
                }
              },
              colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
            )
            if (progress < 100) {
              LinearProgressIndicator(
                progress = { progress / 100f },
                modifier = Modifier
                  .fillMaxWidth()
                  .height(2.dp),
                color = AccentMain,
                trackColor = Color.Transparent
              )
            } else {
              HorizontalDivider(color = Color.White.copy(alpha = 0.1f), thickness = 0.5.dp)
            }
          }
        },
        bottomBar = {
          Surface(
            color = DarkBackground,
            tonalElevation = 8.dp,
            modifier = Modifier.navigationBarsPadding()
          ) {
            Column {
              HorizontalDivider(color = Color.White.copy(alpha = 0.1f), thickness = 0.5.dp)
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .height(52.dp)
                  .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
              ) {
                IconButton(onClick = {
                  session?.stop()
                  onDismiss()
                }) {
                  Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = stringResource(R.string.close),
                    tint = TextPrimary,
                    modifier = Modifier.size(24.dp)
                  )
                }

                IconButton(
                  onClick = { session?.goBack() },
                  enabled = canGoBack
                ) {
                  Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.back),
                    tint = if (canGoBack) TextPrimary else TextGrey,
                    modifier = Modifier.size(24.dp)
                  )
                }

                IconButton(
                  onClick = { session?.goForward() },
                  enabled = canGoForward
                ) {
                  Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = stringResource(R.string.forward),
                    tint = if (canGoForward) TextPrimary else TextGrey,
                    modifier = Modifier.size(24.dp)
                  )
                }

                Spacer(modifier = Modifier.weight(1f))
              }
            }
          }
        },
        containerColor = DarkBackground
      ) { padding ->
        Column(
          modifier = Modifier
            .fillMaxSize()
            .padding(padding)
        ) {
          AndroidView(
            factory = { ctx ->
              val runtime = GeckoRuntimeProvider.get(ctx)
              val settings = GeckoSessionSettings.Builder()
                .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_DESKTOP)
                .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_DESKTOP)
                .allowJavascript(true)
                .useTrackingProtection(false)
                .suspendMediaWhenInactive(false)
                .build()
              val geckoSession = GeckoSession(settings)
              geckoSession.permissionDelegate = GeckoPermissions.permissive
              val view = GeckoView(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(
                  ViewGroup.LayoutParams.MATCH_PARENT,
                  ViewGroup.LayoutParams.MATCH_PARENT
                )
              }

              geckoSession.navigationDelegate = object : GeckoSession.NavigationDelegate {
                override fun onCanGoBack(session: GeckoSession, value: Boolean) {
                  canGoBack = value
                }

                override fun onCanGoForward(session: GeckoSession, value: Boolean) {
                  canGoForward = value
                }

                override fun onLocationChange(
                  session: GeckoSession,
                  location: String?,
                  perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                  hasUserGesture: Boolean
                ) {
                  if (!location.isNullOrBlank()) currentUrl = location
                }
              }

              geckoSession.progressDelegate = object : GeckoSession.ProgressDelegate {
                override fun onProgressChange(session: GeckoSession, newProgress: Int) {
                  progress = newProgress
                }

                override fun onPageStart(session: GeckoSession, startUrl: String) {
                  progress = 5
                  pageLoaded = false
                  pageTitle = loadingText
                }

                override fun onPageStop(session: GeckoSession, success: Boolean) {
                  progress = 100
                  pageLoaded = true
                }
              }

              geckoSession.contentDelegate = object : GeckoSession.ContentDelegate {
                override fun onTitleChange(session: GeckoSession, title: String?) {
                  if (!title.isNullOrBlank()) pageTitle = title
                }
              }

              geckoSession.open(runtime)
              view.setSession(geckoSession)

              GeckoCaptureExtension.ensure(runtime) { ext ->
                if (ext != null) {
                  geckoSession.webExtensionController.setMessageDelegate(
                    ext,
                    object : WebExtension.MessageDelegate {
                      override fun onMessage(
                        nativeApp: String,
                        message: Any,
                        sender: WebExtension.MessageSender
                      ): GeckoResult<Any>? {
                        val report = parseBypassReport(message) ?: return null
                        val challenge = report.optBoolean("challenge", true)
                        val ready = report.optString("ready")
                        val title = report.optString("title")
                        val href = report.optString("href")
                        val media = report.optBoolean("media", false)
                        Log.w(
                          "AvsCore",
                          "bypass probe report challenge=$challenge ready=$ready " +
                            "media=$media href=${href.take(100)} title=${title.take(60)}"
                        )
                        if (challenge) {
                          if (!sawChallenge) {
                            Log.w("AvsCore", "bypass probe challenge seen title=${title.take(60)}")
                          }
                          sawChallenge = true
                          return null
                        }
                        val hrefUri = runCatching { Uri.parse(href) }.getOrNull()
                        val hrefHost = hrefUri?.host.orEmpty()
                        val hrefPath = hrefUri?.path.orEmpty()
                        val hasChallengeToken = runCatching {
                          hrefUri?.queryParameterNames?.any {
                            it.startsWith("__cf_chl")
                          } == true
                        }.getOrDefault(false)
                        val isPlayerHref = hrefHost.equals(expectedHost, ignoreCase = true) &&
                          (expectedPath.isEmpty() || hrefPath == expectedPath) &&
                          !hasChallengeToken
                        if (!isPlayerHref) {
                          Log.w(
                            "AvsCore",
                            "bypass probe waiting host=$hrefHost path=$hrefPath " +
                              "token=$hasChallengeToken ready=$ready"
                          )
                          return null
                        }
                        if (ready == "complete" &&
                          !isChallengeTitle(title) &&
                          (media || sawChallenge)
                        ) {
                          if (!completed) {
                            Log.w(
                              "AvsCore",
                              "bypass probe cleared ready=$ready media=$media " +
                                "title=${title.take(60)}"
                            )
                            completed = true
                            currentOnResult(currentUrl)
                          }
                        }
                        return null
                      }
                    },
                    "avs"
                  )
                }
                // Show the player inside the site's wrapper origin so the
                // provider's iframe-only check passes and Cloudflare stores
                // its clearance cookie in the same partition the hidden
                // capture wrapper uses. The iframe is only marked with
                // avs_bypass=1, which arms the read-only probe but not the
                // capture shims that break Turnstile.
                scope.launch {
                  val cleanUrl = url.replace(Regex("#[^#]*avs_capture=[^#]*"), "")
                  val probeUrl = if (cleanUrl.contains("#")) {
                    "$cleanUrl&avs_bypass=1"
                  } else {
                    "$cleanUrl#avs_bypass=1"
                  }
                  val uri = Uri.parse(cleanUrl)
                  val nextUrl = uri.getQueryParameter("nextUrl")
                  val isPlayer = uri.path.orEmpty().contains("/player/") || nextUrl != null
                  if (!isPlayer) {
                    geckoSession.load(GeckoSession.Loader().uri(probeUrl))
                    return@launch
                  }
                  val wrapperHost = runCatching {
                    java.net.URL(nextUrl ?: cleanUrl).host
                  }.getOrNull()?.takeIf { it.isNotBlank() }
                  val wrapperHtml = "<html><head><meta charset=\"utf-8\">" +
                    "<meta name=\"viewport\" content=\"width=device-width\"></head>" +
                    "<body style=\"margin:0;background:#000\">" +
                    "<iframe id=\"avs-frame\" src=\"" +
                    probeUrl.replace("&", "&amp;").replace("\"", "%22") +
                    "\" allow=\"autoplay; fullscreen\" " +
                    "style=\"position:fixed;left:0;top:0;width:100%;height:100%;border:0\" " +
                    "allowfullscreen></iframe></body></html>"
                  if (wrapperHost != null) {
                    val anchor = "https://$wrapperHost/__avs_bypass__"
                    val installed = GeckoCookieStore.awaitPageOverride(anchor, wrapperHtml, 3_000L)
                    if (installed) {
                      overrideUrl = anchor
                      geckoSession.load(GeckoSession.Loader().uri(anchor))
                      return@launch
                    }
                  }
                  val local = GeckoLocalHtmlPage(wrapperHtml)
                  localPage = local
                  geckoSession.load(GeckoSession.Loader().uri(local.url))
                }
              }

              session = geckoSession
              geckoView = view
              view
            },
            modifier = Modifier.fillMaxSize()
          )
        }
      }
    }
  }
}

private fun isChallengeTitle(title: String): Boolean = title.contains("Just a moment", ignoreCase = true) ||
  title.contains("Chờ", ignoreCase = true) ||
  title.contains("Attention Required", ignoreCase = true) ||
  title.contains("Cloudflare", ignoreCase = true) ||
  title.contains("Xác minh", ignoreCase = true) ||
  title.contains("Verify you are human", ignoreCase = true) ||
  title.contains("Đang xác minh", ignoreCase = true) ||
  title.contains("Verifying", ignoreCase = true)

private fun parseBypassReport(message: Any?): JSONObject? {
  val obj = message as? JSONObject ?: return null
  if (obj.optString("type") != "text") return null
  val text = obj.optString("text")
  if (!text.startsWith("{")) return null
  val report = runCatching { JSONObject(text) }.getOrNull() ?: return null
  return report.takeIf { it.optString("kind") == "bypass" }
}
