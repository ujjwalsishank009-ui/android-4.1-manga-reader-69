package com.example.webtoonreader;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.AsyncTask;
import android.os.Bundle;
import android.os.Handler;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.GestureDetector;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Continuous vertical (webtoon) reader.
 * Pages are cut into slices of at most MAX_DECODED_H pixels (old GPUs can't take taller
 * textures), decoded at screen width in RGB_565 and cached.
 * Tap middle: control panel (position, prev/next chapter, brightness).
 * Tap top/bottom quarter or volume keys: page up/down.
 */
public class ReaderActivity extends Activity {

    private static final int MAX_DECODED_H = 1800;

    private static class Slice {
        int page, top, bottom, srcW, srcH, sample, dispH;
    }

    private final List<Slice> slices = new ArrayList<Slice>();
    private final Set<Integer> inFlight = new HashSet<Integer>();
    private final Handler handler = new Handler();
    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    private volatile int wantLo = 0, wantHi = Integer.MAX_VALUE;

    private LruCache<Integer, Bitmap> cache;
    private PageSource source;
    private LoadTask task;
    private ListView list;
    private TextView status, posLabel;
    private FrameLayout root;
    private View dim;
    private LinearLayout panel;
    private SeekBar posSeek, brightSeek;
    private File file, prevCh, nextCh;
    private SharedPreferences prefs;
    private int screenW;
    private boolean panelVisible, seekTracking, markedRead;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        String path = getIntent().getStringExtra("path");
        if (path == null && getIntent().getData() != null
                && "file".equals(getIntent().getData().getScheme())) {
            path = getIntent().getData().getPath();
        }
        if (path == null) {
            Toast.makeText(this, "Open a local .cbz/.zip or image folder", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        file = new File(path);
        prefs = Lib.prefs(this);
        screenW = getResources().getDisplayMetrics().widthPixels;
        recordOpen();

        int maxBytes = (int) (Runtime.getRuntime().maxMemory() / 4);
        cache = new LruCache<Integer, Bitmap>(maxBytes) {
            @Override protected int sizeOf(Integer k, Bitmap v) {
                return v.getRowBytes() * v.getHeight();
            }
        };

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        status = new TextView(this);
        status.setTextColor(Color.LTGRAY);
        status.setGravity(Gravity.CENTER);
        status.setText("Loading...");
        root.addView(status, new FrameLayout.LayoutParams(-1, -1));
        dim = new View(this);                       // software dimmer for very low brightness
        root.addView(dim, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        applyBrightness();

        task = new LoadTask();
        task.execute();
    }

    private void recordOpen() {
        long now = System.currentTimeMillis();
        SharedPreferences.Editor e = prefs.edit();
        File parent = file.getParentFile();
        if (parent != null) {
            e.putString("lastchap_" + parent.getAbsolutePath(), file.getAbsolutePath());
            e.putLong("last_" + parent.getAbsolutePath(), now);
        }
        e.putLong("last_" + file.getAbsolutePath(), now);
        e.apply();
    }

    // ---------------------------------------------------------------- loading

    private class LoadTask extends AsyncTask<Void, Integer, String> {
        PageSource src;
        final List<Slice> out = new ArrayList<Slice>();

        @Override
        protected String doInBackground(Void... v) {
            try {
                src = PageSource.create(file);
            } catch (IOException e) {
                return "Cannot open file: " + e.getMessage();
            }
            int n = src.names.size();
            if (n == 0) return "No images found";
            for (int i = 0; i < n; i++) {
                if (isCancelled()) return "cancelled";
                InputStream in = null;
                try {
                    in = new BufferedInputStream(src.open(i), 16384);
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inJustDecodeBounds = true;
                    BitmapFactory.decodeStream(in, null, o);
                    if (o.outWidth > 0 && o.outHeight > 0) addSlices(i, o.outWidth, o.outHeight);
                } catch (Exception ignored) {
                } finally {
                    Lib.close(in);
                }
                if (i % 8 == 0) publishProgress(i, n);
            }
            return out.isEmpty() ? "Could not read any images" : null;
        }

        private void addSlices(int page, int w, int h) {
            float scale = (float) screenW / w;
            int s = 1;
            while (w / (s * 2) >= screenW) s *= 2;
            int step = MAX_DECODED_H * s;
            for (int top = 0; top < h; top += step) {
                Slice sl = new Slice();
                sl.page = page;
                sl.top = top;
                sl.bottom = Math.min(h, top + step);
                sl.srcW = w;
                sl.srcH = h;
                sl.sample = s;
                // rounding cumulative edges avoids 1px seams between slices
                sl.dispH = Math.max(1, Math.round(sl.bottom * scale) - Math.round(top * scale));
                out.add(sl);
            }
        }

        @Override
        protected void onProgressUpdate(Integer... p) {
            status.setText("Loading " + p[0] + " / " + p[1]);
        }

        @Override
        protected void onPostExecute(String err) {
            if (err != null) {
                status.setText(err);
                return;
            }
            source = src;
            slices.addAll(out);
            setupList();
        }
    }

    // ------------------------------------------------------------------- list

    private void setupList() {
        root.removeView(status);
        prevCh = Lib.sibling(file, -1);
        nextCh = Lib.sibling(file, 1);

        list = new ListView(this);
        list.setBackgroundColor(Color.BLACK);
        list.setCacheColorHint(Color.BLACK);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setOverScrollMode(View.OVER_SCROLL_NEVER);
        list.setScrollingCacheEnabled(false);
        list.setFastScrollEnabled(true);
        list.addFooterView(buildFooter(), null, false);
        list.setAdapter(new SliceAdapter());

        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView v, int s) {}
            @Override public void onScroll(AbsListView v, int first, int visible, int total) {
                wantLo = first - 1;
                wantHi = first + visible + 2;
                for (int i = Math.max(0, first); i <= wantHi; i++) request(i);
                if (!markedRead && total > 0 && first + visible >= total) {
                    markedRead = true;
                    Lib.setRead(prefs, file, true);
                }
                if (panelVisible && !seekTracking) {
                    posSeek.setProgress(Math.min(first, posSeek.getMax()));
                }
            }
        });

        final GestureDetector gd = new GestureDetector(this,
                new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onSingleTapConfirmed(MotionEvent e) {
                if (panelVisible) { setPanel(false); return true; }
                int h = list.getHeight();
                int jump = (int) (h * 0.85f);
                if (e.getY() < h * 0.25f) list.smoothScrollBy(-jump, 250);
                else if (e.getY() > h * 0.75f) list.smoothScrollBy(jump, 250);
                else setPanel(true);
                return true;
            }
        });
        list.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent e) {
                gd.onTouchEvent(e);
                return false;
            }
        });
        root.addView(list, 0, new FrameLayout.LayoutParams(-1, -1));   // below dim + panel
        buildPanel();

        // resume where you left off (a finished chapter restarts from the top)
        String saved = Lib.isRead(prefs, file) ? null : prefs.getString("pos_" + file.getAbsolutePath(), null);
        if (saved != null) {
            try {
                String[] p = saved.split(",");
                final int pos = Math.min(Integer.parseInt(p[0]), slices.size() - 1);
                final int off = Integer.parseInt(p[1]);
                list.post(new Runnable() {
                    @Override public void run() { list.setSelectionFromTop(pos, off); }
                });
            } catch (Exception ignored) {}
        }
        applyNav();
    }

    private class SliceAdapter extends BaseAdapter {
        @Override public int getCount() { return slices.size(); }
        @Override public Object getItem(int i) { return slices.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public boolean areAllItemsEnabled() { return false; }
        @Override public boolean isEnabled(int i) { return false; }

        @Override
        public View getView(int pos, View cv, ViewGroup parent) {
            ImageView iv = (ImageView) cv;
            if (iv == null) {
                iv = new ImageView(ReaderActivity.this);
                iv.setScaleType(ImageView.ScaleType.FIT_XY);
            }
            iv.setLayoutParams(new AbsListView.LayoutParams(screenW, slices.get(pos).dispH));
            iv.setTag(Integer.valueOf(pos));
            Bitmap bmp = cache.get(pos);
            iv.setImageBitmap(bmp);
            if (bmp == null) request(pos);
            return iv;
        }
    }

    private void request(final int pos) {
        if (pos < 0 || pos >= slices.size() || cache.get(pos) != null || !inFlight.add(pos)) return;
        final Slice s = slices.get(pos);
        try {
            pool.execute(new Runnable() {
                @Override public void run() {
                    // skip work for slices the user has already scrolled past
                    final Bitmap bmp = (pos < wantLo || pos > wantHi) ? null : decode(s);
                    handler.post(new Runnable() {
                        @Override public void run() {
                            inFlight.remove(pos);
                            if (bmp != null) {
                                cache.put(pos, bmp);
                                showIfVisible(pos, bmp);
                            }
                        }
                    });
                }
            });
        } catch (Exception e) {
            inFlight.remove(pos);
        }
    }

    private void showIfVisible(int pos, Bitmap bmp) {
        for (int i = 0; i < list.getChildCount(); i++) {
            View c = list.getChildAt(i);
            if (c instanceof ImageView && Integer.valueOf(pos).equals(c.getTag())) {
                ((ImageView) c).setImageBitmap(bmp);
            }
        }
    }

    private Bitmap decode(Slice s) {
        InputStream in = null;
        try {
            in = new BufferedInputStream(source.open(s.page), 65536);
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            o.inSampleSize = s.sample;
            if (s.top == 0 && s.bottom >= s.srcH) {
                return BitmapFactory.decodeStream(in, null, o);
            }
            BitmapRegionDecoder d = BitmapRegionDecoder.newInstance(in, false);
            try {
                return d.decodeRegion(new Rect(0, s.top, s.srcW, s.bottom), o);
            } finally {
                d.recycle();
            }
        } catch (Throwable t) {   // includes OutOfMemoryError
            cache.evictAll();
            return null;
        } finally {
            Lib.close(in);
        }
    }

    // ------------------------------------------------- footer / panel / chapters

    private void openChapter(File f) {
        Lib.openReader(this, f);
        finish();
    }

    private View buildFooter() {
        LinearLayout f = new LinearLayout(this);
        f.setOrientation(LinearLayout.VERTICAL);
        f.setGravity(Gravity.CENTER);
        f.setPadding(32, 96, 32, 160);
        TextView t = new TextView(this);
        t.setTextColor(Color.LTGRAY);
        t.setGravity(Gravity.CENTER);
        t.setText("End of " + Lib.stripExt(file.getName()));
        f.addView(t);
        if (nextCh != null) {
            Button bt = new Button(this);
            bt.setText("Next: " + Lib.stripExt(nextCh.getName()));
            bt.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { openChapter(nextCh); }
            });
            f.addView(bt);
        }
        return f;
    }

    private void buildPanel() {
        int pad = Lib.dp(this, 12);
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(0xF0101010);
        panel.setPadding(pad, pad, pad, pad);
        panel.setClickable(true);                    // swallow touches so the list below ignores them
        panel.setVisibility(View.GONE);

        TextView title = new TextView(this);
        title.setText(Lib.stripExt(file.getName()));
        title.setTextColor(Color.WHITE);
        title.setTextSize(15);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        panel.addView(title);

        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        Button prev = new Button(this);
        prev.setText("Prev");
        prev.setEnabled(prevCh != null);
        prev.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openChapter(prevCh); }
        });
        posLabel = new TextView(this);
        posLabel.setGravity(Gravity.CENTER);
        posLabel.setTextColor(Color.WHITE);
        Button next = new Button(this);
        next.setText("Next");
        next.setEnabled(nextCh != null);
        next.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openChapter(nextCh); }
        });
        nav.addView(prev, new LinearLayout.LayoutParams(0, -2, 1f));
        nav.addView(posLabel, new LinearLayout.LayoutParams(0, -2, 1f));
        nav.addView(next, new LinearLayout.LayoutParams(0, -2, 1f));
        panel.addView(nav);

        posSeek = new SeekBar(this);
        posSeek.setMax(Math.max(1, slices.size() - 1));
        posSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                updatePosLabel(p);
                if (fromUser) list.setSelection(p);
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { seekTracking = true; }
            @Override public void onStopTrackingTouch(SeekBar sb) { seekTracking = false; }
        });
        panel.addView(posSeek, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout br = new LinearLayout(this);
        br.setOrientation(LinearLayout.HORIZONTAL);
        br.setGravity(Gravity.CENTER_VERTICAL);
        TextView bl = new TextView(this);
        bl.setText("Brightness");
        bl.setTextColor(Color.WHITE);
        bl.setTextSize(13);
        brightSeek = new SeekBar(this);
        brightSeek.setMax(100);
        brightSeek.setProgress(prefs.getInt("bright", 50));
        brightSeek.setEnabled(!prefs.getBoolean("bright_sys", true));
        brightSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                if (!fromUser) return;
                prefs.edit().putInt("bright", p).apply();
                applyBrightness();
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {}
        });
        CheckBox sys = new CheckBox(this);
        sys.setText("Auto");
        sys.setTextColor(Color.WHITE);
        sys.setChecked(prefs.getBoolean("bright_sys", true));
        sys.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton cb, boolean checked) {
                prefs.edit().putBoolean("bright_sys", checked).apply();
                brightSeek.setEnabled(!checked);
                applyBrightness();
            }
        });
        br.addView(bl);
        br.addView(brightSeek, new LinearLayout.LayoutParams(0, -2, 1f));
        br.addView(sys);
        panel.addView(br);

        root.addView(panel, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        updatePosLabel(0);
    }

    private void updatePosLabel(int p) {
        if (posLabel != null) posLabel.setText((p + 1) + " / " + slices.size());
    }

    private void setPanel(boolean show) {
        if (panel == null) return;
        panelVisible = show;
        panel.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) {
            int first = list.getFirstVisiblePosition();
            posSeek.setProgress(Math.min(first, posSeek.getMax()));
            updatePosLabel(Math.min(first, slices.size() - 1));
        }
        applyNav();
    }

    /** Hardware brightness, plus a black overlay for levels below what the screen allows. */
    private void applyBrightness() {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        if (prefs.getBoolean("bright_sys", true)) {
            lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
            dim.setBackgroundColor(0);
        } else {
            int v = prefs.getInt("bright", 50);
            lp.screenBrightness = Math.max(0.01f, v / 100f);
            int alpha = v < 15 ? (int) ((15 - v) / 15f * 170) : 0;
            dim.setBackgroundColor(Color.argb(alpha, 0, 0, 0));
        }
        getWindow().setAttributes(lp);
    }

    private void applyNav() {
        int flags = View.SYSTEM_UI_FLAG_VISIBLE;
        if (!panelVisible) {
            flags = View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;    // last flag only used on 4.4+
        }
        root.setSystemUiVisibility(flags);
    }

    // ---------------------------------------------------- input / lifecycle

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (list != null && (code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_UP)) {
            int jump = (int) (list.getHeight() * 0.85f);
            list.smoothScrollBy(code == KeyEvent.KEYCODE_VOLUME_DOWN ? jump : -jump, 250);
            return true;
        }
        return super.onKeyDown(code, e);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && root != null) applyNav();
    }

    @Override
    public void onBackPressed() {
        if (panelVisible) setPanel(false);
        else super.onBackPressed();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (list != null && !slices.isEmpty()) {
            int pos = list.getFirstVisiblePosition();
            View c = list.getChildAt(0);
            SharedPreferences.Editor e = prefs.edit();
            e.putString("pos_" + file.getAbsolutePath(), pos + "," + (c == null ? 0 : c.getTop()));
            if (!Lib.isRead(prefs, file)) {
                int pct = pos >= slices.size() ? 100 : (pos + 1) * 100 / slices.size();
                e.putInt("pct_" + file.getAbsolutePath(), pct);
            }
            e.apply();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (task != null) task.cancel(true);
        pool.shutdownNow();
        if (cache != null) cache.evictAll();
        if (source != null) source.close();
    }
}
