package com.goreecloud.ai.preview

internal class DesignFixtureCall(private val body: String, private val offer: ToolOffer, private val turn: ToolShelf.Turn?) : LocalTurnSession.ProviderCall {
    override fun requestStop() { turn?.stop() }
    override fun start(prompt: String, listener: LocalTurnSession.Listener) { Thread {
        try {
            Thread.sleep(700)
            if (turn == null || offer.isEmpty) { listener.onText("NO TOOLS offered:" + body.contains("\"tools\"")); listener.onComplete(); return@Thread }
            val names = offer.items.joinToString(",") { it.tool.name }
            fun ask(name: String, json: String): String { val item = offer.items.firstOrNull { it.tool.name == name } ?: return "NOT OFFERED"
                return turn.run(listOf(ToolCalls.Call("c", item.alias, json)))[0] }
            ask("list_events", "{\"start\":\"2026-12-28\",\"end\":\"2027-01-03\"}")
            listener.onText("Tuesday morning is free for both of you. The shop delivers between 8 and noon.\n\n")
            val said = ask("add_event", "{\"title\":\"Tile delivery\",\"start\":\"Tuesday, December 29, 8 AM\",\"end\":\"Tuesday, December 29, noon\"}")
            listener.onText((if (said.startsWith("Done")) "It is on your calendar." else "I did not add it.") + " [" + names + "] " + said.lineSequence().first())
            listener.onComplete()
        } catch (_: java.io.IOException) { }
    }.start() }
}
internal class DesignDocumentCall(private val body: String) : LocalTurnSession.ProviderCall {
    override fun requestStop() {}
    override fun start(prompt: String, listener: LocalTurnSession.Listener) { Thread { Thread.sleep(900)
        listener.onText("# Tile order\n\nFor the wall behind the stove and sink. The wall is **68 square feet**, and 10% is added for cuts.\n\n| Item | Amount | Cost |\n|---|---|---|\n| Blue wall tile | 14 boxes | $392 |\n| Gray grout | 2 bags | $36 |\n\n## Before ordering\n\n- [x] Measure the wall twice\n- [ ] Choose white or gray grout\n- [ ] Ask about returning full boxes\n\n## Delivery\n\nThe shop delivers on weekday mornings. " + (if (body.contains("document.md")) "Someone has to be home." else "Someone has to sign."))
        listener.onComplete() }.start() }
}
