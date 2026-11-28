package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.WindowRecomposerPolicy
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import com.example.ui.VoiceNoteViewModel
import com.example.ui.VoiceNotebookScreen
import com.example.ui.theme.MyApplicationTheme

/**
 * Fixed motion scale so internal Compose animations play smoothly regardless of
 * system Developer Options animation scale settings.
 */
internal object AppMotionDurationScale : MotionDurationScale {
    override val scaleFactor: Float = 1.0f
}

/**
 * Main application entry activity.
 * Configures edge-to-edge window insets and bootstraps the VoiceNotebookScreen.
 */
class MainActivity : ComponentActivity() {

    private val viewModel: VoiceNoteViewModel by viewModels {
        VoiceNoteViewModel.provideFactory(application)
    }

    @OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        WindowRecomposerPolicy.setFactory { rootView ->
            rootView.createLifecycleAwareWindowRecomposer(
                coroutineContext = AppMotionDurationScale
            )
        }
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MyApplicationTheme {
                VoiceNotebookScreen(viewModel = viewModel)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        com.example.reminder.ReminderRinger.stopRinging()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        com.example.reminder.ReminderRinger.stopRinging()
    }
}

