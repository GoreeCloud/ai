package com.goreecloud.ai.preview

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics

/** Explicit device clipboard handoff for drafts that cannot be sent on a closed test session. */
@Composable
internal fun ClosedQualificationDraftCopy(draft: String) {
    val context = LocalContext.current
    val clipboard = remember(context) { context.getSystemService(ClipboardManager::class.java) }
    var status by remember(draft) { mutableStateOf<String?>(null) }
    OutlinedButton(enabled = draft.isNotBlank() && clipboard != null, onClick = {
        if (draft.isNotBlank() && clipboard != null) {
            try {
                val clip = ClipData.newPlainText("Local assistant draft", draft)
                clip.description.extras = PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
                clipboard.setPrimaryClip(clip)
                status = "Draft copied to the device clipboard."
            } catch (_: RuntimeException) {
                status = "Couldn’t copy the draft."
            }
        }
    }) { Text("Copy draft to clipboard") }
    status?.let { Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
}
