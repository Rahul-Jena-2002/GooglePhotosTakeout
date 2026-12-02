package com.takeoutfix.compose.plugins.duplicatefinder

import androidx.compose.runtime.Composable
import com.takeoutfix.compose.plugins.TakeoutPlugin
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import com.takeoutfix.compose.ui.workspaces.DuplicatesWorkspace

class DuplicateFinderPlugin : TakeoutPlugin {
    override val id: String = "duplicate-finder"

    @Composable
    override fun Content(appState: TakeoutAppState) {
        DuplicatesWorkspace(appState)
    }
}
