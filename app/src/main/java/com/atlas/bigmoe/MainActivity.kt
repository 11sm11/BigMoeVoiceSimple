package com.atlas.bigmoe

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.atlas.bigmoe.chat.Chat
import com.atlas.bigmoe.engine.Server
import com.atlas.bigmoe.ui.BmoeTheme
import com.atlas.bigmoe.ui.ChatScreen
import com.atlas.bigmoe.ui.ConnectScreen
import com.atlas.bigmoe.ui.SettingsScreen
import com.atlas.bigmoe.ui.SystemDarkPalette
import com.atlas.bigmoe.ui.SystemLightPalette
import com.atlas.bigmoe.ui.paletteById
import com.atlas.bigmoe.voice.AlwaysListening
import com.atlas.bigmoe.voice.Voice
import kotlinx.coroutines.launch

/**
 * BigMo Voice: a voice and text client of a BigMo server on another computer. On
 * launch it signs in with what was saved (or shows the sign-in screen), then offers the chat, with
 * DarkProof's voice, and Settings. No model runs on the phone.
 */
class MainActivity : ComponentActivity() {
    private val requestNotifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            AlwaysListening.ensureNotificationRunning(this)
        }

    private val requestAlwaysListeningPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            val micOk = results[Manifest.permission.RECORD_AUDIO] == true || AlwaysListening.hasMicPermission(this)
            if (micOk) {
                AlwaysListening.setEnabled(this, true)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Chat.init(this)
        // DarkProof voice: follows the chat to read finished replies aloud (off by default).
        Voice.init(this)
        AlwaysListening.init(this)
        lifecycleScope.launch {
            AlwaysListening.exitEvents.collect { finishAndRemoveTask() }
        }
        // Start the ongoing notification bar whenever the app is running (matching Vocal MOE).
        AlwaysListening.ensureNotificationRunning(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            AlwaysListening.needsNotificationPermission(this) &&
            !intent.getBooleanExtra(EXTRA_REQUEST_ALWAYS_LISTENING, false)
        ) {
            requestNotifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        handleAlwaysListeningIntent(intent)
        Server.autoSignIn(this)
        setContent {
            BmoeTheme(paletteById(if (isSystemInDarkTheme()) SystemDarkPalette else SystemLightPalette)) {
                Surface(color = MaterialTheme.colorScheme.background) { Root() }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAlwaysListeningIntent(intent)
    }

    private fun handleAlwaysListeningIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_REQUEST_ALWAYS_LISTENING, false) != true) return
        intent.removeExtra(EXTRA_REQUEST_ALWAYS_LISTENING)
        val needed = ArrayList<String>()
        if (!AlwaysListening.hasMicPermission(this)) needed.add(Manifest.permission.RECORD_AUDIO)
        if (AlwaysListening.needsNotificationPermission(this)) needed.add(Manifest.permission.POST_NOTIFICATIONS)
        if (Voice.needsBtPermission(this)) {
            Voice.markBtAsked(this)
            needed.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (needed.isNotEmpty()) {
            requestAlwaysListeningPermissions.launch(needed.toTypedArray())
        } else {
            AlwaysListening.setEnabled(this, true)
        }
    }

    // DarkProof voice: the recognizer and the TTS engine released with the Activity.
    override fun onDestroy() {
        if (!AlwaysListening.serviceRunning.value) Voice.shutdown()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_REQUEST_ALWAYS_LISTENING = "request_always_listening"
    }
}

private enum class Screen(val label: String, val icon: ImageVector) {
    CHAT("Chat", Icons.Filled.Email),
    SETTINGS("Settings", Icons.Filled.Settings),
}

@Composable
private fun Root() {
    val server by Server.state.collectAsStateWithLifecycle()
    if (!server.signedIn) {
        ConnectScreen()
        return
    }
    var screen by rememberSaveable { mutableStateOf(Screen.CHAT) }
    BackHandler(enabled = screen != Screen.CHAT) { screen = Screen.CHAT }
    Scaffold(
        contentWindowInsets = WindowInsets.navigationBars.only(WindowInsetsSides.Bottom),
        bottomBar = {
            NavigationBar {
                Screen.values().forEach { s ->
                    NavigationBarItem(
                        selected = screen == s,
                        onClick = { screen = s },
                        icon = { Icon(s.icon, contentDescription = s.label) },
                        label = { Text(s.label) },
                    )
                }
            }
        },
    ) { padding ->
        val m = Modifier.padding(padding).consumeWindowInsets(padding)
        when (screen) {
            Screen.CHAT -> ChatScreen(m)
            Screen.SETTINGS -> SettingsScreen(m)
        }
    }
}
