package com.goreecloud.ai.preview;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** The accounts on this phone and which one is open. It holds names and colors only; what an account keeps is in its {@link AccountSpace}. */
final class AccountList {
    static final int MAX = 8, NAME = 40;
    /** Where an account lives. Only a server keeps a second copy. */
    enum Home { SERVER, PHONE }
    static final class Account {
        final String id, name;
        final int color;
        final Home home;
        Account(String id, String name, int color, Home home) {
            if (!id.equals(AccountSpace.FIRST) && !AccountSpace.valid(id)) throw new IllegalArgumentException("Not an account");
            this.id = id; this.name = clean(name); this.color = color | 0xff000000; this.home = home;
        }
        /** Stands for the account where there is no room for its name. */
        String letter() { return new String(Character.toChars(name.codePointAt(0))).toUpperCase(java.util.Locale.ROOT); }
    }

    final List<Account> all;
    final String open;

    private AccountList(List<Account> all, String open) { this.all = Collections.unmodifiableList(all); this.open = open; }

    /** What everybody has who never added an account. */
    static AccountList first() {
        List<Account> one = new ArrayList<>();
        one.add(new Account(AccountSpace.FIRST, "GoreeCloud", 0xff0e5c40, Home.PHONE));
        return new AccountList(one, AccountSpace.FIRST);
    }

    static String clean(String name) {
        String clean = name == null ? "" : name.replaceAll("[\\p{Cntrl}\\p{Cf}\\s]+", " ").trim();
        if (clean.isEmpty()) throw new IllegalArgumentException("Give the account a name");
        if (clean.codePointCount(0, clean.length()) > NAME) throw new IllegalArgumentException("A name has up to " + NAME + " characters");
        return clean;
    }

    Account now() { return find(open); }
    Account find(String id) {
        for (Account one : all) if (one.id.equals(id)) return one;
        throw new IllegalArgumentException("There is no such account");
    }
    private void unlike(String name, String except) {
        for (Account one : all) if (!one.id.equals(except) && one.name.equalsIgnoreCase(clean(name))) throw new IllegalArgumentException("Another account has that name");
    }

    AccountList add(Account added) {
        if (all.size() >= MAX) throw new IllegalArgumentException("This phone keeps up to " + MAX + " accounts");
        for (Account one : all) if (one.id.equals(added.id)) throw new IllegalArgumentException("This account is already here");
        unlike(added.name, added.id);
        List<Account> more = new ArrayList<>(all);
        more.add(added);
        return new AccountList(more, open);
    }
    AccountList change(Account changed) {
        find(changed.id);
        unlike(changed.name, changed.id);
        List<Account> next = new ArrayList<>();
        for (Account one : all) next.add(one.id.equals(changed.id) ? changed : one);
        return new AccountList(next, open);
    }
    AccountList open(String id) { return new AccountList(new ArrayList<>(all), find(id).id); }
    /** The first account is the app itself, so it stays. Removing the open one opens the first. */
    AccountList without(String id) {
        if (find(id).id.equals(AccountSpace.FIRST)) throw new IllegalArgumentException("The first account cannot be removed");
        List<Account> less = new ArrayList<>();
        for (Account one : all) if (!one.id.equals(id)) less.add(one);
        return new AccountList(less, open.equals(id) ? AccountSpace.FIRST : open);
    }

    /**
     * The open one and how many there are, then one line for each account: id, color, home and name. It never ends with
     * a new line: Android's settings file adds spaces after one, so the text would come back changed.
     */
    String write() {
        StringBuilder text = new StringBuilder("1\t").append(open).append('\t').append(all.size());
        for (Account one : all) text.append('\n').append(one.id).append('\t').append(Integer.toHexString(one.color)).append('\t').append(one.home).append('\t').append(one.name);
        return text.toString();
    }

    /** Unreadable text is an error and never an empty list: the data of the accounts is still there. */
    static AccountList read(String text) {
        if (text == null) return first();
        try {
            String[] lines = text.split("\n", -1);
            String[] head = lines[0].split("\t", -1);
            if (head.length != 3 || !head[0].equals("1") || Integer.parseInt(head[2]) != lines.length - 1) throw new IllegalArgumentException();
            AccountList list = new AccountList(new ArrayList<>(), AccountSpace.FIRST);
            for (int i = 1; i < lines.length; i++) {
                String[] part = lines[i].split("\t", -1);
                if (part.length != 4) throw new IllegalArgumentException();
                list = list.add(new Account(part[0], part[3], Integer.parseUnsignedInt(part[1], 16), Home.valueOf(part[2])));
            }
            list.find(AccountSpace.FIRST);
            return list.open(head[1]);
        } catch (RuntimeException damaged) { throw new IllegalStateException("The list of accounts cannot be read"); }
    }
}
