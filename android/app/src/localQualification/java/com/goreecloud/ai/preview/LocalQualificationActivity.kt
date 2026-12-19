package com.goreecloud.ai.preview

import android.os.Bundle
import android.os.Looper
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
    fun bindLoopback(port: Int, credential: String, reader: Executor, stopper: Executor) {
        check(Looper.myLooper() == Looper.getMainLooper() && !bound && !isFinishing && !isDestroyed)
        require(port in 1..65535 && credential.matches(Regex("[A-Za-z0-9_-]{43}")))
        bound = true
        setContent {
            MaterialTheme {
                LocalAssistantQualificationPane(LocalQualificationRequest::promptIssue) { prompt ->
                    DebugQualificationTurn.prepareCall(port, credential, prompt, reader, stopper)
                }
            }
        }
    }
}
