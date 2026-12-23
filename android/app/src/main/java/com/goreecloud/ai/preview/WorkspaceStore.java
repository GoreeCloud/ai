package com.goreecloud.ai.preview;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.util.ArrayList;
import java.util.List;

/** App-private, owner-local preview records. No authenticated account or network access. */
final class WorkspaceStore extends SQLiteOpenHelper {
    static final class Project {
        final long id, revision;
        final String name, description, instructions, model, glyph, color, theme;
        Project(Cursor c) {
            id=c.getLong(0); revision=c.getLong(1); name=c.getString(2);
            description=c.getString(3); instructions=c.getString(4); model=c.getString(5);
            glyph=c.getString(6); color=c.getString(7); theme=c.getString(8);
        }
    }
    static final class Draft {
        final long id; final String text;
        Draft(long id,String text) { this.id=id; this.text=text; }
    }
    WorkspaceStore(Context context) { super(context,"workspace.db",null,1); }
    @Override public void onConfigure(SQLiteDatabase db) { db.setForeignKeyConstraintsEnabled(true); }
    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE projects (id INTEGER PRIMARY KEY AUTOINCREMENT, revision INTEGER NOT NULL DEFAULT 0, name TEXT NOT NULL, description TEXT NOT NULL DEFAULT '', instructions TEXT NOT NULL DEFAULT '', model TEXT NOT NULL DEFAULT '', glyph TEXT NOT NULL DEFAULT 'folder', color TEXT NOT NULL DEFAULT '#64748B', theme TEXT NOT NULL DEFAULT 'system')");
        db.execSQL("CREATE TABLE drafts (id INTEGER PRIMARY KEY AUTOINCREMENT, project INTEGER NOT NULL REFERENCES projects(id) ON DELETE CASCADE, text TEXT NOT NULL)");
    }
    @Override public void onUpgrade(SQLiteDatabase db,int oldVersion,int newVersion) {
        throw new IllegalStateException("Unsupported database version; existing data preserved");
    }
    List<Project> projects() {
        List<Project> result=new ArrayList<>();
        try(Cursor c=getReadableDatabase().rawQuery("SELECT id,revision,name,description,instructions,model,glyph,color,theme FROM projects ORDER BY id LIMIT 64",null)) {
            while(c.moveToNext()) result.add(new Project(c));
        }
        return result;
    }
    Project read(long id) {
        try(Cursor c=getReadableDatabase().rawQuery("SELECT id,revision,name,description,instructions,model,glyph,color,theme FROM projects WHERE id=?",new String[]{Long.toString(id)})) {
            if(!c.moveToFirst()) throw new IllegalArgumentException("Project unavailable");
            return new Project(c);
        }
    }
    long create(String name) {
        name=WorkspaceRules.name(name);
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransaction();
        try {
            if(DatabaseUtils.longForQuery(db,"SELECT count(*) FROM projects",null)>=WorkspaceRules.MAX_PROJECTS)
                throw new IllegalArgumentException("Project capacity reached");
            ContentValues v=new ContentValues(); v.put("name",name);
            long id=db.insertOrThrow("projects",null,v); db.setTransactionSuccessful(); return id;
        } finally { db.endTransaction(); }
    }
    /** Its drafts go with it. Saved chats and files are kept elsewhere and are handled by the caller. */
    void remove(long id) {
        if(getWritableDatabase().delete("projects","id=?",new String[]{Long.toString(id)})!=1)
            throw new IllegalArgumentException("Project unavailable");
    }
    void update(long id,long revision,String name,String description,String instructions,String model,String glyph,String color,String theme) {
        ContentValues v=new ContentValues();
        v.put("name",WorkspaceRules.name(name)); v.put("description",WorkspaceRules.text(description,2048,false));
        v.put("instructions",WorkspaceRules.text(instructions,16384,false));
        v.put("model",WorkspaceRules.text(model,128,false)); v.put("glyph",WorkspaceRules.glyph(glyph));
        v.put("color",WorkspaceRules.color(color)); v.put("theme",WorkspaceRules.theme(theme)); v.put("revision",revision+1);
        if(getWritableDatabase().update("projects",v,"id=? AND revision=?",new String[]{Long.toString(id),Long.toString(revision)})!=1)
            throw new IllegalArgumentException("Project changed; reopen settings");
    }
    List<Draft> drafts(long project) {
        read(project);
        List<Draft> result=new ArrayList<>();
        try(Cursor c=getReadableDatabase().rawQuery("SELECT id,text FROM drafts WHERE project=? ORDER BY id DESC LIMIT 128",new String[]{Long.toString(project)})) {
            while(c.moveToNext()) result.add(new Draft(c.getLong(0),c.getString(1)));
        }
        return result;
    }
    void saveDraft(long project,String text) {
        text=WorkspaceRules.text(text,32768,true);
        SQLiteDatabase db=getWritableDatabase(); db.beginTransaction();
        try {
            read(project);
            if(DatabaseUtils.longForQuery(db,"SELECT count(*) FROM drafts WHERE project=?",new String[]{Long.toString(project)})>=WorkspaceRules.MAX_DRAFTS)
                throw new IllegalArgumentException("Draft capacity reached");
            ContentValues v=new ContentValues(); v.put("project",project); v.put("text",text);
            db.insertOrThrow("drafts",null,v); db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }
    void updateDraft(long project,long id,String expected,String text) {
        ContentValues values=new ContentValues();
        values.put("text",WorkspaceRules.text(text,32768,true));
        if(getWritableDatabase().update("drafts",values,"project=? AND id=? AND text=?",
                new String[]{Long.toString(project),Long.toString(id),expected})!=1)
            throw new IllegalArgumentException("Draft changed or unavailable; reopen before editing");
    }
    void removeDraft(long project,long id) {
        if(getWritableDatabase().delete("drafts","project=? AND id=?",new String[]{Long.toString(project),Long.toString(id)})!=1)
            throw new IllegalArgumentException("Draft unavailable");
    }
}
