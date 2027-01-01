package com.watermelon.desktop

import androidx.compose.runtime.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlin.system.exitProcess

fun main() {
    System.setProperty("apple.awt.application.name", "Watermelon")
    Engine.initToolkit()
    application {
        val scope = remember { CoroutineScope(SupervisorJob() + Dispatchers.Default) }
        val state = remember { AppState(scope) }
        Window(
            onCloseRequest = { state.shutdown(); exitApplication(); exitProcess(0) },
            title = "Watermelon Media Player",
            icon = painterResource("ic_watermelon.png"),
            state = rememberWindowState(size = DpSize(1000.dp, 700.dp))
        ) {
            WatermelonTheme { WatermelonApp(state) }
        }
    }
}
