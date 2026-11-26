package com.example.webtoonreader;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.AsyncTask;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Home screen: grid of series with covers, unread badges and "recent" sorting. */
public class LibraryActivity extends Activity {

    private static final int REQ_PICK = 1;
    private static final int M_ADD = 1, M_REFRESH = 2, M_SORT = 3, M_REMOVE = 4, M_BROWSE = 5, M_ACCESS = 6;

    private static List<Lib.Series> cache;      // survives rotation
    private static String cacheKey;
    private static boolean askedAllFiles;
    private boolean accessOk;

    private final List<Lib.Series> series = new ArrayList<Lib.Series>();
    private SharedPreferences prefs;
    private GridView grid;
    private LinearLayout emptyBox;
    private TextView emptyText;
    private Button emptyAdd, emptySuggest;
    private File suggested;
    private SeriesAdapter adapter;
    private int cellW;
    private ScanTask scanTask;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = Lib.prefs(this);

        DisplayMetrics dm = getResources().getDisplayMetrics();
        int gap = Lib.dp(this, 8);
        int cols = Math.max(2, dm.widthPixels / Lib.dp(this, 120));
        cellW = (dm.widthPixels - gap * (cols + 1)) / cols;

        FrameLayout root = new FrameLayout(this);

        grid = new GridView(this);
        grid.setNumColumns(cols);
        grid.setHorizontalSpacing(gap);
        grid.setVerticalSpacing(gap);
        grid.setPadding(gap, gap, gap, gap);
        grid.setClipToPadding(false);
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        adapter = new SeriesAdapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                Lib.Series s = series.get(pos);
                if (s.chapters.size() == 1) {
                    Lib.openReader(LibraryActivity.this, s.chapters.get(0));
                } else {
                    Intent i = new Intent(LibraryActivity.this, SeriesActivity.class);
                    i.putExtra("path", s.dir.getAbsolutePath());
                    startActivity(i);
                }
            }
        });
        root.addView(grid, new FrameLayout.LayoutParams(-1, -1));

        emptyBox = new LinearLayout(this);
        emptyBox.setOrientation(LinearLayout.VERTICAL);
        emptyBox.setGravity(Gravity.CENTER);
        int pad = Lib.dp(this, 24);
        emptyBox.setPadding(pad, pad, pad, pad);
        emptyText = new TextView(this);
        emptyText.setGravity(Gravity.CENTER);
        emptyText.setTextSize(16);
        emptyText.setTextColor(Color.LTGRAY);
        emptyBox.addView(emptyText, new LinearLayout.LayoutParams(-1, -2));
        emptyAdd = new Button(this);
        emptyAdd.setText("Choose library folder");
        emptyAdd.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { startPicker(); }
        });
        emptyBox.addView(emptyAdd, new LinearLayout.LayoutParams(-1, -2));
        emptySuggest = new Button(this);
        emptySuggest.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (suggested != null) addRoot(suggested); }
        });
        emptyBox.addView(emptySuggest, new LinearLayout.LayoutParams(-1, -2));
        root.addView(emptyBox, new FrameLayout.LayoutParams(-1, -1));

        setContentView(root);
        accessOk = Lib.hasAccess(this);
        load(false);
        ensureAccess();
    }

    // ----------------------------------------------------------------- loading

    private void load(boolean force) {
        List<File> roots = Lib.roots(this);
        if (roots.isEmpty()) {
            series.clear();
            adapter.notifyDataSetChanged();
            showEmpty("Welcome!\n\nPick the folder that holds your comics.\n"
                    + "Each sub-folder is a series; chapters inside can be .cbz / .zip files "
                    + "or folders of images (same layout as Mihon / Tachiyomi local source).", true);
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (File f : roots) sb.append(f.getAbsolutePath()).append('\n');
        String key = sb.toString();

        if (!force && cache != null && key.equals(cacheKey)) {
            applyScan(cache);
            return;
        }
        if (scanTask != null) scanTask.cancel(true);
        showEmpty("Scanning library...", false);
        scanTask = new ScanTask(roots, key);
        scanTask.execute();
    }

    private class ScanTask extends AsyncTask<Void, Void, List<Lib.Series>> {
        private final List<File> roots;
        private final String key;

        ScanTask(List<File> roots, String key) {
            this.roots = roots;
            this.key = key;
        }

        @Override protected List<Lib.Series> doInBackground(Void... v) {
            return Lib.scan(roots);
        }

        @Override protected void onPostExecute(List<Lib.Series> result) {
            cache = result;
            cacheKey = key;
            applyScan(result);
        }
    }

    private void applyScan(List<Lib.Series> result) {
        series.clear();
        series.addAll(result);
        sortSeries();
        adapter.notifyDataSetChanged();
        if (series.isEmpty()) {
            showEmpty("No comics found in your library folder(s).\n\n"
                    + "Series folders need .cbz / .zip files or image folders inside.", true);
        } else {
            emptyBox.setVisibility(View.GONE);
        }
    }

    private void showEmpty(String msg, boolean buttons) {
        emptyBox.setVisibility(View.VISIBLE);
        emptyText.setText(msg);
        emptyAdd.setVisibility(buttons ? View.VISIBLE : View.GONE);
        suggested = buttons ? suggest() : null;
        if (suggested != null) {
            emptySuggest.setText("Use " + suggested.getAbsolutePath());
            emptySuggest.setVisibility(View.VISIBLE);
        } else {
            emptySuggest.setVisibility(View.GONE);
        }
    }

    /** A likely comics folder that already exists on this phone. */
    private File suggest() {
        String[] names = {"Mihon/local", "Tachiyomi/local", "Comics", "Manga", "Webtoons"};
        for (File vol : Lib.volumes()) {           // internal storage and SD card(s)
            for (String n : names) {
                File f = new File(vol, n);
                if (f.isDirectory()) return f;
            }
        }
        return null;
    }

    // ---------------------------------------------------------- storage access

    private void ensureAccess() {
        if (Lib.hasAccess(this)) return;
        if (Build.VERSION.SDK_INT >= 30) {
            if (askedAllFiles) return;
            askedAllFiles = true;
            new AlertDialog.Builder(this)
                    .setTitle("Allow storage access")
                    .setMessage("To read comics from your phone and SD card, turn on \"Allow access to all files\" for this app on the next screen.")
                    .setPositiveButton("Open settings", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) { openAccessSettings(); }
                    })
                    .setNegativeButton("Later", null)
                    .show();
        } else if (Build.VERSION.SDK_INT >= 23) {
            requestPermissions(new String[] {Manifest.permission.READ_EXTERNAL_STORAGE}, 100);
        }
    }

    private void openAccessSettings() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            }
        } else if (Build.VERSION.SDK_INT >= 23) {
            requestPermissions(new String[] {Manifest.permission.READ_EXTERNAL_STORAGE}, 100);
        } else {
            Toast.makeText(this, "Storage access is already granted", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        super.onRequestPermissionsResult(req, perms, results);
        if (Lib.hasAccess(this)) {
            accessOk = true;
            load(true);
        }
    }

    private void sortSeries() {
        final boolean recent = "recent".equals(prefs.getString("sort", "az"));
        Collections.sort(series, new Comparator<Lib.Series>() {
            @Override public int compare(Lib.Series a, Lib.Series b) {
                if (recent) {
                    long x = Lib.lastRead(prefs, a), y = Lib.lastRead(prefs, b);
                    if (x != y) return x > y ? -1 : 1;
                }
                return PageSource.natural(a.title.toLowerCase(Locale.US), b.title.toLowerCase(Locale.US));
            }
        });
    }

    private void startPicker() {
        Intent i = new Intent(this, BrowseActivity.class);
        i.putExtra("pick", true);
        startActivityForResult(i, REQ_PICK);
    }

    private void addRoot(File f) {
        List<File> roots = Lib.roots(this);
        if (!roots.contains(f)) roots.add(f);
        Lib.saveRoots(this, roots);
        load(true);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_PICK && res == RESULT_OK && data != null) {
            String p = data.getStringExtra("path");
            if (p != null) addRoot(new File(p));
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!accessOk && Lib.hasAccess(this)) {      // came back from the permission screen
            accessOk = true;
            load(true);
        }
        if (adapter != null) {
            sortSeries();
            adapter.notifyDataSetChanged();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (scanTask != null) scanTask.cancel(true);
    }

    // -------------------------------------------------------------------- menu

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, M_ADD, 0, "Add library folder").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        menu.add(0, M_REFRESH, 1, "Refresh").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        menu.add(0, M_SORT, 2, "Sort");
        menu.add(0, M_REMOVE, 3, "Remove library folder");
        menu.add(0, M_BROWSE, 4, "Browse files");
        menu.add(0, M_ACCESS, 5, "Storage access");
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        boolean recent = "recent".equals(prefs.getString("sort", "az"));
        menu.findItem(M_SORT).setTitle(recent ? "Sort: A-Z" : "Sort: recently read");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        switch (item.getItemId()) {
            case M_ADD:
                startPicker();
                return true;
            case M_REFRESH:
                load(true);
                return true;
            case M_SORT:
                boolean recent = "recent".equals(prefs.getString("sort", "az"));
                prefs.edit().putString("sort", recent ? "az" : "recent").apply();
                sortSeries();
                adapter.notifyDataSetChanged();
                return true;
            case M_REMOVE:
                showRemoveDialog();
                return true;
            case M_BROWSE:
                startActivity(new Intent(this, BrowseActivity.class));
                return true;
            case M_ACCESS:
                openAccessSettings();
                return true;
            default:
                return super.onOptionsItemSelected(item);
        }
    }

    private void showRemoveDialog() {
        final List<File> roots = Lib.roots(this);
        if (roots.isEmpty()) {
            Toast.makeText(this, "No library folders yet", Toast.LENGTH_SHORT).show();
            return;
        }
        CharSequence[] items = new CharSequence[roots.size()];
        for (int i = 0; i < items.length; i++) items[i] = roots.get(i).getAbsolutePath();
        new AlertDialog.Builder(this)
                .setTitle("Remove library folder")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        roots.remove(which);
                        Lib.saveRoots(LibraryActivity.this, roots);
                        load(true);
                    }
                })
                .show();
    }

    // ----------------------------------------------------------------- adapter

    private static class Holder {
        ImageView cover;
        TextView badge, title, sub;
    }

    private View buildCell(Holder h) {
        int coverH = cellW * 3 / 2;
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setLayoutParams(new AbsListView.LayoutParams(cellW, AbsListView.LayoutParams.WRAP_CONTENT));

        FrameLayout box = new FrameLayout(this);
        h.cover = new ImageView(this);
        h.cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        h.cover.setBackgroundColor(0xFF222222);
        box.addView(h.cover, new FrameLayout.LayoutParams(cellW, coverH));

        h.badge = new TextView(this);
        h.badge.setTextColor(Color.WHITE);
        h.badge.setTextSize(11);
        h.badge.setBackgroundColor(0xFFE53935);
        h.badge.setPadding(Lib.dp(this, 6), Lib.dp(this, 2), Lib.dp(this, 6), Lib.dp(this, 2));
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.RIGHT);
        bp.setMargins(0, Lib.dp(this, 4), Lib.dp(this, 4), 0);
        box.addView(h.badge, bp);
        cell.addView(box, new LinearLayout.LayoutParams(cellW, coverH));

        h.title = new TextView(this);
        h.title.setTextColor(Color.WHITE);
        h.title.setTextSize(13);
        h.title.setMinLines(2);
        h.title.setMaxLines(2);
        h.title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        h.title.setPadding(0, Lib.dp(this, 4), 0, 0);
        cell.addView(h.title, new LinearLayout.LayoutParams(-1, -2));

        h.sub = new TextView(this);
        h.sub.setTextColor(Color.GRAY);
        h.sub.setTextSize(11);
        h.sub.setSingleLine(true);
        cell.addView(h.sub, new LinearLayout.LayoutParams(-1, -2));
        return cell;
    }

    private class SeriesAdapter extends BaseAdapter {
        @Override public int getCount() { return series.size(); }
        @Override public Object getItem(int i) { return series.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int pos, View cv, ViewGroup parent) {
            Holder h;
            if (cv == null) {
                h = new Holder();
                cv = buildCell(h);
                cv.setTag(h);
            } else {
                h = (Holder) cv.getTag();
            }
            final Lib.Series s = series.get(pos);
            h.title.setText(s.title);

            int total = s.chapters.size();
            int read = Lib.readCount(prefs, s);
            if (total == 1) {
                h.sub.setText(read == 1 ? "Read" : "1 chapter");
            } else {
                h.sub.setText(read + " / " + total + " read");
            }
            int unread = total - read;
            if (total > 1 && unread > 0) {
                h.badge.setText(String.valueOf(unread));
                h.badge.setVisibility(View.VISIBLE);
            } else {
                h.badge.setVisibility(View.GONE);
            }

            final ImageView iv = h.cover;
            final String key = s.dir.getAbsolutePath();
            iv.setTag(key);
            Bitmap bmp = Lib.cachedCover(s);
            iv.setImageBitmap(bmp);
            if (bmp == null) {
                Lib.loadCover(s, new Lib.CoverCallback() {
                    @Override public boolean stillWanted() { return key.equals(iv.getTag()); }
                    @Override public void onCover(Bitmap b) {
                        if (b != null && key.equals(iv.getTag())) iv.setImageBitmap(b);
                    }
                });
            }
            return cv;
        }
    }
}
