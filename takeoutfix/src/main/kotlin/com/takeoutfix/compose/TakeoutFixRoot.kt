package com.takeoutfix.compose

import androidx.compose.runtime.Composable
import com.takeoutfix.compose.ui.shell.AppShell
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import org.springframework.context.ConfigurableApplicationContext

@Composable
fun TakeoutFixRoot(
    springContext: ConfigurableApplicationContext?,
    appState: TakeoutAppState = TakeoutAppState()
) {
    AppShell(appState = appState, springContext = springContext)
}
