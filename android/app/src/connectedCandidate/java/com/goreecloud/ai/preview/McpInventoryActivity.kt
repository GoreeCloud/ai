package com.goreecloud.ai.preview

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.maxLengthReject
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.unit.dp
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
    private var token by mutableStateOf(TextFieldState())
    private var useBearer by mutableStateOf(false)
    private fun clearCredential() {
        token = TextFieldState()
        useBearer = false
    }
    private fun dismissReview() {
        review = false
        clearCredential()
    }
    private var status by mutableStateOf("")
    private val scope get() = intent.getLongExtra("scope", -1)
    private val revision get() = intent.getLongExtra("revision", -1)
    private val definitionId get() = intent.getLongExtra("definition", -1)

    private val place by lazy { AccountSpace.of(this, intent.getStringExtra(Accounts.ACCOUNT).orEmpty()) }

    private fun readDefinition(): McpDefinitionStore.Definition {
        WorkspaceStore(place).use { projects ->
            McpDefinitionStore(place, projects).use { store ->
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
        // An access token can be typed on this whole page.
        secret = Screens.shared.protectSecret()
        try {
            definition = readDefinition()
            scopeName = if (scope == McpDefinitionStore.PERSONAL) "Personal workspace"
                else WorkspaceStore(place).use { it.read(scope).name }
        } catch (_: Exception) { status = "Definition changed or unavailable. Return and reload." }
        setContent {
            val dark = isSystemInDarkTheme()
            SideEffect {
                val transparent = android.graphics.Color.TRANSPARENT
                val bars = if (dark) SystemBarStyle.dark(transparent) else SystemBarStyle.light(transparent, transparent)
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
            }
            ChatTheme(dark) {
                Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }, color = MaterialTheme.colorScheme.background) {
                    Inventory()
                }
            }
        }
    }

    override fun onStart() { super.onStart(); foreground = true }
    override fun onStop() {
        foreground = false
        dismissReview()
        cancel()
        inventory = null
        super.onStop()
    }
    private var secret: AutoCloseable? = null
    override fun onDestroy() {
        secret?.close()
        dismissReview()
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
        var admission: McpInventoryAuthorization? = null
        try {
            val current = readDefinition()
            require(current.endpoint == approved.endpoint && current.label == approved.label)
            val entered = token.text
            val owned = if (useBearer) CharArray(entered.length) { entered[it] } else null
            admission = McpInventoryAuthorization(scope, revision, definitionId, current.endpoint, owned)
            clearCredential()
            val call = McpInventoryCall(current.endpoint, scope, revision, definitionId, admission)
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
            admission?.close()
            clearCredential()
            cancel()
            status = "Definition changed, token format rejected, or request could not start. Return and reload."
        }
    }

    @Composable private fun Inventory() {
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        LazyColumn(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 16.dp),
            contentPadding = PaddingValues(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { finish() }) { Text("Back") }
                Text("MCP tool discovery", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            }
            }
            item { Text(scopeName, style = MaterialTheme.typography.labelMedium) }
            val server = definition
            if (server != null) {
                item {
                    Text(server.label, style = MaterialTheme.typography.titleMedium)
                    Text(server.endpoint, style = MaterialTheme.typography.bodySmall)
                    Text("Development candidate · JSON inventory only · MCP 2026-07-28",
                        style = MaterialTheme.typography.bodySmall)
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = useBearer, enabled = foreground && !loading,
                            onCheckedChange = { checked ->
                                if (!checked) clearCredential() else useBearer = true
                            }, modifier = Modifier.testTag("mcp-use-bearer"))
                        Text("Use a server-specific bearer access token")
                    }
                }
                if (useBearer) {
                    item {
                        OutlinedSecureTextField(state = token, label = { Text("MCP access token") },
                            enabled = !loading, textObfuscationMode = TextObfuscationMode.Hidden,
                            inputTransformation = InputTransformation.maxLengthReject(McpInventoryAuthorization.MAX_TOKEN),
                            modifier = Modifier.fillMaxWidth().testTag("mcp-access-token"))
                    }
                    item { Text("Use only a short-lived token issued for this exact MCP server. Never enter an OpenRouter key or another service's token. It is not saved or reused.",
                        style = MaterialTheme.typography.bodySmall) }
                }
                item {
                    if (loading) TextButton(onClick = { cancel(); status = "Discovery stopped locally." }) { Text("Stop") }
                    else Button(enabled = foreground && (!useBearer || token.text.isNotEmpty()), onClick = {
                        focus.clearFocus(); keyboard?.hide(); review = true
                    }, modifier = Modifier.testTag("mcp-review-discovery")) { Text("Review discovery") }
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
            item { Text("Server output is untrusted. Only the explicitly reviewed optional server token is sent. No conversations, project instructions or tool arguments are sent.", style = MaterialTheme.typography.bodySmall) }
        }
        if (review) AlertDialog(onDismissRequest = { dismissReview() },
            title = { Text("Request MCP tool inventory?") },
            text = {
                Text("Send tools/list to ${definition?.endpoint} for this workspace. " +
                    (if (useBearer) "The entered bearer token will be sent once to this endpoint. You confirm it was issued for this exact resource. "
                    else "No credential will be sent. ") +
                    "The server receives a network request and generic client identity. No tool is executed and this does not grant access.")
            },
            confirmButton = { TextButton(enabled = foreground && (!useBearer || token.text.isNotEmpty()),
                onClick = { discover() }) { Text("Discover tools") } },
            dismissButton = { TextButton(onClick = { dismissReview() }) { Text("Cancel") } })
    }
}
