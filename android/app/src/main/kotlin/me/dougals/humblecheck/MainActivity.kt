package me.dougals.humblecheck

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.MutableStateFlow
import me.dougals.humblecheck.ui.theme.HumbleCheckTheme

class MainActivity : ComponentActivity() {
  private val incomingSharedText = MutableStateFlow<String?>(null)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // A recreated activity (rotation, theme change) has already handled its launch intent.
    if (savedInstanceState == null) handleIntent(intent)

    enableEdgeToEdge()
    setContent {
      val sharedText by incomingSharedText.collectAsState()
      HumbleCheckTheme {
        Surface(
          modifier = Modifier.fillMaxSize(),
          color = MaterialTheme.colorScheme.background,
        ) {
          MainNavigation(
            incomingSharedText = sharedText,
            onSharedTextConsumed = { incomingSharedText.value = null },
          )
        }
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    handleIntent(intent)
  }

  private fun handleIntent(intent: Intent?) {
    if (intent == null) return
    val text =
      when (intent.action) {
        Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
        Intent.ACTION_VIEW -> intent.dataString
        else -> null
      }
    if (!text.isNullOrBlank()) {
      incomingSharedText.value = text
    }
  }
}
