package com.local.avplayer;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 媒体库：扫描系统媒体库 + 遍历存储目录，负责收藏、排序、扫描结果缓存。
 * 扫描必须在子线程调用 {@link #scan(ScanListener)}。
 */
public class MediaLibrary {

    private static final String TAG = "MediaLibrary";
    private static final String PREF = "avplayer_prefs";
    private static final String KEY_FAV = "favorites";
    private static final String KEY_HIDDEN = "hidden_paths";
    private static final String KEY_SORT = "sort_mode";
    private static final String KEY_LAST_SCAN = "last_scan";

    public interface ScanListener {
        void onStage(String stage);

        void onProgress(int count, String currentPath);
    }

    private static MediaLibrary instance;

    private final Context appCtx;
    private final SharedPreferences prefs;

    private volatile List<MediaItem> items = Collections.emptyList();

    private MediaLibrary(Context c) {
        appCtx = c.getApplicationContext();
        prefs = appCtx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    public static synchronized MediaLibrary get(Context c) {
        if (instance == null) {
            instance = new MediaLibrary(c);
        }
        return instance;
    }

    public List<MediaItem> items() {
        return items;
    }

    /**
     * 按文件路径反查 MediaStore 的 content:// URI。
     * 部分设备（尤其鸿蒙电视、Android 11+ 的受限存储）第三方应用直接读路径会失败，
     * 但通过系统媒体库给的 content URI 可以正常播放。
     */
    public static Uri findContentUri(Context ctx, String path) {
        if (ctx == null || path == null || path.length() == 0) return null;
        Cursor c = null;
        try {
            Uri base = MediaStore.Files.getContentUri("external");
            c = ctx.getContentResolver().query(base,
                    new String[]{MediaStore.MediaColumns._ID},
                    MediaStore.MediaColumns.DATA + "=?",
                    new String[]{path}, null);
            if (c != null && c.moveToFirst()) {
                long id = c.getLong(0);
                return android.content.ContentUris.withAppendedId(base, id);
            }
        } catch (Throwable t) {
            Log.w(TAG, "findContentUri failed: " + path, t);
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    public boolean isEmpty() {
        return items.isEmpty();
    }

    public long lastScanTime() {
        return prefs.getLong(KEY_LAST_SCAN, 0L);
    }

    // ------------------------------------------------------------------ 排序

    public int sortMode() {
        return prefs.getInt(KEY_SORT, 0);
    }

    public void setSortMode(int mode) {
        prefs.edit().putInt(KEY_SORT, mode).apply();
    }

    public static String sortLabel(int mode) {
        switch (mode) {
            case 1:
                return "时间";
            case 2:
                return "大小";
            default:
                return "名称";
        }
    }

    public static void sortItems(List<MediaItem> list, final int mode) {
        Comparator<MediaItem> cmp = new Comparator<MediaItem>() {
            @Override
            public int compare(MediaItem a, MediaItem b) {
                if (mode == 1) {
                    if (a.modified != b.modified) return a.modified > b.modified ? -1 : 1;
                    return FileUtils.naturalCompare(a.name, b.name);
                }
                if (mode == 2) {
                    if (a.size != b.size) return a.size > b.size ? -1 : 1;
                    return FileUtils.naturalCompare(a.name, b.name);
                }
                return FileUtils.naturalCompare(a.name, b.name);
            }
        };
        Collections.sort(list, cmp);
    }

    // ------------------------------------------------------------------ 收藏

    public Set<String> favorites() {
        Set<String> raw = prefs.getStringSet(KEY_FAV, null);
        if (raw == null) return new HashSet<>();
        return new HashSet<>(raw);
    }

    public int favoriteCount() {
        return favorites().size();
    }

    public boolean isFavorite(String path) {
        return favorites().contains(path);
    }

    /** @return true 表示加入收藏，false 表示取消收藏 */
    public boolean toggleFavorite(String path) {
        Set<String> set = favorites();
        boolean added;
        if (set.contains(path)) {
            set.remove(path);
            added = false;
        } else {
            set.add(path);
            added = true;
        }
        prefs.edit().putStringSet(KEY_FAV, set).apply();
        return added;
    }

    /** 直接取消收藏（删除文件后清理用），没有收藏时什么也不做 */
    public void removeFavorite(String path) {
        if (path == null) return;
        Set<String> set = favorites();
        if (set.remove(path)) prefs.edit().putStringSet(KEY_FAV, set).apply();
    }

    public List<MediaItem> favoritesItems() {
        Set<String> fav = favorites();
        Set<String> hid = hidden();
        List<MediaItem> out = new ArrayList<>();
        HashSet<String> added = new HashSet<>();
        for (MediaItem m : items) {
            if (fav.contains(m.path) && !hid.contains(m.path)) {
                out.add(m);
                added.add(m.path);
            }
        }
        // 收藏但当前扫描不到的（例如 SD 卡未挂载）也列出来，避免"收藏消失"
        for (String p : fav) {
            if (added.contains(p)) continue;
            if (hid.contains(p)) continue;
            if (!FileUtils.isAudioPath(p) && !FileUtils.isVideoPath(p)) continue;
            File f = new File(p);
            if (!f.exists()) continue;
            MediaItem m = new MediaItem(p, FileUtils.stripExt(FileUtils.fileName(p)),
                    f.length(), 0, f.lastModified(), FileUtils.isVideoPath(p));
            out.add(m);
        }
        sortItems(out, sortMode());
        return out;
    }

    // ------------------------------------------------------------------ 扫描

    public void scan(ScanListener listener) {
        long start = System.currentTimeMillis();
        ArrayList<MediaItem> found = new ArrayList<>();
        HashSet<String> seen = new HashSet<>();

        stage(listener, "正在读取系统媒体库…");
        try {
            queryTable(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, false, found, seen, listener);
            queryTable(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, found, seen, listener);
        } catch (Throwable t) {
            Log.w(TAG, "MediaStore scan failed", t);
        }
        publish(found);
        if (listener != null) listener.onProgress(found.size(), null);

        stage(listener, "正在搜索存储目录…");
        try {
            scanFolders(found, seen, listener);
        } catch (Throwable t) {
            Log.w(TAG, "file scan failed", t);
        }
        publish(found);

        prefs.edit().putLong(KEY_LAST_SCAN, System.currentTimeMillis()).apply();
        Log.i(TAG, "scan finished: " + found.size() + " items, "
                + (System.currentTimeMillis() - start) + "ms");
        stage(listener, "扫描完成，共 " + found.size() + " 个文件");
    }

    private static void stage(ScanListener l, String s) {
        if (l != null) l.onStage(s);
    }

    private void publish(ArrayList<MediaItem> list) {
        Set<String> hid = hidden();
        ArrayList<MediaItem> copy = new ArrayList<>(list.size());
        for (MediaItem m : list) {
            if (m != null && !hid.contains(m.path)) copy.add(m);
        }
        sortItems(copy, sortMode());
        items = Collections.unmodifiableList(copy);
    }

    // ------------------------------------------------------------------ 隐藏（不删文件，只是不入库）

    /** 被隐藏的文件路径集合（扫描时跳过，不再出现在曲库里） */
    public Set<String> hidden() {
        try {
            Set<String> raw = prefs.getStringSet(KEY_HIDDEN, null);
            return raw == null ? new HashSet<String>() : new HashSet<>(raw);
        } catch (Throwable t) {
            return new HashSet<>();
        }
    }

    public int hiddenCount() {
        return hidden().size();
    }

    public boolean isHidden(String path) {
        return path != null && hidden().contains(path);
    }

    /** 把文件从曲库隐藏，文件本身不动 */
    public void hide(String path) {
        if (path == null || path.length() == 0) return;
        Set<String> set = hidden();
        set.add(path);
        prefs.edit().putStringSet(KEY_HIDDEN, set).apply();
        forget(path);
    }

    /** 取消隐藏，下次扫描/刷新时重新出现 */
    public void unhide(String path) {
        if (path == null) return;
        Set<String> set = hidden();
        if (set.remove(path)) {
            prefs.edit().putStringSet(KEY_HIDDEN, set).apply();
        }
    }

    public void unhideAll() {
        prefs.edit().remove(KEY_HIDDEN).apply();
    }

    /** 立即从当前曲库列表里剔掉（不重新扫描） */
    public void forget(String path) {
        if (path == null) return;
        ArrayList<MediaItem> copy = new ArrayList<>();
        for (MediaItem m : items) {
            if (m != null && !path.equals(m.path)) copy.add(m);
        }
        items = Collections.unmodifiableList(copy);
    }

    private void queryTable(Uri uri, boolean video, List<MediaItem> out, Set<String> seen,
                            ScanListener listener) {
        String[] projection = {
                MediaStore.MediaColumns.DATA,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DURATION,
                MediaStore.MediaColumns.DATE_MODIFIED
        };
        Cursor c = null;
        try {
            c = appCtx.getContentResolver().query(uri, projection, null, null, null);
            if (c == null) return;
            int iData = c.getColumnIndex(MediaStore.MediaColumns.DATA);
            int iName = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME);
            int iSize = c.getColumnIndex(MediaStore.MediaColumns.SIZE);
            int iDur = c.getColumnIndex(MediaStore.MediaColumns.DURATION);
            int iMod = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED);
            if (iData < 0) return;
            int count = 0;
            while (c.moveToNext()) {
                String path = c.getString(iData);
                if (path == null || path.length() == 0) continue;
                if (FileUtils.ext(path).isEmpty()) continue;
                long size = iSize >= 0 ? c.getLong(iSize) : 0L;
                long dur = iDur >= 0 ? c.getLong(iDur) : 0L;
                long mod = iMod >= 0 ? c.getLong(iMod) * 1000L : 0L;
                if (size == 0 && dur == 0) continue;
                if (seen.contains(path)) continue;
                seen.add(path);
                String display = iName >= 0 ? c.getString(iName) : null;
                if (display == null || display.length() == 0) {
                    display = FileUtils.fileName(path);
                }
                String name = FileUtils.stripExt(display);
                out.add(new MediaItem(path, name, size, dur, mod, video));
                count++;
                if (listener != null && count % 60 == 0) {
                    listener.onProgress(out.size(), null);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "query failed: " + uri, t);
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 常用媒体目录，优先扫描，避免一上来就遍历整块存储 */
    private static final String[] PRIORITY_DIRS = {
            "Music", "音乐", "Movies", "Movie", "电影", "Video", "Videos", "视频",
            "Download", "Downloads", "下载", "DCIM", "Pictures", "图片", "Podcast",
            "Audio", "音频", "Recordings", "录音", "Media", "媒体", "Tencent"
    };

    private static final String[] SKIP_DIRS = {
            "android", "lost.dir", "system volume information", "$recycle.bin",
            ".thumbnails", "obb", "cache", "recovery", "firmware", "backup"
    };

    private void scanFolders(List<MediaItem> out, Set<String> seen, ScanListener listener) {
        List<File> roots = storageRoots();
        long deadline = System.currentTimeMillis() + 22000L;
        int[] budget = {40000};

        // 第一轮：常见媒体目录，深一点
        for (File root : roots) {
            File[] children = root.listFiles();
            if (children == null) continue;
            for (File child : children) {
                if (System.currentTimeMillis() > deadline || budget[0] <= 0) break;
                if (!child.isDirectory()) continue;
                String n = child.getName();
                for (String p : PRIORITY_DIRS) {
                    if (p.equalsIgnoreCase(n)) {
                        walk(child, 0, 5, out, seen, listener, deadline, budget);
                        break;
                    }
                }
            }
        }
        // 第二轮：存储根全盘浅扫，兜住自定义目录
        for (File root : roots) {
            if (System.currentTimeMillis() > deadline || budget[0] <= 0) break;
            walk(root, 0, 3, out, seen, listener, deadline, budget);
        }
    }

    private List<File> storageRoots() {
        LinkedHashSet<File> roots = new LinkedHashSet<>();
        try {
            File primary = Environment.getExternalStorageDirectory();
            if (primary != null && primary.isDirectory()) roots.add(primary);
        } catch (Throwable ignored) {
        }
        try {
            File[] dirs = appCtx.getExternalFilesDirs(null);
            if (dirs != null) {
                for (File d : dirs) {
                    if (d == null) continue;
                    File p = d;
                    // /storage/XXXX-XXXX/Android/data/<pkg>/files -> 上溯到存储卡根
                    for (int i = 0; i < 4 && p != null; i++) p = p.getParentFile();
                    if (p != null && p.isDirectory()) roots.add(p);
                }
            }
        } catch (Throwable ignored) {
        }
        return new ArrayList<>(roots);
    }

    private void walk(File root, int baseDepth, int maxDepth, List<MediaItem> out,
                      Set<String> seen, ScanListener listener, long deadline, int[] budget) {
        if (root == null || !root.isDirectory()) return;
        ArrayDeque<File> stack = new ArrayDeque<>();
        ArrayDeque<Integer> depths = new ArrayDeque<>();
        stack.push(root);
        depths.push(0);
        int added = 0;
        while (!stack.isEmpty()) {
            if (System.currentTimeMillis() > deadline || budget[0] <= 0) return;
            File dir = stack.pop();
            int depth = depths.pop();
            File[] children;
            try {
                children = dir.listFiles();
            } catch (Throwable t) {
                continue;
            }
            if (children == null) continue;
            for (File f : children) {
                budget[0]--;
                if (budget[0] <= 0) return;
                String fn = f.getName();
                if (fn.length() == 0 || fn.charAt(0) == '.') continue;
                try {
                    if (f.isDirectory()) {
                        if (depth + 1 > maxDepth) continue;
                        if (isSkipDir(fn)) continue;
                        stack.push(f);
                        depths.push(depth + 1);
                    } else {
                        long len = f.length();
                        if (len < 4096) continue;
                        String path = f.getAbsolutePath();
                        if (seen.contains(path)) continue;
                        boolean video = FileUtils.isVideoPath(path);
                        if (!video && !FileUtils.isAudioPath(path)) continue;
                        seen.add(path);
                        out.add(new MediaItem(path, FileUtils.stripExt(fn), len, 0,
                                f.lastModified(), video));
                        added++;
                        if (listener != null && added % 25 == 0) {
                            listener.onProgress(out.size(), f.getParent());
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static boolean isSkipDir(String name) {
        String n = name.toLowerCase();
        for (String s : SKIP_DIRS) {
            if (n.equals(s)) return true;
        }
        return false;
    }
}