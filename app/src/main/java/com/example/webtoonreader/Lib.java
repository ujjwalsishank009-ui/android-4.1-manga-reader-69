package com.example.webtoonreader;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Rect;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Shared helpers: library scanning, read-state, covers. */
final class Lib {
    private Lib() {}

    static final String PREFS = "reader";

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, 0);
    }

    static int dp(Context c, int v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    static void close(InputStream in) {
        if (in != null) try { in.close(); } catch (IOException ignored) {}
    }

    static void openReader(Context c, File chapter) {
        Intent i = new Intent(c, ReaderActivity.class);
        i.putExtra("path", chapter.getAbsolutePath());
        c.startActivity(i);
    }

    // ------------------------------------------------------------ library roots

    static List<File> roots(Context c) {
        List<File> out = new ArrayList<File>();
        String s = prefs(c).getString("roots", "");
        for (String p : s.split("\n")) {
            if (p.length() > 0) out.add(new File(p));
        }
        return out;
    }

    static void saveRoots(Context c, List<File> roots) {
        StringBuilder sb = new StringBuilder();
        for (File f : roots) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(f.getAbsolutePath());
        }
        prefs(c).edit().putString("roots", sb.toString()).apply();
    }

    // ------------------------------------------------------------------- model

    static class Series {
        File dir;                       // series folder, or the archive itself for a standalone file
        String title;
        File coverFile;                 // optional cover.jpg/png in the folder
        final List<File> chapters = new ArrayList<File>();
    }

    static final Comparator<File> BY_NAME = new Comparator<File>() {
        @Override public int compare(File a, File b) {
            return PageSource.natural(a.getName(), b.getName());
        }
    };

    static String stripExt(String n) {
        int i = n.lastIndexOf('.');
        return (i > 0 && PageSource.isArchive(n)) ? n.substring(0, i) : n;
    }

    static boolean hasImages(File dir) {
        File[] k = dir.listFiles();
        if (k == null) return false;
        for (File f : k) {
            if (f.isFile() && !f.getName().startsWith(".") && PageSource.isImage(f.getName())) return true;
        }
        return false;
    }

    private static boolean isCoverName(String n) {
        return n.toLowerCase(java.util.Locale.US).startsWith("cover.");
    }

    /** Build a Series from a folder (chapters inside) or from a single archive. */
    static Series seriesFrom(File f) {
        Series s = new Series();
        s.dir = f;
        if (f.isFile()) {
            if (!PageSource.isArchive(f.getName())) return null;
            s.title = stripExt(f.getName());
            s.chapters.add(f);
            return s;
        }
        File[] kids = f.listFiles();
        if (kids == null) return null;
        s.title = f.getName();
        boolean directImages = false;
        for (File k : kids) {
            String n = k.getName();
            if (n.startsWith(".")) continue;
            if (k.isDirectory()) {
                if (hasImages(k)) s.chapters.add(k);
            } else if (PageSource.isArchive(n)) {
                s.chapters.add(k);
            } else if (PageSource.isImage(n)) {
                if (isCoverName(n)) s.coverFile = k; else directImages = true;
            }
        }
        if (s.chapters.isEmpty()) {
            if (!directImages) return null;
            s.chapters.add(f);          // the folder itself is a single chapter
        }
        Collections.sort(s.chapters, BY_NAME);
        return s;
    }

    static List<Series> scan(List<File> roots) {
        List<Series> out = new ArrayList<Series>();
        Set<String> seen = new HashSet<String>();
        for (File root : roots) {
            File[] kids = root.listFiles();
            if (kids == null) continue;
            for (File k : kids) {
                if (k.getName().startsWith(".")) continue;
                if (!seen.add(k.getAbsolutePath())) continue;
                Series s = seriesFrom(k);
                if (s != null) out.add(s);
            }
        }
        return out;
    }

    /** Previous (-1) / next (+1) chapter next to the given one, or null. */
    static File sibling(File chapter, int delta) {
        File parent = chapter.getParentFile();
        if (parent == null) return null;
        File[] kids = parent.listFiles();
        if (kids == null) return null;
        List<File> sibs = new ArrayList<File>();
        for (File f : kids) {
            String n = f.getName();
            if (n.startsWith(".")) continue;
            if (f.isDirectory() ? hasImages(f) : PageSource.isArchive(n)) sibs.add(f);
        }
        Collections.sort(sibs, BY_NAME);
        int i = sibs.indexOf(chapter);
        if (i < 0) return null;
        int j = i + delta;
        return (j >= 0 && j < sibs.size()) ? sibs.get(j) : null;
    }

    // -------------------------------------------------------------- read state

    static boolean isRead(SharedPreferences p, File ch) {
        return p.getBoolean("read_" + ch.getAbsolutePath(), false);
    }

    static int percent(SharedPreferences p, File ch) {
        return p.getInt("pct_" + ch.getAbsolutePath(), 0);
    }

    static void setRead(SharedPreferences p, File ch, boolean read) {
        String path = ch.getAbsolutePath();
        SharedPreferences.Editor e = p.edit().putBoolean("read_" + path, read);
        if (read) {
            e.putInt("pct_" + path, 100);
        } else {
            e.putInt("pct_" + path, 0).remove("pos_" + path);
        }
        e.apply();
    }

    static int readCount(SharedPreferences p, Series s) {
        int n = 0;
        for (File c : s.chapters) if (isRead(p, c)) n++;
        return n;
    }

    static long lastRead(SharedPreferences p, Series s) {
        return p.getLong("last_" + s.dir.getAbsolutePath(), 0L);
    }

    /** Which chapter the "Continue" button should open. */
    static File pickContinue(SharedPreferences p, Series s) {
        String last = p.getString("lastchap_" + s.dir.getAbsolutePath(), null);
        int idx = -1;
        if (last != null) {
            for (int i = 0; i < s.chapters.size(); i++) {
                if (s.chapters.get(i).getAbsolutePath().equals(last)) idx = i;
            }
        }
        if (idx >= 0) {
            File c = s.chapters.get(idx);
            if (!isRead(p, c)) return c;
            for (int i = idx + 1; i < s.chapters.size(); i++) {
                if (!isRead(p, s.chapters.get(i))) return s.chapters.get(i);
            }
        }
        for (File c : s.chapters) if (!isRead(p, c)) return c;
        return s.chapters.get(0);
    }

    // ----------------------------------------------------------------- storage

    /** True when the app may read shared storage (runtime permission / all-files access). */
    static boolean hasAccess(Context c) {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        if (Build.VERSION.SDK_INT >= 23) {
            return c.checkSelfPermission("android.permission.READ_EXTERNAL_STORAGE")
                    == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    private static void addSplit(List<String> out, String s) {
        if (s == null) return;
        for (String p : s.split(":")) if (p.length() > 0) out.add(p);
    }

    /** Internal storage first, then every readable SD card / USB volume we can find. */
    static List<File> volumes() {
        List<String> cands = new ArrayList<String>();
        cands.add(Environment.getExternalStorageDirectory().getAbsolutePath());
        addSplit(cands, System.getenv("SECONDARY_STORAGE"));
        addSplit(cands, System.getenv("EXTERNAL_STORAGE"));
        String[] fixed = {
                "/storage/emulated/0", "/storage/sdcard0", "/storage/sdcard1", "/storage/extSdCard",
                "/storage/external_SD", "/storage/usbotg", "/mnt/extSdCard", "/mnt/sdcard2",
                "/mnt/external_sd", "/mnt/ext_sdcard", "/mnt/sdcard/external_sd", "/removable/sdcard1"};
        for (String s : fixed) cands.add(s);

        File[] kids = new File("/storage").listFiles();
        if (kids != null) {
            for (File k : kids) {
                String n = k.getName();
                if (!n.equals("self") && !n.equals("emulated")) cands.add(k.getAbsolutePath());
            }
        }
        try {
            BufferedReader r = new BufferedReader(new FileReader("/proc/mounts"));
            try {
                String line;
                while ((line = r.readLine()) != null) {
                    String[] t = line.split(" ");
                    if (t.length < 3) continue;
                    String mp = t[1], fs = t[2];
                    if (!(mp.startsWith("/storage/") || mp.startsWith("/mnt/"))) continue;
                    if (!(fs.equals("vfat") || fs.equals("exfat") || fs.equals("texfat")
                            || fs.equals("ntfs") || fs.equals("sdcardfs") || fs.equals("fuse"))) continue;
                    String l = mp.toLowerCase(java.util.Locale.US);
                    if (l.contains("asec") || l.contains("obb") || l.contains("secure")
                            || l.contains("runtime") || l.contains("shell") || l.contains("media_rw")
                            || l.contains("/user")) continue;
                    cands.add(mp);
                }
            } finally {
                r.close();
            }
        } catch (Exception ignored) {
            // /proc/mounts not readable on some ROMs - the fixed list above still works
        }

        List<File> out = new ArrayList<File>();
        Set<String> seenPath = new HashSet<String>();
        Set<String> seenSpace = new HashSet<String>();
        for (String p : cands) {
            File f = new File(p);
            if (!f.isDirectory() || f.listFiles() == null) continue;
            String key;
            try { key = f.getCanonicalPath(); } catch (IOException e) { key = p; }
            if (!seenPath.add(key)) continue;
            long total = f.getTotalSpace();
            if (total > 0 && !seenSpace.add(total + "/" + (f.getFreeSpace() / (1024 * 1024)))) continue;  // alias of a volume already listed
            out.add(f);
        }
        return out;
    }

    static String volumeLabel(List<File> vols, File v) {
        int i = vols.indexOf(v);
        if (i == 0) return "Internal storage";
        return "SD card / USB  (" + v.getName() + ")";
    }

    // ------------------------------------------------------------------ covers

    interface CoverCallback {
        boolean stillWanted();
        void onCover(Bitmap b);
    }

    private interface Opener {
        InputStream open() throws IOException;
    }

    private static final int COVER_W = 240;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService COVER_POOL = Executors.newFixedThreadPool(2);
    private static final LruCache<String, Bitmap> COVERS =
            new LruCache<String, Bitmap>((int) (Runtime.getRuntime().maxMemory() / 10)) {
                @Override protected int sizeOf(String k, Bitmap v) {
                    return v.getRowBytes() * v.getHeight();
                }
            };

    static Bitmap cachedCover(Series s) {
        return COVERS.get(s.dir.getAbsolutePath());
    }

    static void loadCover(final Series s, final CoverCallback cb) {
        COVER_POOL.execute(new Runnable() {
            @Override public void run() {
                if (!cb.stillWanted()) return;
                final Bitmap b = decodeCover(s);
                if (b != null) COVERS.put(s.dir.getAbsolutePath(), b);
                MAIN.post(new Runnable() {
                    @Override public void run() { cb.onCover(b); }
                });
            }
        });
    }

    private static Bitmap decodeCover(Series s) {
        try {
            if (s.coverFile != null) {
                final File cf = s.coverFile;
                return decodeTop(new Opener() {
                    @Override public InputStream open() throws IOException {
                        return new FileInputStream(cf);
                    }
                });
            }
            final PageSource src = PageSource.create(s.chapters.get(0));
            try {
                if (src.names.isEmpty()) return null;
                return decodeTop(new Opener() {
                    @Override public InputStream open() throws IOException {
                        return src.open(0);
                    }
                });
            } finally {
                src.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    /** Decode a small cover; for very tall webtoon strips only the top part. */
    private static Bitmap decodeTop(Opener o) throws IOException {
        BitmapFactory.Options b = new BitmapFactory.Options();
        b.inJustDecodeBounds = true;
        InputStream in = o.open();
        try {
            BitmapFactory.decodeStream(in, null, b);
        } finally {
            close(in);
        }
        int w = b.outWidth, h = b.outHeight;
        if (w <= 0 || h <= 0) return null;

        int sample = 1;
        while (w / (sample * 2) >= COVER_W) sample *= 2;
        BitmapFactory.Options d = new BitmapFactory.Options();
        d.inPreferredConfig = Bitmap.Config.RGB_565;
        d.inSampleSize = sample;

        int cropH = w * 3 / 2;
        if (h > cropH * 5 / 4) {
            try {
                InputStream ri = o.open();
                try {
                    BitmapRegionDecoder r = BitmapRegionDecoder.newInstance(ri, false);
                    try {
                        return r.decodeRegion(new Rect(0, 0, w, cropH), d);
                    } finally {
                        r.recycle();
                    }
                } finally {
                    close(ri);
                }
            } catch (Throwable ignored) {
                // fall through to a heavier-sampled full decode
            }
            while (Math.max(w, h) / sample > 1600) sample *= 2;
            d.inSampleSize = sample;
        }
        InputStream in2 = o.open();
        try {
            return BitmapFactory.decodeStream(in2, null, d);
        } finally {
            close(in2);
        }
    }
}
