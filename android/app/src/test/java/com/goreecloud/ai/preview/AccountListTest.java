package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import com.goreecloud.ai.preview.AccountList.Account;
import com.goreecloud.ai.preview.AccountList.Home;
import org.junit.Test;

public class AccountListTest {
    private static final String P = "0123456789abcdef", T = "fedcba9876543210";
    private final AccountList two = AccountList.first().add(new Account(P, " Personal ", 0x3f4fa8, Home.SERVER));

    @Test public void whoeverNeverAddedOneHasTheAppAsItWas() {
        AccountList list = AccountList.read(null);
        assertEquals(1, list.all.size());
        assertEquals(AccountSpace.FIRST, list.open);
        assertEquals("GoreeCloud", list.now().name);
    }

    @Test public void switchingKeepsEveryAccount() {
        AccountList other = two.open(P);
        assertEquals("Personal", other.now().name);
        assertEquals("P", other.now().letter());
        assertEquals(2, other.all.size());
        assertEquals("GoreeCloud", other.open(AccountSpace.FIRST).now().name);
        assertThrows(IllegalArgumentException.class, () -> two.open(T));
    }

    @Test public void theListComesBackExactly() {
        AccountList list = two.add(new Account(T, "Größe 📦 & Söhne", 0xb5541c, Home.PHONE)).open(T);
        AccountList back = AccountList.read(list.write());
        assertEquals(list.write(), back.write());
        assertEquals(T, back.open);
        assertEquals(Home.PHONE, back.now().home);
        assertEquals(Home.SERVER, back.find(P).home);
        assertEquals(0xffb5541c, back.now().color);
        assertEquals("😀", new Account(P, "😀 fun", 0, Home.PHONE).letter());
    }

    /** Android indents the end of a text that ends with a new line. Then every added account was gone after a restart. */
    @Test public void theTextHasNoNewLineAtItsEnd() {
        for (AccountList list : new AccountList[] {AccountList.first(), two, two.open(P)}) assertEquals(list.write().trim(), list.write());
    }

    @Test public void aDamagedListIsNeverTakenForAnEmptyOne() {
        String good = two.write();
        for (String bad : new String[] {"", "2" + good.substring(1), good.substring(0, good.lastIndexOf('\n')), good + "\n", good + "\n    ", good.replace(P, "../../x"), good.replace("SERVER", "CLOUD"), good + good,
                "1\t" + T + good.substring(2), "1\t\t0", good.replace("\t2\n", "\t3\n"), good.replace("Personal", "GoreeCloud"), good.replace("Personal", "")})
            assertThrows(bad, IllegalStateException.class, () -> AccountList.read(bad));
    }

    @Test public void namesAreClearAndDifferent() {
        assertEquals("a b", AccountList.clean(" a\n\u202e\tb "));
        for (String bad : new String[] {null, "", " \n", "\u200b", "x".repeat(41)}) assertThrows(IllegalArgumentException.class, () -> AccountList.clean(bad));
        assertThrows(IllegalArgumentException.class, () -> two.add(new Account(T, "personal", 0, Home.PHONE)));
        assertThrows(IllegalArgumentException.class, () -> two.add(new Account(P, "Other", 0, Home.PHONE)));
        assertThrows(IllegalArgumentException.class, () -> two.change(new Account(P, "GOREECLOUD", 0, Home.PHONE)));
        assertEquals("Private", two.change(new Account(P, "Private", 0, Home.PHONE)).find(P).name);
        assertThrows(IllegalArgumentException.class, () -> new Account("P", "x", 0, Home.PHONE));
    }

    @Test public void theFirstAccountStaysAndRemovingTheOpenOneOpensIt() {
        assertThrows(IllegalArgumentException.class, () -> two.without(AccountSpace.FIRST));
        AccountList left = two.open(P).without(P);
        assertEquals(1, left.all.size());
        assertEquals(AccountSpace.FIRST, left.open);
        AccountList full = two;
        for (int i = 2; i < AccountList.MAX; i++) full = full.add(new Account(String.format("%016x", i), "Account " + i, i, Home.PHONE));
        AccountList all = full;
        assertThrows(IllegalArgumentException.class, () -> all.add(new Account(T, "One more", 0, Home.PHONE)));
    }
}
