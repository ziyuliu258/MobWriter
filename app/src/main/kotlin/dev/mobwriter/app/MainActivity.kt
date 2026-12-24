package dev.mobwriter.app

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import dev.mobwriter.app.platform.AndroidPlatform
import dev.mobwriter.app.ui.MobWriterApp
import dev.mobwriter.app.ui.finishAuthorization
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var platform: AndroidPlatform

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        platform = AndroidPlatform.shared(
            this,
            AndroidPlatform.installedBuild(this, BuildConfig.UPDATE_OWNER, BuildConfig.UPDATE_REPO),
        )
        handleLink(intent)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        window.isStatusBarContrastEnforced = false
        window.isNavigationBarContrastEnforced = false
        setContent {
            MobWriterApp(platform)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLink(intent)
    }

    /** 授权完成后从浏览器跳回 `mobwriter://oauth/finish`。 */
    private fun handleLink(intent: Intent) {
        val url = intent.dataString ?: return
        if (!url.startsWith("mobwriter://oauth/finish")) return
        intent.data = null
        lifecycleScope.launch {
            finishAuthorization(platform, url)?.let(platform::toast)
        }
    }
}
