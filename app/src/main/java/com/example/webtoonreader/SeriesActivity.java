package com.example.webtoonreader;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;

/** Chapter list of one series with read markers and a Continue button. */
public class SeriesActivity extends Activity {

    private static final int M_ALL_READ = 1, M_ALL_UNREAD = 2, M_REVERSE = 3;

    private Lib.Series series;
    private SharedPreferences prefs;
    private boolean reverse;
    private TextView summary;
    private Button cont;
    private File continueTarget;
    private BaseAdapter adapter;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = Lib.prefs(this);
        String path = getIntent().getStringExtra("path");
        series = path == null ? null : Lib.seriesFrom(new File(path));
        if (series == null) {
            Toast.makeText(this, "Nothing to read here", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        setTitle(series.title);
        reverse = prefs.getBoolean("reverse", false);

        ListView list = new ListView(this);
        list.addHeaderView(buildHeader(), null, false);
        adapter = new ChapterAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                if (id < 0) return;                      // header
                Lib.openReader(SeriesActivity.this, chapterAt((int) id));
            }
        });
        list.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override public boolean onItemLongClick(AdapterView<?> p, View v, int pos, long id) {
                if (id < 0) return false;
                File ch = chapterAt((int) id);
                boolean now = !Lib.isRead(prefs, ch);
                Lib.setRead(prefs, ch, now);
                Toast.makeText(SeriesActivity.this, now ? "Marked read" : "Marked unread",
                        Toast.LENGTH_SHORT).show();
                refresh();
                return true;
            }
        });
        setContentView(list);
        refresh();
    }

    private File chapterAt(int i) {
        int n = series.chapters.size();
        return series.chapters.get(reverse ? n - 1 - i : i);
    }

    private View buildHeader() {
        int pad = Lib.dp(this, 12);
        LinearLayout h = new LinearLayout(this);
        h.setOrientation(LinearLayout.VERTICAL);
        h.setPadding(pad, pad, pad, pad);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);

        final ImageView cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackgroundColor(0xFF222222);
        top.addView(cover, new LinearLayout.LayoutParams(Lib.dp(this, 90), Lib.dp(this, 135)));
        Bitmap cached = Lib.cachedCover(series);
        if (cached != null) {
            cover.setImageBitmap(cached);
        } else {
            Lib.loadCover(series, new Lib.CoverCallback() {
                @Override public boolean stillWanted() { return !isFinishing(); }
                @Override public void onCover(Bitmap bmp) { if (bmp != null) cover.setImageBitmap(bmp); }
            });
        }

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(pad, 0, 0, 0);
        TextView title = new TextView(this);
        title.setText(series.title);
        title.setTextColor(Color.WHITE);
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(title);
        summary = new TextView(this);
        summary.setTextColor(Color.GRAY);
        summary.setTextSize(13);
        summary.setPadding(0, Lib.dp(this, 4), 0, 0);
        col.addView(summary);
        top.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
        h.addView(top);

        cont = new Button(this);
        cont.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (continueTarget != null) Lib.openReader(SeriesActivity.this, continueTarget);
            }
        });
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-1, -2);
        cp.topMargin = pad;
        h.addView(cont, cp);
        return h;
    }

    private void refresh() {
        int total = series.chapters.size();
        int read = Lib.readCount(prefs, series);
        summary.setText(total + " chapters  |  " + read + " read");
        continueTarget = Lib.pickContinue(prefs, series);
        String name = Lib.stripExt(continueTarget.getName());
        String verb;
        if (read == total) verb = "Read again: ";
        else if (read > 0 || Lib.percent(prefs, continueTarget) > 0) verb = "Continue: ";
        else verb = "Start: ";
        cont.setText(verb + name);
        adapter.notifyDataSetChanged();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (series != null) refresh();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, M_REVERSE, 0, "Reverse order");
        menu.add(0, M_ALL_READ, 1, "Mark all read");
        menu.add(0, M_ALL_UNREAD, 2, "Mark all unread");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        switch (item.getItemId()) {
            case M_REVERSE:
                reverse = !reverse;
                prefs.edit().putBoolean("reverse", reverse).apply();
                refresh();
                return true;
            case M_ALL_READ:
            case M_ALL_UNREAD:
                boolean r = item.getItemId() == M_ALL_READ;
                for (File c : series.chapters) Lib.setRead(prefs, c, r);
                refresh();
                return true;
            default:
                return super.onOptionsItemSelected(item);
        }
    }

    private class ChapterAdapter extends BaseAdapter {
        @Override public int getCount() { return series.chapters.size(); }
        @Override public Object getItem(int i) { return chapterAt(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int pos, View cv, ViewGroup parent) {
            LinearLayout row;
            TextView t, st;
            if (cv == null) {
                row = new LinearLayout(SeriesActivity.this);
                row.setOrientation(LinearLayout.VERTICAL);
                int p = Lib.dp(SeriesActivity.this, 14);
                row.setPadding(p, p - 2, p, p - 2);
                t = new TextView(SeriesActivity.this);
                t.setTextSize(16);
                t.setSingleLine(true);
                t.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                st = new TextView(SeriesActivity.this);
                st.setTextSize(12);
                row.addView(t);
                row.addView(st);
                row.setTag(new TextView[] {t, st});
            } else {
                row = (LinearLayout) cv;
                TextView[] tv = (TextView[]) row.getTag();
                t = tv[0];
                st = tv[1];
            }
            File ch = chapterAt(pos);
            boolean read = Lib.isRead(prefs, ch);
            int pct = Lib.percent(prefs, ch);
            t.setText(Lib.stripExt(ch.getName()));
            t.setTextColor(read ? 0xFF777777 : Color.WHITE);
            if (read) {
                st.setText("Read");
                st.setTextColor(0xFF666666);
            } else if (pct > 0) {
                st.setText("In progress - " + pct + "%");
                st.setTextColor(0xFFFFAA3C);
            } else {
                st.setText("Unread");
                st.setTextColor(Color.GRAY);
            }
            return row;
        }
    }
}
