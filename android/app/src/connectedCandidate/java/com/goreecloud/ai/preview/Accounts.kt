package com.goreecloud.ai.preview

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.security.SecureRandom

/**
 * Who uses the app now, and who else is on this phone. Only names, colors and the choice are kept here. Everything an
 * account has is in its own [AccountSpace], which the screens, scheduled tasks, notifications and widgets are given.
 */
internal object Accounts {
    const val ACCOUNT = "account"
    private const val STORE = "gcai.accounts"
    private const val LIST = "list"
    private val lock = Any()
    private var unreadable = false
    private var known by mutableStateOf<AccountList?>(null)
    /** Up to two at a time: the screen that is seen, and one that is still writing an answer behind it. Main thread only. */
    val screens = HashMap<String, ConnectedChatActivity>()

    private fun store(context: Context) = AccountSpace.app(context).getSharedPreferences(STORE, Context.MODE_PRIVATE)

    /** A list that cannot be read is never replaced by an empty one: the first account opens, and nothing can be added or removed. */
    fun list(context: Context): AccountList = known ?: synchronized(lock) {
        known ?: (try { AccountList.read(store(context).getString(LIST, null)) } catch (_: RuntimeException) { unreadable = true; AccountList.first() }).also { known = it }
    }

    /** Saved before it counts, so a phone that loses power never comes back to a list that was only shown. */
    fun change(context: Context, edit: (AccountList) -> AccountList): AccountList = synchronized(lock) {
        val now = list(context)
        if (unreadable) throw IllegalStateException("The list of accounts cannot be read on this phone, so it is left as it is")
        val next = edit(now)
        if (!store(context).edit().putString(LIST, next.write()).commit()) throw IllegalStateException("This phone could not save the change")
        next.also { known = it }
    }

    /** The place of the account in use. */
    fun now(context: Context): Context = AccountSpace.of(context, list(context).open)
    fun every(context: Context): List<Context> = list(context).all.map { AccountSpace.of(context, it.id) }
    /** Those that may work by themselves. An account that waits for its person to sign in does nothing. */
    fun open(context: Context): List<Context> = every(context).filterNot { Sessions.locked(it) }

    /** How the app works and looks. Never what was said, spent or connected. */
    private val SETTINGS = setOf("asked_notify", "finish_away", "free_keeps_data", "glass", "image_quality", "image_shape", "interactive_answers", "link_previews", "project_pin_limit", "router_day_limit",
        "router_level", "router_mode", "save_chats", "talk_captions")
    /** Belongs to the connections, so it comes along only with them. */
    private val CONNECTED = setOf("pick_for_me", "server_model", "server_models", "server_pace")

    fun copy(from: Context, to: Context, settings: Boolean, connections: Boolean) {
        val all = OwnAi.kept(from).all
        val into = OwnAi.kept(to).edit()
        all.filterKeys { settings && it in SETTINGS || connections && it in CONNECTED || it == "asked_notify" }.forEach { (key, value) ->
            when (value) {
                is Boolean -> into.putBoolean(key, value); is Int -> into.putInt(key, value); is Long -> into.putLong(key, value)
                is Float -> into.putFloat(key, value); is String -> into.putString(key, value)
            }
        }
        // The guide is for somebody who starts anew.
        if (settings || connections) into.putBoolean("welcomed", true)
        if (!into.commit()) throw IllegalStateException("This phone could not save the settings of the account")
    }

    fun newId(): String = ByteArray(8).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

    /** What was deleted is deleted for good, so the list forgets the account only after its data is gone. */
    fun remove(context: Context, id: String) {
        // What is being saved to a server stops first, or it would write into what was just deleted.
        Keeping.stopped(id) { AccountSpace.remove(context, id); change(context) { it.without(id) } }
        OwnAi.forget(id)
        Sessions.forget(id)
        MadeFiles.forget(context, Long.MAX_VALUE)
        android.os.Handler(android.os.Looper.getMainLooper()).post { Keeping.forget(id) }
    }
}
