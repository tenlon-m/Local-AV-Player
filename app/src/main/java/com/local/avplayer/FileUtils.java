package com.local.avplayer;

import java.util.Locale;

/**
 * 通用工具：扩展名判断、时长/大小格式化、自然排序等。
 */
public final class FileUtils {

    private FileUtils() {
    }

    public static final String[] AUDIO_EXT = {
            "mp3", "m4a", "aac", "wav", "flac", "ogg", "opus", "wma", "amr", "ape",
            "mka", "mid", "midi", "ac3", "dts", "aiff", "aif", "wv", "mp2", "mpga",
            "ra", "tta", "dsf", "dff", "m4b", "oga", "spx", "mpc", "3ga"
    };

    public static final String[] VIDEO_EXT = {
            "mp4", "mkv", "avi", "mov", "wmv", "flv", "ts", "m2ts", "mts", "mpg",
            "mpeg", "rmvb", "rm", "webm", "3gp", "3g2", "vob", "f4v", "asf", "m4v",
            "divx", "ogv", "mxf", "dat", "tp", "trp", "rec", "m2v", "m1v", "ivf"
    };

    public static String ext(String path) {
        if (path == null) return "";
        int slash = path.lastIndexOf('/');
        int dot = path.lastIndexOf('.');
        if (dot < 0 || dot < slash) return "";
        String e = path.substring(dot + 1);
        if (e.length() > 6) return "";
        return e.toLowerCase(Locale.ROOT);
    }

    public static boolean isVideoPath(String path) {
        String e = ext(path);
        if (e.isEmpty()) return false;
        for (String s : VIDEO_EXT) {
            if (s.equals(e)) return true;
        }
        return false;
    }

    public static boolean isAudioPath(String path) {
        String e = ext(path);
        if (e.isEmpty()) return false;
        for (String s : AUDIO_EXT) {
            if (s.equals(e)) return true;
        }
        return false;
    }

    public static String fileName(String path) {
        if (path == null) return "";
        int i = path.lastIndexOf('/');
        return i < 0 ? path : path.substring(i + 1);
    }

    public static String stripExt(String name) {
        if (name == null) return "";
        int i = name.lastIndexOf('.');
        if (i <= 0) return name;
        return name.substring(0, i);
    }

    public static String parentOf(String path) {
        if (path == null) return "";
        int i = path.lastIndexOf('/');
        if (i <= 0) return "/";
        return path.substring(0, i);
    }

    /**
     * 歌词备用副本的文件名（不带目录）。
     * 歌曲目录写不进去时（Android 10+ 分区存储），歌词会以这个名字
     * 存到应用自己的目录里，保证不同文件夹下的同名歌曲不会互相覆盖。
     */
    public static String lyricKey(String audioPath) {
        if (audioPath == null) return "";
        String p = audioPath.replace('\\', '/');
        String base = stripExt(fileName(p));
        // 清掉文件名里可能出现的非法字符
        base = base.replaceAll("[:\\\\/*?\"<>|\\r\\n\\t]", "_");
        String h = Integer.toHexString(p.hashCode());
        return base + "-" + h + ".lrc";
    }

    /** 目录显示名（存储根目录用中文标识，便于车机/电视上识别） */
    public static String folderLabel(String folder) {
        if (folder == null || folder.isEmpty()) return "未知目录";
        String p = folder.endsWith("/") && folder.length() > 1
                ? folder.substring(0, folder.length() - 1) : folder;
        String name = fileName(p);
        if (name == null || name.isEmpty()) return p;
        if (p.equals("/sdcard") || p.equals("/storage/emulated/0")
                || p.equals("/mnt/sdcard")) {
            return "内部存储";
        }
        if (!p.contains("/") || p.matches("/storage/[A-Za-z0-9\\-]+")) {
            return "存储卡";
        }
        return name;
    }

    public static String formatDuration(long ms) {
        if (ms <= 0) return "--:--";
        long total = ms / 1000;
        long h = total / 3600;
        long m = (total % 3600) / 60;
        long s = total % 60;
        if (h > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        }
        return String.format(Locale.US, "%02d:%02d", m, s);
    }

    public static String formatSize(long bytes) {
        if (bytes <= 0) return "0 B";
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(Locale.US, "%.0f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb);
        double gb = mb / 1024.0;
        return String.format(Locale.US, "%.2f GB", gb);
    }

    /** 从文件名猜测 "歌手 - 歌名" */
    public static String guessArtist(String nameNoExt) {
        if (nameNoExt == null) return "";
        String[] seps = {" - ", " – ", " — ", "-"};
        for (String sep : seps) {
            int i = nameNoExt.indexOf(sep);
            if (i > 0 && i < nameNoExt.length() - sep.length()) {
                String left = nameNoExt.substring(0, i).trim();
                if (left.length() > 0 && left.length() <= 40) return left;
            }
        }
        return "";
    }

    public static String guessTitle(String nameNoExt) {
        String artist = guessArtist(nameNoExt);
        if (artist.isEmpty()) return nameNoExt;
        int i = nameNoExt.indexOf(artist);
        String rest = nameNoExt.substring(i + artist.length()).trim();
        while (rest.startsWith("-") || rest.startsWith("–") || rest.startsWith("—")) {
            rest = rest.substring(1).trim();
        }
        return rest.isEmpty() ? nameNoExt : rest;
    }

    /** 自然排序：让 "第2集" 排在 "第10集" 前面 */
    public static int naturalCompare(String s1, String s2) {
        if (s1 == null) s1 = "";
        if (s2 == null) s2 = "";
        int n1 = s1.length();
        int n2 = s2.length();
        int i = 0;
        int j = 0;
        while (i < n1 && j < n2) {
            char c1 = s1.charAt(i);
            char c2 = s2.charAt(j);
            if (isDigit(c1) && isDigit(c2)) {
                int b1 = i;
                int b2 = j;
                while (i < n1 && isDigit(s1.charAt(i))) i++;
                while (j < n2 && isDigit(s2.charAt(j))) j++;
                int r = compareNumber(s1.substring(b1, i), s2.substring(b2, j));
                if (r != 0) return r;
            } else {
                char l1 = Character.toLowerCase(c1);
                char l2 = Character.toLowerCase(c2);
                if (l1 != l2) return l1 - l2;
                i++;
                j++;
            }
        }
        return (n1 - i) - (n2 - j);
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static int compareNumber(String a, String b) {
        int ia = 0;
        int ib = 0;
        while (ia < a.length() - 1 && a.charAt(ia) == '0') ia++;
        while (ib < b.length() - 1 && b.charAt(ib) == '0') ib++;
        String x = a.substring(ia);
        String y = b.substring(ib);
        if (x.length() != y.length()) return x.length() - y.length();
        return x.compareTo(y);
    }
}