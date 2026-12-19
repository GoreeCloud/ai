package com.goreecloud.ai.preview

import android.os.Bundle
import android.os.Looper
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Column
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import java.util.concurrent.Executor

/** Same-process qualification only. The private activity reads no launch extras. */
class LocalQualificationActivity : ComponentActivity() {
    private var bound = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { Text("Local qualification is not connected") } }
    }

    /** An in-process harness supplies one explicit ephemeral loopback binding. */
    fun bindLoopback(port: Int, credential: String, reader: Executor, stopper: Executor, allowHistory: Boolean) {
        check(Looper.myLooper() == Looper.getMainLooper() && !bound && !isFinishing && !isDestroyed)
        require(port in 1..65535 && credential.matches(Regex("[A-Za-z0-9_-]{43}")))
        bound = true
        val history = if (allowHistory) QualificationHistoryBinding(
            rejection = { prompt, previous ->
                try {
                    LocalQualificationRequest.createWithSelectedHistory(port, credential, prompt, previous)
                    null
                } catch (_: IllegalArgumentException) {
                    "This prompt and exchange exceed the local limits. Shorten the prompt or leave the exchange out."
                }
            },
            call = { prompt, previous ->
                DebugQualificationTurn.prepareCallWithPrevious(port, credential, prompt, reader, stopper, previous)
            }
        ) else null
        setContent {
            MaterialTheme {
                Column {
                    Text("Local test only. Leaving this screen closes this Android session.")
                    LocalAssistantQualificationPane(LocalQualificationRequest::promptIssue, history) { prompt ->
                        DebugQualificationTurn.prepareCall(port, credential, prompt, reader, stopper)
                    }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        if (bound && !isFinishing) {
            // Detach the pane so its disposal drops the turn and requests transport stop.
            // A later launch has no retained binding and must be admitted again.
            setContentView(FrameLayout(this))
            finish()
        }
    }

}
