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
        /** Stays the same on every phone. The number above is only this phone's own. */
        final String uid;
        Project(Cursor c) {
            id=c.getLong(0); revision=c.getLong(1); name=c.getString(2);
            description=c.getString(3); instructions=c.getString(4); model=c.getString(5);
            glyph=c.getString(6); color=c.getString(7); theme=c.getString(8); uid=c.getString(9);
        }
    }
    static final class Draft {
        final long id; final String text;
        Draft(long id,String text) { this.id=id; this.text=text; }
    }
    WorkspaceStore(Context context) { super(context,"workspace.db",null,2); }
    @Override public void onConfigure(SQLiteDatabase db) { db.setForeignKeyConstraintsEnabled(true); }
    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE projects (id INTEGER PRIMARY KEY AUTOINCREMENT, revision INTEGER NOT NULL DEFAULT 0, name TEXT NOT NULL, description TEXT NOT NULL DEFAULT '', instructions TEXT NOT NULL DEFAULT '', model TEXT NOT NULL DEFAULT '', glyph TEXT NOT NULL DEFAULT 'folder', color TEXT NOT NULL DEFAULT '#64748B', theme TEXT NOT NULL DEFAULT 'system', uid TEXT NOT NULL DEFAULT '')");
        db.execSQL("CREATE UNIQUE INDEX projects_uid ON projects(uid)");
        db.execSQL("CREATE TABLE drafts (id INTEGER PRIMARY KEY AUTOINCREMENT, project INTEGER NOT NULL REFERENCES projects(id) ON DELETE CASCADE, text TEXT NOT NULL)");
    }
    @Override public void onUpgrade(SQLiteDatabase db,int oldVersion,int newVersion) {
        // Runs inside one transaction. Version 2 only adds a lasting ID to each project.
        if(oldVersion!=1 || newVersion!=2) throw new IllegalStateException("Unsupported database version; existing data preserved");
        db.execSQL("ALTER TABLE projects ADD COLUMN uid TEXT NOT NULL DEFAULT ''");
        db.execSQL("UPDATE projects SET uid=lower(hex(randomblob(16)))");
        db.execSQL("CREATE UNIQUE INDEX projects_uid ON projects(uid)");
    }
    List<Project> projects() {
        List<Project> result=new ArrayList<>();
        try(Cursor c=getReadableDatabase().rawQuery("SELECT id,revision,name,description,instructions,model,glyph,color,theme,uid FROM projects ORDER BY id LIMIT 64",null)) {
            while(c.moveToNext()) result.add(new Project(c));
        }
        return result;
    }
    Project read(long id) {
        try(Cursor c=getReadableDatabase().rawQuery("SELECT id,revision,name,description,instructions,model,glyph,color,theme,uid FROM projects WHERE id=?",new String[]{Long.toString(id)})) {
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
            ContentValues v=new ContentValues(); v.put("name",name); v.put("uid",ChatLibrary.newId());
            long id=db.insertOrThrow("projects",null,v); db.setTransactionSuccessful(); return id;
        } finally { db.endTransaction(); }
    }
    /** This phone's number for a project, or 0 when it is not here. */
    long find(String uid) {
        try(Cursor c=getReadableDatabase().rawQuery("SELECT id FROM projects WHERE uid=?",new String[]{uid})) {
            return c.moveToFirst() ? c.getLong(0) : 0;
        }
    }
    ChatBackup.Room archive(Project p) {
        List<String> texts=new ArrayList<>();
        for(Draft draft : drafts(p.id)) texts.add(0,draft.text);
        return new ChatBackup.Room(p.uid,p.name,p.description,p.instructions,p.model,p.glyph,p.color,p.theme,texts);
    }
    /** Adds a project from a backup with its drafts, all or nothing. One already here must not be passed. */
    long restore(ChatBackup.Room room) {
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransaction();
        try {
            if(DatabaseUtils.longForQuery(db,"SELECT count(*) FROM projects",null)>=WorkspaceRules.MAX_PROJECTS)
                throw new IllegalArgumentException("Project capacity reached");
            ContentValues v=new ContentValues();
            v.put("uid",room.uid); v.put("name",room.name); v.put("description",room.description);
            v.put("instructions",room.instructions); v.put("model",room.model); v.put("glyph",room.glyph);
            v.put("color",room.color); v.put("theme",room.theme);
            long id=db.insertOrThrow("projects",null,v);
            for(String text : room.drafts) {
                ContentValues draft=new ContentValues(); draft.put("project",id); draft.put("text",text);
                db.insertOrThrow("drafts",null,draft);
            }
            db.setTransactionSuccessful(); return id;
        } finally { db.endTransaction(); }
    }
    /** What the server has for this project. One already here is changed as a whole, and an open form of it then says so. */
    long keep(ChatBackup.Room room) {
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransaction();
        try {
            long id=find(room.uid);
            if(id==0) id=restore(room);
            else {
                ContentValues v=new ContentValues();
                v.put("name",room.name); v.put("description",room.description); v.put("instructions",room.instructions); v.put("model",room.model);
                v.put("glyph",room.glyph); v.put("color",room.color); v.put("theme",room.theme); v.put("revision",read(id).revision+1);
                db.update("projects",v,"id=?",new String[]{Long.toString(id)});
                List<String> here=archive(read(id)).drafts;
                if(!here.equals(room.drafts)) {
                    db.delete("drafts","project=?",new String[]{Long.toString(id)});
                    for(String text : room.drafts) { ContentValues draft=new ContentValues(); draft.put("project",id); draft.put("text",text); db.insertOrThrow("drafts",null,draft); }
                }
            }
            db.setTransactionSuccessful(); return id;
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
