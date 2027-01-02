package com.goreecloud.ai.preview

import android.content.Context
import com.goreecloud.ai.preview.AccountSync.Odd
import com.goreecloud.ai.preview.AccountSync.Snapshot
import com.goreecloud.ai.preview.AccountSync.Thing
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * The app's own storage, as [AccountSync] sees it: everything of one account on this phone. It is made new for each
 * run and is used by one thread. A chat is only written when all news about it that came together is known, and always
 * while nobody else can write it.
 */
internal class AccountPhone(private val context: Context, private val store: SyncStore) : AccountSync.Phone {
    private val library = ChatLibrary(context)
    private val chatFiles = ChatFiles(context)
    private val projectFiles = ProjectFiles(context)
    private val docs = DocStore(context)
    private val account = AccountSpace.id(context)
    /** Chats that changed on this phone in this run, and whether anything else did. The screen looks at them afterwards. */
    val changedChats = HashSet<String>()
    var changedOther = false
        private set

    // ---------------------------------------------------------------- What is here

    /** Marks of a chat that is still the same as when it was last read. In memory only. */
    private class Seen(val stamp: String, val ids: List<String>, val marks: List<String>, val given: List<Int>)
    /** How many pictures and files go with a message, for those that have any. */
    val given = HashMap<String, Int>()

    override fun now(): Snapshot = try { look() } catch (failed: RuntimeException) { throw IOException("This phone's storage cannot be read now") }

    private fun look(): Snapshot {
        val all = Snapshot()
        val known = store.known().keys
        // When something cannot be opened, nothing of its kind that is missing counts as deleted.
        fun unsure(kind: String) { known.filterTo(all.unreadable) { it.startsWith("$kind/") && it !in all.things } }
        val names = HashMap<Long, String>()
        WorkspaceStore(context).use { rooms ->
            for (room in rooms.projects()) { names[room.id] = room.uid; all.add(Thing(AccountThings.PROJECT, room.uid, Json.write(AccountThings.project(rooms.archive(room))))) }
        }
        try {
            val (facts, rules) = MemoryStore(context).use { it.facts() to it.rules() }
            // What belongs to a project that is gone goes nowhere.
            for (one in facts) (if (one.project == ProjectMemory.SHARED) "" else names[one.project])?.let { uid -> all.add(Thing(AccountThings.MEMORY, one.id, Json.write(AccountThings.Note(one, uid).value()))) }
            for ((id, one) in rules) names[id]?.let { uid -> AccountThings.Note(uid, one).let { all.add(Thing(AccountThings.MEMORY, it.id, Json.write(it.value()))) } }
        } catch (_: IOException) { unsure(AccountThings.MEMORY) }
        var damaged = false
        for ((id, uid) in names) {
            val listing = projectFiles.list(id)
            damaged = damaged or (listing.unreadable > 0)
            for (one in listing.items) {
                val sha = try { sha("file/${one.id}") { projectFiles.text(one).toByteArray() } } catch (_: IOException) { damaged = true; continue }
                all.add(Thing(AccountThings.FILE, one.id, Json.write(AccountThings.Page(one.id, uid, one.name, one.kind, one.on, one.bytes, sha).value())))
            }
        }
        if (damaged) unsure(AccountThings.FILE)
        PromptStore(context).use { it.list() }.forEach { all.add(Thing(AccountThings.PROMPT, it.uid, Json.write(AccountThings.prompt(it)), PromptStore.original(it))) }
        docs.list().let { listing -> listing.documents.forEach { all.add(Thing(AccountThings.DOCUMENT, it.id, Json.write(AccountThings.document(it)))) }; if (listing.unreadable > 0) unsure(AccountThings.DOCUMENT) }
        TaskStore(context).use { it.list() }.forEach { all.add(Thing(AccountThings.TASK, it.uid, Json.write(AccountThings.job(it, names[it.project].orEmpty()).value()))) }
        tools().forEach { (tool, _) -> all.add(Thing(AccountThings.TOOL, tool.id(), Json.write(tool.value()))) }
        settings().all.forEach { (name, value) -> if (AccountThings.isSetting(name) && value != null) all.add(Thing(AccountThings.SETTING, name, Json.write(AccountThings.setting(value)))) }
        chats(all, names, known)
        // What waits is here too, or it would look deleted.
        store.waiting().forEach { (key, text) -> if (key !in all.things) all.add(Thing(key.substringBefore('/'), key.substringAfter('/'), text.substringAfterLast('\n'))) }
        return all
    }

    private fun chats(all: Snapshot, names: Map<Long, String>, known: Set<String>) {
        val listing = library.list()
        for (chat in listing.chats) {
            all.add(Thing(AccountThings.CHAT, chat.id, Json.write(AccountThings.Talk(chat.title, chat.updatedAt, names[chat.project] ?: if (chat.project == 0L) store.belongs(chat.id) else "", chat.pinned, chat.archived).value())))
            val stamp = library.stamp(chat.id)
            val place = "$account/${chat.id}"
            val now = seen[place]?.takeIf { it.stamp == stamp } ?: try {
                val messages = messages(chat.id)
                Seen(stamp, messages.map { it.id }, messages.map { AccountSync.hex(Json.write(it.value()).toByteArray()) }, messages.map { it.exchange.stored().size }).also { seen[place] = it }
            } catch (_: IOException) {
                known.filterTo(all.unreadable) { it.startsWith("${AccountThings.MESSAGE}/${chat.id}-") }
                continue
            }
            now.ids.forEachIndexed { i, id -> if (now.given[i] > 0) given[id] = now.given[i]; all.add(Thing(AccountThings.MESSAGE, id, now.marks[i], Thing.Later { value(chat.id, id) })) }
        }
        if (listing.unreadable > 0) {
            val here = listing.chats.mapTo(HashSet()) { it.id }
            known.filterTo(all.unreadable) { it.startsWith("${AccountThings.CHAT}/") && it.substringAfter('/') !in here || it.startsWith("${AccountThings.MESSAGE}/") && it.substringAfter('/').substringBefore('-') !in here }
        }
    }

    private fun messages(chat: String, history: OpenRouterHistory = library.load(chat)): List<AccountThings.Message> {
        val ids = AccountThings.ids(chat, history.exchanges())
        val places = AccountThings.places(ids, store.places(chat))
        store.places(chat, ids, places)
        return history.exchanges().mapIndexed { i, one -> AccountThings.Message(chat, ids[i], places[i], one, one.stored().associate { it.id to sha(chat, it) }) }
    }

    private var open: Pair<String, Map<String, String>>? = null
    private fun value(chat: String, id: String): String {
        val texts = open?.takeIf { it.first == chat }?.second ?: messages(chat).associate { it.id to Json.write(it.value()) }.also { open = chat to it }
        // It went away while this was running. The next run sees that.
        return texts[id] ?: throw IOException("The chat changed")
    }

    private fun sha(thing: String, content: () -> ByteArray): String = store.sha(thing) ?: AccountSync.hex(content()).also { store.sha(thing, it) }
    /** Empty when this phone does not have what was given. */
    private fun sha(chat: String, what: Attachment): String = try { sha("$chat/${what.id}") { chatFiles.get(chat, what) }.also { described[it] = what } } catch (_: IOException) { "" }

    private fun settings() = OwnAi.kept(context)

    private fun <T> places(task: (McpDefinitionStore) -> T): T = WorkspaceStore(context).use { rooms -> McpDefinitionStore(context, rooms).use(task) }
    private fun tools(): List<Pair<AccountThings.Tool, Long>> = places { it.list(McpDefinitionStore.PERSONAL).definitions.map { one -> AccountThings.Tool(one.label, one.endpoint, one.purpose) to one.id } }

    // ---------------------------------------------------------------- Files

    /** What just arrived, until the thing it belongs to is put away. */
    private val arrived = HashMap<String, ByteArray>()
    private val described = HashMap<String, Attachment>()

    override fun files(kind: String, value: Map<String, Any?>): List<String> = AccountThings.files(kind, value)
    override fun has(sha: String) = sha in arrived || try { find(sha) != null } catch (_: IOException) { false }
    override fun keep(sha: String, content: ByteArray) { arrived[sha] = content }
    override fun read(sha: String): ByteArray = arrived[sha] ?: find(sha) ?: throw IOException("The file is not here any more")

    private fun find(sha: String): ByteArray? {
        for (thing in store.holding(sha)) {
            val content = if (thing.startsWith("file/")) text(thing.substringAfter('/'))?.toByteArray()
                else described[sha]?.let { what -> try { chatFiles.get(thing.substringBefore('/'), Attachment(thing.substringAfter('/'), what.name, what.kind, what.bytes, what.width, what.height)) } catch (_: IOException) { null } }
            if (content != null && AccountSync.hex(content) == sha) return content
        }
        return null
    }
    private fun text(file: String): String? = WorkspaceStore(context).use { it.projects() }.firstNotNullOfOrNull { room -> projectFiles.list(room.id).items.firstOrNull { it.id == file }?.let { projectFiles.text(it) } }

    // ---------------------------------------------------------------- What came

    /** News about one chat, until [settle]. */
    private class News { var talk: AccountThings.Talk? = null; var removed = false; val came = LinkedHashMap<String, AccountThings.Message>(); val gone = HashSet<String>() }
    private val news = LinkedHashMap<String, News>()
    private fun about(chat: String) = news.getOrPut(chat) { News() }

    override fun put(kind: String, id: String, value: Map<String, Any?>): Thing = try { take(kind, id, value) } catch (failed: RuntimeException) { throw IOException("This phone's storage cannot be written now") }

    private fun take(kind: String, id: String, value: Map<String, Any?>): Thing {
        fun thing(now: Map<String, Any?>) = Thing(kind, id, Json.write(now))
        return when (kind) {
            AccountThings.CHAT -> AccountThings.chat(id, value).let { about(id).talk = it; about(id).removed = false; thing(it.value()) }
            AccountThings.MESSAGE -> {
                val one = AccountThings.message(id, value)
                for (what in one.exchange.stored()) {
                    val sha = one.shas[what.id].orEmpty()
                    if (sha.isEmpty() || chatFiles.has(one.chat, what.id)) continue
                    described[sha] = what
                    val content = arrived[sha] ?: find(sha) ?: throw IOException("A file is missing")
                    if (!what.fits(content)) throw Odd("It is not what it says")
                    chatFiles.put(one.chat, what, content)
                    store.sha("${one.chat}/${what.id}", sha)
                }
                arrived.clear()
                about(one.chat).let { it.gone.remove(id); it.came[id] = one }
                thing(one.value())
            }
            AccountThings.PROJECT -> {
                val room = AccountThings.project(id, value)
                WorkspaceStore(context).use { rooms ->
                    if (rooms.find(id) == 0L && rooms.projects().size >= WorkspaceRules.MAX_PROJECTS) throw Odd("No room for another project")
                    val here = rooms.keep(room)
                    for (chat in store.longingFor(id)) { try { library.move(chat, here); changedChats += chat } catch (_: IOException) { }; store.belongs(chat, "") }
                }
                changedOther = true
                placeWaiting()
                thing(AccountThings.project(room))
            }
            AccountThings.FILE -> {
                val one = AccountThings.file(id, value)
                val text = String(arrived[one.sha] ?: find(one.sha) ?: throw IOException("A file is missing"), Charsets.UTF_8)
                arrived.clear()
                try { WorkspaceRules.text(text, FileText.MAX_TEXT, true) } catch (_: IllegalArgumentException) { throw Odd("It is not a text") }
                if (!put(one, text)) store.waits("$kind/$id", text.length.toString() + "." + text + "\n" + Json.write(one.value()))
                thing(one.value())
            }
            AccountThings.PROMPT -> {
                val one = AccountThings.prompt(id, value)
                PromptStore(context).use { all -> if (all.list().let { here -> here.size >= PromptStore.MAX && here.none { it.uid == id } }) throw Odd("No room for another prompt"); all.save(one) }
                changedOther = true
                thing(AccountThings.prompt(one))
            }
            AccountThings.DOCUMENT -> AccountThings.document(id, value).let { docs.put(it); changedOther = true; thing(AccountThings.document(it)) }
            AccountThings.TASK -> {
                val job = AccountThings.task(id, value)
                val room = if (job.project.isEmpty()) 0L else WorkspaceStore(context).use { it.find(job.project) }
                if (room == 0L && job.project.isNotEmpty()) store.waits("$kind/$id", "\n" + Json.write(job.value()))
                else TaskStore(context).use { all -> if (all.find(id) == null && all.list().size >= TaskStore.MAX) throw Odd("No room for another task"); all.keep(id, job, room, System.currentTimeMillis()); store.waits("$kind/$id", null) }
                changedOther = true
                thing(job.value())
            }
            AccountThings.MEMORY -> {
                val note = AccountThings.memory(id, value)
                val room = if (note.project.isEmpty()) ProjectMemory.SHARED else WorkspaceStore(context).use { it.find(note.project) }
                if (room == 0L && note.project.isNotEmpty()) store.waits("$kind/$id", "\n" + Json.write(note.value()))
                else {
                    MemoryStore(context).use { all ->
                        if (note.fact == null) all.rules(room, note.rules)
                        else if (!all.keep(ProjectMemory.Fact(note.fact.id, room, note.fact.words, note.fact.at))) throw Odd("No room for another fact")
                    }
                    store.waits("$kind/$id", null)
                }
                changedOther = true
                thing(note.value())
            }
            AccountThings.TOOL -> {
                val tool = AccountThings.tool(id, value)
                if (tools().none { it.first.id() == id }) try { places { it.add(McpDefinitionStore.PERSONAL, it.list(McpDefinitionStore.PERSONAL).revision, tool.label, tool.endpoint, tool.purpose) } }
                    catch (_: IllegalArgumentException) { throw Odd("No room for this tool") }
                changedOther = true
                thing(tool.value())
            }
            AccountThings.SETTING -> {
                val now = AccountThings.setting(id, value)
                settings().edit().apply { when (now) { is Boolean -> putBoolean(id, now); is Int -> putInt(id, now); else -> putString(id, now as String) } }.commit()
                changedOther = true
                thing(AccountThings.setting(now))
            }
            else -> throw Odd("Unknown")
        }
    }

    /** False when its project is not here yet. */
    private fun put(one: AccountThings.Page, text: String): Boolean {
        val room = WorkspaceStore(context).use { it.find(one.project) }
        if (room == 0L) return false
        try { projectFiles.keep(room, one.id, one.name, one.kind, one.on, text) } catch (full: FileText.Refused) { throw Odd(full.message) }
        store.sha("file/${one.id}", one.sha)
        store.waits("${AccountThings.FILE}/${one.id}", null)
        changedOther = true
        return true
    }

    /** A project came. What waited for it is put into it. */
    private fun placeWaiting() {
        for ((key, text) in store.waiting()) {
            val value = Json.`object`(text.substringAfterLast('\n'))
            val id = key.substringAfter('/')
            when (key.substringBefore('/')) {
                AccountThings.FILE -> { val length = text.substringBefore('.').toInt(); val from = text.indexOf('.') + 1; put(AccountThings.file(id, value), text.substring(from, from + length)) }
                AccountThings.TASK -> take(AccountThings.TASK, id, value)
                // Without room it goes on waiting. The project itself is fine.
                AccountThings.MEMORY -> try { take(AccountThings.MEMORY, id, value) } catch (_: Odd) { }
            }
        }
    }

    override fun remove(kind: String, id: String) = try {
        store.waits("$kind/$id", null)
        when (kind) {
            AccountThings.CHAT -> about(id).let { it.talk = null; it.removed = true }
            AccountThings.MESSAGE -> about(id.substringBefore('-')).let { it.came.remove(id); it.gone += id }
            else -> { drop(kind, id); changedOther = true }
        }
    } catch (failed: RuntimeException) { throw IOException("This phone's storage cannot be written now") }

    private fun drop(kind: String, id: String) {
        when (kind) {
            // The same as when a person deletes it here: its chats and tasks go on without it.
            AccountThings.PROJECT -> WorkspaceStore(context).use { rooms ->
                val here = rooms.find(id)
                if (here != 0L) {
                    library.list().chats.filter { it.project == here }.forEach { library.move(it.id, 0); changedChats += it.id }
                    projectFiles.removeAll(here)
                    TaskStore(context).use { it.leave(here) }
                    MemoryStore(context).use { it.leave(here) }
                    rooms.remove(here)
                }
            }
            AccountThings.FILE -> WorkspaceStore(context).use { it.projects() }.forEach { room -> projectFiles.list(room.id).items.firstOrNull { it.id == id }?.let { projectFiles.remove(it) } }
            AccountThings.PROMPT -> PromptStore(context).use { it.remove(id) }
            AccountThings.DOCUMENT -> docs.remove(id)
            AccountThings.TASK -> TaskStore(context).use { it.remove(id) }
            AccountThings.MEMORY -> MemoryStore(context).use { all ->
                if (id.startsWith("rules-")) WorkspaceStore(context).use { it.find(id.removePrefix("rules-")) }.let { if (it != 0L) all.undecided(it) } else all.remove(id)
            }
            AccountThings.TOOL -> tools().firstOrNull { it.first.id() == id }?.second?.let { here ->
                McpKeys(context).remove(here)
                McpToolStore(context).use { it.remove(here) }
                places { it.remove(McpDefinitionStore.PERSONAL, it.list(McpDefinitionStore.PERSONAL).revision, here) }
            }
            AccountThings.SETTING -> if (AccountThings.isSetting(id)) settings().edit().remove(id).commit()
        }
    }

    override fun settle(): Set<String> {
        val refused = HashSet<String>()
        try {
            for ((chat, new) in news) settle(chat, new, refused)
            news.clear()
        } catch (failed: RuntimeException) { throw IOException("This phone's storage cannot be written now") }
        return refused
    }

    private fun settle(chat: String, new: News, refused: MutableSet<String>) {
        val name = "${AccountThings.CHAT}/$chat"
        val waited = store.waiting()[name]?.let { AccountThings.chat(chat, Json.`object`(it.substringAfterLast('\n'))) }
        var talk = new.talk ?: waited
        var changed = false
        try {
            library.change(chat) { now ->
                val stored = if (now == null) emptyList() else messages(chat, now.history)
                val all = AccountThings.together(stored, new.gone, new.came)
                if (all.isEmpty()) {
                    // Nothing to keep yet, or nothing any more. What it is called waits for its first message.
                    changed = now != null
                    return@change null
                }
                val history = AccountThings.history(all.map { it.exchange })
                if (history == null) { refused += new.came.keys.filter { id -> stored.none { it.id == id } }.map { "${AccountThings.MESSAGE}/$it" }; return@change now }
                val room = talk?.project.orEmpty().let { uid -> if (uid.isEmpty()) 0L else WorkspaceStore(context).use { it.find(uid) } }
                val head = talk?.let { ChatLibrary.Summary(chat, it.title, it.updated, room, it.pinned, it.archived) } ?: now?.chat ?: ChatLibrary.Summary(chat, ChatLibrary.title(all[0].exchange.prompt), 0)
                store.places(chat, all.map { it.id }, all.map { it.n })
                if (talk != null) store.belongs(chat, if (room == 0L) talk!!.project else "")
                if (now != null && ChatLibrary.same(now.history, history) && now.chat.title == head.title && now.chat.updatedAt == head.updatedAt && now.chat.project == head.project && now.chat.pinned == head.pinned && now.chat.archived == head.archived) return@change now
                changed = true
                ChatLibrary.Kept(head, history)
            }
        } catch (full: ChatLibrary.FullException) {
            refused += name
            refused += new.came.keys.map { "${AccountThings.MESSAGE}/$it" }
            return
        }
        val here = try { library.open(chat); true } catch (_: IOException) { false }
        if (here) store.waits(name, null)
        else {
            if (new.removed) talk = null
            store.waits(name, talk?.let { "\n" + Json.write(it.value()) })
            if (talk == null) { chatFiles.removeAll(chat); store.belongs(chat, ""); store.places(chat, emptyList(), emptyList()) }
        }
        if (changed) changedChats += chat
    }

    // ---------------------------------------------------------------- Changed in both places

    override fun join(kind: String, id: String, here: Map<String, Any?>, there: Map<String, Any?>): Map<String, Any?> {
        // Two versions of a text cannot be made one. The server's stays, and this phone's is kept beside it.
        if (AccountThings.worthACopy(kind, here, there)) copy(kind, here)
        return when (kind) { AccountThings.CHAT -> AccountThings.joinChat(here, there); AccountThings.PROJECT -> AccountThings.joinProject(here, there); AccountThings.MEMORY -> AccountThings.joinMemory(here, there); else -> there }
    }

    private fun copy(kind: String, here: Map<String, Any?>) {
        val id = ChatLibrary.newId()
        val named = LinkedHashMap(here).also { it["title"] = (here["title"] as? String).orEmpty().take(60).trim() + " (this phone)" }
        when (kind) {
            AccountThings.DOCUMENT -> docs.put(AccountThings.document(id, named))
            AccountThings.PROMPT -> PromptStore(context).use { it.save(AccountThings.prompt(id, named)) }
            AccountThings.MEMORY -> AccountThings.memory(id, here).let { note ->
                val room = if (note.project.isEmpty()) ProjectMemory.SHARED else WorkspaceStore(context).use { it.find(note.project) }
                if (room != 0L || note.project.isEmpty()) MemoryStore(context).use { it.keep(ProjectMemory.Fact(id, room, note.fact.words, note.fact.at)) }
            }
            AccountThings.TASK -> AccountThings.task(id, named).let { job -> TaskStore(context).use { it.keep(id, job, if (job.project.isEmpty()) 0L else WorkspaceStore(context).use { rooms -> rooms.find(job.project) }, System.currentTimeMillis()) } }
        }
        changedOther = true
    }

    companion object {
        private val seen = ConcurrentHashMap<String, Seen>()
        fun forget(id: String) { seen.keys.removeAll { it.startsWith("$id/") } }
    }
}
