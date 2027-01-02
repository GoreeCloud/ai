package com.goreecloud.ai.preview

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.*
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Tool servers, what the person allows, and the one question that may be waiting for an answer. Permissions are
 * checked here, in the app, right before a tool is used. A model can only ask.
 */
@Stable
internal class ToolShelf(context: Context) {
    private val context = context.applicationContext
    /** Everything that is stored, in order. Nothing in here waits for the network, so a tap is never held up by a server that does not answer. */
    private val io = Executors.newSingleThreadExecutor()
    /** Asking servers what they offer. */
    private val line = Executors.newFixedThreadPool(4)
    private val main = Handler(Looper.getMainLooper())
    private val store = McpToolStore(this.context)
    private val keys = McpKeys(this.context)
    private val passes = McpKeys.passes(this.context)
    private val placesFile = this.context.getSharedPreferences(PLACES, Context.MODE_PRIVATE)

    class Shelved(val place: McpDefinitionStore.Definition, val project: Long, val projectName: String?, val server: McpToolStore.Server, val hasKey: Boolean, val signedIn: Boolean, home: String?, /** What the person chose for all its tools. Null is asking every time. */ val level: ToolRisk?) {
        /** Null for a server that was added by its address. */
        val service = ToolService.of(place.endpoint, home)
        /** What the person calls it. */
        val account get() = service?.account(place.label) ?: place.label
        /** Worked out once, because pages with many tools ask often. */
        val risks: Map<String, ToolRisk> by lazy { server.tools.associate { it.tool.name to ToolRisk.of(it.tool, service) } }
        val differ by lazy { ToolRisk.differ(server.tools, level, service) }
    }
    enum class Answer { ONCE, ALWAYS, NOT_NOW, NEVER }
    class Question(val item: ToolOffer.Item, val arguments: Map<String, Any?>, val changed: Boolean) { val answer = CompletableFuture<Answer>() }

    var servers by mutableStateOf<List<Shelved>?>(null)
        private set
    var checking by mutableStateOf<Set<Long>>(emptySet())
        private set
    /** Waiting for the person. Nothing was sent to the tool yet. */
    var question by mutableStateOf<Question?>(null)
        private set
    var using by mutableStateOf<ToolOffer.Item?>(null)
        private set
    /** What happened so far for the message being answered. */
    var used by mutableStateOf<List<ToolUse>>(emptyList())
        private set
    var problem by mutableStateOf<String?>(null)
    /** Which account may be used where. */
    var where by mutableStateOf(ToolPlaces.NOWHERE)
        private set

    fun find(id: Long) = servers?.firstOrNull { it.place.id == id }

    private fun <T> places(task: (WorkspaceStore, McpDefinitionStore) -> T): T =
        WorkspaceStore(context).use { projects -> McpDefinitionStore(context, projects).use { task(projects, it) } }

    /** The server this account lives on, or null. */
    private fun home() = SignInStore(context).who()?.server
    /** Where Mesh is for this account, or null when the account lives only on this phone. */
    fun mesh(): String? = ToolService.mesh(home())

    /** Servers that an earlier version kept inside a project, where no chat could use them. Now they are in Plugins like all others, and on in that project. */
    private fun lift() = places { projects, places ->
        val lifted = places.lift(projects.projects().map { it.id }.toSet())
        if (lifted.isEmpty()) return@places
        val mine = places.list(McpDefinitionStore.PERSONAL).definitions
        var now = kept(mine.map { it.id }.toSet())
        for ((id, project) in lifted) {
            val address = mine.single { it.id == id }.endpoint
            // The same service may be connected in Plugins already, with its key. Then the project gets that one.
            val known = mine.filter { it.id !in lifted && it.endpoint == address }.singleOrNull()
            if (known != null) { now = now.turn(known.id, project, true); places.remove(McpDefinitionStore.PERSONAL, places.list(McpDefinitionStore.PERSONAL).revision, id); store.remove(id) }
            else { now = now.only(id, setOf(project)); store.turn(id, true) }
        }
        keep(now)
    }

    private fun read(): List<Shelved> = places { projects, places ->
        val home = home()
        val scopes = listOf(McpDefinitionStore.PERSONAL to null) + projects.projects().map { it.id to it.name }
        val all = scopes.flatMap { (scope, name) -> places.list(scope).definitions.map { Shelved(it, scope, name, store.read(it.id), keys.has(it.id), passes.has(it.id), home, placesFile.getString(LEVEL + it.id, null)?.let { kept -> ToolRisk.entries.firstOrNull { one -> one.name == kept } }) } }
        val here = all.map { it.place.id }.toSet()
        keys.keepOnly(here); passes.keepOnly(here)
        val now = kept(here).keepOnly(here, scopes.map { it.first }.toSet())
        if (now.write() != placesFile.getString(PLACES, null)) keep(now)
        placesFile.all.keys.filter { it.startsWith(LEVEL) && it.removePrefix(LEVEL).toLongOrNull() !in here }.let { old -> if (old.isNotEmpty()) placesFile.edit().apply { old.forEach { remove(it) } }.commit() }
        main.post { where = now }
        all
    }

    private fun keep(now: ToolPlaces) { if (!placesFile.edit().putString(PLACES, now.write()).commit()) throw IOException("Not saved") }
    private fun kept(here: Set<Long>) = ToolPlaces.read(placesFile.getString(PLACES, null), here)
    private fun kept() = kept(places { _, places -> places.list(McpDefinitionStore.PERSONAL).definitions.map { it.id }.toSet() })

    /** Turns an account on or off in one place: a project, or [ToolPlaces.CHATS]. Nothing else changes. */
    fun use(id: Long, project: Long, on: Boolean) = change("That could not be changed.", { if (on && find(id)?.server?.checkedAt == 0L) check(id) }) {
        // One that was off as a whole, as earlier builds could, comes back only here.
        if (on && !store.read(id).on) { keep(kept().only(id, setOf(project))); store.turn(id, true) } else keep(kept().turn(id, project, on))
    }
    /** Whether the switch for this place is on. */
    fun on(one: Shelved, project: Long) = one.server.on && uses(one, project)

    /** One choice for all tools of an account, as they were on the page. Tools set to Never stay so. */
    fun level(one: Shelved, now: ToolRisk?) = change("That could not be changed.") {
        store.allow(one.place.id, one.server.tools.filter { it.permission != McpTool.Permission.NEVER }.associate { it.tool to ToolRisk.under(now, one.risks.getValue(it.tool.name)) })
        if (!placesFile.edit().apply { if (now == null) remove(LEVEL + one.place.id) else putString(LEVEL + one.place.id, now.name) }.commit()) throw IOException("Not saved")
    }
    /** Whether a message in this project may use this account at all. */
    fun uses(one: Shelved, project: Long) = (one.project == McpDefinitionStore.PERSONAL || one.project == project) && where.uses(one.place.id, project)

    /** Runs a change and then shows what is really stored. */
    private fun change(wrong: String, done: () -> Unit = {}, task: () -> Unit) = io.execute {
        val failed = try { task(); null } catch (known: IllegalArgumentException) { known.message ?: wrong } catch (_: Exception) { wrong }
        val now = try { read() } catch (_: Exception) { null }
        main.post { if (now != null) servers = now; problem = failed; if (failed == null) done() }
    }

    fun load() = change("Tool servers could not be read.") { lift() }

    /** Services that are on here and cannot be used now, each with the reason. Without this a chat would only seem to not know them. */
    fun missing(project: Long): List<Pair<Shelved, String>> = servers.orEmpty().filter { it.server.on && uses(it, project) && it.server.tools.none { one -> one.permission != McpTool.Permission.NEVER } }.mapNotNull { one ->
        val why = one.server.problem ?: if (one.place.id in checking) return@mapNotNull null else if (one.server.checkedAt == 0L) "It was not checked yet." else if (one.server.tools.isEmpty()) "It offers no tools." else "All its tools are set to Never allow."
        one to why }

    /** Looks for changes at servers that are on and were not checked lately. */
    fun freshen(olderThan: Long) = servers.orEmpty().filter { it.server.on && where.of(it.place.id).isNotEmpty() && System.currentTimeMillis() - it.server.checkedAt > olderThan && it.place.id !in checking }.forEach { check(it.place.id) }

    fun check(id: Long) {
        val one = find(id) ?: return
        if (id in checking) return
        checking = checking + id
        // Stored behind everything that was tapped meanwhile, and only when the server is still there.
        fun stored(what: () -> Unit) = try { io.execute {
            val now = try { if (places { _, places -> places.list(McpDefinitionStore.PERSONAL).definitions.any { it.id == id } }) what(); read() } catch (_: Exception) { null }
            main.post { if (now != null) servers = now; checking = checking - id }
        } } catch (_: java.util.concurrent.RejectedExecutionException) { }
        if (one.service?.moved(one.place.endpoint) == true) { stored { store.problem(id, MOVED) }; return }
        line.execute {
            try {
                val key = ToolDoor.key(context, id, one.place.endpoint)
                val found = try { client(one.place.endpoint, key?.copyOf()).use { it.list() } } catch (why: McpClient.Problem) {
                    // A service can end a sign-in before its time. It is renewed once.
                    if (why.why != McpClient.Why.KEY || !one.signedIn) throw why
                    client(one.place.endpoint, ToolDoor.key(context, id, one.place.endpoint, key)).use { it.list() }
                }
                stored { store.offered(id, found, System.currentTimeMillis()) }
            } catch (why: McpClient.Problem) { stored { store.problem(id, said(why, one.hasKey, one.signedIn)) } }
            catch (why: SignIn.Failed) { stored { store.problem(id, said(why)) } }
            catch (_: Exception) { stored { store.problem(id, "Its access key could not be used. Enter it again.") } }
        }
    }

    private fun said(why: SignIn.Failed) = if (why.why == SignIn.Why.LATER) "Its sign-in is not answering." else AGAIN

    private fun said(why: McpClient.Problem, hasKey: Boolean, signedIn: Boolean = false) = when (why.why) {
        McpClient.Why.KEY -> if (signedIn) AGAIN else if (hasKey) "It did not accept the access key." else "It wants an access key."
        McpClient.Why.NOT_MCP -> "This address did not answer like a tool server."
        McpClient.Why.SAID_NO -> "It answered with a problem" + if (why.detail.isEmpty()) "." else ": " + why.detail
        McpClient.Why.NO_ANSWER -> "It took too long to answer."
        else -> "It is not answering."
    }

    /** [key] belongs to this function and is cleared. */
    fun add(name: String, address: String, key: CharArray?, done: (Long) -> Unit) {
        var made = 0L
        change("That server could not be added.", { check(made); done(made) }) {
            try {
                val endpoint = McpDefinitionStore.endpoint(address.trim().let { if (it.contains("://")) it else "https://$it" })
                if (key != null) McpInventoryAuthorization.validate(key)
                made = places { _, places ->
                    places.add(McpDefinitionStore.PERSONAL, places.list(McpDefinitionStore.PERSONAL).revision, name.trim(), endpoint, "general")
                    places.list(McpDefinitionStore.PERSONAL).definitions.single { it.label == name.trim() }.id
                }
                keep(kept().only(made, setOf(ToolPlaces.CHATS)))
                if (key != null) keys.put(made, endpoint, key)
                store.turn(made, true)
            } catch (failed: Exception) {
                // Half a server is worse than none.
                if (made > 0) try { forget(McpDefinitionStore.PERSONAL, made) } catch (_: Exception) { }
                throw failed
            } finally { key?.fill('\u0000') }
        }
    }

    /**
     * An account of a known service, on in [on] and nowhere else. Exactly one of [key] and [got] opens it. [key]
     * belongs to this function and is cleared.
     */
    fun connect(service: ToolService, account: String, on: Set<Long>, key: CharArray?, got: ToolSigning.Got?, done: (Long) -> Unit, failed: () -> Unit = {}) {
        var made = 0L
        val task = {
            try {
                val label = service.kept(account)
                val endpoint = McpDefinitionStore.endpoint(requireNotNull(if (service == ToolService.MESH) mesh() else service.endpoint) { "This account has no server" })
                if (key != null) McpInventoryAuthorization.validate(key)
                made = places { _, places ->
                    if (places.list(McpDefinitionStore.PERSONAL).definitions.any { it.label.equals(label, true) }) throw IllegalArgumentException("You already have an account with that name")
                    places.add(McpDefinitionStore.PERSONAL, places.list(McpDefinitionStore.PERSONAL).revision, label, endpoint, "general")
                    places.list(McpDefinitionStore.PERSONAL).definitions.single { it.label == label }.id
                }
                // The limit is kept before anything can use it.
                keep(kept().only(made, on))
                if (key != null) keys.put(made, endpoint, key)
                if (got != null) ToolDoor.keep(context, made, endpoint, got.place, got.pass)
                store.turn(made, true)
            } catch (why: Exception) {
                if (made > 0) try { forget(McpDefinitionStore.PERSONAL, made) } catch (_: Exception) { }
                main.post(failed)
                throw why
            } finally { key?.fill('\u0000') }
        }
        change("That account could not be connected.", { check(made); done(made) }) { task() }
    }

    /** The same person signed in again. */
    fun again(id: Long, got: ToolSigning.Got, done: () -> Unit, failed: () -> Unit) = change("That sign-in could not be saved.", { check(id); done() }) { try {
        val one = places { _, places -> places.list(McpDefinitionStore.PERSONAL).definitions.single { it.id == id } }
        if (one.endpoint != got.wish.endpoint) places { _, places -> places.move(id, got.wish.endpoint) }
        ToolDoor.keep(context, id, got.wish.endpoint, got.place, got.pass)
    } catch (why: Exception) { main.post(failed); throw why } }

    private fun forget(scope: Long, id: Long) {
        places { _, places -> places.list(scope).definitions.firstOrNull { it.id == id }?.let { ToolDoor.leave(context, id, it.endpoint) } }
        keys.remove(id); store.remove(id)
        places { _, places -> places.remove(scope, places.list(scope).revision, id) }
    }

    fun remove(one: Shelved, done: () -> Unit) = change("That server could not be removed.", done) { forget(one.project, one.place.id) }
    fun turn(id: Long, on: Boolean) = change("That could not be changed.", { if (on && find(id)?.server?.checkedAt == 0L) check(id) }) { store.turn(id, on) }
    fun start(id: Long, permission: McpTool.Permission) = change("That could not be changed.") { store.start(id, permission) }
    fun allow(id: Long, tool: McpTool, permission: McpTool.Permission) = change("That could not be changed.") {
        require(store.allow(id, tool, permission)) { "The server changed this tool. Look at it again." }
    }
    fun replaceKey(one: Shelved, key: CharArray?, done: () -> Unit) = change("That access key could not be saved.", { check(one.place.id); done() }) {
        if (key == null) keys.remove(one.place.id) else keys.put(one.place.id, one.place.endpoint, key)
    }

    /** What a message in this project may use. Tools set to never allow are not mentioned to the model at all. */
    fun offer(project: Long): ToolOffer {
        var number = 0
        return ToolOffer(servers.orEmpty().filter { it.server.on && uses(it, project) }.flatMap { one ->
            number++
            one.server.tools.filter { it.permission != McpTool.Permission.NEVER }.map { ToolOffer.Item(number, one.place.id, one.place.label, it.tool) }
        })
    }

    /** What a task may use while nobody is there: tools that are always allowed, of the accounts [chosen] for it. Read from what is stored, off the main thread. */
    fun offerAlone(project: Long, chosen: Set<Long>): ToolOffer {
        if (chosen.isEmpty()) return ToolOffer.NONE
        val all = read(); val places = kept(all.map { it.place.id }.toSet())
        var number = 0
        return ToolOffer(all.filter { it.place.id in chosen && it.server.on && (it.project == McpDefinitionStore.PERSONAL || it.project == project) && places.uses(it.place.id, project) }.flatMap { one ->
            number++
            one.server.tools.filter { it.permission == McpTool.Permission.ALWAYS && !it.changed }.map { ToolOffer.Item(number, one.place.id, one.place.label, it.tool) }
        })
    }

    /** The person's answer, only to the question they are looking at. */
    fun reply(to: Question, answer: Answer) { if (question === to) { question = null; to.answer.complete(answer) } }

    /** Answers of tools that only look something up, and how long a project keeps them. */
    val cache = ToolCache()
    var minutesOf: (Long) -> Int = { 0 }

    fun forgetUses() { used = emptyList() }

    fun close() { io.shutdown(); line.shutdown() }

    /** One message. Everything here runs on the network thread and stops with the message. */
    inner class Turn(private val offer: ToolOffer, private val project: Long, /** Nobody is there to answer. */ private val alone: Boolean = false) : OpenRouterTurnCall.ToolRunner {
        val uses = CopyOnWriteArrayList<ToolUse>()
        @Volatile private var stopped = false
        @Volatile private var asking: Question? = null
        @Volatile private var active: McpClient? = null
        private val declined = HashSet<String>()

        init { used = emptyList() }

        override fun run(calls: List<ToolCalls.Call>): List<String> = calls.map { one(it) }

        override fun stop() {
            stopped = true
            asking?.answer?.cancel(true)
            active?.stop()
        }

        private fun alive() { if (stopped) throw IOException("Stopped") }

        private fun note(item: ToolOffer.Item, outcome: ToolUse.Outcome, sent: String, got: String, problem: Boolean = false) {
            uses.add(ToolUse(item.serverLabel, item.tool.title, outcome, sent, got, problem, System.currentTimeMillis()))
            val now = uses.toList()
            main.post { used = now }
        }

        private fun one(call: ToolCalls.Call): String {
            alive()
            if (offer.looks) when (call.name) {
                ToolOffer.FIND -> return offer.search(ToolCalls.arguments(call.arguments)?.get("query") as? String)
                ToolOffer.USE -> {
                    val all = ToolCalls.arguments(call.arguments) ?: return "The input was not valid, so nothing was sent. Correct it and try again."
                    val name = all["tool"] as? String ?: return "Say which tool, with the name that " + ToolOffer.FIND + " returned."
                    val input = when (val given = all["input"]) { null -> "{}"; is String -> given; else -> Json.write(given) }
                    return if (offer.find(name) == null) "There is no tool with that name. Look for it with " + ToolOffer.FIND + "." else one(ToolCalls.Call(call.id, name, input))
                }
            }
            val item = offer.find(call.name) ?: return "There is no tool with that name."
            if (uses.size >= ToolUse.MAX) return "No more tools can be used for this message."
            val arguments = ToolCalls.arguments(call.arguments) ?: return "The input was not valid, so nothing was sent. Correct it and try again."
            val sent = shown(arguments)
            if (call.name in declined) return "The user already declined this tool for this message. Nothing was sent."
            // Read again now, because it may have been changed or turned off since the message was sent.
            val server = store.read(item.server)
            val saved = server.find(item.tool.name)
            val here = try { kept(setOf(item.server)).uses(item.server, project) } catch (_: IllegalArgumentException) { false }
            if (!here || !server.on || saved == null || saved.tool.print != item.tool.print || saved.permission == McpTool.Permission.NEVER) {
                note(item, ToolUse.Outcome.NEVER, sent, "")
                return "The user does not allow this tool. Nothing was sent."
            }
            if (alone && (saved.permission != McpTool.Permission.ALWAYS || saved.changed)) {
                declined.add(call.name); note(item, ToolUse.Outcome.NOT_NOW, sent, "Nobody was there to allow it.", problem = true)
                return "Nobody is there to allow this tool now. Nothing was sent. Say so in your answer."
            }
            var outcome = ToolUse.Outcome.ALWAYS
            if (saved.permission == McpTool.Permission.ASK) when (ask(item, arguments, saved.changed)) {
                Answer.ONCE -> outcome = ToolUse.Outcome.ONCE
                Answer.ALWAYS -> if (!store.allow(item.server, item.tool, McpTool.Permission.ALWAYS)) return "This tool changed, so nothing was sent."
                Answer.NOT_NOW -> { declined.add(call.name); note(item, ToolUse.Outcome.NOT_NOW, sent, ""); return "The user said not now. Nothing was sent." }
                Answer.NEVER -> {
                    declined.add(call.name)
                    store.allow(item.server, item.tool, McpTool.Permission.NEVER)
                    note(item, ToolUse.Outcome.NEVER, sent, "")
                    refresh()
                    return "The user does not allow this tool. Nothing was sent."
                }
            }
            if (outcome == ToolUse.Outcome.ALWAYS && saved.permission == McpTool.Permission.ASK) refresh()
            alive()
            // The same question a moment ago was already answered. Only for tools that say they look something up.
            val minutes = if (item.tool.saysReads) minutesOf(project) else 0
            val key = ToolCache.key(project, item.server, item.tool, arguments); val now = System.currentTimeMillis()
            cache.find(key, minutes, now)?.let { old -> uses.add(ToolUse(item.serverLabel, item.tool.title + ", kept answer", outcome, sent, old.answer, false, now)); val all = uses.toList(); main.post { used = all }; return old.answer }
            main.post { using = item }
            fun keeping(answer: String): String { if (!item.tool.saysReads) cache.clear() else if (minutes > 0 && uses.lastOrNull()?.let { it.reached() && !it.problem } == true) cache.keep(key, answer, System.currentTimeMillis()); return answer }
            try { return keeping(use(item, arguments, server.legacy, outcome, sent)) } finally { main.post { using = null } }
        }

        private fun refresh() { val now = try { read() } catch (_: Exception) { return }; main.post { servers = now } }

        private fun ask(item: ToolOffer.Item, arguments: Map<String, Any?>, changed: Boolean): Answer {
            val one = Question(item, arguments, changed)
            asking = one
            if (stopped) throw IOException("Stopped")
            main.post { if (!stopped) question = one }
            try { return one.answer.get() }
            catch (_: java.util.concurrent.CancellationException) { throw IOException("Stopped") }
            catch (_: InterruptedException) { throw IOException("Stopped") }
            finally { asking = null; main.post { if (question === one) question = null } }
        }

        private fun use(item: ToolOffer.Item, arguments: Map<String, Any?>, legacy: Boolean, outcome: ToolUse.Outcome, sent: String, refused: CharArray? = null): String {
            var opened: CharArray? = null
            val signedIn = passes.has(item.server)
            val client = try {
                val place = places { projects, places -> (listOf(McpDefinitionStore.PERSONAL) + projects.projects().map { it.id }).firstNotNullOf { scope -> places.list(scope).definitions.firstOrNull { it.id == item.server } } }
                opened = ToolDoor.key(context, place.id, place.endpoint, refused)
                client(place.endpoint, opened?.copyOf())
            } catch (why: SignIn.Failed) {
                note(item, ToolUse.Outcome.REFUSED, sent, said(why), problem = true)
                store.problem(item.server, said(why)); refresh()
                return "The user has to sign in to this service again, in Plugins. Nothing was sent."
            } catch (_: Exception) {
                note(item, ToolUse.Outcome.REFUSED, sent, "The server or its access key could not be used.", problem = true)
                return "The tool could not be reached. Nothing was sent."
            }
            active = client
            try {
                alive()
                val answer = client.use { it.call(item.tool, arguments, legacy) }
                note(item, outcome, sent, answer.text, answer.problem)
                return if (answer.problem) "The tool reported a problem:\n" + answer.text else answer.text
            } catch (why: McpClient.Problem) {
                // Not let in means that nothing was done, so a sign-in that ended early is renewed and tried once more.
                if (why.why == McpClient.Why.KEY && signedIn && refused == null && opened != null && !stopped) { client.close(); return use(item, arguments, legacy, outcome, sent, opened) }
                val unsure = why.why == McpClient.Why.NO_ANSWER || why.why == McpClient.Why.STOPPED
                if (unsure) note(item, ToolUse.Outcome.FAILED, sent, "No answer came back. It may or may not have been done.", problem = true)
                else if (why.why == McpClient.Why.SAID_NO) note(item, outcome, sent, why.detail, problem = true)
                else note(item, ToolUse.Outcome.REFUSED, sent, said(why, true, signedIn), problem = true)
                if (stopped) throw IOException("Stopped")
                return when {
                    unsure -> "No answer came back. It may or may not have been done. Tell the user to check, and do not try it again."
                    why.why == McpClient.Why.SAID_NO -> "The server refused: " + why.detail
                    else -> "The tool could not be reached, so nothing was done."
                }
            } finally { active = null; client.close() }
        }
    }

    companion object {
        private const val PLACES = "gcai_tool_places"
        private const val LEVEL = "level."
        /** Tests put a server in here that never answers. */
        internal var client: (String, CharArray?) -> McpClient = { address, key -> McpClient(address, key) }
        const val AGAIN = "Sign in again."
        const val MOVED = "It has a new address. Sign in again."
        /** What is sent, one line for each value, exactly as it goes. */
        fun lines(arguments: Map<String, Any?>): List<Pair<String, String>> = arguments.map { (name, value) ->
            McpTool.spoken(name) to if (value is String) value else Json.write(value) }
        fun shown(arguments: Map<String, Any?>) = lines(arguments).joinToString("\n") { it.first + ": " + it.second }
    }
}
