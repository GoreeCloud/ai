package com.goreecloud.ai.preview

import android.app.Application
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goreecloud.ui.material3.GoreeAi
import com.goreecloud.ui.material3.GoreeAiProvider
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.util.concurrent.Executor
import java.util.concurrent.ScheduledExecutorService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Sets the screenshot rule before the first screen appears, so that none can be forgotten. */
internal class ConnectedApp : Application() {
    override fun onCreate() { super.onCreate(); Screens.install(this) }
}

/** The person's own AI, from GoreeCloud UI: a GoreeCloud AI server or an OpenRouter key. Each account has its own, shared by its screens and its scheduled tasks. */
internal object OwnAi {
    private val lock = Mutex()
    private class Held(val id: String, val ai: GoreeAi) {
        /** The person left the choice between both to this app. Every other GoreeCloud app keeps to the one the person chose. */
        @Volatile var picks = false
        /** What this app itself chose last, to tell it apart from a tap. */
        @Volatile var placed: GoreeAiProvider? = null
    }
    private val held = java.util.concurrent.CopyOnWriteArrayList<Held>()
    private fun of(ai: GoreeAi) = held.first { it.ai === ai }
    /** Only one request at a time looks up its details, because the shared store gives out those of the AI in use. */
    private val turns = Mutex()
    fun picksFor(context: Context) = kept(context).getBoolean("pick_for_me", false)
    fun readPicks(context: Context, ai: GoreeAi) { of(ai).picks = picksFor(context) }
    fun pick(ai: GoreeAi, on: Boolean) = of(ai).let { it.picks = on; it.placed = ai.state.chosen }
    fun placed(ai: GoreeAi) = of(ai).placed
    fun picking(ai: GoreeAi) = of(ai).picks && ai.state.chosen != null && ai.state.saved.size == 2

    /** The details for one request, or null when they are not those of the AI it was written for. */
    private suspend fun access(ai: GoreeAi, provider: GoreeAiProvider) = turns.withLock {
        if (picking(ai) && ai.state.chosen != provider) { of(ai).placed = provider; ai.choose(provider) }
        ai.access()?.takeIf { it.provider == provider }
    }

    suspend fun open(context: Context): GoreeAi = lock.withLock {
        val id = AccountSpace.id(context)
        held.firstOrNull { it.id == id }?.ai ?: (if (id == AccountSpace.FIRST) GoreeAi.open(context) else GoreeAi.open(context, id))
            .also { if (id == AccountSpace.FIRST) moveKey(context.applicationContext, it); held += Held(id, it) }
    }
    /** After an account was removed from this phone. */
    fun forget(id: String) { held.removeAll { it.id == id } }

    /**
     * Up to build 22 this app kept the OpenRouter key in a store of its own. It moves over once. The old copy is only
     * deleted after the new one was saved, and it is never brought back once the person removed the key.
     */
    private suspend fun moveKey(context: Context, ai: GoreeAi) {
        val kept = context.getSharedPreferences("gcai.connected.settings", Context.MODE_PRIVATE)
        val old = OpenRouterKeyVault.live(context)
        try {
            if (!withContext(Dispatchers.IO) { old.configured(0) }) return
            if (!kept.getBoolean("ai_moved", false)) {
                if (GoreeAiProvider.OpenRouter !in ai.state.saved) {
                    val key = withContext(Dispatchers.IO) { val opened = old.open(0); try { String(opened) } finally { opened.fill('\u0000') } }
                    if (!ai.saveOpenRouter(key)) return
                    if (ai.state.chosen == GoreeAiProvider.OpenRouter && ai.access()?.secret != key) return
                }
                if (!withContext(Dispatchers.IO) { kept.edit().putBoolean("ai_moved", true).commit() }) return
            }
            withContext(Dispatchers.IO) { old.remove(0) }
        } catch (stopped: CancellationException) { throw stopped // The app was closed in between. Nothing is lost, and the next start does it.
        } catch (_: RuntimeException) { } // The old store cannot be read now. It is left as it is and tried again next time.
    }

    /** Always encrypted, except to a server on this very phone, where nothing leaves it. */
    private fun connect(address: String): HttpURLConnection {
        val place = URL(address)
        if (place.protocol != "https" && place.host !in setOf("localhost", "127.0.0.1")) throw IOException("Not encrypted")
        return place.openConnection(Proxy.NO_PROXY) as HttpURLConnection
    }

    /** What the server offers, or null when it could not be asked. */
    suspend fun models(ai: GoreeAi): List<ServerModels.Model>? = look(ai, "/models")?.let { ServerModels.read(it) }
    /** Its answer about itself, or null when it could not be asked. */
    suspend fun status(ai: GoreeAi): String? = look(ai, "/status")

    private suspend fun look(ai: GoreeAi, place: String): String? {
        val access = access(ai, GoreeAiProvider.GoreeCloudAi) ?: return null
        return withContext(Dispatchers.IO) {
            try {
                val connection = connect(access.address + place)
                try {
                    // The token must never follow a redirect to another place.
                    connection.instanceFollowRedirects = false
                    connection.useCaches = false
                    connection.connectTimeout = 10_000
                    connection.readTimeout = 15_000
                    connection.setRequestProperty("Authorization", OpenRouterTurnCall.serverAuthorization(access.secret.toCharArray()))
                    connection.setRequestProperty("Accept", "application/json")
                    if (connection.responseCode != 200) return@withContext null
                    connection.inputStream.use { from ->
                        val out = java.io.ByteArrayOutputStream(); val part = ByteArray(4_096)
                        while (true) { val n = from.read(part); if (n < 0) break; if (out.size() + n > ServerModels.MAX_ANSWER_BYTES) return@withContext null; out.write(part, 0, n) }
                        out.toString("UTF-8")
                    }
                } finally { connection.disconnect() }
            } catch (_: IOException) { null } catch (_: RuntimeException) { null }
        }
    }

    /** One request to the AI it was written for. The key is read just before it is needed, on the network thread, and is not kept. */
    class Line(private val ai: GoreeAi, private val provider: GoreeAiProvider) : OpenRouterTurnCall.CredentialLease, OpenRouterTurnCall.ConnectionFactory {
        private var address: String? = null
        override fun acquire(): CharArray {
            // Null when the person chose another AI in the meantime. A question written for one is never sent to the other.
            val now = runBlocking { access(ai, provider) } ?: throw IllegalStateException("The AI in use has changed")
            address = now.address
            return now.secret.toCharArray()
        }
        override fun open(): HttpURLConnection = connect((address ?: throw IOException("No address")) + "/chat/completions")
    }

    fun call(ai: GoreeAi, request: OpenRouterRequest, worker: Executor, stopper: ScheduledExecutorService): OpenRouterTurnCall =
        if (request.own) Line(ai, GoreeAiProvider.GoreeCloudAi).let { OpenRouterTurnCall(request, it, worker, stopper, it) }
        else OpenRouterTurnCall(request, Line(ai, GoreeAiProvider.OpenRouter), worker, stopper)

    fun kept(context: Context) = context.getSharedPreferences("gcai.connected.settings", Context.MODE_PRIVATE)
    fun knownModels(context: Context): List<ServerModels.Model> = ServerModels.kept(kept(context).getString("server_models", null))
    fun model(context: Context): ServerModels.Model? = ServerModels.chosen(knownModels(context), kept(context).getString("server_model", null))
}

/** The person's own server and OpenRouter on one sheet. Tapping one is the only way to change who answers. */
@Composable
internal fun ConnectedChatActivity.WhoAnswers(close: () -> Unit) {
    val p = palette
    val used = ServerModels.chosen(serverModels, serverModel)
    SheetTitle("Who answers")
    val both = GoreeAiProvider.OpenRouter in ai?.state?.saved.orEmpty()
    if (both) {
        Pick("Pick for me", "Your server when it is good enough", mixed(), "pick-for-me", R.drawable.gcai_glyph_sparkle) { pickForMe(); close() }
        HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = p.line)
    }
    Party(if (both) "Only your server" else "Your server", "Stays there, no cost")
    Column(Modifier.selectableGroup()) {
        LaunchedEffect(Unit) { if (serverModels.isEmpty()) { askForModels() } }
        if (serverModels.isEmpty() && askingModels) ListBones("Asking your server for its models", Modifier.padding(horizontal = 24.dp, vertical = 12.dp), 3)
        if (serverModels.isEmpty() && !askingModels) Pick("Your server's first model", "Its list of models could not be read yet", own(), "server-model", R.drawable.gcai_glyph_server) { only(GoreeAiProvider.GoreeCloudAi); close() }
        serverModels.forEach { one -> Pick(ServerModels.said(one.id), if (one.view > 0) "Keeps ${"%,d".format(one.view / 1_000 * 1_000)} tokens in view" else "Runs on your server", own() && one.id == used?.id, "server-model", R.drawable.gcai_glyph_server) {
            chooseServerModel(one.id); only(GoreeAiProvider.GoreeCloudAi); close() } }
    }
    HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = p.line)
    if (both) {
        Party("Only OpenRouter", dollars(spentToday()) + (if (dayLimit > 0) " of " + dollars(dayLimit / 100.0) else "") + " today")
        val on = hasAi() && !own() && !mixed()
        Column(Modifier.selectableGroup()) {
            RouterMode.entries.forEach { mode -> Pick(if (mode == RouterMode.PICK) "Any router" else mode.label, mode.does, on && automatic && routerMode == mode, "mode-" + mode.name.lowercase(), mode.icon) { chooseMode(mode); only(GoreeAiProvider.OpenRouter); close() } }
        }
        HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = p.line)
        SheetLink(if (on && !automatic) "One exact OpenRouter model, in use now" else "One exact OpenRouter model", "mode-exact") { close(); only(GoreeAiProvider.OpenRouter) { automatic = false; openPage(ConnectedChatActivity.Page.MODEL) } }
    } else SheetLink("Add an OpenRouter key", "mode-add-key") { close(); openPage(ConnectedChatActivity.Page.AI) }
}

@Composable
private fun Party(name: String, note: String) = Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(name, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = palette.soft, modifier = Modifier.weight(1f).semantics { heading() })
    Text(note, fontSize = 15.sp, lineHeight = 20.sp, color = palette.soft)
}

@Composable
internal fun SheetLink(text: String, tag: String, go: () -> Unit) = Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = go).heightIn(min = 52.dp).padding(horizontal = 24.dp).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
    Text(text, fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.Medium, color = palette.text, modifier = Modifier.weight(1f))
    Glyph(R.drawable.gcai_glyph_chevron, palette.soft, size = 16)
}

/** Under a question that the person's own server has not begun to answer. */
@Composable
internal fun ServerThinks(away: Boolean) = Text("Your server thinks before it answers. That can take minutes on a slower computer. " + (if (away) "If you leave the app, Android gives it about 3 more minutes." else "Keep the app open until it is done."),
    style = MaterialTheme.typography.bodyMedium, color = palette.soft, modifier = Modifier.padding(top = 2.dp).testTag("server-thinks"))

/** The person's own server gave no answer. OpenRouter is asked only if the person taps it here. */
@Composable
internal fun ConnectedChatActivity.ServerTrouble(text: String) {
    val p = palette
    Column(Modifier.padding(top = 4.dp)) {
        Row(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
            Glyph(R.drawable.gcai_glyph_info, p.danger, Modifier.padding(top = 1.dp), size = 22)
            val first = text.indexOf(". ") + 1
            Text(buildAnnotatedString { if (first > 0) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(text.take(first)) }; append(text.drop(maxOf(first, 0))) },
                style = MaterialTheme.typography.bodyLarge, color = p.text, modifier = Modifier.padding(start = 10.dp))
        }
        val free = !diskBusy && !catalogLoading
        Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = { askAgain() }, enabled = free, colors = quietButton(), modifier = Modifier.heightIn(min = 48.dp).testTag("connected-retry")) { Text("Try again", fontWeight = FontWeight.SemiBold) }
            if (mixed()) OutlinedButton(onClick = { sendAway() }, enabled = free,
                border = BorderStroke(1.dp, p.line), colors = ButtonDefaults.outlinedButtonColors(contentColor = p.text), modifier = Modifier.heightIn(min = 48.dp).testTag("ask-openrouter")) { Text("Ask OpenRouter", fontWeight = FontWeight.SemiBold) }
            else if (own() && GoreeAiProvider.OpenRouter in ai?.state?.saved.orEmpty()) OutlinedButton(onClick = { only(GoreeAiProvider.OpenRouter) { if (!automatic) chooseMode(routerMode); askAgain() } }, enabled = free,
                border = BorderStroke(1.dp, p.line), colors = ButtonDefaults.outlinedButtonColors(contentColor = p.text), modifier = Modifier.heightIn(min = 48.dp).testTag("ask-openrouter")) { Text("Ask OpenRouter", fontWeight = FontWeight.SemiBold) }
        }
        if (mixed() || own() && GoreeAiProvider.OpenRouter in ai?.state?.saved.orEmpty()) Text("OpenRouter would get this chat and can cost money. " + (if (!mixed()) "The app never switches by itself." else if (privateChat) "A private chat is never passed on without asking you." else ""), style = MaterialTheme.typography.bodyMedium, color = p.soft, modifier = Modifier.padding(top = 10.dp))
    }
}
