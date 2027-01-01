package com.goreecloud.ai.preview;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.database.DatabaseErrorHandler;
import android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.io.IOException;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The place of one account on this phone. Everything that keeps something is given such a place instead of the app
 * itself, so it can only ever find what belongs to that account: databases, settings, files and keys.
 *
 * <p>The first account is the app as it always was. Its data has not moved and has no mark, so an older version still
 * finds it. Working files that Android hands to other apps, such as a photo being taken, stay in the app's own folders.
 */
final class AccountSpace extends ContextWrapper {
    static final String FIRST = "";
    private static final Pattern ID = Pattern.compile("[0-9a-f]{16}");
    private static final String FOLDER = "gcai.accounts.v1";
    private final String id;

    private AccountSpace(Context app, String id) { super(app); this.id = id; }

    static Context of(Context context, String id) {
        Context app = app(context);
        if (id.equals(FIRST)) return app;
        if (!valid(id)) throw new IllegalArgumentException("Not an account");
        return new AccountSpace(app, id);
    }

    static boolean valid(String id) { return id != null && ID.matcher(id).matches(); }

    /** The app behind any place. Only for things that all accounts share, such as the list of accounts. */
    static Context app(Context context) {
        Context app = context.getApplicationContext();
        while (app instanceof AccountSpace) app = ((AccountSpace) app).getBaseContext();
        return app;
    }

    static String id(Context context) {
        Context here = context.getApplicationContext();
        return here instanceof AccountSpace ? ((AccountSpace) here).id : FIRST;
    }

    /** The name of a key in Android's key store. Without this, emptying one account would destroy the key of another. */
    static String alias(Context context, String base) {
        String id = id(context);
        return id.equals(FIRST) ? base : base + "@" + id;
    }

    private String own(String name) { return "account." + id + "." + name; }
    private File files() { return new File(new File(getBaseContext().getFilesDir(), "accounts"), id); }
    private File folder() { return new File(new File(getBaseContext().getNoBackupFilesDir(), FOLDER), id); }

    @Override public Context getApplicationContext() { return this; }
    @Override public SharedPreferences getSharedPreferences(String name, int mode) { return getBaseContext().getSharedPreferences(own(name), mode); }
    @Override public boolean deleteSharedPreferences(String name) { return getBaseContext().deleteSharedPreferences(own(name)); }
    @Override public File getDatabasePath(String name) { return getBaseContext().getDatabasePath(own(name)); }
    @Override public boolean deleteDatabase(String name) { return getBaseContext().deleteDatabase(own(name)); }
    @Override public SQLiteDatabase openOrCreateDatabase(String name, int mode, SQLiteDatabase.CursorFactory factory) {
        return getBaseContext().openOrCreateDatabase(own(name), mode, factory);
    }
    @Override public SQLiteDatabase openOrCreateDatabase(String name, int mode, SQLiteDatabase.CursorFactory factory, DatabaseErrorHandler handler) {
        return getBaseContext().openOrCreateDatabase(own(name), mode, factory, handler);
    }
    @Override public String[] databaseList() {
        List<String> mine = new ArrayList<>();
        for (String name : getBaseContext().databaseList()) if (name.startsWith(own(""))) mine.add(name.substring(own("").length()));
        return mine.toArray(new String[0]);
    }
    @Override public File getNoBackupFilesDir() {
        File folder = folder();
        folder.mkdirs();
        return folder;
    }
    @Override public File getFilesDir() {
        File files = files();
        files.mkdirs();
        return files;
    }

    /** Deletes everything of one added account from this phone, its keys first. Nothing of another account is touched. */
    static void remove(Context context, String id) throws IOException {
        if (!valid(id)) throw new IllegalArgumentException("Not an account that can be removed");
        AccountSpace space = (AccountSpace) of(context, id);
        Context app = space.getBaseContext();
        boolean whole = true;
        try {
            KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
            keys.load(null);
            for (String alias : Collections.list(keys.aliases())) if (alias.contains(id)) keys.deleteEntry(alias);
        } catch (Exception failed) { whole = false; }
        for (String name : space.databaseList()) if (!space.deleteDatabase(name) && space.getDatabasePath(name).exists()) whole = false;
        String[] settings = new File(app.getDataDir(), "shared_prefs").list();
        if (settings != null) for (String name : settings) if (name.startsWith(space.own("")) && name.endsWith(".xml"))
            whole &= app.deleteSharedPreferences(name.substring(0, name.length() - 4));
        whole &= delete(space.folder());
        whole &= delete(space.files());
        if (!whole) throw new IOException("Not everything could be deleted");
    }

    private static boolean delete(File file) {
        File[] inside = file.listFiles();
        boolean whole = true;
        if (inside != null) for (File one : inside) whole &= delete(one);
        return (file.delete() || !file.exists()) && whole;
    }
}
