package com.goreecloud.ai.preview

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** "Hey GoreeCloud" on real Android: the recognizer with made voices, and a conversation with a stand-in for the person's server. Refuses any other target. */
class HeyRuntimeTest {
    private val tools = InstrumentationRegistry.getInstrumentation()
    private val app: Context = tools.targetContext.also { assertEquals("disposable-connected-chats", InstrumentationRegistry.getArguments().getString("gcConnectedFixture")); assertTrue(it.packageName.endsWith(".connected")) }
    private val one = "00000000000000d1"

    @After fun remove() { if (Accounts.list(app).all.any { it.id == one }) Accounts.remove(app, one) }

    private fun sound(name: String): ByteArray = tools.context.assets.open("hey/$name").use { it.readBytes() }.let { it.copyOfRange(Wav.HEADER, it.size) }
    /** In pieces of a tenth of a second, with the quiet of a room around it. */
    private fun hears(word: WakeWord, voice: ByteArray, loud: Float = 1f): Boolean {
        val quiet = java.util.Random(7)
        val all = ByteArray(HeyGate.PIECE * 8) + ByteArray(voice.size).also { for (i in 0 until voice.size / 2) { val v = (((voice[i * 2].toInt() and 255) or (voice[i * 2 + 1].toInt() shl 8)).toShort() * loud).toInt(); it[i * 2] = v.toByte(); it[i * 2 + 1] = (v shr 8).toByte() } } + ByteArray(HeyGate.PIECE * 14)
        for (i in 0 until all.size / 2) { val v = ((all[i * 2].toInt() and 255) or (all[i * 2 + 1].toInt() shl 8)).toShort() + (quiet.nextGaussian() * 8).toInt(); all[i * 2] = v.toByte(); all[i * 2 + 1] = (v shr 8).toByte() }
        var at = 0
        var called = false
        while (at + HeyGate.PIECE <= all.size) { called = word.hear(all.copyOfRange(at, at + HeyGate.PIECE)) || called; at += HeyGate.PIECE }
        word.rest()
        return called
    }

    @Test fun theRecognizerHearsTheCallAndNothingElse() = WakeWord(app).use { word ->
        val names = tools.context.assets.list("hey")!!.sorted()
        assertEquals(10, names.size)
        for (name in names) assertEquals(name, name.startsWith("call"), hears(word, sound(name)))
        // From across the room, and again after a rest.
        assertTrue(hears(word, sound("call-1.wav"), 0.05f))
        assertFalse("silence", hears(word, ByteArray(HeyGate.PIECE * 30)))
        val began = SystemClock.elapsedRealtime()
        val talk = sound("other-5.wav")
        repeat(10) { hears(word, talk) }
        val spent = SystemClock.elapsedRealtime() - began
        val lasted = 10 * (talk.size / 32 + 2_200)
        println("The recognizer needed $spent ms for $lasted ms of talk")
        assertTrue("$spent ms for $lasted ms", spent < lasted / 2)
    }

    /** What a server of the person would answer. Anything else that arrives fails the test. */
    private class Server(private val answer: String) : Thread("hey-server"), AutoCloseable {
        private val door = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val address = "http://127.0.0.1:${door.localPort}/v1"
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        init { isDaemon = true; start() }
        override fun run() { while (true) { val one = try { door.accept() } catch (_: SocketException) { return }
            one.use { socket ->
                val from = socket.getInputStream(); val head = StringBuilder()
                while (!head.endsWith("\r\n\r\n")) { val c = from.read(); if (c < 0) return@use; head.append(c.toChar()) }
                val size = Regex("(?i)content-length: (\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
                val body = ByteArray(size); var got = 0
                while (got < size) { val n = from.read(body, got, size - got); if (n < 0) break; got += n }
                val chat = head.startsWith("POST")
                if (chat) asked += String(body, Charsets.UTF_8)
                fun part(text: String, end: String) = "data: {\"id\":\"x\",\"model\":\"small\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"$text\"},\"finish_reason\":$end}]}\n\n"
                val out = if (chat) answer.split(" ").joinToString("") { part("$it ", "null") } + part("", "\"stop\"") + "data: [DONE]\n\n" else "{\"data\":[{\"id\":\"small\",\"meta\":{\"n_ctx\":8192}}]}"
                socket.getOutputStream().apply { write(("HTTP/1.1 200 OK\r\nContent-Type: " + (if (chat) "text/event-stream" else "application/json") + "\r\nConnection: close\r\n\r\n" + out).toByteArray()); flush() }
            } } }
        override fun close() = door.close()
    }

    private fun open() = tools.startActivitySync(Intent(app, HeyActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(HeyActivity.SILENT, true)) as HeyActivity
    private fun until(what: String, seconds: Int = 30, yes: () -> Boolean) { repeat(seconds * 10) { var is1 = false; tools.runOnMainSync { is1 = yes() }; if (is1) return; Thread.sleep(100) }; fail("Not seen: $what") }

    @Test fun aQuestionIsAnsweredShownAndSavedInTheAccountInUse() {
        Accounts.change(app) { it.add(AccountList.Account(one, "Hey test", 0x3F4FA8, AccountList.Home.PHONE)) }
        val place = AccountSpace.of(app, one)
        Server("Six and a half minutes. Then a minute in cold water.").use { server ->
            assertTrue(runBlocking { OwnAi.open(place).saveServer(server.address, "made-up-token-made-up-token-made-up") })
            Accounts.change(app) { it.open(one) }
            val screen = open()
            tools.runOnMainSync { assertTrue("while it is open nobody else calls", Hey.busy || HeyActivity.here === screen); screen.hey!!.ask("How long do I boil eggs") }
            until("the answer") { screen.hey!!.now == HeyTalk.Now.ANSWERING && screen.hey!!.answer.contains("cold water") || screen.hey!!.now == HeyTalk.Now.TROUBLE }
            tools.runOnMainSync { assertEquals(screen.hey!!.answer, HeyTalk.Now.ANSWERING, screen.hey!!.now); assertTrue(screen.hey!!.answer.startsWith("Six and a half minutes.")) }
            assertEquals(1, server.asked.size)
            assertTrue(server.asked[0], "read aloud" in server.asked[0] && "How long do I boil eggs" in server.asked[0])
            val library = ChatLibrary(place)
            until("the saved chat") { library.list().chats.size == 1 }
            assertEquals("How long do I boil eggs", library.list().chats[0].title)
            // A second question goes on in the same chat.
            tools.runOnMainSync { screen.hey!!.ask("And hard ones") }
            until("the second answer") { server.asked.size == 2 && library.list().chats.firstOrNull()?.let { library.load(it.id).exchanges().size } == 2 }
            assertEquals(1, library.list().chats.size)
            assertTrue("the first question goes along", "How long do I boil eggs" in server.asked[1])
            assertTrue("other accounts have none of it", ChatLibrary(AccountSpace.of(app, AccountSpace.FIRST)).list().chats.none { it.title == "How long do I boil eggs" })
            tools.runOnMainSync { screen.hey!!.close() }
            until("it closes") { screen.isFinishing || screen.isDestroyed }
        }
    }

    @Test fun withoutAnAiItSaysSoAndSendsNothing() {
        Accounts.change(app) { it.add(AccountList.Account(one, "Hey test", 0x3F4FA8, AccountList.Home.PHONE)).open(one) }
        val screen = open()
        tools.runOnMainSync { screen.hey!!.ask("Is anybody there") }
        until("what is missing") { screen.hey!!.now == HeyTalk.Now.TROUBLE }
        tools.runOnMainSync { assertTrue(screen.hey!!.answer, screen.hey!!.answer.startsWith("AI is off.")); screen.hey!!.tap() }
        until("it closes") { screen.isFinishing || screen.isDestroyed }
        assertTrue(ChatLibrary(AccountSpace.of(app, one)).list().chats.isEmpty())
    }

    @Test fun itStaysOffUntilThePersonTurnsItOn() {
        tools.runOnMainSync {
            assertFalse(Hey.on(app))
            Hey.look(app)
            assertEquals(HeyRules.Now.OFF, Hey.state)
            assertFalse(HeyListening.runs)
        }
    }
}
