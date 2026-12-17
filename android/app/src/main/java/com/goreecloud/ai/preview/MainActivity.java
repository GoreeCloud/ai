package com.goreecloud.ai.preview;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.View;
import android.view.WindowInsets;
import android.widget.*;
import android.text.InputType;
import android.database.sqlite.SQLiteException;

/** Native Android offline development preview; no requests or simulated AI replies. */
public final class MainActivity extends Activity {
    private WorkspaceStore store;
    private LinearLayout body;
    private long activeProject=-1;
    private int foreground, background, surface, accent;
    private EditText unsaved;
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        store=new WorkspaceStore(this);
        activeProject=state==null?-1:state.getLong("project",-1);
        safe(this::render);
    }
    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putLong("project",activeProject);
    }
    @Override protected void onDestroy() { if(store!=null) store.close(); super.onDestroy(); }
    private int dp(int n) { return Math.round(getResources().getDisplayMetrics().density*n); }
    private void safe(Runnable action) {
        try { action.run(); }
        catch(IllegalArgumentException e) { new AlertDialog.Builder(this).setTitle("Review input").setMessage(e.getMessage()).setPositiveButton("OK",null).show(); }
        catch(SQLiteException|IllegalStateException e) { new AlertDialog.Builder(this).setTitle("Local workspace unavailable").setMessage("No successful change was confirmed. Reopen the workspace before retrying.").setPositiveButton("OK",null).show(); }
    }
    private void palette(WorkspaceStore.Project p) {
        boolean systemDark=(getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES;
        boolean dark=p==null?systemDark:p.theme.equals("dark")||(p.theme.equals("system")&&systemDark);
        background=Color.parseColor(dark?"#172033":"#F8FAFC");
        surface=Color.parseColor(dark?"#232E40":"#FFFFFF");
        foreground=Color.parseColor(dark?"#F1F5F9":"#172033");
        accent=Color.parseColor(p==null?"#2563EB":p.color);
    }
    private void layout(WorkspaceStore.Project p) {
        palette(p); unsaved=null;
        ScrollView scroll=new ScrollView(this);
        scroll.setFillViewport(true); scroll.setBackgroundColor(background);
        body=new LinearLayout(this); body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(20),dp(20),dp(20),dp(24));
        scroll.addView(body,new ScrollView.LayoutParams(-1,-2));
        scroll.setOnApplyWindowInsetsListener((view,insets)->{
            if(android.os.Build.VERSION.SDK_INT>=30) {
                android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime());
                view.setPadding(bars.left,bars.top,bars.right,bars.bottom);
            } else {
                view.setPadding(insets.getSystemWindowInsetLeft(),insets.getSystemWindowInsetTop(),insets.getSystemWindowInsetRight(),insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        setContentView(scroll); scroll.requestApplyInsets();
        title("GoreeCloud AI");
        label("DEVELOPMENT PREVIEW  ·  OFFLINE",13);
        label("Synthetic test data only. Drafts and settings stay in app-private storage; encryption and recovery are not qualified. No AI requests can be sent.",14);
    }
    private void title(String s) { TextView t=label(s,28); t.setTypeface(null,Typeface.BOLD); }
    private TextView label(String s,int size) {
        TextView t=new TextView(this); t.setText(s); t.setTextSize(size); t.setTextColor(foreground);
        t.setPadding(0,dp(8),0,dp(6)); body.addView(t,new LinearLayout.LayoutParams(-1,-2)); return t;
    }
    private void button(String text,Runnable action) {
        Button b=new Button(this); b.setText(text); b.setAllCaps(false); b.setMinHeight(dp(48)); b.setOnClickListener(v->safe(action));
        body.addView(b,new LinearLayout.LayoutParams(-1,-2));
    }
    private EditText field(String label,String value,boolean multiline,int maxChars) {
        TextView title=label(label,15);
        EditText e=new EditText(this);
        e.setId(View.generateViewId()); title.setLabelFor(e.getId());
        e.setInputType(multiline?InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE:InputType.TYPE_CLASS_TEXT);
        e.setSingleLine(!multiline); if(multiline) e.setMinLines(3);
        e.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(maxChars)});
        e.setSaveEnabled(false);
        e.setTextColor(foreground); e.setHintTextColor(foreground);
        e.setBackgroundColor(surface); e.setPadding(dp(12),dp(12),dp(12),dp(12));
        e.setText(value); body.addView(e,new LinearLayout.LayoutParams(-1,-2)); return e;
    }
    private String text(EditText e) { return e.getText().toString(); }
    private Spinner choices(String title,String[] values,String selected) {
        TextView label=label(title,15);
        Spinner spinner=new Spinner(this); spinner.setId(View.generateViewId()); label.setLabelFor(spinner.getId());
        ArrayAdapter<String> adapter=new ArrayAdapter<String>(this,android.R.layout.simple_spinner_item,values) {
            @Override public View getView(int pos,View convert,android.view.ViewGroup parent) {
                TextView t=(TextView)super.getView(pos,convert,parent); t.setTextColor(foreground); return t;
            }
        };
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        for(int i=0;i<values.length;i++) if(values[i].equals(selected)) spinner.setSelection(i);
        spinner.setMinimumHeight(dp(48)); body.addView(spinner,new LinearLayout.LayoutParams(-1,-2)); return spinner;
    }
    private void render() {
        if(activeProject<0) { home(); return; }
        project(store.read(activeProject));
    }
    private void home() {
        activeProject=-1; layout(null); label("Your local projects",22);
        EditText name=field("New project name","",false,128);
        button("Create project",()->{ activeProject=store.create(text(name)); render(); });
        for(WorkspaceStore.Project p:store.projects()) button(p.name+"  ·  "+p.glyph,()->{activeProject=p.id; render();});
    }
    private void leave(Runnable next) {
        if(unsaved==null||text(unsaved).isEmpty()) { next.run(); return; }
        new AlertDialog.Builder(this).setTitle("Discard unsaved text?")
            .setMessage("Only explicitly saved drafts and settings are retained.")
            .setNegativeButton("Keep editing",null).setPositiveButton("Discard",(d,w)->safe(next)).show();
    }
    private void project(WorkspaceStore.Project p) {
        layout(p);
        button("All projects",()->leave(this::home));
        TextView banner=label(p.glyph+"  ·  "+p.name,24);
        int r=Color.red(accent),g=Color.green(accent),b=Color.blue(accent);
        double luminance=.2126*linear(r)+.7152*linear(g)+.0722*linear(b);
        banner.setBackgroundColor(accent); banner.setTextColor(luminance>.179?Color.BLACK:Color.WHITE);
        label(p.description.isEmpty()?"No description":p.description,16);
        label("Theme: "+p.theme+"  ·  Model preference: "+(p.model.isEmpty()?"Not set":p.model),14);
        button("Project settings",()->leave(()->settings(p)));
        label("Local conversation drafts",20);
        EditText prompt=field("New draft (not sent)","",true,32768); unsaved=prompt;
        button("Save draft locally",()->{
            String reviewed=text(prompt);
            new AlertDialog.Builder(this).setTitle("Save local draft?")
                .setMessage("The text will be retained in this project only. No request is sent.")
                .setNegativeButton("Cancel",null).setPositiveButton("Save",(dlg,w)->safe(()->{
                    if(!reviewed.equals(text(prompt))) throw new IllegalArgumentException("Draft changed; review again");
                    store.saveDraft(p.id,reviewed); render();
                })).show();
        });
        for(WorkspaceStore.Draft draft:store.drafts(p.id)) {
            label(draft.text,16);
            button("Remove saved draft",()->leave(()->new AlertDialog.Builder(this).setTitle("Remove this saved draft?")
                .setMessage("This removes the local record, not a secure erase guarantee.")
                .setNegativeButton("Cancel",null).setPositiveButton("Remove",(dlg,w)->safe(()->{store.removeDraft(p.id,draft.id); render();})).show()));
        }
    }
    private static double linear(int c) { double v=c/255.0; return v<=.04045?v/12.92:Math.pow((v+.055)/1.055,2.4); }
    private void settings(WorkspaceStore.Project p) {
        layout(p); label("Project settings",22);
        EditText name=field("Name",p.name,false,128);
        EditText desc=field("Description",p.description,true,2048);
        EditText instructions=field("Saved instructions (not sent)",p.instructions,true,16384);
        EditText model=field("Model preference (not connected)",p.model,false,128);
        Spinner glyph=choices("Glyph",WorkspaceRules.GLYPHS,p.glyph);
        EditText color=field("Accent color (#RRGGBB)",p.color,false,7);
        Spinner theme=choices("Theme",WorkspaceRules.THEMES,p.theme);
        button("Review and save settings",()->{
            String n=WorkspaceRules.name(text(name)),de=WorkspaceRules.text(text(desc),2048,false),
                ins=WorkspaceRules.text(text(instructions),16384,false),m=WorkspaceRules.text(text(model),128,false),
                gl=WorkspaceRules.glyph(glyph.getSelectedItem().toString()),co=WorkspaceRules.color(text(color)),
                th=WorkspaceRules.theme(theme.getSelectedItem().toString());
            new AlertDialog.Builder(this).setTitle("Save this project's settings?")
                .setMessage("Name: "+n+"\nGlyph: "+gl+"\nColor: "+co+"\nTheme: "+th+"\nInstructions and model preference remain local.")
                .setNegativeButton("Cancel",null).setPositiveButton("Save",(dlg,w)->safe(()->{
                    store.update(p.id,p.revision,n,de,ins,m,gl,co,th); render();
                })).show();
        });
        button("Cancel settings",()->new AlertDialog.Builder(this).setTitle("Discard unsaved settings?")
            .setNegativeButton("Keep editing",null).setPositiveButton("Discard",(dlg,w)->safe(this::render)).show());
    }
}
