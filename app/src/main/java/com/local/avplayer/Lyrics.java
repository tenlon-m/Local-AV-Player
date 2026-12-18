package com.local.avplayer;

import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.RandomAccessFile;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 歌词加载：
 * 1. 同目录同名 .lrc / .LRC / .txt
 * 2. 同目录下文件名包含歌曲名的 .lrc（如“01-歌名.lrc”“歌名 - 歌手.lrc”）
 * 3. 音频文件内嵌歌词（MP3 的 ID3v2 USLT 帧）
 */
public final class Lyrics {

    private static final String TAG = "Lyrics";

    /** 歌曲目录写不进时，歌词副本所在的应用目录（由 Activity 启动时注入） */
    private static File fallbackDir;

    public static void setFallbackDir(File dir) {
        fallbackDir = dir;
    }

    /** 取某首歌曲在应用目录里的歌词副本（可能不存在） */
    public static File fallbackFile(String audioPath) {
        File d = fallbackDir;
        if (d == null || audioPath == null || audioPath.isEmpty()) return null;
        try {
            return new File(d, FileUtils.lyricKey(audioPath));
        } catch (Throwable t) {
            return null;
        }
    }

    public final long[] times;
    public final String[] lines;
    public final String source;

    Lyrics(long[] times, String[] lines, String source) {
        this.times = times;
        this.lines = lines;
        this.source = source;
    }

    public boolean isEmpty() {
        return lines == null || lines.length == 0;
    }

    public int size() {
        return lines == null ? 0 : lines.length;
    }

    /** 二分查找当前时间对应的歌词行下标，找不到返回 -1 */
    public int indexAt(long positionMs) {
        if (times == null || times.length == 0) return -1;
        int lo = 0;
        int hi = times.length - 1;
        int ans = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (times[mid] <= positionMs) {
                ans = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return ans;
    }

    // ------------------------------------------------------------ 加载入口

    public static Lyrics load(String audioPath, long durationMs) {
        try {
            File audio = new File(audioPath);
            File dir = audio.getParentFile();
            String base = FileUtils.stripExt(audio.getName());

            File lrc = findLrcFile(dir, base);
            if (lrc != null) {
                Lyrics l = parseLrc(readText(lrc), durationMs, lrc.getName());
                if (l != null && !l.isEmpty()) return l;
            }

            // 歌曲目录里没有，再看应用目录里的下载副本（分区存储下歌词会存到那里）
            File fb = fallbackFile(audioPath);
            if (fb != null && fb.isFile() && fb.length() > 0) {
                Lyrics l = parseLrc(readText(fb), durationMs, "下载歌词");
                if (l != null && !l.isEmpty()) return l;
            }

            Lyrics embedded = parseId3Lyrics(audioPath);
            if (embedded != null && !embedded.isEmpty()) return embedded;
        } catch (Throwable t) {
            Log.w(TAG, "load lyrics failed", t);
        }
        return new Lyrics(new long[0], new String[0], "");
    }

    private static File findLrcFile(File dir, String base) {
        if (dir == null || !dir.isDirectory()) return null;
        String[] exact = {
                base + ".lrc", base + ".LRC", base + ".Lrc",
                base + ".txt", base + ".TXT"
        };
        for (String name : exact) {
            File f = new File(dir, name);
            if (f.isFile() && f.length() > 0) return f;
        }
        // 目录内模糊匹配：取文件名里包含歌名、体积最小的 lrc
        File[] all = dir.listFiles();
        if (all == null) return null;
        String lowerBase = base.toLowerCase();
        File best = null;
        long bestLen = Long.MAX_VALUE;
        for (File f : all) {
            if (f == null || !f.isFile()) continue;
            String n = f.getName();
            String nl = n.toLowerCase();
            if (!nl.endsWith(".lrc") && !nl.endsWith(".txt")) continue;
            if (f.length() <= 0 || f.length() > 512 * 1024) continue;
            String stem = FileUtils.stripExt(nl);
            // 排除 "1.lrc" 这种过短的名字，否则一个短 lrc 会被误认成整个目录里所有歌的歌词
            if (stem.length() < 2 || lowerBase.length() < 2) continue;
            boolean hit;
            if (stem.contains(lowerBase)) {
                // 歌词文件名比歌名长，如 "01-晴天.lrc"、"晴天 - 周杰伦.lrc"
                hit = true;
            } else if (lowerBase.contains(stem)) {
                // 歌词文件名只是歌名的一部分，长度必须接近，避免 "晴天.lrc" 命中 "晴天娃娃的夏天"
                hit = stem.length() * 100 >= lowerBase.length() * 60;
            } else {
                hit = false;
            }
            if (hit) {
                if (f.length() < bestLen) {
                    best = f;
                    bestLen = f.length();
                }
            }
        }
        return best;
    }

    private static String readText(File f) throws Exception {
        byte[] data = new byte[(int) Math.min(f.length(), 512 * 1024)];
        FileInputStream in = new FileInputStream(f);
        try {
            int read = 0;
            while (read < data.length) {
                int n = in.read(data, read, data.length - read);
                if (n <= 0) break;
                read += n;
            }
            if (read < data.length) data = Arrays.copyOf(data, read);
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
        String text;
        try {
            text = Charset.forName("UTF-8").newDecoder().decode(java.nio.ByteBuffer.wrap(data)).toString();
            if (text.indexOf('\uFFFD') >= 0) throw new Exception("not utf8");
        } catch (Throwable t) {
            try {
                text = new String(data, Charset.forName("GBK"));
            } catch (Throwable t2) {
                text = new String(data, Charset.forName("ISO-8859-1"));
            }
        }
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        return text;
    }

    // ------------------------------------------------------------ LRC 解析

    private static Lyrics parseLrc(String text, long durationMs, String source) {
        if (text == null) return null;
        // 内嵌歌词常见多重 BOM，先清掉，否则首行无法识别时间标签
        text = text.replace("\uFEFF", "");
        List<long[]> stamps = new ArrayList<>();
        List<String> textsC = new ArrayList<>();
        List<String> plain = new ArrayList<>();

        String[] rawLines = text.split("\r\n|\n|\r");
        for (String raw : rawLines) {
            if (raw == null) continue;
            String line = raw.trim();
            if (line.length() == 0) continue;
            List<Long> lineTimes = new ArrayList<>();
            String content = line;
            // 行首可能有多个 [mm:ss.xx]
            while (content.startsWith("[")) {
                int end = content.indexOf(']');
                if (end < 0) break;
                String tag = content.substring(1, end);
                long ms = parseTimeTag(tag);
                if (ms >= 0) {
                    lineTimes.add(ms);
                    content = content.substring(end + 1).trim();
                } else {
                    // [ti:][ar:][al:][by:] 等元数据，整行丢弃
                    content = "";
                    break;
                }
            }
            if (content.length() == 0) continue;
            if (lineTimes.isEmpty()) {
                plain.add(content);
            } else {
                for (Long t : lineTimes) {
                    stamps.add(new long[]{t});
                    textsC.add(content);
                }
            }
        }

        // 纯文本歌词（无时间轴）：按总时长平均分配
        if (stamps.isEmpty() && !plain.isEmpty()) {
            long total = durationMs > 0 ? durationMs : plain.size() * 4000L;
            long step = Math.max(1500L, total / (plain.size() + 1));
            for (int i = 0; i < plain.size(); i++) {
                stamps.add(new long[]{step * i});
                textsC.add(plain.get(i));
            }
        }
        if (stamps.isEmpty()) return null;

        Integer[] order = new Integer[stamps.size()];
        for (int i = 0; i < order.length; i++) order[i] = i;
        final List<Long> sortKey = new ArrayList<>();
        for (long[] s : stamps) sortKey.add(s[0]);
        Arrays.sort(order, new Comparator<Integer>() {
            @Override
            public int compare(Integer a, Integer b) {
                return Long.compare(sortKey.get(a), sortKey.get(b));
            }
        });

        long[] times = new long[order.length];
        String[] lines = new String[order.length];
        for (int i = 0; i < order.length; i++) {
            times[i] = stamps.get(order[i])[0];
            lines[i] = textsC.get(order[i]);
        }
        return new Lyrics(times, lines, source);
    }

    /** 解析 [mm:ss]、[mm:ss.xx]、[mm:ss.xxx]、[hh:mm:ss.xx] */
    private static long parseTimeTag(String tag) {
        if (tag == null) return -1;
        int colon = tag.indexOf(':');
        if (colon <= 0) return -1;
        String mmStr = tag.substring(0, colon);
        String rest = tag.substring(colon + 1);
        String ssStr = rest;
        String frac = null;
        int dot = rest.indexOf('.');
        if (dot < 0) dot = rest.indexOf(':');
        if (dot >= 0) {
            ssStr = rest.substring(0, dot);
            frac = rest.substring(dot + 1);
        }
        try {
            long mm = Long.parseLong(mmStr.trim());
            long ss = Long.parseLong(ssStr.trim());
            long ms = 0;
            if (frac != null && frac.length() > 0) {
                String f = frac.replaceAll("[^0-9]", "");
                if (f.length() > 3) f = f.substring(0, 3);
                while (f.length() < 3) f = f + "0";
                ms = Long.parseLong(f);
            }
            return mm * 60000L + ss * 1000L + ms;
        } catch (Throwable t) {
            return -1;
        }
    }

    // ------------------------------------------------------------ 内嵌歌词（ID3v2 USLT）

    private static Lyrics parseId3Lyrics(String path) {
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(path, "r");
            byte[] head = new byte[10];
            if (raf.read(head) != 10) return null;
            if (head[0] != 'I' || head[1] != 'D' || head[2] != '3') return null;
            int ver = head[3] & 0xFF;
            int flags = head[5] & 0xFF;
            int size = ((head[6] & 0x7F) << 21)
                    | ((head[7] & 0x7F) << 14)
                    | ((head[8] & 0x7F) << 7)
                    | (head[9] & 0x7F);
            if (size <= 0 || size > 8 * 1024 * 1024) return null;
            long start = 10;
            if ((flags & 0x40) != 0 && ver >= 3) {
                byte[] ext = new byte[4];
                if (raf.read(ext) == 4) {
                    int extSize = ver == 4
                            ? (((ext[0] & 0x7F) << 21) | ((ext[1] & 0x7F) << 14)
                            | ((ext[2] & 0x7F) << 7) | (ext[3] & 0x7F))
                            : (((ext[0] & 0xFF) << 24) | ((ext[1] & 0xFF) << 16)
                            | ((ext[2] & 0xFF) << 8) | (ext[3] & 0xFF));
                    start += extSize;
                }
            }
            long end = 10 + size;
            long pos = start;
            while (pos < end - 10) {
                raf.seek(pos);
                byte[] fh = new byte[ver == 2 ? 6 : 10];
                if (raf.read(fh) != fh.length) break;
                String id;
                int frameSize;
                if (ver == 2) {
                    id = new String(fh, 0, 3, "ISO-8859-1");
                    frameSize = ((fh[3] & 0xFF) << 16) | ((fh[4] & 0xFF) << 8) | (fh[5] & 0xFF);
                } else {
                    id = new String(fh, 0, 4, "ISO-8859-1");
                    if (ver == 4) {
                        frameSize = ((fh[4] & 0x7F) << 21) | ((fh[5] & 0x7F) << 14)
                                | ((fh[6] & 0x7F) << 7) | (fh[7] & 0x7F);
                    } else {
                        frameSize = ((fh[4] & 0xFF) << 24) | ((fh[5] & 0xFF) << 16)
                                | ((fh[6] & 0xFF) << 8) | (fh[7] & 0xFF);
                    }
                }
                if (frameSize <= 0 || frameSize > 4 * 1024 * 1024) break;
                if ("USLT".equals(id) || "ULT".equals(id) || "TXXX".equals(id)) {
                    long bodyLen = Math.min(frameSize, 1024 * 1024);
                    byte[] body = new byte[(int) bodyLen];
                    raf.seek(pos + fh.length);
                    if (raf.read(body) == body.length) {
                        String text = "TXXX".equals(id) ? decodeTxxxLyrics(body) : decodeUslt(body);
                        if (text != null && text.trim().length() > 0) {
                            Lyrics l = parseLrc(text, 0, "内嵌歌词");
                            if (l != null && !l.isEmpty()) return l;
                            // 无时间轴的内嵌歌词：按行返回
                            return plainLyrics(text);
                        }
                    }
                    if (!"TXXX".equals(id)) break;
                }
                pos += fh.length + frameSize;
            }
        } catch (Throwable t) {
            Log.w(TAG, "id3 lyrics failed", t);
        } finally {
            if (raf != null) {
                try {
                    raf.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static String decodeUslt(byte[] body) {
        if (body.length < 5) return null;
        int idx = 4; // 跳过 encoding + 3 字节语言
        String all = decodeWithFallback(body, idx);
        if (all == null) return null;
        int sep = all.indexOf('\u0000');
        String text = sep >= 0 ? all.substring(sep + 1) : all;
        return text.replace("\u0000", "").trim();
    }

    /** TXXX 帧：部分软件（含 ffmpeg）把歌词写成 TXXX，描述符为 USLT/LYRICS */
    private static String decodeTxxxLyrics(byte[] body) {
        if (body.length < 3) return null;
        String all = decodeWithFallback(body, 1);
        if (all == null) return null;
        int sep = all.indexOf('\u0000');
        if (sep < 0) return null;
        String desc = all.substring(0, sep).trim().toLowerCase();
        if (!desc.equals("uslt") && !desc.equals("lyric") && !desc.equals("lyrics")
                && !desc.equals("unsyncedlyrics") && !desc.equals("unsynced lyrics")
                && !desc.equals("同步歌词") && !desc.equals("歌词")) {
            return null;
        }
        return all.substring(sep + 1).replace("\u0000", "").trim();
    }

    /** 按 encoding 字节解码；出现明显乱码时依次回退到其他编码 */
    private static String decodeWithFallback(byte[] body, int idx) {
        if (idx >= body.length) return null;
        int enc = body[0] & 0xFF;
        String[] order;
        if (enc == 1 || enc == 2) {
            order = new String[]{"UTF-16", "UTF-8", "GBK"};
        } else if (enc == 3) {
            order = new String[]{"UTF-8", "GBK", "UTF-16"};
        } else {
            order = new String[]{"ISO-8859-1", "GBK", "UTF-8"};
        }
        String best = null;
        for (String name : order) {
            String s;
            try {
                s = new String(body, idx, body.length - idx, Charset.forName(name));
            } catch (Throwable t) {
                continue;
            }
            if (best == null) best = s;
            if (!looksBroken(s)) return s;
        }
        return best;
    }

    private static boolean looksBroken(String s) {
        if (s == null || s.length() == 0) return true;
        int bad = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\uFFFD' || (c < 0x20 && c != '\n' && c != '\r' && c != '\t' && c != 0)) bad++;
        }
        return bad * 10 > s.length();
    }

    private static Lyrics plainLyrics(String text) {
        List<String> list = new ArrayList<>();
        Collections.addAll(list, text.split("\r\n|\n|\r"));
        while (!list.isEmpty() && list.get(0).trim().length() == 0) list.remove(0);
        while (!list.isEmpty() && list.get(list.size() - 1).trim().length() == 0) {
            list.remove(list.size() - 1);
        }
        if (list.isEmpty()) return null;
        long[] times = new long[list.size()];
        String[] lines = new String[list.size()];
        for (int i = 0; i < list.size(); i++) {
            times[i] = i * 4000L;
            lines[i] = list.get(i).trim();
        }
        return new Lyrics(times, lines, "内嵌歌词");
    }
}