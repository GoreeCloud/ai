package com.goreecloud.ai.preview

internal class DesignChatCall(private val body: String) : LocalTurnSession.ProviderCall {
    @Volatile private var stopped = false
    override fun requestStop() { stopped = true }
    override fun start(prompt: String, listener: LocalTurnSession.Listener) { Thread {
        android.util.Log.i("GCAIDesign", "sound=" + Regex("input_audio\",").findAll(body).count() + " video=" + Regex("video_url\",").findAll(body).count() + " pictures=" + Regex("image_url\",").findAll(body).count()
            + " spoken=" + body.contains("hears your answer read aloud") + " free=" + body.contains("openrouter/free") + " size=" + body.length + " asked=" + prompt)
        val text = when {
            body.contains("hears your answer read aloud") -> "Put a ring of crushed eggshell around each plant, and check under boards in the evening. Beer traps work too, but keep them away from the hedgehogs. Shall I add a reminder for Friday?"
            body.contains("video_url") -> "Moving colors on a plain ground, filmed upright. The sound is **not a dog**. It is a steady tone that grows and fades about once a second.\n\nAt 0:03 the picture ends. If you hear it again, note the time."
            else -> "Copper tape around the bed works well, and so does a rough ring of grit. Water in the morning, not in the evening, so the ground is dry when slugs come out."
        }
        Thread.sleep(1800)
        for (word in text.split(" ")) { if (stopped) return@Thread; listener.onText(word + " "); Thread.sleep(70) }
        if (!stopped) listener.onComplete() }.start() }
}
