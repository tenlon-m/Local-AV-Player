package com.local.avplayer;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/**
 * 歌词搜索与下载。
 *
 * 原则：**宁可没有，也绝不拿别的歌顶替**。
 * 只有「歌名严格匹配（文件名可为 歌名-歌手 或 歌手-歌名）+ 歌手匹配 + 时长接近 + 歌词头部 [ti:][ar:] 一致」
 * 才会落盘，任何一项对不上就放弃这一首。
 *
 * 数据源（依次尝试）：
 * 1. QQ 音乐  smartbox 搜索 + fcg_query_lyric_new 歌词
 * 2. 网易云音乐 搜索接口 + 歌词接口
 * 3. LRCLIB（国际库，英文歌友好）
 */
public final class LyricFetcher {

    private static final String TAG = "LyricFetcher";
    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    public static final int OK = 0;
    public static final int NONE = 1;
    public static final int FAIL = 2;
    /** 已下载成功，但因为写不进歌曲目录，保存在应用自己的目录（播放时同样会显示） */
    public static final int OK_PRIVATE = 3;

    /** 单首曲目最多花的时间，超时就不再换源，直接跳过 */
    private static final long PER_SONG_BUDGET_MS = 22000L;

    /** 写不进歌曲目录时的备用目录（Activity 启动时注入） */
    private static File fallbackDir;

    public static void setFallbackDir(File dir) {
        fallbackDir = dir;
    }

    /** 本轮失败/跳过原因明细（供界面展示，帮助定位“为什么一首都没下到”） */
    private static final List<String> NOTES = new ArrayList<>();

    public static List<String> notes() {
        synchronized (NOTES) {
            return new ArrayList<>(NOTES);
        }
    }

    private static void note(String s) {
        if (s == null) return;
        synchronized (NOTES) {
            if (NOTES.size() < 40) NOTES.add(s);
        }
    }

    /** 当前线程内：stat[0]=成功的 HTTP 请求数，stat[1]=失败的 HTTP 请求数 */
    private static final ThreadLocal<int[]> STAT = new ThreadLocal<int[]>() {
        @Override
        protected int[] initialValue() {
            return new int[2];
        }
    };

    /** 当前线程内：最后一次网络异常的文字描述，用于把“连不上”讲清楚 */
    private static final ThreadLocal<String> LAST_ERR = new ThreadLocal<>();

    /** 当前线程内：三个源一共返回了多少条搜索候选，用来区分“没匹配上”和“接口没给数据” */
    private static final ThreadLocal<int[]> HITS = new ThreadLocal<int[]>() {
        @Override
        protected int[] initialValue() {
            return new int[1];
        }
    };

    private LyricFetcher() {
    }

    public interface Listener {
        /** 扫描完成，共 need 首需要下载（0 表示都已有歌词） */
        void onTotal(int total, int scanned);

        /** 每首开始下载时回调（done 为已完成数） */
        void onProgress(int done, int total, String name);

        /** 全部结束：counts = {保存到歌曲目录, 保存到应用目录, 未找到, 失败} */
        void onDone(boolean cancelled, int[] counts);
    }

    // ------------------------------------------------------------------ 对外入口

    /** 已有歌词（同名 lrc/txt、目录内同名、应用目录副本、内嵌 USLT）就不算缺 */
    public static boolean hasLyric(File audio, long durationMs) {
        if (audio == null || !audio.isFile()) return true;
        try {
            Lyrics l = Lyrics.load(audio.getAbsolutePath(), durationMs);
            return l != null && !l.isEmpty();
        } catch (Throwable t) {
            // 读歌词出错不能当成“已有歌词”，否则整库都会被跳过
            return false;
        }
    }

    /** 曲库里缺歌词的音频（视频不参与） */
    public static List<MediaItem> missing(List<MediaItem> items) {
        List<MediaItem> out = new ArrayList<>();
        if (items == null) return out;
        for (MediaItem it : items) {
            if (it == null || it.video) continue;
            File f = new File(it.path);
            if (!f.isFile()) continue;
            if (hasLyric(f, it.duration)) continue;
            out.add(it);
        }
        return out;
    }

    /**
     * 后台批量下载。cancel[0] 置 true 可随时中止。
     */
    public static void download(final List<MediaItem> items, final boolean[] cancel,
                                final Listener listener) {
        new Thread(() -> {
            synchronized (NOTES) {
                NOTES.clear();
            }
            List<MediaItem> miss = missing(items);
            int scanned = items == null ? 0 : items.size();
            listener.onTotal(miss.size(), scanned);
            if (miss.isEmpty()) {
                listener.onDone(false, new int[]{0, 0, 0, 0});
                return;
            }
            int ok = 0, priv = 0, none = 0, fail = 0;
            for (int i = 0; i < miss.size(); i++) {
                if (cancel != null && cancel[0]) {
                    listener.onDone(true, new int[]{ok, priv, none, fail});
                    return;
                }
                MediaItem it = miss.get(i);
                listener.onProgress(i, miss.size(), FileUtils.stripExt(it.name));
                int r;
                try {
                    r = fetch(it);
                } catch (Throwable t) {
                    Log.w(TAG, "fetch failed: " + it.path, t);
                    note(FileUtils.stripExt(it.name) + "：出现异常 " + t.getClass().getSimpleName());
                    r = FAIL;
                }
                if (r == OK) ok++;
                else if (r == OK_PRIVATE) priv++;
                else if (r == NONE) none++;
                else fail++;
                try {
                    Thread.sleep(250); // 轻微限速，避免被接口限制
                } catch (InterruptedException ignored) {
                }
            }
            listener.onDone(false, new int[]{ok, priv, none, fail});
        }, "lyric-download").start();
    }

    /** 下载单首 */
    public static int fetch(MediaItem it) {
        if (it == null || it.path == null) return FAIL;
        File audio = new File(it.path);
        if (!audio.isFile()) {
            note(FileUtils.stripExt(it.name) + "：文件不存在");
            return FAIL;
        }
        File dir = audio.getParentFile();
        final String base = baseName(audio.getName());
        if (base.isEmpty()) return NONE;
        // 歌曲目录里已有同名歌词就跳过（不再重复下载）
        if (nonEmpty(new File(dir, base + ".lrc"))) return NONE;

        String[] ta = splitName(base);
        // 优先用文件里内嵌的标题/歌手（ID3 标签），它比文件名可靠
        String[] tags = embeddedTags(audio);
        List<String[]> pairs = new ArrayList<>();
        addPair(pairs, tags[0], tags[1]);
        if (ta[1].length() > 0) {
            addPair(pairs, ta[0], ta[1]);
            addPair(pairs, ta[1], ta[0]);
        } else {
            addPair(pairs, ta[0], "");
        }
        if (pairs.isEmpty()) {
            note(base + "：读不出歌名，无法搜索");
            return NONE;
        }

        long start = System.currentTimeMillis();
        int[] stat = STAT.get();
        stat[0] = 0;
        stat[1] = 0;
        LAST_ERR.remove();
        HITS.get()[0] = 0;
        String lrc = null;
        for (String[] pair : pairs) {
            if (System.currentTimeMillis() - start > PER_SONG_BUDGET_MS) break;
            lrc = trySources(pair[0], pair[1], it.duration, start);
            if (lrc != null) break;
        }
        if (lrc == null) {
            if (stat[0] == 0) {
                String e = LAST_ERR.get();
                note(base + "：连不上歌词网站（"
                        + (e == null || e.length() == 0 ? "网络不通或系统时间错误" : e) + "）");
                return FAIL;
            }
            if (HITS.get()[0] == 0) {
                note(base + "：歌词网站没有返回任何搜索结果（网络被拦截或接口有变动）");
                return FAIL;
            }
            note(base + "：搜索到 " + HITS.get()[0] + " 条候选，但没有歌名、歌手都对得上的");
            return NONE;
        }
        return save(audio, dir, base, lrc);
    }

    /**
     * 保存歌词：先写歌曲所在文件夹；没有写入权限（Android 10 以上分区存储）时
     * 改存到应用自己的目录，播放时同样能读到。
     */
    private static int save(File audio, File songDir, String base, String lrc) {
        if (songDir != null) {
            try {
                File t = new File(songDir, base + ".lrc");
                writeText(t, lrc);
                if (nonEmpty(t)) return OK;
            } catch (Throwable t) {
                Log.w(TAG, "write to song dir failed: " + songDir, t);
            }
        }
        File fb = fallbackDir;
        if (fb != null) {
            try {
                if (!fb.exists()) fb.mkdirs();
                File t = new File(fb, FileUtils.lyricKey(audio.getAbsolutePath()));
                writeText(t, lrc);
                if (nonEmpty(t)) return OK_PRIVATE;
            } catch (Throwable t) {
                Log.w(TAG, "write to app dir failed", t);
                note(base + "：写入失败 " + t.getClass().getSimpleName());
                return FAIL;
            }
        }
        note(base + "：没有写入权限，请在菜单里开启「所有文件访问权限」后重试");
        return FAIL;
    }

    private static boolean nonEmpty(File f) {
        try {
            return f != null && f.isFile() && f.length() > 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void addPair(List<String[]> pairs, String title, String artist) {
        if (title == null) return;
        String t = title.trim();
        if (t.length() == 0) return;
        if ("unknown".equalsIgnoreCase(t) || "<unknown>".equals(t)) return;
        String a = artist == null ? "" : artist.trim();
        if ("unknown".equalsIgnoreCase(a) || "<unknown>".equals(a)) a = "";
        String key = norm(t) + "|" + norm(a);
        for (String[] p : pairs) {
            if ((norm(p[0]) + "|" + norm(p[1])).equals(key)) return;
        }
        pairs.add(new String[]{t, a});
    }

    /** 读取音频内嵌的标题/歌手，读不到返回空串 */
    private static String[] embeddedTags(File f) {
        String[] res = new String[]{"", ""};
        android.media.MediaMetadataRetriever mmr = null;
        try {
            mmr = new android.media.MediaMetadataRetriever();
            mmr.setDataSource(f.getAbsolutePath());
            res[0] = nz(mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE));
            res[1] = nz(mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST));
        } catch (Throwable t) {
            Log.w(TAG, "read tags failed", t);
        } finally {
            try {
                if (mmr != null) mmr.release();
            } catch (Throwable ignored) {
            }
        }
        return res;
    }

    private static String nz(String s) {
        return s == null ? "" : s.trim();
    }

    /** 依次尝试三个源，返回通过校验的歌词文本（未通过返回 null） */
    private static String trySources(String title, String artist, long durationMs, long start) {
        try {
            String s = fromQQ(title, artist, durationMs);
            if (s != null) return s;
        } catch (Throwable t) {
            Log.w(TAG, "qq source failed", t);
        }
        if (System.currentTimeMillis() - start > PER_SONG_BUDGET_MS) return null;
        try {
            String s = fromWy(title, artist, durationMs);
            if (s != null) return s;
        } catch (Throwable t) {
            Log.w(TAG, "wy source failed", t);
        }
        if (System.currentTimeMillis() - start > PER_SONG_BUDGET_MS) return null;
        try {
            String s = fromLrclib(title, artist, durationMs);
            if (s != null) return s;
        } catch (Throwable t) {
            Log.w(TAG, "lrclib source failed", t);
        }
        return null;
    }

    // ------------------------------------------------------------------ QQ 音乐

    private static String fromQQ(String title, String artist, long durationMs) throws Exception {
        List<Cand> list = qqSearch(artist.length() == 0 ? title : title + " " + artist);
        if (list.isEmpty() && artist.length() > 0) list = qqSearch(title);
        Cand best = pickBest(list, title, artist, 0);
        if (best == null) return null;
        String lrc = qqLyric(best.id);
        if (!lyricOk(lrc, title, artist)) return null;
        return clean(lrc);
    }

    private static List<Cand> qqSearch(String kw) throws Exception {
        List<Cand> out = new ArrayList<>();
        String url = "https://c.y.qq.com/splcloud/fcgi-bin/smartbox_new.fcg?format=json&key=" + enc(kw);
        JSONObject o = new JSONObject(jsonOf(http(url, "https://y.qq.com/")));
        JSONObject data = o.optJSONObject("data");
        if (data == null) return out;
        JSONObject song = data.optJSONObject("song");
        if (song == null) return out;
        JSONArray arr = song.optJSONArray("itemlist");
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject it = arr.optJSONObject(i);
            if (it == null) continue;
            Cand c = new Cand();
            c.title = it.optString("name", "");
            c.artist = it.optString("singer", "");
            c.id = it.optString("mid", "");
            if (c.title.length() > 0 && c.id.length() > 0) out.add(c);
        }
        HITS.get()[0] += out.size();
        return out;
    }

    private static String qqLyric(String mid) throws Exception {
        String url = "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=" + enc(mid)
                + "&format=json&nobase64=1&g_tk=5381";
        String body = jsonOf(http(url, "https://y.qq.com/portal/player.html"));
        JSONObject o = new JSONObject(body);
        String lrc = o.optString("lyric", "");
        if (lrc.length() > 0 && lrc.indexOf('[') < 0) {
            // 个别情况下仍返回 base64
            String de = tryBase64(lrc);
            if (de != null) lrc = de;
        }
        return lrc;
    }

    // ------------------------------------------------------------------ 网易云

    private static String fromWy(String title, String artist, long durationMs) throws Exception {
        List<Cand> list = wySearch(artist.length() == 0 ? title : title + " " + artist);
        if (list.isEmpty() && artist.length() > 0) list = wySearch(title);
        Cand best = pickBest(list, title, artist, durationMs);
        if (best == null) return null;
        String lrc = wyLyric(best.id);
        if (!lyricOk(lrc, title, artist)) return null;
        return clean(lrc);
    }

    private static List<Cand> wySearch(String kw) throws Exception {
        List<Cand> out = new ArrayList<>();
        String url = "https://music.163.com/api/search/get/web?s=" + enc(kw) + "&type=1&limit=25";
        JSONObject o = new JSONObject(jsonOf(http(url, "https://music.163.com/")));
        JSONObject result = o.optJSONObject("result");
        if (result == null) return out;
        JSONArray songs = result.optJSONArray("songs");
        if (songs == null) return out;
        for (int i = 0; i < songs.length(); i++) {
            JSONObject s = songs.optJSONObject(i);
            if (s == null) continue;
            Cand c = new Cand();
            c.title = s.optString("name", "");
            c.id = String.valueOf(s.optLong("id", 0));
            c.durMs = s.optLong("duration", 0);
            JSONArray artists = s.optJSONArray("artists");
            StringBuilder sb = new StringBuilder();
            if (artists != null) {
                for (int k = 0; k < artists.length(); k++) {
                    JSONObject a = artists.optJSONObject(k);
                    if (a == null) continue;
                    if (sb.length() > 0) sb.append('/');
                    sb.append(a.optString("name", ""));
                }
            }
            c.artist = sb.toString();
            if (c.title.length() > 0 && !"0".equals(c.id)) out.add(c);
        }
        HITS.get()[0] += out.size();
        return out;
    }

    private static String wyLyric(String id) throws Exception {
        String url = "https://music.163.com/api/song/lyric?id=" + enc(id) + "&lv=1&kv=1&tv=-1";
        JSONObject o = new JSONObject(jsonOf(http(url, "https://music.163.com/")));
        JSONObject lrc = o.optJSONObject("lrc");
        return lrc == null ? "" : lrc.optString("lyric", "");
    }

    // ------------------------------------------------------------------ LRCLIB

    private static String fromLrclib(String title, String artist, long durationMs) throws Exception {
        String url = "https://lrclib.net/api/search?track_name=" + enc(title)
                + (artist.length() > 0 ? "&artist_name=" + enc(artist) : "");
        String body = http(url, "https://lrclib.net/");
        if (!body.trim().startsWith("[")) return null;
        JSONArray arr = new JSONArray(body);
        HITS.get()[0] += arr.length();
        Cand best = null;
        String bestLrc = null;
        int bestScore = 0;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String t = o.optString("trackName", "");
            String a = o.optString("artistName", "");
            long dur = o.optLong("duration", 0) * 1000L;
            int ts = titleScore(title, t);
            if (ts == 0) continue;
            if (artist.length() == 0 && ts < 100) continue;
            if (!artistOk(artist, a)) continue;
            if (!durOk(durationMs, dur)) continue;
            String lrc = o.optString("syncedLyrics", "");
            if (lrc.length() == 0) lrc = o.optString("plainLyrics", "");
            if (!lyricOk(lrc, title, artist)) continue;
            int score = ts + (artist.length() > 0 ? 30 : 0)
                    + (durationMs > 0 && dur > 0 ? 50 - (int) (Math.abs(durationMs - dur) / 1000) : 0);
            if (score > bestScore) {
                bestScore = score;
                best = new Cand();
                bestLrc = lrc;
            }
        }
        return best == null ? null : clean(bestLrc);
    }

    // ------------------------------------------------------------------ 匹配与校验

    private static class Cand {
        String title = "";
        String artist = "";
        String id = "";
        long durMs = 0;
    }

    /** 从候选中挑一个最稳的；有歧义（同名多个且没有歌手信息）就放弃 */
    private static Cand pickBest(List<Cand> list, String title, String artist, long durMs) {
        if (list == null || list.isEmpty()) return null;
        boolean noArtist = artist == null || norm(artist).length() == 0;
        if (noArtist) {
            // 没有歌手信息：只接受「歌名完全相同」的候选，且优先取搜索排序最靠前的那条
            // （QQ/网易的搜索排序把原唱排在最前，翻唱在后）
            for (Cand c : list) {
                if (titleScore(title, c.title) != 100) continue;
                if (!durOk(durMs, c.durMs)) continue;
                return c;
            }
            return null;
        }
        Cand best = null;
        int bestScore = 0;
        for (Cand c : list) {
            int ts = titleScore(title, c.title);
            if (ts == 0) continue;
            if (!artistOk(artist, c.artist)) continue;
            if (!durOk(durMs, c.durMs)) continue;
            int score = ts;
            if (artistExact(artist, c.artist)) score += 40;
            if (durMs > 0 && c.durMs > 0) score += Math.max(0, 40 - (int) (Math.abs(durMs - c.durMs) / 1000));
            if (score > bestScore) {
                bestScore = score;
                best = c;
            }
        }
        return best;
    }

    /** 100 = 完全相同；80 = 一方包含另一方且长度接近；0 = 不匹配 */
    static int titleScore(String local, String cand) {
        String a = norm(local);
        String b = norm(cand);
        if (a.length() == 0 || b.length() == 0) return 0;
        if (a.equals(b)) return 100;
        if (b.length() >= 3 && a.contains(b) && a.length() - b.length() <= 3) return 80;
        if (a.length() >= 3 && b.contains(a) && b.length() - a.length() <= 3) return 80;
        return 0;
    }

    /** 候选歌手（可能多人，用 / 、 , 分隔）里有一个与本地歌手对得上即可 */
    static boolean artistOk(String local, String cand) {
        String a = norm(local);
        if (a.length() == 0) return true; // 本地没有歌手信息时由 titleScore 严格性兜底
        String raw = cand == null ? "" : cand;
        String[] parts = raw.split("[/、,;&|]");
        for (String p : parts) {
            String b = norm(p);
            if (b.length() == 0) continue;
            if (b.equals(a)) return true;
            if (b.contains(a) || a.contains(b)) return true;
        }
        return false;
    }

    static boolean artistExact(String local, String cand) {
        String a = norm(local);
        if (a.length() == 0) return false;
        String[] parts = (cand == null ? "" : cand).split("[/、,;&|]");
        for (String p : parts) {
            if (norm(p).equals(a)) return true;
        }
        return false;
    }

    static boolean durOk(long localMs, long candMs) {
        if (localMs <= 0 || candMs <= 0) return true; // 时长未知时不作为否决条件
        return Math.abs(localMs - candMs) <= 12000L;
    }

    /** 歌词本身是否可信：要有时间轴、要排除占位文案、头部 ti/ar 要与本地一致 */
    static boolean lyricOk(String lrc, String title, String artist) {
        if (lrc == null) return false;
        String t = lrc.trim();
        if (t.length() == 0) return false;
        int tags = countTimeTags(t);
        if (tags < 3) return false;
        if (t.contains("纯音乐") && tags < 5) return false;
        if (t.contains("暂无歌词") || t.contains("沒有歌詞") || t.contains("歌词正在加载")) return false;
        String ti = metaTag(t, "ti");
        if (ti != null && ti.length() > 0 && titleScore(title, ti) == 0) return false;
        String ar = metaTag(t, "ar");
        if (ar != null && ar.length() > 0 && artist != null && norm(artist).length() > 0
                && !artistOk(artist, ar)) {
            return false;
        }
        return true;
    }

    private static int countTimeTags(String s) {
        int n = 0;
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '[' && i + 3 < s.length()
                    && Character.isDigit(s.charAt(i + 1))
                    && Character.isDigit(s.charAt(i + 2))
                    && s.charAt(i + 3) == ':') {
                n++;
                i += 4;
            } else {
                i++;
            }
        }
        return n;
    }

    private static String metaTag(String s, String key) {
        String tag = "[" + key + ":";
        int i = s.indexOf(tag);
        if (i < 0) return null;
        int end = s.indexOf(']', i);
        if (end < 0) return null;
        return s.substring(i + tag.length(), end).trim();
    }

    /** 规范化：小写、去括号内容、去标点与空格 */
    static String norm(String s) {
        if (s == null) return "";
        String t = s.toLowerCase();
        StringBuilder sb = new StringBuilder(t.length());
        int depth = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '(' || c == '[' || c == '【' || c == '（' || c == '〔') {
                depth++;
                continue;
            }
            if (c == ')' || c == ']' || c == '】' || c == '）' || c == '〕') {
                if (depth > 0) depth--;
                continue;
            }
            if (depth > 0) continue;
            if (Character.isLetterOrDigit(c)) sb.append(c);
        }
        String out = sb.toString();
        // 去掉 feat./ft. 之后的客串信息
        int f = out.indexOf("feat");
        if (f > 2) out = out.substring(0, f);
        int ft = out.indexOf("ft");
        if (ft > 2) out = out.substring(0, ft);
        return out;
    }

    // ------------------------------------------------------------------ 文件名拆解

    static String baseName(String n) {
        int d = n.lastIndexOf('.');
        return d > 0 ? n.substring(0, d) : n;
    }

    /** 返回 {第一段, 第二段}，第二段可能为空串 */
    static String[] splitName(String base) {
        // 去掉开头的曲目编号：03 - xxx / 03. xxx / 03 xxx
        String b = base.replaceAll("^\\s*(\\d{1,3}\\s*[.、\\-_]\\s*|\\d{1,3}\\s+)", "").trim();
        String[] res = new String[]{b, ""};
        int idx = sepIndex(b);
        if (idx > 0 && idx + 1 < b.length()) {
            String a = b.substring(0, idx).trim();
            String c = b.substring(idx + 1).trim();
            // 去掉分隔符本身
            a = a.replaceAll("[\\-–—－]+$", "").trim();
            c = c.replaceAll("^[\\-–—－]+", "").trim();
            if (a.length() > 0 && c.length() > 0) {
                res[0] = a;
                res[1] = c;
            }
        }
        return res;
    }

    private static int sepIndex(String s) {
        for (int i = 1; i < s.length() - 1; i++) {
            char c = s.charAt(i);
            if (c == '－' || c == '–' || c == '—' || c == '-' || c == '−') {
                return i;
            }
        }
        return -1;
    }

    // ------------------------------------------------------------------ 网络与文件

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return "";
        }
    }

    private static String http(String url, String referer) throws IOException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept-Encoding", "identity");
            if (referer != null) conn.setRequestProperty("Referer", referer);
            int code = conn.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            int total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > 4 * 1024 * 1024) break;
                bo.write(buf, 0, n);
            }
            in.close();
            STAT.get()[0]++;
            return new String(bo.toByteArray(), "UTF-8");
        } catch (IOException e) {
            STAT.get()[1]++;
            String m = e.getMessage();
            LAST_ERR.set(e.getClass().getSimpleName() + (m == null || m.length() == 0 ? "" : ": " + m));
            throw e;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** 去掉 JSONP 包裹，取最外层 JSON */
    private static String jsonOf(String body) {
        if (body == null) return "";
        int s = body.indexOf('{');
        int e = body.lastIndexOf('}');
        if (s >= 0 && e > s) return body.substring(s, e + 1);
        return body;
    }

    private static String tryBase64(String s) {
        try {
            byte[] raw = s.getBytes("UTF-8");
            String cleaned = s.replaceAll("[^A-Za-z0-9+/=]", "");
            byte[] data = android.util.Base64.decode(cleaned, android.util.Base64.DEFAULT);
            String t = new String(data, "UTF-8");
            return t.indexOf('[') >= 0 ? t : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 统一换行、去掉行尾空白、统一 UTF-8 内容 */
    private static String clean(String lrc) {
        String t = lrc.replace("\r\n", "\n").replace('\r', '\n');
        t = t.replace("\uFEFF", "");
        StringBuilder sb = new StringBuilder(t.length());
        String[] lines = t.split("\n");
        for (String line : lines) {
            String l = line.trim();
            if (l.length() == 0) continue;
            sb.append(l).append('\n');
        }
        return sb.toString();
    }

    private static void writeText(File f, String text) throws IOException {
        FileOutputStream out = new FileOutputStream(f);
        try {
            out.write(text.getBytes("UTF-8"));
            out.flush();
        } finally {
            try {
                out.close();
            } catch (Throwable ignored) {
            }
        }
    }
}