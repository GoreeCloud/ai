package com.goreecloud.ai.preview

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import com.goreecloud.ui.material3.GoreeAiProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Adding, copying to and removing accounts with the app's own parts. Every key is made up. Refuses any other target. */
class AccountsTest {
    private val app: Context = InstrumentationRegistry.getInstrumentation().targetContext.also {
        assertEquals("disposable-connected-chats", InstrumentationRegistry.getArguments().getString("gcConnectedFixture")); assertTrue(it.packageName.endsWith(".connected")) }
    private val one = "00000000000000c1"
    private val two = "00000000000000c2"
    private fun place(id: String) = AccountSpace.of(app, id)

    @Before fun add() = listOf(one, two).forEach { id -> Accounts.change(app) { it.add(AccountList.Account(id, "Test $id", 0x3F4FA8, AccountList.Home.PHONE)) } }
    @After fun remove() = Accounts.list(app).all.filter { it.id == one || it.id == two }.forEach { Accounts.remove(app, it.id) }

    @Test fun aNewAccountTakesSettingsButNeverWhatHappened() {
        OwnAi.kept(place(one)).edit().putInt("router_day_limit", 300).putString("router_mode", "FREE").putBoolean("pick_for_me", true).putString("server_model", "m")
            .putLong("router_spent", 5L).putString("project_pins", "1").putLong("backup_at", 9L).commit()
        Accounts.copy(place(one), place(two), settings = true, connections = false)
        assertEquals(setOf("router_day_limit", "router_mode", "welcomed"), OwnAi.kept(place(two)).all.keys)
        Accounts.copy(place(one), place(two), settings = false, connections = true)
        assertEquals(setOf("router_day_limit", "router_mode", "welcomed", "pick_for_me", "server_model"), OwnAi.kept(place(two)).all.keys)
    }

    @Test fun connectionsAreApartAndCopiedOnlyWhenAsked() = runBlocking {
        val first = OwnAi.open(place(one))
        assertSame(first, OwnAi.open(place(one)))
        assertTrue(first.saveOpenRouter("made-up-key-one"))
        val second = OwnAi.open(place(two))
        assertNotSame(first, second)
        assertTrue(second.state.saved.isEmpty())
        assertTrue(first.copyTo(second))
        assertEquals("made-up-key-one", second.access()!!.secret)
        // One is chosen for each message, the other is not.
        OwnAi.pick(first, true)
        assertFalse(OwnAi.picking(second))
        assertTrue(second.remove(GoreeAiProvider.OpenRouter))
        assertEquals("made-up-key-one", first.access()!!.secret)
        Accounts.remove(app, one)
        assertTrue(OwnAi.open(place(one)).state.saved.isEmpty())
        OwnAi.forget(one)
        assertTrue(Accounts.list(app).all.none { it.id == one })
        assertEquals("The one in use stays in use", AccountSpace.FIRST, Accounts.list(app).open)
    }
}
