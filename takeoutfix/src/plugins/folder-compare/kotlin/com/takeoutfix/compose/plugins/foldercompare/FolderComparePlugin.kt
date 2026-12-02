package com.takeoutfix.compose.plugins.foldercompare

import androidx.compose.runtime.Composable
import com.takeoutfix.compose.plugins.TakeoutPlugin
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import com.takeoutfix.compose.ui.workspaces.CompareWorkspace

class FolderComparePlugin : TakeoutPlugin {
    override val id: String = "folder-compare"

    @Composable
    override fun Content(appState: TakeoutAppState) {
        CompareWorkspace(appState)
    }
}
