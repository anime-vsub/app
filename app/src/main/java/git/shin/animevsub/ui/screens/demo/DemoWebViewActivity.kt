package git.shin.animevsub.ui.screens.demo

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import git.shin.animevsub.ui.theme.AnimeVsubTheme

class DemoWebViewActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    setContent {
      AnimeVsubTheme {
        DemoWebViewScreen(
          url = intent.getStringExtra("url") ?: DEMO_DEFAULT_URL,
          onNavigateBack = { finish() }
        )
      }
    }
  }
}
