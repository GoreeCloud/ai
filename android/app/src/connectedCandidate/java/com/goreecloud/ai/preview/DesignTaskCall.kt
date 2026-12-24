package com.goreecloud.ai.preview

internal class DesignTaskCall(private val body: String) : LocalTurnSession.ProviderCall {
    @Volatile private var stopped = false
    override fun requestStop() { stopped = true }
    override fun start(prompt: String, listener: LocalTurnSession.Listener) { Thread { Thread.sleep(6000)
        if (stopped) return@Thread
        val earlier = Regex("\"role\":\"assistant\"").findAll(body).count()
        val time = Regex("It is now ([^.]*?) where").find(body)?.groupValues?.get(1) ?: "NO TIME"
        listener.onText("Answer number " + (earlier + 1) + ", asked on " + time + ".\n\n1. **Monday:** lentil soup and bread\n2. **Tuesday:** chicken, rice and green beans\n3. **Wednesday:** pasta with roasted peppers\n4. **Thursday:** black bean tacos\n5. **Friday:** baked potatoes with toppings\n\nTools offered: " + body.contains("\"tools\""))
        listener.onComplete() }.start() }
}
