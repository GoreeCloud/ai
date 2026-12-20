package com.goreecloud.ai.preview

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.unit.dp
import com.goreecloud.ui.material3.GoreeCloudExpressiveTheme
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Separate internal connected screen; the endpoint comes only from a scoped saved definition. */
class McpInventoryActivity : ComponentActivity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val stopper = Executors.newSingleThreadScheduledExecutor()
    private var active: McpInventoryCall? = null
    private var foreground by mutableStateOf(false)
    private var definition by mutableStateOf<McpDefinitionStore.Definition?>(null)
    private var scopeName by mutableStateOf("")
    private var inventory by mutableStateOf<McpToolInventory?>(null)
    private var loading by mutableStateOf(false)
    private var review by mutableStateOf(false)
    private var status by mutableStateOf("")
    private val scope get() = intent.getLongExtra("scope", -1)
    private val revision get() = intent.getLongExtra("revision", -1)
    private val definitionId get() = intent.getLongExtra("definition", -1)

    private fun readDefinition(): McpDefinitionStore.Definition {
        WorkspaceStore(this).use { projects ->
            McpDefinitionStore(this, projects).use { store ->
                val snapshot = store.list(scope)
                require(snapshot.revision == revision)
                val entry = snapshot.definitions.single { it.id == definitionId }
                McpDefinitionStore.endpoint(entry.endpoint)
                return entry
            }
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        try {
            definition = readDefinition()
            scopeName = if (scope == McpDefinitionStore.PERSONAL) "Personal workspace"
                else WorkspaceStore(this).use { it.read(scope).name }
        } catch (_: Exception) { status = "Definition changed or unavailable. Return and reload." }
        setContent {
            val dark = isSystemInDarkTheme()
            SideEffect {
                val transparent = android.graphics.Color.TRANSPARENT
                val bars = if (dark) SystemBarStyle.dark(transparent) else SystemBarStyle.light(transparent, transparent)
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
            }
            GoreeCloudExpressiveTheme(customAccent = Color(0xFF2563EB), darkTheme = dark, reduceMotion = true) {
                Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }, color = MaterialTheme.colorScheme.background) {
                    Inventory()
                }
            }
        }
    }

    override fun onStart() { super.onStart(); foreground = true }
    override fun onStop() {
        foreground = false
        review = false
        cancel()
        inventory = null
        super.onStop()
    }
    override fun onDestroy() {
        cancel()
        worker.shutdownNow()
        stopper.shutdown()
        super.onDestroy()
    }

    private fun cancel() {
        val old = active
        active = null
        loading = false
        if (old != null) { old.cancel(); stopper.execute { old.close() } }
    }

    private fun discover() {
        review = false
        if (!foreground || loading) return
        val approved = definition ?: return
        try {
            val current = readDefinition()
            require(current.endpoint == approved.endpoint && current.label == approved.label)
            val call = McpInventoryCall(current.endpoint)
            active = call
            loading = true
            inventory = null
            status = "Requesting tool names…"
            worker.execute {
                val timeout = stopper.schedule({ call.close() }, 30, TimeUnit.SECONDS)
                val result = try { call.fetch() } catch (_: Exception) { null }
                finally { timeout.cancel(false) }
                runOnUiThread {
                    if (foreground && active === call) {
                        active = null
                        loading = false
                        inventory = result
                        status = if (result == null) "Discovery unavailable. Check endpoint, authentication and protocol support."
                            else "Inventory received. No tools authorized."
                    }
                }
            }
        } catch (_: Exception) {
            cancel()
            status = "Definition changed or request could not start. Return and reload."
        }
    }

    @Composable private fun Inventory() {
        LazyColumn(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp),
            contentPadding = PaddingValues(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { finish() }) { Text("Back") }
                Text("MCP tool discovery", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            }
            }
            item { Text(scopeName, style = MaterialTheme.typography.labelMedium) }
            val server = definition
            if (server != null) item {
                Text(server.label, style = MaterialTheme.typography.titleMedium)
                Text(server.endpoint, style = MaterialTheme.typography.bodySmall)
                Text("Development candidate · unauthenticated JSON inventory only · MCP 2026-07-28",
                    style = MaterialTheme.typography.bodySmall)
                if (loading) TextButton(onClick = { cancel(); status = "Discovery stopped locally." }) { Text("Stop") }
                else Button(enabled = foreground, onClick = { review = true }, modifier = Modifier.testTag("mcp-review-discovery")) {
                    Text("Review discovery")
                }
            }
            item { Text(status, style = MaterialTheme.typography.bodyMedium) }
            val result = inventory
            if (result != null) {
                item {
                    Text("${result.names.size} reported tool names", style = MaterialTheme.typography.titleMedium)
                    if (result.more) Text("First page only · More tools reported by server.", style = MaterialTheme.typography.bodySmall)
                }
                items(result.names, key = { it }) { name ->
                        Text(name, style = MaterialTheme.typography.bodyLarge)
                        Text("Not authorized · Metadata only", style = MaterialTheme.typography.labelSmall)
                        HorizontalDivider()
                }
            }
            item { Text("Server output is untrusted. No credentials, conversations, project instructions or tool arguments are sent.", style = MaterialTheme.typography.bodySmall) }
        }
        if (review) AlertDialog(onDismissRequest = { review = false },
            title = { Text("Request MCP tool inventory?") },
            text = { Text("Send tools/list to ${definition?.endpoint} for this workspace. The server receives a network request and generic client identity. No tool is executed, no API key is sent, and this does not grant access.") },
            confirmButton = { TextButton(enabled = foreground, onClick = { discover() }) { Text("Discover tools") } },
            dismissButton = { TextButton(onClick = { review = false }) { Text("Cancel") } })
    }
}
