package com.local.avplayer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

/**
 * 关于 + 在线更新。主界面和播放器共用。
 */
public class About {

    public static String versionName(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return pi.versionName;
        } catch (Throwable t) {
            return "?";
        }
    }

    public static int versionCode(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return pi.versionCode;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** @param extra 额外说明（播放器里可传当前数据源方式），可为 null */
    public static void show(final Activity act, String extra) {
        if (act == null || act.isFinishing()) return;
        String msg = "版本：v" + versionName(act) + "（build " + versionCode(act) + "）\n"
                + "包名：" + act.getPackageName() + "\n"
                + "设备：" + DeviceProfile.describe(act) + "\n"
                + "系统：Android " + Build.VERSION.RELEASE
                + "（API " + Build.VERSION.SDK_INT + "）\n";
        if (extra != null && extra.length() > 0) {
            msg += "当前读取方式：" + extra + "\n";
        }
        msg += "\n开源地址：\n" + Updater.REPO_URL;
        new AlertDialog.Builder(act)
                .setTitle("关于 本地播放器")
                .setMessage(msg)
                .setPositiveButton("检查更新", (d, w) -> checkUpdate(act))
                .setNeutralButton("打开项目主页", (d, w) -> openUrl(act, Updater.REPO_URL))
                .setNegativeButton("关闭", null)
                .show();
    }

    public static void checkUpdate(final Activity act) {
        if (act == null || act.isFinishing()) return;
        final String cur = versionName(act);
        final Handler ui = new Handler(Looper.getMainLooper());
        final android.widget.Toast[] wait = new android.widget.Toast[1];
        wait[0] = android.widget.Toast.makeText(act, "正在检查更新…", android.widget.Toast.LENGTH_SHORT);
        wait[0].show();
        Updater.check(ui, cur, (ok, latest, hasNew, message) -> {
            if (act.isFinishing()) return;
            if (!ok) {
                new AlertDialog.Builder(act)
                        .setTitle("检查更新失败")
                        .setMessage(message + "\n\n当前版本：v" + cur
                                + "\n也可以手动访问发布页查看：\n" + Updater.RELEASE_PAGE)
                        .setPositiveButton("打开发布页", (d, w) -> openUrl(act, Updater.RELEASE_PAGE))
                        .setNegativeButton("关闭", null)
                        .show();
                return;
            }
            if (hasNew) {
                new AlertDialog.Builder(act)
                        .setTitle("发现新版本 v" + latest)
                        .setMessage("当前版本：v" + cur + "\n最新版本：v" + latest
                                + "\n\n下载新版安装包覆盖安装即可，收藏和播放记录都会保留。")
                        .setPositiveButton("打开下载页", (d, w) -> openUrl(act, Updater.RELEASE_PAGE))
                        .setNegativeButton("以后再说", null)
                        .show();
            } else {
                new AlertDialog.Builder(act)
                        .setTitle("已是最新版本")
                        .setMessage("当前 v" + cur + "，远端最新 v" + latest + "。")
                        .setPositiveButton("打开发布页", (d, w) -> openUrl(act, Updater.RELEASE_PAGE))
                        .setNegativeButton("关闭", null)
                        .show();
            }
        });
    }

    public static void openUrl(Activity act, String url) {
        try {
            act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Throwable t) {
            android.widget.Toast.makeText(act, "没有可用的浏览器：\n" + url,
                    android.widget.Toast.LENGTH_LONG).show();
        }
    }
}