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

    public interface Callback {
        /**
         * @param ok      网络与接口是否成功
         * @param latest  远端版本号（已去掉 v 前缀，可能为 null）
         * @param hasNew  是否有更新
         * @param message 失败原因或说明
         */
        void onResult(boolean ok, String latest, boolean hasNew, String message);
    }

    public static void check(final Handler ui, final String currentVersion, final Callback cb) {
        new Thread(() -> {
            boolean ok = false;
            String latest = null;
            String msg = "";
            HttpURLConnection conn = null;
            try {
                URL url = new URL(RELEASE_API);
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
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
                } else if (code == 404) {
                    msg = "仓库还没有发布版本";
                } else {
                    msg = "服务器返回 " + code;
                }
            } catch (Throwable t) {
                Log.w(TAG, "check failed", t);
                msg = "网络不可用或无法访问 GitHub";
            } finally {
                if (conn != null) conn.disconnect();
            }
            final boolean fOk = ok;
            final String fLatest = latest;
            final String fMsg = msg;
            final boolean hasNew = ok && compare(fLatest, currentVersion) > 0;
            ui.post(() -> cb.onResult(fOk, fLatest, hasNew, fMsg));
        }, "update-check").start();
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