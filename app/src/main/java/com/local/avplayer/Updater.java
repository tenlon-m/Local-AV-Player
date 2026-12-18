package com.local.avplayer;

import android.os.Handler;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 在线更新检查：读取 GitHub Releases 的最新版本号并与本机版本比较。
 * 只用 framework 的 HttpURLConnection + org.json，不引入任何第三方库。
 */
public class Updater {

    private static final String TAG = "Updater";

    /** 项目仓库（发布新版本时在 Releases 里打 tag，例如 v1.7） */
    public static final String REPO = "tenlon-m/Local-AV-Player";
    public static final String REPO_URL = "https://github.com/" + REPO;
    public static final String RELEASE_API = "https://api.github.com/repos/" + REPO + "/releases/latest";
    public static final String RELEASE_PAGE = REPO_URL + "/releases/latest";

    /**
     * 国内网络访问 GitHub 经常被拦，这里按顺序逐个尝试：
     * 直连 → gh-proxy.com → ghproxy.net（镜像只是把原地址拼在前面，返回内容完全一样）
     */
    private static final String[] API_CANDIDATES = {
            RELEASE_API,
            "https://gh-proxy.com/" + RELEASE_API,
            "https://ghproxy.net/" + RELEASE_API
    };

    /** 下载安装包时的前缀候选，第一个是直连 */
    private static final String[] DL_PREFIX = {
            "",
            "https://gh-proxy.com/",
            "https://ghproxy.net/"
    };

    public interface Callback {
        /**
         * @param ok      网络与接口是否成功
         * @param latest  远端版本号（已去掉 v 前缀，可能为 null）
         * @param hasNew  是否有更新
         * @param message 失败原因或说明
         * @param apkUrl  发布页里 apk 附件的直链，可能为 null（没有附件时退回打开发布页）
         */
        void onResult(boolean ok, String latest, boolean hasNew, String message, String apkUrl);
    }

    public static void check(final Handler ui, final String currentVersion, final Callback cb) {
        new Thread(() -> {
            boolean ok = false;
            String latest = null;
            String apkUrl = null;
            String msg = "";
            String lastErr = "";
            for (String api : API_CANDIDATES) {
                HttpURLConnection conn = null;
                try {
                    URL url = new URL(api);
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setConnectTimeout(8000);
                    conn.setReadTimeout(10000);
                    conn.setInstanceFollowRedirects(true);
                    conn.setRequestProperty("Accept", "application/vnd.github+json");
                    conn.setRequestProperty("User-Agent", "LocalAVPlayer");
                    int code = conn.getResponseCode();
                    if (code == 200) {
                        StringBuilder sb = new StringBuilder();
                        try (BufferedReader br = new BufferedReader(
                                new InputStreamReader(conn.getInputStream(), "UTF-8"))) {
                            String line;
                            while ((line = br.readLine()) != null) sb.append(line);
                        }
                        JSONObject o = new JSONObject(sb.toString());
                        latest = o.optString("tag_name", "");
                        if (latest.startsWith("v") || latest.startsWith("V")) {
                            latest = latest.substring(1);
                        }
                        ok = latest.length() > 0;
                        if (!ok) msg = "发布信息里没有版本号";
                        apkUrl = pickApk(o);
                        break;
                    } else if (code == 404) {
                        msg = "仓库还没有发布版本";
                        break;
                    } else {
                        lastErr = "服务器返回 " + code;
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "check failed via " + api, t);
                    lastErr = "连不上（" + t.getClass().getSimpleName() + "）";
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
            if (!ok && msg.length() == 0) {
                msg = "直连和镜像都没能访问 GitHub。" + (lastErr.length() > 0 ? "最后错误：" + lastErr : "");
            }
            final boolean fOk = ok;
            final String fLatest = latest;
            final String fMsg = msg;
            final String fApk = apkUrl;
            final boolean hasNew = ok && compare(fLatest, currentVersion) > 0;
            ui.post(() -> cb.onResult(fOk, fLatest, hasNew, fMsg, fApk));
        }, "update-check").start();
    }

    /** 从 release json 里挑出 apk 附件直链（优先 .apk，其次最大附件） */
    private static String pickApk(JSONObject release) {
        try {
            org.json.JSONArray arr = release.optJSONArray("assets");
            if (arr == null || arr.length() == 0) return null;
            String best = null;
            long bestSize = -1;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject a = arr.optJSONObject(i);
                if (a == null) continue;
                String name = a.optString("name", "");
                String url = a.optString("browser_download_url", "");
                if (url.length() == 0) continue;
                long size = a.optLong("size", 0);
                boolean isApk = name.toLowerCase().endsWith(".apk");
                if (isApk && size >= bestSize) {
                    best = url;
                    bestSize = size;
                }
            }
            return best;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 下载进度回调（0~100，-1 表示长度未知） */
    public interface DownloadCallback {
        void onProgress(int percent);

        void onDone(boolean ok, String message);
    }

    /**
     * 把安装包下载到应用自己的目录（不需要任何存储权限）。
     * 直连失败会自动换镜像重下，最多试 {@link #DL_PREFIX} 里的几个源。
     *
     * @param dest 目标文件
     */
    public static void download(final String url, final java.io.File dest,
                                final DownloadCallback cb) {
        new Thread(() -> {
            String err = null;
            boolean ok = false;
            for (int i = 0; i < DL_PREFIX.length; i++) {
                String full = DL_PREFIX[i] + url;
                HttpURLConnection conn = null;
                java.io.InputStream in = null;
                java.io.FileOutputStream out = null;
                try {
                    URL u = new URL(full);
                    conn = (HttpURLConnection) u.openConnection();
                    conn.setConnectTimeout(10000);
                    conn.setReadTimeout(30000);
                    conn.setInstanceFollowRedirects(true);
                    conn.setRequestProperty("User-Agent", "LocalAVPlayer");
                    conn.setRequestProperty("Accept", "application/octet-stream");
                    int code = conn.getResponseCode();
                    if (code != 200) {
                        err = "服务器返回 " + code;
                    } else {
                        long total = conn.getContentLength();
                        in = conn.getInputStream();
                        java.io.File dir = dest.getParentFile();
                        if (dir != null && !dir.exists()) dir.mkdirs();
                        out = new java.io.FileOutputStream(dest);
                        byte[] buf = new byte[32 * 1024];
                        long got = 0;
                        int n;
                        int lastPct = -1;
                        while ((n = in.read(buf)) > 0) {
                            out.write(buf, 0, n);
                            got += n;
                            if (total > 0) {
                                int pct = (int) (got * 100 / total);
                                if (pct != lastPct) {
                                    lastPct = pct;
                                    if (cb != null) cb.onProgress(pct);
                                }
                            }
                        }
                        out.flush();
                        ok = got > 0;
                        if (!ok) err = "下载到的内容为空";
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "download failed via " + full, t);
                    err = "下载失败：" + t.getClass().getSimpleName();
                } finally {
                    try {
                        if (out != null) out.close();
                    } catch (Throwable ignored) {
                    }
                    try {
                        if (in != null) in.close();
                    } catch (Throwable ignored) {
                    }
                    if (conn != null) conn.disconnect();
                }
                if (ok) break;
                // 这一路失败：把残缺文件清掉，换下一个源
                try {
                    if (dest.exists()) dest.delete();
                } catch (Throwable ignored) {
                }
            }
            final boolean fOk = ok;
            final String fErr = err == null ? "" : err;
            if (cb != null) cb.onDone(fOk, fErr);
        }, "update-download").start();
    }

    /** 版本号比较：1.10 > 1.9，返回 >0 表示 a 更新 */
    public static int compare(String a, String b) {
        int[] va = parse(a);
        int[] vb = parse(b);
        for (int i = 0; i < 3; i++) {
            if (va[i] != vb[i]) return va[i] > vb[i] ? 1 : -1;
        }
        return 0;
    }

    private static int[] parse(String s) {
        int[] out = new int[]{0, 0, 0};
        if (s == null) return out;
        s = s.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        String[] parts = s.split("[^0-9]+");
        int k = 0;
        for (String p : parts) {
            if (p.length() == 0) continue;
            if (k >= 3) break;
            try {
                out[k++] = Integer.parseInt(p);
            } catch (Throwable ignored) {
                k++;
            }
        }
        return out;
    }
}