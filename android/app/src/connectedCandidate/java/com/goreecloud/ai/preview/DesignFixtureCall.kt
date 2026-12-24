package com.goreecloud.ai.preview

internal var designRun: OpenRouterRun? = null

private const val PAINT = "Set your room below. The answer changes as you move things.\n\n```iui\ninterface RoomPaint version \"1.0\" {\n  state { width: number = 13; length: number = 16 }\n  computed { gallons = 2 * (width + length) * 16 / 350 }\n  view {\n    Heading(\"Paint for the room\")\n    Metric(\"Paint needed\", format(gallons, 1), unit: \"gallons\")\n    Slider(\"Width\", bind: width, min: 4, max: 40, unit: \"ft\")\n    Slider(\"Length\", bind: length, min: 4, max: 60, unit: \"ft\")\n  }\n}\n```\n\nThis assumes 8 foot walls."
/** The fixed guide and any picture are long, so they are shortened before the request is shown. */
private fun plain(body: String) = body.replace(Regex("# Interactive interfaces.*?Do not use `request`[.](\\\\n)*", RegexOption.DOT_MATCHES_ALL), "")
    .replace("{\"role\":\"system\",\"content\":\"\"},", "").replace(Regex("base64,[^\"]*"), "PICTURE")

/** Repeats the messages that would be sent. No network, credential or provider. */
internal class DesignFixtureCall(private val body: String) : LocalTurnSession.ProviderCall {
    override fun requestStop() {}
    override fun start(prompt: String, listener: LocalTurnSession.Listener) {
        val route = body.substring(body.indexOf("\"max_tokens\"")).substringBefore(",\"provider\"")
        val tier = route.substringAfter("cost_tier\":\"").substringBefore("\"")
        Thread { Thread.sleep(if (prompt.contains("wait")) 9_000 else 400)
            if (prompt.contains("real")) listener.onText("Keep **three copies**, and make sure one of them is out of the house.\n\n| Copy | Where | How often |\n|---|---|---|\n| Main | Photo drive | Always on |\n| Second | USB drive at home | Every night |\n| Away | Encrypted, off site | Every week |\n\nStart with the USB drive. **Restore one album this week** to prove the copy works.")
            else if (prompt.contains("paint")) { PAINT.chunked(24).forEach { listener.onText(it); Thread.sleep(60) } }
            else listener.onText((if (body.contains("# Interactive interfaces")) "GUIDE " else "") + "SENT " + plain(body).substring(plain(body).indexOf("messages")).substringBefore("],\"stream") + " ROUTE " + route)
            designRun = OpenRouterRun("synthetic/$tier-model", 120, 80, if (tier == "low") 0.0004 else 0.02, 2400)
            listener.onComplete()
        }.start()
    }
}
