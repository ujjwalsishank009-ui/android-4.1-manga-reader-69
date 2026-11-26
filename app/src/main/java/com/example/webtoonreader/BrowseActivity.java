package com.example.webtoonreader;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Environment;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * File browser with a storage list (internal storage + SD card / USB).
 * In "pick" mode it chooses a library folder (returns "path"),
 * otherwise it lets you open any .cbz/.zip or image folder directly.
 */
public class BrowseActivity extends Activity {

    private static class Entry {
        String label;
        File file;
        boolean up, toVolumes, readFolder;
        @Override public String toString() { return label; }
    }

    private final List<Entry> entries = new ArrayList<Entry>();
    private ArrayAdapter<Entry> adapter;
    private TextView pathView;
    private Button useBtn;
    private File dir;                       // null = showing the storage list
    private List<File> vols;
    private boolean pick;
    private SharedPreferences prefs;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = Lib.prefs(this);
        pick = getIntent().getBooleanExtra("pick", false);
        setTitle(pick ? "Choose library folder" : "Browse files");
        vols = Lib.volumes();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        pathView = new TextView(this);
        pathView.setPadding(Lib.dp(this, 12), Lib.dp(this, 10), Lib.dp(this, 12), Lib.dp(this, 10));
        pathView.setTextColor(Color.LTGRAY);
        pathView.setTextSize(13);
        root.addView(pathView);

        if (pick) {
            useBtn = new Button(this);
            useBtn.setText("Use this folder as library");
            useBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (dir == null) return;
                    Intent r = new Intent();
                    r.putExtra("path", dir.getAbsolutePath());
                    setResult(RESULT_OK, r);
                    finish();
                }
            });
            root.addView(useBtn, new LinearLayout.LayoutParams(-1, -2));
        }

        ListView lv = new ListView(this);
        adapter = new ArrayAdapter<Entry>(this, android.R.layout.simple_list_item_1, entries);
        lv.setAdapter(adapter);
        lv.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                Entry e = entries.get(pos);
                if (e.toVolumes) {
                    showVolumes();
                } else if (e.up || (e.file.isDirectory() && !e.readFolder)) {
                    load(e.file);
                } else {
                    Lib.openReader(BrowseActivity.this, e.file);
                }
            }
        });
        root.addView(lv, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);

        File start = new File(prefs.getString("lastDir", ""));
        if (start.isDirectory() && start.canRead()) {
            load(start);
        } else if (vols.size() > 1) {
            showVolumes();
        } else {
            load(vols.isEmpty() ? Environment.getExternalStorageDirectory() : vols.get(0));
        }
    }

    private boolean sameFile(File a, File b) {
        if (a.getAbsolutePath().equals(b.getAbsolutePath())) return true;
        try {
            return a.getCanonicalPath().equals(b.getCanonicalPath());
        } catch (IOException e) {
            return false;
        }
    }

    private boolean isVolumeRoot(File d) {
        for (File v : vols) if (sameFile(v, d)) return true;
        return false;
    }

    /** Top level: internal storage and SD card(s). */
    private void showVolumes() {
        vols = Lib.volumes();
        dir = null;
        entries.clear();
        for (File v : vols) {
            Entry e = new Entry();
            e.label = Lib.volumeLabel(vols, v) + "\n" + v.getAbsolutePath();
            e.file = v;
            entries.add(e);
        }
        pathView.setText("Storage - pick internal storage or SD card");
        if (useBtn != null) useBtn.setEnabled(false);
        if (vols.isEmpty()) {
            Toast.makeText(this, Lib.hasAccess(this)
                    ? "No storage found" : "Storage access not allowed yet - open the Library menu > Storage access",
                    Toast.LENGTH_LONG).show();
        }
        adapter.notifyDataSetChanged();
    }

    private void load(File d) {
        File[] kids = d.listFiles();
        if (kids == null) {
            Toast.makeText(this, Lib.hasAccess(this)
                    ? "Can't read this folder"
                    : "Storage access not allowed yet - open the Library menu > Storage access",
                    Toast.LENGTH_LONG).show();
            return;
        }
        dir = d;
        entries.clear();
        if (useBtn != null) useBtn.setEnabled(true);

        if (isVolumeRoot(d)) {
            Entry up = new Entry();
            up.label = ".. (internal storage / SD card list)";
            up.toVolumes = true;
            entries.add(up);
        } else if (d.getParentFile() != null) {
            Entry up = new Entry();
            up.label = ".. (up)";
            up.file = d.getParentFile();
            up.up = true;
            entries.add(up);
        }

        List<File> dirs = new ArrayList<File>();
        List<File> archives = new ArrayList<File>();
        int images = 0;
        for (File f : kids) {
            String n = f.getName();
            if (n.startsWith(".")) continue;
            if (f.isDirectory()) dirs.add(f);
            else if (PageSource.isArchive(n)) archives.add(f);
            else if (PageSource.isImage(n)) images++;
        }
        Collections.sort(dirs, Lib.BY_NAME);
        Collections.sort(archives, Lib.BY_NAME);

        if (!pick && images > 0) {
            Entry r = new Entry();
            r.label = ">> Read this folder (" + images + " images)";
            r.file = d;
            r.readFolder = true;
            entries.add(r);
        }
        for (File f : dirs) {
            Entry e = new Entry();
            e.label = f.getName() + "/";
            e.file = f;
            entries.add(e);
        }
        if (!pick) {
            for (File f : archives) {
                Entry e = new Entry();
                e.label = f.getName();
                e.file = f;
                entries.add(e);
            }
        }
        pathView.setText(d.getAbsolutePath());
        adapter.notifyDataSetChanged();
    }

    @Override
    public void onBackPressed() {
        if (dir == null) {
            super.onBackPressed();
        } else if (isVolumeRoot(dir)) {
            if (vols.size() > 1) showVolumes(); else super.onBackPressed();
        } else if (dir.getParentFile() != null && dir.getParentFile().canRead()) {
            load(dir.getParentFile());
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (dir != null) prefs.edit().putString("lastDir", dir.getAbsolutePath()).apply();
    }
}
