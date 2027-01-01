package git.shin.animevsub

import android.os.Bundle
import android.util.Log
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import git.shin.animevsub.data.local.ApiStorage
import git.shin.animevsub.data.model.PlayerData
import git.shin.animevsub.data.model.ServerInfo
import git.shin.animevsub.data.remote.GeckoCookieJar
import git.shin.animevsub.data.remote.SegmentUrlInterceptor
import git.shin.animevsub.data.remote.TransformableDataSourceFactory
import git.shin.animevsub.data.remote.api_hidden.AnimeApiCore
import git.shin.animevsub.data.remote.api_hidden.PngHeaderTrimInterceptor
import git.shin.animevsub.data.remote.api_hidden.RustCore
import git.shin.animevsub.ui.components.dialogs.CloudflareBypassDialog
import git.shin.animevsub.ui.theme.AnimeVsubTheme
import git.shin.animevsub.utils.CloudflareManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File

@OptIn(UnstableApi::class)
class LiveCaptureTestActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val mode = intent.getStringExtra("mode") ?: "live"
    val cloudflare = CloudflareManager(applicationContext)
    if (mode != "live") {
      val root = FrameLayout(this)
      setContentView(root)
      root.addView(
        ComposeView(this).apply {
          setContent {
            AnimeVsubTheme {
              Box(Modifier.fillMaxSize()) {
                Text(text = "mode=$mode", modifier = Modifier.align(Alignment.Center))
              }
            }
          }
        }
      )
      lifecycleScope.launch {
        when (mode) {
          "pv-render" -> {
            val html = intent.getStringExtra("html")
              ?: "<html><body><script>var x=1;</script></body></html>"
            val r = cloudflare.evaluatePvOnRenderedPage(
              html,
              intent.getStringExtra("baseUrl"),
              8000
            )
            Log.w("AvsHeadlessTest", "pv-render result=$r")
          }
          "pv-script" -> {
            val r = cloudflare.evaluatePvScript(
              intent.getStringExtra("script") ?: "var x=1;",
              6000
            )
            Log.w("AvsHeadlessTest", "pv-script result=$r")
          }
          "render" -> {
            val url = intent.getStringExtra("url") ?: return@launch
            val r = cloudflare.loadRenderedPlayer(url)
            Log.w(
              "AvsHeadlessTest",
              "render html=${r?.html?.length} pv=${r?.pv?.take(16)} " +
                "sk=${r?.sk?.take(16)} kw=${r?.kw?.take(16)}"
            )
          }
          "direct" -> {
            val url = intent.getStringExtra("url") ?: return@launch
            val json = Json {
              ignoreUnknownKeys = true
              coerceInputValues = true
              encodeDefaults = true
              isLenient = true
            }
            val client = OkHttpClient.Builder()
              .cookieJar(GeckoCookieJar())
              .build()
            val core = AnimeApiCore(
              client,
              json,
              ApiStorage(applicationContext),
              cloudflare
            )
            val r = runCatching {
              core.getM3u8Content(url, intent.getStringExtra("referer") ?: "https://animevietsub.zone/")
            }
            Log.w(
              "AvsHeadlessTest",
              "direct ok=${r.isSuccess} len=${r.getOrNull()?.content?.length} " +
                "err=${r.exceptionOrNull()?.message}"
            )
          }
          "directplay" -> {
            val url = intent.getStringExtra("url") ?: return@launch
            val json = Json {
              ignoreUnknownKeys = true
              coerceInputValues = true
              encodeDefaults = true
              isLenient = true
            }
            val client = OkHttpClient.Builder()
              .cookieJar(GeckoCookieJar())
              .build()
            val core = AnimeApiCore(
              client,
              json,
              ApiStorage(applicationContext),
              cloudflare
            )
            val r = runCatching {
              core.getM3u8Content(url, intent.getStringExtra("referer") ?: "https://animevietsub.zone/")
            }
            val result = r.getOrNull()
            Log.w(
              "AvsHeadlessTest",
              "directplay playlist ok=${r.isSuccess} len=${result?.content?.length} " +
                "err=${r.exceptionOrNull()?.message}"
            )
            if (result == null) return@launch
            val tempFile = File(cacheDir, "temp_direct.m3u8")
            tempFile.writeText(result.content)
            val player = ExoPlayer.Builder(applicationContext).build()
            player.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
              override fun onRenderedFirstFrame(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
                Log.w("AvsHeadlessTest", "directplay firstframe renderMs=$renderTimeMs")
              }
              override fun onVideoSizeChanged(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, videoSize: androidx.media3.common.VideoSize) {
                Log.w("AvsHeadlessTest", "directplay vsize=${videoSize.width}x${videoSize.height}")
              }
              override fun onDroppedVideoFrames(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
                Log.w("AvsHeadlessTest", "directplay dropped=$droppedFrames elapsed=$elapsedMs")
              }
              override fun onLoadError(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
                mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData,
                error: java.io.IOException,
                wasCanceled: Boolean
              ) {
                Log.w(
                  "AvsHeadlessTest",
                  "directplay loaderr type=${mediaLoadData.dataType} uri=${loadEventInfo.uri.toString().take(100)} " +
                    "err=${error.javaClass.simpleName}:${error.message?.take(160)}"
                )
              }
            })
            root.addView(
              androidx.media3.ui.PlayerView(this@LiveCaptureTestActivity).apply {
                setPlayer(player)
              },
              FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
              )
            )
            val server = ServerInfo(name = "direct", extra = mapOf("file" to url, "type" to "iframe"))
            val playerData = PlayerData(
              link = result.content,
              type = "hls",
              headers = emptyMap(),
              isContent = true
            )
            val dsf = TransformableDataSourceFactory(
              server = server,
              playerData = playerData,
              urlInterceptor = SegmentUrlInterceptor { _, _, segmentUrl ->
                try {
                  RustCore.decryptSegmentUrl(segmentUrl)
                } catch (e: Exception) {
                  Log.w("AvsHeadlessTest", "seg url decrypt failed", e)
                  segmentUrl
                }
              },
              dataInterceptor = PngHeaderTrimInterceptor
            )
            val defaultFactory = androidx.media3.datasource.DefaultDataSource.Factory(
              applicationContext,
              dsf
            )
            player.setMediaSource(
              HlsMediaSource.Factory(defaultFactory).createMediaSource(
                MediaItem.fromUri(android.net.Uri.fromFile(tempFile))
              )
            )
            player.prepare()
            player.playWhenReady = true
            repeat(50) { tick ->
              delay(1000)
              val err = player.playerError
              Log.w(
                "AvsHeadlessTest",
                "directplay tick=$tick state=${player.playbackState} " +
                  "pos=${player.currentPosition} dur=${player.duration} " +
                  "buf=${player.bufferedPosition} ready=${player.playWhenReady} " +
                  "err=${err?.errorCode}:${err?.message?.take(120)}"
              )
              if (tick == 14) {
                player.seekTo(30000)
                Log.w("AvsHeadlessTest", "directplay seek=30000")
              }
              if (tick == 28) {
                player.playWhenReady = false
                Log.w("AvsHeadlessTest", "directplay pause")
              }
              if (tick == 33) {
                player.playWhenReady = true
                Log.w("AvsHeadlessTest", "directplay resume")
              }
            }
          }
          "seg" -> {
            val url = intent.getStringExtra("url") ?: return@launch
            val html = intent.getStringExtra("html") ?: "<html><body></body></html>"
            val r = cloudflare.captureSegKeysOnRenderedPage(
              html,
              intent.getStringExtra("baseUrl"),
              url,
              0,
              15000
            )
            Log.w(
              "AvsHeadlessTest",
              "seg keys=${r.byId.size} ordered=${r.ordered.size} " +
                "playlist=${r.playlist?.length} error=${r.error}"
            )
          }
        }
      }
      return
    }
    val url = intent.getStringExtra("url") ?: return
    val baseUrl = intent.getStringExtra("baseUrl")
    val root = FrameLayout(this)
    setContentView(root)
    lifecycleScope.launch {
      val session = cloudflare.startLiveCapture(url, baseUrl)
      Log.w("AvsLiveTest", "session started url=" + session.watchUrl)
      session.detachView()
      root.addView(
        session.view,
        FrameLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        )
      )
      root.addView(
        ComposeView(this@LiveCaptureTestActivity).apply {
          setContent {
            AnimeVsubTheme {
              val bypassUrl by cloudflare.bypassUrl.collectAsState()
              bypassUrl?.let { target ->
                CloudflareBypassDialog(
                  url = target,
                  onResult = { cloudflare.onBypassCompleted(it ?: target) },
                  onDismiss = { cloudflare.cancelBypass() }
                )
              }
            }
          }
        }
      )
      repeat(45) { delay(2000); Log.w("AvsLiveTest", "tick") }
    }
  }
}
