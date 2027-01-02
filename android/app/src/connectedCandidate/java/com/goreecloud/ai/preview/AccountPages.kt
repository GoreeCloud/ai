package com.goreecloud.ai.preview

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** Where the person is while adding an account, or changing the one in use. */
internal enum class AccountStep { WHERE, ALONE, SIGN_IN, NEW, CHANGE, MOVE }

internal val accountColors = listOf(0x1B7353 to "Green", 0x3F4FA8 to "Blue", 0xB5541C to "Orange", 0x8B3A86 to "Purple", 0xA62B45 to "Red", 0x0F6B8A to "Teal")

/** The account's letter on its color. On a painted field it has a white ring, and the app's own green turns around so that it can be seen there. */
@Composable
internal fun Face(letter: String, color: Int, size: Dp, ring: Boolean = false, modifier: Modifier = Modifier) {
    val turned = ring && color and 0xffffff == 0x0E5C40
    val own = Color(color or 0xff000000.toInt())
    Box(modifier.size(size).background(if (turned) Color.White else own, CircleShape).then(if (ring && !turned) Modifier.border(2.dp, Color.White, CircleShape) else Modifier).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        // The letter belongs to the circle, so it does not grow with the text beside it.
        val fixed = androidx.compose.ui.platform.LocalDensity.current.run { (size * .46f).toSp() }
        Text(letter, fontSize = fixed, lineHeight = fixed, fontWeight = FontWeight.Bold, color = if (turned) own else Color.White)
    }
}

/** Says who is here now. On Home and in the sidebar it opens the list of accounts. */
@Composable
internal fun ConnectedChatActivity.AccountButton() {
    val now = Accounts.list(this).find(account)
    Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button) { openAccounts() }.semantics { contentDescription = "Accounts. You are in ${now.name}" }.testTag("account-button"), contentAlignment = Alignment.Center) {
        Face(now.letter(), now.color, 34.dp, ring = true)
    }
}

@Composable
internal fun ConnectedChatActivity.AccountHead() {
    val now = Accounts.list(this).find(account)
    Row(Modifier.fillMaxWidth().padding(start = 6.dp).clip(CircleShape).clickable(role = Role.Button, onClickLabel = "Change the account") { menuOpen = false; openAccounts() }.testTag("menu-account")
        .heightIn(min = 56.dp).padding(start = 8.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Face(now.letter(), now.color, 36.dp)
        // The close button stands beside it. A name of several words takes a second line. One long word gets smaller and is never cut in two.
        Text(now.name, autoSize = TextAutoSize.StepBased(12.sp, 17.sp, 0.5.sp), lineHeight = 21.sp, fontWeight = FontWeight.Bold, color = palette.text, maxLines = if (now.name.trim().any { it.isWhitespace() }) 2 else 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 9.dp, end = 5.dp).testTag("menu-account-name"))
        Glyph(R.drawable.gcai_glyph_switch, palette.glass.soft, size = 16)
    }
}

/** What the line under an account says, and whether it is a warning. */
internal fun ConnectedChatActivity.accountLine(one: AccountList.Account): Pair<String, Boolean> {
    if (Accounts.screens[one.id]?.writes() == true) return "Writing an answer" to false
    if (one.home == AccountList.Home.SERVER) return if (Sessions.locked(AccountSpace.of(this, one.id))) "Signed out" to true else keptLine(Keeping.of(AccountSpace.of(this, one.id)))
    val days = OwnAi.kept(AccountSpace.of(this, one.id)).getLong("backup_at", 0L).let { if (it == 0L) null else maxOf(0L, (System.currentTimeMillis() - it) / 86_400_000L) }
    return when {
        days == null -> "Only on this phone, no backup yet" to true
        days >= 7 -> "Only on this phone, no backup for $days days" to true
        days == 0L -> "Only on this phone, backed up today" to false
        else -> "Only on this phone, backed up " + (if (days == 1L) "yesterday" else "$days days ago") to false
    }
}

private fun ago(at: Long): String = maxOf(0L, System.currentTimeMillis() - at).let { when {
    it < 60_000 -> "just now"
    it < 3_600_000 -> (it / 60_000).let { n -> if (n == 1L) "a minute ago" else "$n minutes ago" }
    it < 86_400_000 -> (it / 3_600_000).let { n -> if (n == 1L) "an hour ago" else "$n hours ago" }
    else -> (it / 86_400_000).let { n -> if (n == 1L) "yesterday" else "$n days ago" }
} }

/** How an account and the person's server stand, and whether it is a warning. */
internal fun keptLine(told: Keeping.Told): Pair<String, Boolean> = when {
    told.works && told.savedAt == 0L -> "Saving to your server" to false
    told.trouble == AccountSync.Result.FULL -> "Your server has no more room for it" to true
    told.trouble == AccountSync.Result.NOT_ALLOWED -> "Your server does not let you save" to true
    told.trouble == AccountSync.Result.ASK_FIRST -> "Most of it is missing on this phone" to true
    told.trouble != null -> (if (told.waits > 0) "No connection, ${told.waits} not saved yet" else "No connection to your server") to (told.waits > 0)
    told.savedAt == 0L -> "On your server" to false
    else -> "Saved on your server ${ago(told.savedAt)}" to false
}

@Composable
internal fun ConnectedChatActivity.AccountsSheet() {
    if (!accountsOpen) return
    val p = palette
    val list = Accounts.list(this)
    Sheet("accounts-sheet", { accountsOpen = false }) {
        SheetTitle("Accounts")
        Column(Modifier.selectableGroup()) {
            list.all.forEach { one ->
                val (said, warn) = accountLine(one)
                Row(Modifier.fillMaxWidth().clickable(role = Role.RadioButton) { accountsOpen = false; if (one.id != account) changeAccount(one.id) }.semantics { selected = one.id == account }.testTag("account-row")
                    .heightIn(min = 68.dp).padding(horizontal = 24.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Face(one.letter(), one.color, 44.dp)
                    Column(Modifier.weight(1f).padding(horizontal = 18.dp)) {
                        Text(one.name, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, color = p.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(said, fontSize = 15.sp, lineHeight = 21.sp, color = if (warn) p.danger else p.soft)
                    }
                    if (one.id == account) Box(Modifier.size(26.dp).background(p.action, CircleShape), contentAlignment = Alignment.Center) { Glyph(R.drawable.gcai_glyph_check, p.onAction, size = 16) }
                }
                HorizontalDivider(color = p.line)
            }
        }
        // An account that waits for its person can only be opened, removed or left.
        if (!locked) { SheetLine("Add an account", R.drawable.gcai_glyph_plus, "account-add") { accountsOpen = false; addAccount() }; HorizontalDivider(color = p.line) }
        if (!locked) SheetLine("Manage ${list.find(account).name}", R.drawable.gcai_glyph_settings, "account-manage") { accountsOpen = false; go(ConnectedChatActivity.Page.ACCOUNT) }
        Said("Nothing is mixed between accounts. Work goes on after you switch.", Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun SheetLine(text: String, icon: Int, tag: String, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).testTag(tag).heightIn(min = 64.dp).padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(44.dp), contentAlignment = Alignment.Center) { Glyph(icon, palette.action, size = 26) }
        Text(text, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium, color = palette.text, modifier = Modifier.padding(start = 18.dp))
    }

@Composable
private fun Said(text: String, modifier: Modifier = Modifier) = Text(text, fontSize = 15.sp, lineHeight = 22.sp, color = palette.soft, modifier = modifier.padding(horizontal = 24.dp))

/** Right after changing: which account this is, and the way back. */
@Composable
internal fun ConnectedChatActivity.Arrived() {
    val from = cameFrom ?: return
    val now = Accounts.list(this).find(account)
    val back = Accounts.list(this).all.any { it.id == from }
    LaunchedEffect(from) { delay(8_000); cameFrom = null }
    Row(Modifier.fillMaxWidth().then(pageSides).padding(start = 16.dp, end = 16.dp, bottom = 12.dp).background(Pine, androidx.compose.foundation.shape.RoundedCornerShape(30.dp)).semantics { liveRegion = LiveRegionMode.Polite }
        .testTag("account-arrived").heightIn(min = 60.dp).padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Face(now.letter(), now.color, 38.dp)
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text("You are in ${now.name}", fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(if (startsEmpty && now.home == AccountList.Home.SERVER) "Your things come from your server now" else if (startsEmpty) "It starts empty" else "Everything is where you left it", fontSize = 15.sp, lineHeight = 21.sp, color = OnRail)
        }
        if (back) TextButton({ changeAccount(from) }, Modifier.heightIn(min = 48.dp).testTag("account-back")) { Text("Go back", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Lime) }
    }
}

// ---------------------------------------------------------------- Adding and changing

/** A page of its own with the app's green on top. Very large text scrolls as a whole. */
@Composable
internal fun AccountFrame(title: String?, back: () -> Unit, tag: String, top: @Composable ColumnScope.() -> Unit = {}, foot: (@Composable ColumnScope.() -> Unit)? = null, body: @Composable ColumnScope.() -> Unit) {
    val p = palette
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().background(p.canvas).imePadding().testTag(tag)) {
        // This strip stays when the page is scrolled. The clock is light and needs the field behind it, and Back is always there.
        Row(Modifier.fillMaxWidth().background(p.field).statusBarsPadding().then(pageSides)) {
            GlyphButton(R.drawable.gcai_glyph_back, "Back", "$tag-back", Modifier.padding(start = 12.dp, top = 4.dp), tint = p.onField, size = 24, onClick = back)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Column(Modifier.fillMaxWidth().background(p.field).then(pageSides).padding(bottom = 22.dp)) {
                if (title != null) Text(title, style = titleLine(30), color = p.onField, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp).semantics { heading() })
                top()
            }
            Column(Modifier.fillMaxWidth().then(pageSides), content = body)
            if (foot == null) Spacer(Modifier.navigationBarsPadding().height(16.dp))
        }
        if (foot != null) Column(Modifier.fillMaxWidth().then(pageSides).navigationBarsPadding().padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 12.dp), content = foot)
    }
}

@Composable
internal fun Quiet(text: String, tag: String, color: Color = palette.text, enabled: Boolean = true, onClick: () -> Unit) =
    TextButton(onClick, Modifier.fillMaxWidth().padding(top = 4.dp).heightIn(min = 48.dp).testTag(tag), enabled) { Text(text, fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.Medium, color = if (enabled) color else palette.soft) }

@Composable
internal fun ConnectedChatActivity.AccountFlow() {
    when (accountStep) {
        AccountStep.WHERE -> Where()
        AccountStep.ALONE -> Alone()
        AccountStep.SIGN_IN -> {
            LaunchedEffect(SigningIn.got, SigningIn.changes) {
                if (SigningIn.got != null) accountStep = AccountStep.NEW
                else if (movesHome && SignInStore(applicationContext).signedIn()) { movesHome = false; moveToServer() }
            }
            SignInPage(false)
        }
        AccountStep.MOVE -> MovePage()
        AccountStep.NEW -> Details(null)
        AccountStep.CHANGE -> Details(Accounts.list(this).find(account))
        null -> { }
    }
}

@Composable
private fun ConnectedChatActivity.Where() {
    var server by remember { mutableStateOf(true) }
    AccountFrame("Where should your account live?", { accountStep = null }, "account-where", foot = {
        GuideButton("Continue", "account-where-next") { accountStep = if (server) AccountStep.SIGN_IN else AccountStep.ALONE }
    }) {
        Column(Modifier.selectableGroup()) {
            Pick("On your GoreeCloud server", "Safe if this phone is lost, and the same on all your devices. This is the usual choice.", server, "account-server") { server = true }
            HorizontalDivider(color = palette.line)
            Pick("Only on this phone", "If the phone is lost, broken or reset, everything is gone.", !server, "account-phone") { server = false }
            HorizontalDivider(color = palette.line)
        }
        Said("To run your agents, the server has to read your chats. Whoever runs that server could read them too. Private chats are never saved there.", Modifier.padding(top = 16.dp))
    }
}

@Composable
private fun ConnectedChatActivity.Alone() {
    val p = palette
    var sure by remember { mutableStateOf(false) }
    AccountFrame("Only you can keep this safe", { accountStep = AccountStep.WHERE }, "account-alone", foot = {
        GuideButton("Use a server instead", "account-use-server") { accountStep = AccountStep.WHERE }
        Quiet("Keep it on this phone", "account-alone-next", enabled = sure) { accountStep = AccountStep.NEW }
    }) {
        Fact(R.drawable.gcai_glyph_phone, "No second copy", "A lost, broken or reset phone takes your chats, projects and tasks with it")
        Fact(R.drawable.gcai_glyph_download, "Backups are your job", "The app reminds you, but you have to save the file somewhere else")
        Fact(R.drawable.gcai_glyph_clock, "Tasks need this phone", "They wait while it is off")
        Row(Modifier.fillMaxWidth().toggleable(sure, role = Role.Checkbox) { sure = it }.testTag("account-sure").heightIn(min = 68.dp).padding(horizontal = 24.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(sure, null, Modifier.size(26.dp))
            Text("I understand that nobody can bring it back", fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium, color = p.text, modifier = Modifier.padding(start = 18.dp))
        }
    }
}

@Composable
internal fun Fact(icon: Int, title: String, detail: String, end: @Composable () -> Unit = {}) = FactRow(Modifier, icon, title, detail, end = end)

@Composable
internal fun FactRow(modifier: Modifier, icon: Int, title: String, detail: String, color: Color = palette.text, end: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().then(modifier).heightIn(min = 68.dp).padding(horizontal = 24.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, if (color == palette.text) palette.action else color, size = 26)
        Column(Modifier.weight(1f).padding(horizontal = 18.dp)) {
            Text(title, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, color = color)
            if (detail.isNotEmpty()) Text(detail, fontSize = 15.sp, lineHeight = 21.sp, color = palette.soft)
        }
        end()
    }
    HorizontalDivider(color = palette.line)
}

/** The name and color of a new account and what it starts with, or of the one in use. */
@Composable
private fun ConnectedChatActivity.Details(old: AccountList.Account?) {
    val p = palette
    val list = Accounts.list(this)
    val here = list.find(account)
    // Somebody who signed in has a name already. It can still be changed.
    val signed = remember { if (old == null) SigningIn.got else null }
    var name by remember { mutableStateOf(old?.name ?: signed?.pass?.name.orEmpty()) }
    var color by remember { mutableIntStateOf((old?.color ?: accountColors.map { it.first }.firstOrNull { one -> list.all.none { it.color and 0xffffff == one } } ?: accountColors[1].first) and 0xffffff) }
    var settings by remember { mutableStateOf(true) }
    var connections by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val named = name.isNotBlank()
    AccountFrame(null, { if (signed != null) SigningIn.cancel(); accountStep = if (old != null) null else if (signed != null) AccountStep.SIGN_IN else AccountStep.ALONE }, "account-details", top = {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Face(if (named) AccountList.Account(AccountSpace.FIRST, name, color, AccountList.Home.PHONE).letter() else "", color, 68.dp, ring = true)
            BasicTextField(name, { if (it.length <= AccountList.NAME) { name = it; problem = null } }, singleLine = true, cursorBrush = SolidColor(p.onField), textStyle = titleLine(28).copy(color = p.onField),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Words),
                modifier = Modifier.weight(1f).padding(start = 18.dp).semantics { contentDescription = "Name of the account" }.testTag("account-name"), decorationBox = { field ->
                    Column { Box { if (name.isEmpty()) Text("Name", style = titleLine(28), color = p.onFieldSoft); field() }; HorizontalDivider(Modifier.padding(top = 6.dp), 2.dp, p.onFieldSoft) }
                })
        }
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp).selectableGroup(), horizontalArrangement = Arrangement.SpaceBetween) {
            accountColors.forEach { (one, said) ->
                Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.RadioButton) { color = one }.semantics { selected = one == color; contentDescription = said }.testTag("account-color-$said"), contentAlignment = Alignment.Center) {
                    if (one == color) Box(Modifier.size(44.dp).border(2.dp, p.onField, CircleShape))
                    Box(Modifier.size(32.dp).background(Color(one or 0xff000000.toInt()), CircleShape).border(1.dp, p.onFieldSoft, CircleShape))
                }
            }
        }
    }, foot = {
        GuideButton(if (old != null) "Save" else if (named) "Add ${name.trim()}" else "Add the account", "account-save", enabled = named && !accountWork) {
            problem = if (old != null) saveAccount(name, color) else makeAccount(name, color, settings, connections, signed)
        }
    }) {
        problem?.let { Notice(it, Modifier.padding(horizontal = 24.dp, vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag("account-problem")) }
        if (old == null) {
            Text("Start with", fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.Bold, color = p.text, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp).semantics { heading() })
            Column(Modifier.selectableGroup()) {
                Pick("The settings from ${here.name}", "How it looks, how messages are routed, and the daily limit", settings, "account-same") { settings = true }
                Pick("New settings", "As if the app was just installed", !settings, "account-new") { settings = false }
            }
            HorizontalDivider(color = p.line)
            if (ai?.state?.saved.isNullOrEmpty().not()) {
                Row(Modifier.fillMaxWidth().toggleable(connections, role = Role.Switch) { connections = it }.testTag("account-connections").heightIn(min = 68.dp).padding(horizontal = 24.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 18.dp)) {
                        Text("Copy the connections too", fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, color = p.text)
                        Text(connected() + ". Each account counts its own spending.", fontSize = 15.sp, lineHeight = 21.sp, color = p.soft)
                    }
                    Switch(connections, null)
                }
                HorizontalDivider(color = p.line)
            }
            Said("Chats and projects are never copied. Tool servers are not either.", Modifier.padding(vertical = 14.dp))
        }
    }
}

private fun ConnectedChatActivity.connected() = ai?.state?.saved.orEmpty().let { saved ->
    listOfNotNull("OpenRouter key".takeIf { com.goreecloud.ui.material3.GoreeAiProvider.OpenRouter in saved }, "your server".takeIf { com.goreecloud.ui.material3.GoreeAiProvider.GoreeCloudAi in saved })
        .joinToString(" and ").replaceFirstChar { it.uppercase() }.ifEmpty { "None" }
}

// ---------------------------------------------------------------- One account

@Composable
internal fun ConnectedChatActivity.AccountPage(back: () -> Unit) {
    val p = palette
    val now = Accounts.list(this).find(account)
    var removing by remember { mutableStateOf(false) }
    val (said, warn) = accountLine(now)
    AccountFrame(null, back, "account-page", top = {
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Change name and color") { accountStep = AccountStep.CHANGE }.testTag("account-change").padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Face(now.letter(), now.color, 68.dp, ring = true)
            Column(Modifier.weight(1f).padding(horizontal = 18.dp)) {
                Text(now.name, style = titleLine(30), color = p.onField, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
                Text(if (warn && now.home == AccountList.Home.PHONE) "Only on this phone" else said, fontSize = 15.sp, lineHeight = 21.sp, color = p.onFieldSoft)
            }
            Glyph(R.drawable.gcai_glyph_edit, p.onField, size = 24)
        }
    }) {
        failure?.let { Notice(it, Modifier.padding(horizontal = 24.dp, vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }) }
        val kept = now.home == AccountList.Home.SERVER
        val told = Keeping.of(applicationContext)
        fun some(count: Int, one: String) = "$count $one" + if (count == 1) "" else "s"
        if (kept) {
            if (told.trouble == AccountSync.Result.ASK_FIRST) Notice("Most of this account is missing on this phone. Nothing was deleted on your server.", Modifier.padding(horizontal = 24.dp, vertical = 12.dp).clickable(role = Role.Button) { askingGone = true }.testTag("account-gone"))
            if (told.tooLarge > 0) Notice("${some(told.tooLarge, "thing")} ${if (told.tooLarge == 1) "is" else "are"} too large for your server and ${if (told.tooLarge == 1) "stays" else "stay"} only on this phone.", Modifier.padding(horizontal = 24.dp, vertical = 12.dp))
            FactRow(Modifier.testTag("account-kept"), R.drawable.gcai_glyph_server, "Kept on your server", "${some(chats.size, "chat")}, ${some(projects.orEmpty().size, "project")}, ${some(tasks.orEmpty().size, "task")}, your files, prompts, tools and settings. The keys of your connections stay on this phone")
        } else {
        Text("Kept in this account", fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.Bold, color = p.text, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 4.dp).semantics { heading() })
        listOf("Chats" to "${chats.size}", "Projects" to "${projects.orEmpty().size}", "Scheduled tasks" to "${tasks.orEmpty().size}", "Connections" to connected()).forEach { (what, much) ->
            Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { }.padding(horizontal = 24.dp, vertical = 8.dp)) {
                Text(what, fontSize = 17.sp, lineHeight = 23.sp, color = p.text, modifier = Modifier.weight(1f))
                Text(much, fontSize = 17.sp, lineHeight = 23.sp, color = p.soft, textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.padding(start = 16.dp))
            }
        }
        HorizontalDivider(Modifier.padding(top = 8.dp), color = p.line)
        FactRow(Modifier.clickable(role = Role.Button) { movesHome = true; accountStep = AccountStep.SIGN_IN }.testTag("account-move"), R.drawable.gcai_glyph_server, "Keep it on your server", "Safe if this phone is lost, and the same on all your devices") { Glyph(R.drawable.gcai_glyph_chevron, p.soft, size = 18) }
        }
        FactRow(Modifier.clickable(role = Role.Button) { offerBackup() }.testTag("account-backup"), R.drawable.gcai_glyph_download, "Save a copy yourself", if (warn && !kept) said.removePrefix("Only on this phone, ").replaceFirstChar { it.uppercase() } + ". Only ${now.name} goes into the file" else "Only ${now.name} goes into the file") {
            Glyph(R.drawable.gcai_glyph_chevron, p.soft, size = 18) }
        if (now.home == AccountList.Home.SERVER) FactRow(Modifier.clickable(role = Role.Button) { signOut() }.testTag("account-sign-out"), R.drawable.gcai_glyph_locked, "Sign out on this phone", "Everything stays on your server")
        if (now.id != AccountSpace.FIRST) FactRow(Modifier.clickable(role = Role.Button) { removing = true }.testTag("account-remove"), R.drawable.gcai_glyph_trash, "Remove this account", "", p.danger)
        else Said("This is the first account on this phone, so it stays. You can rename it.", Modifier.padding(vertical = 14.dp))
    }
    if (removing) Sheet("account-remove-sheet", { removing = false }) {
        SheetTitle("Remove ${now.name}?")
        fun some(count: Int, one: String) = "$count $one" + if (count == 1) "" else "s"
        if (now.home == AccountList.Home.SERVER) Text("The copy on this phone is deleted. What is on your server stays there." + Keeping.of(applicationContext).waits.let { if (it > 0) " ${some(it, "change")} ${if (it == 1) "is" else "are"} not saved there yet and would be lost." else "" },
            fontSize = 17.sp, lineHeight = 25.sp, color = p.soft, modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 18.dp))
        else Text("Its ${some(chats.size, "chat")}, ${some(projects.orEmpty().size, "project")}, ${some(tasks.orEmpty().size, "task")}, files and connections are deleted from this phone. That cannot be undone. Your other accounts stay as they are.",
            fontSize = 17.sp, lineHeight = 25.sp, color = p.soft, modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 18.dp))
        Column(Modifier.padding(horizontal = 24.dp)) {
            GuideButton("Back it up first", "account-backup-first") { removing = false; offerBackup() }
            Quiet("Remove without a backup", "account-remove-now", p.danger) { removing = false; removeAccount() }
            Quiet("Keep it", "account-keep") { removing = false }
        }
    }
}

// ---------------------------------------------------------------- Moving to the server

/** Everything of this account on its way to the person's server. The app can be used meanwhile. */
@Composable
private fun ConnectedChatActivity.MovePage() {
    val p = palette
    val now = Accounts.list(this).find(account)
    val told = Keeping.of(applicationContext)
    val all = told.parts.sumOf { it.all }
    val done = told.parts.sumOf { it.done }
    val checked = told.differs != null
    val ready = told.differs == 0
    AccountFrame(if (ready) "${now.name} is on your server" else "Moving ${now.name} to your server", { accountStep = null }, "account-moving", top = {
        LinearProgressIndicator({ if (all == 0) 0f else done.toFloat() / all }, Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 16.dp).height(6.dp).clearAndSetSemantics { }, color = p.fieldAccent, trackColor = p.watermark, gapSize = 0.dp, drawStopIndicator = { })
    }, foot = {
        if (ready) GuideButton("Open ${now.name}", "account-moved") { accountStep = null }
        else if (told.trouble != null) GuideButton("Try again", "account-move-again") { Keeping.move(applicationContext) }
        if (!ready) Quiet("Continue in the background", "account-move-behind") { accountStep = null }
    }) {
        listOf(Triple(Keeping.What.CHATS, "Chats", R.drawable.gcai_glyph_chats), Triple(Keeping.What.PROJECTS, "Projects", R.drawable.gcai_glyph_folder), Triple(Keeping.What.FILES, "Files and pictures", R.drawable.gcai_glyph_pages),
            Triple(Keeping.What.REST, "Documents, tasks, tools and settings", R.drawable.gcai_glyph_settings)).forEach { (what, name, icon) ->
            val part = told.parts.firstOrNull { it.what == what }
            FactRow(Modifier.testTag("move-${what.name.lowercase()}"), icon, name, when {
                part == null -> "Next"
                part.all == 0 -> "Nothing here"
                part.done < part.all -> "${part.done} of ${part.all}"
                ready -> "${part.all} of ${part.all}, checked"
                else -> "${part.all} of ${part.all}"
            })
        }
        Said(when {
            ready -> "Everything on your server was compared with this phone, and it is the same. From now on, both stay the same by themselves."
            checked -> "Not everything on your server is the same yet. The copy on this phone stays, and the app goes on by itself."
            told.trouble == AccountSync.Result.FULL -> "Your server has no more room for this account. What is not there yet stays on this phone."
            told.trouble == AccountSync.Result.NOT_ALLOWED -> "You may not save on this server yet. Ask the person who runs it. Everything is still on this phone."
            told.trouble != null -> "Your server does not answer. Everything is still on this phone, and the app goes on as soon as it is back."
            else -> "You can keep using the app. The copy on this phone stays also after every part on the server was compared with it."
        }, Modifier.padding(top = 16.dp).semantics { liveRegion = LiveRegionMode.Polite })
    }
}

/** Much is suddenly missing here. Whether that was meant is for the person to say. */
@Composable
internal fun ConnectedChatActivity.GoneSheet() {
    if (!askingGone) return
    Sheet("account-gone-sheet", { askingGone = false }) {
        SheetTitle("Delete it on your server too?")
        Text("Most of this account is missing on this phone. If you deleted it here, it can be deleted on your server too. If you did not, get it back.",
            fontSize = 17.sp, lineHeight = 25.sp, color = palette.soft, modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 18.dp))
        Column(Modifier.padding(horizontal = 24.dp)) {
            GuideButton("Get it back", "account-get-back") { askingGone = false; Keeping.getBack(applicationContext) }
            Quiet("Delete it there too", "account-gone-too", palette.danger) { askingGone = false; Keeping.now(applicationContext, sure = true) }
        }
    }
}
