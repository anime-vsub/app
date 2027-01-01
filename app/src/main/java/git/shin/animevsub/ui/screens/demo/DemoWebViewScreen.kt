package git.shin.animevsub.ui.screens.demo

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import git.shin.animevsub.R
import git.shin.animevsub.ui.theme.AccentMain
import git.shin.animevsub.ui.theme.DarkBackground
import git.shin.animevsub.ui.theme.TextGrey
import git.shin.animevsub.ui.theme.TextPrimary
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import git.shin.animevsub.utils.GeckoRuntimeProvider
import git.shin.animevsub.utils.GeckoPermissions

const val DEMO_DEFAULT_URL = "https://animevietsub.zone/phim/meitantei-precure-a5914/xem-phim.html"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DemoWebViewScreen(
  url: String = DEMO_DEFAULT_URL,
  onNavigateBack: () -> Unit
) {
  var geckoView by remember { mutableStateOf<GeckoView?>(null) }
  var session by remember { mutableStateOf<GeckoSession?>(null) }
  var canGoBack by remember { mutableStateOf(false) }
  var progress by remember { mutableIntStateOf(0) }
  var pageTitle by remember { mutableStateOf("") }
  var currentUrl by remember { mutableStateOf(url) }

  val handleBack: () -> Unit = {
    val s = session
    if (s != null && canGoBack) {
      s.goBack()
    } else {
      onNavigateBack()
    }
  }

  BackHandler(onBack = handleBack)

  DisposableEffect(Unit) {
    onDispose {
      geckoView?.releaseSession()
      session?.close()
    }
  }

  Scaffold(
    modifier = Modifier.fillMaxSize(),
    topBar = {
      Column {
        TopAppBar(
          title = {
            Column {
              Text(
                text = pageTitle.ifBlank { stringResource(R.string.loading) },
                color = TextPrimary,
                fontSize = 15.sp,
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
          navigationIcon = {
            IconButton(onClick = handleBack) {
              Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.back),
                tint = TextPrimary
              )
            }
          },
          actions = {
            IconButton(onClick = { session?.reload() }) {
              Icon(
                imageVector = Icons.Default.Refresh,
                contentDescription = stringResource(R.string.reload),
                tint = TextPrimary
              )
            }
          },
          colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
        )
        if (progress in 1..99) {
          LinearProgressIndicator(
            progress = { progress / 100f },
            modifier = Modifier
              .fillMaxWidth()
              .height(2.dp),
            color = AccentMain,
            trackColor = Color.Transparent
          )
        }
      }
    },
    containerColor = DarkBackground
  ) { padding ->
    AndroidView(
      modifier = Modifier
        .fillMaxSize()
        .padding(padding),
      factory = { context ->
        val view = GeckoView(context)
        val runtime = GeckoRuntimeProvider.get(context)
        val geckoSession = GeckoSession()
        geckoSession.permissionDelegate = GeckoPermissions.permissive
        geckoSession.navigationDelegate = object : GeckoSession.NavigationDelegate {
          override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
            canGoBackState = canGoBack
          }

          override fun onLocationChange(
            session: GeckoSession,
            url: String?,
            perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
            hasUserGesture: Boolean
          ) {
            if (url != null) currentUrl = url
          }

          private var canGoBackState: Boolean
            get() = canGoBack
            set(value) {
              canGoBack = value
            }
        }
        geckoSession.progressDelegate = object : GeckoSession.ProgressDelegate {
          override fun onProgressChange(session: GeckoSession, newProgress: Int) {
            progress = newProgress
          }

          override fun onPageStart(session: GeckoSession, url: String) {
            progress = 1
          }

          override fun onPageStop(session: GeckoSession, success: Boolean) {
            progress = 100
          }
        }
        geckoSession.contentDelegate = object : GeckoSession.ContentDelegate {
          override fun onTitleChange(session: GeckoSession, title: String?) {
            pageTitle = title.orEmpty()
          }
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
