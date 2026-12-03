package com.windstrom5.rebit.desktop

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.windstrom5.rebit.desktop.ui.App
import com.windstrom5.rebit.desktop.ui.ReBitTheme

fun main() {
    val model = AppModel()
    application {
        Window(
            onCloseRequest = { model.player.stop(); exitApplication() },
            title = "Re:Bit",
            state = rememberWindowState(size = DpSize(1180.dp, 780.dp)),
        ) {
            ReBitTheme { App(model) }
        }
    }
}
