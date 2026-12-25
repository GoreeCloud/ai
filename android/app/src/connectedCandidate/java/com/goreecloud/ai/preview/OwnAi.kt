package com.goreecloud.ai.preview

import android.app.Application
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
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

/** The person's own AI, from GoreeCloud UI: a GoreeCloud AI server or an OpenRouter key. One for the app and its scheduled tasks. */
internal object OwnAi {
    private val lock = Mutex()
    private var held: GoreeAi? = null

    suspend fun open(context: Context): GoreeAi = lock.withLock {
        held ?: GoreeAi.open(context).also { moveKey(context.applicationContext, it); held = it }
    }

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
    suspend fun models(ai: GoreeAi): List<ServerModels.Model>? {
        val access = ai.access()?.takeIf { it.provider == GoreeAiProvider.GoreeCloudAi } ?: return null
        return withContext(Dispatchers.IO) {
            try {
                val connection = connect(access.address + "/models")
                try {
                    // The token must never follow a redirect to another place.
                    connection.instanceFollowRedirects = false
                    connection.useCaches = false
                    connection.connectTimeout = 10_000
                    connection.readTimeout = 15_000
                    connection.setRequestProperty("Authorization", OpenRouterTurnCall.serverAuthorization(access.secret.toCharArray()))
                    connection.setRequestProperty("Accept", "application/json")
                    if (connection.responseCode != 200) return@withContext null
                    val bytes = connection.inputStream.use { from ->
                        val out = java.io.ByteArrayOutputStream(); val part = ByteArray(4_096)
                        while (true) { val n = from.read(part); if (n < 0) break; if (out.size() + n > ServerModels.MAX_ANSWER_BYTES) return@withContext null; out.write(part, 0, n) }
                        out.toString("UTF-8")
                    }
                    ServerModels.read(bytes)
                } finally { connection.disconnect() }
            } catch (_: IOException) { null } catch (_: RuntimeException) { null }
        }
    }

    /** One request to the AI it was written for. The key is read just before it is needed, on the network thread, and is not kept. */
    class Line(private val ai: GoreeAi, private val provider: GoreeAiProvider) : OpenRouterTurnCall.CredentialLease, OpenRouterTurnCall.ConnectionFactory {
        private var address: String? = null
        override fun acquire(): CharArray {
            val now = runBlocking { ai.access() }
            // The person chose another AI in the meantime. A question written for one is never sent to the other.
            if (now == null || now.provider != provider) throw IllegalStateException("The AI in use has changed")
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

/** Which model of the person's own server answers. */
@Composable
internal fun ConnectedChatActivity.ServerPart(close: () -> Unit) {
    val p = palette
    val used = ServerModels.chosen(serverModels, serverModel)
    SheetTitle("Your server")
    if (serverModels.isEmpty()) Text("Its list of models could not be read yet. The server's first model answers.", fontSize = 15.sp, lineHeight = 21.sp, color = p.soft, modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp).testTag("server-models-unknown"))
    else Column(Modifier.selectableGroup()) {
        serverModels.forEach { one -> Pick(one.id, if (one.view > 0) "Keeps up to " + ChatRoom.tokens(one.view * 4L) + " tokens in view" else "Runs on your server", one.id == used?.id, "server-model", R.drawable.gcai_glyph_server) { chooseServerModel(one.id); close() } }
    }
    HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = p.line)
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { close(); openPage(ConnectedChatActivity.Page.AI) }.heightIn(min = 52.dp).padding(horizontal = 24.dp).testTag("server-settings"), verticalAlignment = Alignment.CenterVertically) {
        Text("AI settings", fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.Medium, color = p.text, modifier = Modifier.weight(1f))
        Glyph(R.drawable.gcai_glyph_chevron, p.soft, size = 16)
    }
    Text("Answers from your server cost nothing. It reads words only: pictures, sound, video and tools need OpenRouter.", fontSize = 15.sp, lineHeight = 21.sp, color = p.soft, modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp))
}
