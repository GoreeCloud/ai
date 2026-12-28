package com.goreecloud.ai.preview

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.zip.ZipInputStream
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Finished files from a reply: the drawn PDF, the rows in a chat, and what other apps are lent. Refuses any other target. */
class MadeFileRuntimeTest {
    private val tools = InstrumentationRegistry.getInstrumentation()
    private val app: Context = tools.targetContext.also { assertEquals("disposable-connected-chats", InstrumentationRegistry.getArguments().getString("gcConnectedFixture")); assertTrue(it.packageName.endsWith(".connected")) }
    private val library = ChatLibrary(app)
    private val ids = List(2) { ChatLibrary.newId() }
    private lateinit var screen: ConnectedChatActivity
    private val out = File(app.getExternalFilesDir(null), "made").apply { deleteRecursively(); mkdirs() }

    private fun until(what: String, seconds: Int = 30, yes: () -> Boolean) { repeat(seconds * 10) { var is1 = false; tools.runOnMainSync { is1 = yes() }; if (is1) return; Thread.sleep(100) }; fail("Not seen: $what") }
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(tools.uiAutomation.executeShellCommand(command)).use { String(it.readBytes()) }
    private fun picture(name: String) { Thread.sleep(900); shell("mkdir -p /data/local/tmp/services"); shell("screencap -p /data/local/tmp/services/$name.png") }
    private fun on(task: () -> Unit) = tools.runOnMainSync(task)
    private fun find(node: android.view.accessibility.AccessibilityNodeInfo?, words: String): android.view.accessibility.AccessibilityNodeInfo? = node?.let { if (it.text?.contains(words) == true || it.contentDescription?.contains(words) == true) it else (0 until it.childCount).firstNotNullOfOrNull { i -> find(it.getChild(i), words) } }
    private fun seen(words: String): android.view.accessibility.AccessibilityNodeInfo { repeat(300) { find(tools.uiAutomation.rootInActiveWindow, words)?.let { return it }; Thread.sleep(100) }; throw AssertionError("Not on the page: $words") }

    private val budget = "````xlsx Garden budget\n## Costs\n| Item | Count | Price | Total |\n|---|---|---|---|\n| Soil | 4 | $8.50 | =B2*C2 |\n| Seeds | 6 | $2.25 | =B3*C3 |\n| Sum | | | =SUM(D2:D3) |\n\n## Notes\n| Note |\n|---|\n| Order before March |\n````\n"
    private val letter = "````pdf Letter to the town\nMaple Street 4\n\nDear town office,\n\nWe would like to use the empty lot beside the library as a **shared garden**.\n\n1. Six beds\n2. One shed\n\nThank you for reading this.\n````\n"
    private val slides = "````pptx Garden plan\n# Our garden\n- Six beds\n- One shed\n# Who does what\n| Person | Job |\n|---|---|\n| Alex | Soil |\n````\n"

    @Before fun open() {
        shell("settings put global hide_error_dialogs 1")
        app.getSharedPreferences("gcai.connected.settings", Context.MODE_PRIVATE).edit().putBoolean("welcomed", true).commit()
        Accounts.change(app) { it.open(AccountSpace.FIRST) }
    }
    @After fun close() {
        if (::screen.isInitialized) { on { screen.finish() }; until("the screen closes") { Accounts.screens.isEmpty() } }
        val here = library.list().chats.mapTo(HashSet()) { it.id }; ids.filter { it in here }.forEach { library.remove(it) }
        shell("cmd uimode night no")
    }

    private fun <T> read(paper: PaperPages.Paper, name: String, work: (PdfRenderer) -> T): T {
        val file = File(out, "$name.pdf").apply { writeBytes(paper.bytes) }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { PdfRenderer(it).use(work) }
    }
    private fun PdfRenderer.look(index: Int, name: String): Bitmap = openPage(index).use { page ->
        Bitmap.createBitmap(page.width * 2, page.height * 2, Bitmap.Config.ARGB_8888).also { it.eraseColor(-1); page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY); File(out, "$name.png").outputStream().use { to -> it.compress(Bitmap.CompressFormat.PNG, 90, to) } } }
    /** The share of a stretch of the page that is not white. */
    private fun Bitmap.ink(left: Int = 0, top: Int = 0, right: Int = width, bottom: Int = height): Float { var dark = 0; var all = 0; for (y in top until bottom step 3) for (x in left until right step 3) { all++; if (getPixel(x, y) != -1) dark++ }; return dark.toFloat() / all }

    @Test fun aPdfHoldsEveryKindOfTextOnWholePages() {
        val every = "## What we plan\nWords with **bold**, *slanted* and `exact` ones. \u05E9\u05DC\u05D5\u05DD, \u4F60\u597D, \u0645\u0631\u062D\u0628\u0627, Gr\u00FC\u00DFe \uD83C\uDF31\n\n- One dot\n  - A smaller one\n- Two\n\n1. First\n2. Second\n  1. Inside\n3. Third\n\n- [ ] To do\n- [x] Done\n\n> Somebody said this, and it goes on long enough to need a second line on a page of this width, which shows the bar beside both.\n\n" +
            "```\nfun main() {\n    println(\"hi\")\n}\n```\n\n---\n\n### Costs\n| Item | Count | Price |\n|---|---|---|\n| Soil with a name that is quite long and has to be broken over lines when the other columns need their room too | 4 | $8.50 |\n| Seeds | 16 | $2.25 |\n"
        val one = PaperPages.draw("The garden", Doc.read(every))
        assertEquals("%PDF", String(one.bytes, 0, 4)); assertEquals(1, one.pages)
        read(one, "every") { pdf ->
            assertEquals(1, pdf.pageCount); val page = pdf.look(0, "every"); assertEquals(1224, page.width); assertEquals(1584, page.height)
            assertTrue("words are there", page.ink(130, 130, 1094, 1454) > .02f)
            assertEquals("nothing in the left edge", 0f, page.ink(0, 0, 120), 0f); assertEquals("nor in the right one", 0f, page.ink(1100), 0f); assertEquals("nor below", 0f, page.ink(0, 1460), 0f)
        }
        val raw = String(one.bytes, Charsets.ISO_8859_1)
        for (tell in listOf(android.os.Build.MODEL, android.os.Build.DEVICE, app.packageName, "/JavaScript", "/URI", "/Launch")) assertFalse(tell, tell in raw)
    }

    @Test fun longTextsAndTablesGoOnOverPagesWithoutLosingOrRepeatingALine() {
        // A black mark per line is easy to count on the pages.
        val lines = 170
        val long = PaperPages.draw("", listOf(Doc.Block.of(Doc.Kind.CODE, List(lines) { "\u2588\u2588" }.joinToString("\n") { it + "" }.replace("\n", "\n\n"))))
        assertTrue(long.pages > 3)
        val seen = read(long, "long") { pdf -> (0 until pdf.pageCount).sumOf { index -> val page = pdf.look(index, "long$index"); var bars = 0; var on = false
            for (y in 0 until 1470) { val now = page.getPixel(150, y).let { (it and 0xFF) < 90 && (it shr 16 and 0xFF) < 90 }; if (now && !on) bars++; on = now }; assertEquals("edge of page $index", 0f, page.ink(0, 1480, 560), 0f); bars } }
        assertEquals("every line once", lines, seen)
        val rows = StringBuilder("| Day | What happened |\n|---|---|\n"); for (i in 1..90) rows.append("| $i | ${"Watered the beds and looked at the soil. ".repeat(1 + i % 4)} |\n")
        rows.append("| last | ${"A cell longer than a page. ".repeat(400)} |\n")
        val table = PaperPages.draw("Diary", Doc.read(rows.toString()))
        read(table, "table") { pdf -> assertTrue(pdf.pageCount in 5..14); for (i in 0 until pdf.pageCount) { val page = pdf.look(i, "table$i"); assertTrue("page $i", page.ink(130, 130, 1094, 1454) > .01f); assertEquals("edge $i", 0f, page.ink(0, 1470, 560), 0f) } }
        // Whatever comes in, it ends.
        assertTrue(PaperPages.draw("", Doc.read("| " + "W".repeat(4_000) + " | b |\n|---|---|\n| 1 | 2 |\n")).pages > 0)
        assertTrue(PaperPages.draw("x".repeat(120), Doc.read("word ".repeat(40_000))).pages > 40)
    }

    @Test fun aQuestionThatAToolAnsweredShowsBarsAndWhatComesNext() {
        val said = "**36 GB are free** on the built-in drive. That is little: it is 84% full. The external drive has plenty of room.\n\n```levels\nBuilt-in drive | 36 GB free | 84 | low\nExternal drive | 1.2 TB free | 38\n```\n\n```next\nWhat takes the most room?\nWhich backups are old?\n```"
        val used = listOf(ToolUse("GoreeCloud Mesh", "Find", ToolUse.Outcome.ALWAYS, "storage", "disk.free", false, 1), ToolUse("GoreeCloud Mesh", "Read", ToolUse.Outcome.ALWAYS, "disk.free", "36 GB", false, 2))
        library.save(ids[0], "Storage at home", System.currentTimeMillis(), OpenRouterHistory.empty().appendNext(LocalTurnController.Snapshot(1, LocalTurnController.Phase.COMPLETE, "How much storage is remaining on my Home Server?", said, null), null, emptyList(), used))
        app.startActivity(Intent(app, ConnectedChatActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(Accounts.ACCOUNT, AccountSpace.FIRST))
        until("the app") { Accounts.screens[AccountSpace.FIRST]?.chats?.any { it.id == ids[0] } == true }
        screen = Accounts.screens[AccountSpace.FIRST]!!
        on { screen.openChat(screen.chats.single { it.id == ids[0] }, ConnectedChatActivity.Page.HOME) }
        seen("Asked GoreeCloud Mesh, 2 steps"); seen("36 GB free"); seen("1.2 TB free"); seen("What takes the most room?"); picture("levels")
        assertNull("the lines themselves are not shown", find(tools.uiAutomation.rootInActiveWindow, "Built-in drive |"))
        shell("cmd uimode night yes"); Thread.sleep(1_500); screen = Accounts.screens[AccountSpace.FIRST]!!; seen("36 GB free"); picture("levels-dark")
    }

    @Test fun linksAreRowsAndOnlyGivenOnesAreLoaded() {
        val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
        val photo = Bitmap.createBitmap(1_200, 800, Bitmap.Config.ARGB_8888).apply { android.graphics.Canvas(this).apply { drawColor(0xFF9CC7DB.toInt()); drawCircle(900f, 250f, 130f, android.graphics.Paint().apply { color = 0xFFF5D46B.toInt() }); drawRect(0f, 560f, 1_200f, 800f, android.graphics.Paint().apply { color = 0xFF2F7F9E.toInt() }) } }
            .let { one -> java.io.ByteArrayOutputStream().also { one.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray() }
        LinkPeek.forget()
        LinkPeek.net = { at, _ -> asked += at.toString(); when {
            at.path.endsWith(".jpg") -> LinkPeek.Reply("image/jpeg", null, photo)
            at.path == "/old" -> LinkPeek.Reply("", "https://192.168.1.1/admin", ByteArray(0))
            else -> LinkPeek.Reply("text/html; charset=utf-8", null, "<head><meta property='og:title' content='Indoor pool, family day'><meta property='og:image' content='/pool.jpg'></head>".toByteArray()) } }
        try {
            val said = "Two places that work in any weather.\n\n- [Children\u2019s museum](https://museum.example/visit)\n- [City aquarium](https://aquarium.example/?who=alex)"
            val used = listOf(ToolUse("GoreeCloud Mesh", "Search", ToolUse.Outcome.ALWAYS, "museum", "{\"url\":\"https://museum.example/visit\"}", false, 1))
            val chat = OpenRouterHistory.empty().appendNext(LocalTurnController.Snapshot(1, LocalTurnController.Phase.COMPLETE, "Where can we go with the kids on Saturday if it rains?", said, null), null, emptyList(), used)
            val mine = OpenRouterHistory.empty().appendNext(LocalTurnController.Snapshot(1, LocalTurnController.Phase.COMPLETE, "And this one? https://pool.example/family And https://pool.example/old", "That works too.", null))
            library.save(ids[0], "Saturday with the kids", System.currentTimeMillis(), chat); library.save(ids[1], "Pool", System.currentTimeMillis() - 1000, mine)
            app.startActivity(Intent(app, ConnectedChatActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(Accounts.ACCOUNT, AccountSpace.FIRST))
            until("the app") { Accounts.screens[AccountSpace.FIRST]?.chats?.let { all -> ids.all { id -> all.any { it.id == id } } } == true }
            screen = Accounts.screens[AccountSpace.FIRST]!!
            on { screen.openChat(screen.chats.single { it.id == ids[0] }, ConnectedChatActivity.Page.HOME) }
            seen("City aquarium"); seen("aquarium.example"); until("the picture") { LinkPeek.known("https://museum.example/visit")?.picture != null }; picture("links")
            on { screen.openChat(screen.chats.single { it.id == ids[1] }, ConnectedChatActivity.Page.HOME) }; seen("pool.example/old")
            until("the given ones are there") { LinkPeek.known("https://museum.example/visit")?.picture != null && LinkPeek.known("https://pool.example/family")?.picture != null && LinkPeek.known("https://pool.example/old") != null }
            picture("links-mine")
            assertTrue(asked.toString(), "https://pool.example/family" in asked && "https://pool.example/pool.jpg" in asked)
            assertTrue("an address that only the model wrote is not asked: $asked", asked.none { "aquarium" in it }); assertTrue("nor one at home: $asked", asked.none { "192.168" in it })
            assertTrue("the picture is small in memory", LinkPeek.known("https://pool.example/family")!!.picture!!.width <= 700)
        } finally { LinkPeek.net = { _, _ -> throw java.io.IOException("closed") }; LinkPeek.forget() }
    }

    @Test fun filesOfAReplyAreRowsThatOtherAppsCanBeLent() {
        val said = "All three are ready. The budget adds itself up when you change a price.\n\n" + budget + letter + slides
        library.save(ids[0], "Garden plan", System.currentTimeMillis(), OpenRouterHistory.empty().appendNext(LocalTurnController.Snapshot(1, LocalTurnController.Phase.COMPLETE, "Make a budget for the garden in Excel, a letter to the town as PDF, and slides for the family.", said, null)))
        val mixed = "Try it:\n\n```iui\ninterface Paint version \"1.0\" {\n    view { Heading(\"Paint for one wall\") }\n}\n```\n\n" + budget + "\n````docx Not finished\n# Half"
        library.save(ids[1], "Paint", System.currentTimeMillis() - 1000, OpenRouterHistory.empty().appendNext(LocalTurnController.Snapshot(1, LocalTurnController.Phase.COMPLETE, "Both please", mixed, null)))
        app.startActivity(Intent(app, ConnectedChatActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(Accounts.ACCOUNT, AccountSpace.FIRST))
        until("the app") { Accounts.screens[AccountSpace.FIRST]?.let { one -> ids.all { id -> one.chats.any { it.id == id } } } == true }
        screen = Accounts.screens[AccountSpace.FIRST]!!
        on { screen.openChat(screen.chats.single { it.id == ids[0] }, ConnectedChatActivity.Page.HOME) }
        seen("Garden budget.xlsx"); seen("2 sheets, "); seen("Letter to the town.pdf"); seen("1 page, "); seen("Garden plan.pptx"); seen("2 slides, "); seen("Say what to change"); picture("files")
        assertNull("nothing of the block is on the page", find(tools.uiAutomation.rootInActiveWindow, "SUM(D2:D3)"))
        shell("cmd uimode night yes"); Thread.sleep(1_500); screen = Accounts.screens[AccountSpace.FIRST]!!; seen("Garden budget.xlsx"); picture("files-dark"); shell("cmd uimode night no"); Thread.sleep(1_500); screen = Accounts.screens[AccountSpace.FIRST]!!

        // What another app gets is the file and nothing else, under its own name.
        val file = MadeFile.split(said)[1].file; val ready = MadeFiles.make(file)
        val uri = MadeFiles.lend(app, file, ready.bytes!!)
        assertEquals("content", uri.scheme); assertEquals("Garden budget.xlsx", uri.lastPathSegment)
        val back = app.contentResolver.openInputStream(uri)!!.use { it.readBytes() }; assertArrayEquals(ready.bytes, back)
        assertTrue(ZipInputStream(back.inputStream()).use { zip -> generateSequence { zip.nextEntry }.any { it.name == "xl/workbook.xml" } })
        val folder = File(app.cacheDir, "made"); MadeFiles.forget(app); assertTrue("a fresh copy stays", folder.listFiles()!!.isNotEmpty())
        MadeFiles.forget(app, Long.MAX_VALUE); assertEquals(0, folder.listFiles()!!.size)
        // No app for a kind of file: the person is told, and can keep a copy.
        on { val made = MadeFile.split("```xlsx A\n| A |\n|---|\n| 1 |\n```")[0].file; val none = app.packageManager.queryIntentActivities(Intent(Intent.ACTION_VIEW).setDataAndType(uri, made.type.mime), 0).isEmpty()
            if (none) assertTrue(MadeFiles.open(screen, made, byteArrayOf(1))!!.startsWith("No app on this phone opens Excel files.")) }

        on { screen.openChat(screen.chats.single { it.id == ids[1] }, ConnectedChatActivity.Page.HOME) }
        seen("Paint for one wall"); seen("Garden budget.xlsx"); seen("Not finished.docx"); seen("It was not finished. Ask for it again."); picture("files-mixed")
        on { screen.panel = Panel.ARTIFACTS; screen.menuOpen = true; screen.collect() }; seen("Excel, "); seen("PowerPoint, "); picture("files-list")
    }
}
