package com.goreecloud.ai.preview

internal var designRun: OpenRouterRun? = null

/** Repeats the messages that would be sent. No network, credential or provider. */
internal class DesignFixtureCall(private val body: String) : LocalTurnSession.ProviderCall {
    override fun requestStop() {}
    override fun start(prompt: String, listener: LocalTurnSession.Listener) {
        val route = body.substring(body.indexOf("\"max_tokens\"")).substringBefore(",\"provider\"")
        val tier = route.substringAfter("cost_tier\":\"").substringBefore("\"")
        Thread { Thread.sleep(if (prompt.contains("wait")) 9_000 else 400)
            if (prompt.contains("real")) listener.onText("Keep **three copies**, and make sure one of them is out of the house.\n\n| Copy | Where | How often |\n|---|---|---|\n| Main | Photo drive | Always on |\n| Second | USB drive at home | Every night |\n| Away | Encrypted, off site | Every week |\n\nStart with the USB drive. **Restore one album this week** to prove the copy works.")
            else listener.onText("SENT " + body.substring(body.indexOf("messages")).substringBefore("],\"stream") + " ROUTE " + route)
            designRun = OpenRouterRun("synthetic/$tier-model", 120, 80, if (tier == "low") 0.0004 else 0.02, 2400)
            listener.onComplete()
        }.start()
    }
}
