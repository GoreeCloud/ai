package com.goreecloud.ai.preview

internal class DesignChatCall(private val body: String) : LocalTurnSession.ProviderCall {
    @Volatile private var stopped = false
    override fun requestStop() { stopped = true }
    override fun start(prompt: String, listener: LocalTurnSession.Listener) { Thread {
        val model = Regex("\"model\":\"([^\"]*)\"").find(body)?.groupValues?.get(1)
        val on = body.contains("Carry on with the same answer")
        val text = when {
            on && prompt.contains("Friday") -> "keep the plan as it is. Friday stays free for packing. " + LONG + " " + LONG
            on -> "jungle are close to the main gate, so everyone can see both without a long walk. Borrow a wheelchair at the entrance and take the tram for the rest.\n\n**Saturday afternoon.** Swap the river walk for the garden center, which has benches and level paths. For Friday, ask the hotel for a room near the elevator.\n\n" + LONG
            prompt.contains("page") -> "Here is the page:\n\n```html\n<h1>Yard sale</h1>\n" + "<p>Tables, lamps and books.</p>\n".repeat(40) + "```\n\nWORDS SEEN: " + (prompt.contains("Sunday"))
            else -> "**Friday evening.** Check in downtown, then walk to the Old Market for dinner. The brick streets are best around sunset.\n\n**Saturday morning.** Start at the zoo when it opens. The desert dome and the jungle hall are the two you should not miss, and both open first. " + LONG
        }
        android.util.Log.i("GCAIDesign", "model=" + model + " on=" + on + " free=" + body.contains("\"max_price\":{\"prompt\":0,\"completion\":0}") + " session=" + body.contains("\"session_id\":\"gcai-"))
        if (model == "openrouter/free" && prompt.contains("busy")) { Thread.sleep(1500); if (!stopped) listener.onFailure(LocalTurnController.Failure.GATEWAY_RATE_LIMITED); return@Thread }
        Thread.sleep(if (prompt.contains("python")) 9000L else 1500L)
        for (word in text.split(" ")) { if (stopped) return@Thread; listener.onText(word + " "); Thread.sleep(PACE) }
        if (!stopped) listener.onComplete() }.start() }
    companion object { const val PACE = 220L; const val LONG = "Take water, sunscreen and a light jacket, because the afternoon can turn windy. Buy the tickets online the evening before, so that you walk straight in. Lunch inside is simple but fine, and there are picnic tables by the lake if you would rather bring your own. Leave by four to beat the traffic back downtown." }
}
