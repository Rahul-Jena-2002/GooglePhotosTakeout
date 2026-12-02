package com.takeoutfix.compose.plugins.metadataeditor

import androidx.compose.runtime.Composable
import com.takeoutfix.compose.plugins.TakeoutPlugin
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import com.takeoutfix.compose.ui.workspaces.MetadataEditorWorkspace

class MetadataEditorPlugin : TakeoutPlugin {
    override val id: String = "metadata-editor"

    @Composable
    override fun Content(appState: TakeoutAppState) {
        MetadataEditorWorkspace(appState)
    }
}
