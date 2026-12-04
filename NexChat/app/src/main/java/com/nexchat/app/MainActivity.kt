package com.nexchat.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.nexchat.app.ui.ChatScreen
import com.nexchat.app.ui.NexTheme
import com.nexchat.app.ui.SettingsScreen

class MainActivity : ComponentActivity() {
    private val vm: ChatViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            NexTheme { AppRoot(vm) }
        }
    }
}

@Composable
private fun AppRoot(vm: ChatViewModel) {
    var inSettings by rememberSaveable { mutableStateOf(false) }
    if (inSettings) {
        BackHandler { inSettings = false }
        SettingsScreen(vm) { inSettings = false }
    } else {
        ChatScreen(vm) { inSettings = true }
    }
}
