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
        Updater.check(ui, cur, (ok, latest, hasNew, message, apkUrl) -> {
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
                                + "\n\n点「立即更新」会在后台下载安装包，下载完自动弹出安装界面；"
                                + "覆盖安装后收藏、播放记录都会保留。")
                        .setPositiveButton("立即更新", (d, w) -> startDownload(act, latest, apkUrl))
                        .setNeutralButton("打开发布页", (d, w) -> openUrl(act, Updater.RELEASE_PAGE))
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

    // ------------------------------------------------------------ 应用内自动更新

    /** 下载安装包 → 拉起系统安装器，全程不用浏览器、不用手动找文件 */
    private static void startDownload(final Activity act, final String version, final String apkUrl) {
        if (act == null || act.isFinishing()) return;
        if (apkUrl == null || apkUrl.length() == 0) {
            new AlertDialog.Builder(act)
                    .setTitle("没有可直接下载的安装包")
                    .setMessage("这次发布没有上传 apk 附件，请到发布页手动下载：\n"
                            + Updater.RELEASE_PAGE)
                    .setPositiveButton("打开发布页", (d, w) -> openUrl(act, Updater.RELEASE_PAGE))
                    .setNegativeButton("关闭", null)
                    .show();
            return;
        }
        java.io.File dir = act.getExternalFilesDir("update");
        if (dir == null) dir = new java.io.File(act.getFilesDir(), "update");
        if (!dir.exists()) dir.mkdirs();
        final java.io.File dest = new java.io.File(dir, "LocalAVPlayer-" + version + ".apk");
        // 上次已经下好了（比如刚去开了「允许安装未知应用」又回来），直接用，不再重复下载
        if (dest.isFile() && dest.length() > 100 * 1024) {
            installApk(act, dest);
            return;
        }
        // 先清掉以前版本的旧包，免得占空间
        try {
            java.io.File[] old = dir.listFiles();
            if (old != null) {
                for (java.io.File f : old) f.delete();
            }
        } catch (Throwable ignored) {
        }

        final AlertDialog[] dlg = new AlertDialog[1];
        dlg[0] = new AlertDialog.Builder(act)
                .setTitle("正在下载 v" + version)
                .setMessage("0%")
                .setCancelable(false)
                .setNegativeButton("取消", (d, w) -> {
                })
                .create();
        dlg[0].show();

        final Handler ui = new Handler(Looper.getMainLooper());
        Updater.download(apkUrl, dest, new Updater.DownloadCallback() {
            @Override
            public void onProgress(final int percent) {
                ui.post(() -> {
                    if (act.isFinishing()) return;
                    try {
                        if (dlg[0].isShowing()) dlg[0].setMessage(percent + "%");
                    } catch (Throwable ignored) {
                    }
                });
            }

            @Override
            public void onDone(final boolean ok, final String message) {
                ui.post(() -> {
                    if (act.isFinishing()) return;
                    try {
                        if (dlg[0].isShowing()) dlg[0].dismiss();
                    } catch (Throwable ignored) {
                    }
                    if (!ok) {
                        try {
                            dest.delete();
                        } catch (Throwable ignored) {
                        }
                        new AlertDialog.Builder(act)
                                .setTitle("下载失败")
                                .setMessage(message + "\n\n可以到发布页手动下载：\n"
                                        + Updater.RELEASE_PAGE)
                                .setPositiveButton("打开发布页", (d, w) -> openUrl(act, Updater.RELEASE_PAGE))
                                .setNegativeButton("关闭", null)
                                .show();
                        return;
                    }
                    installApk(act, dest);
                });
            }
        });
    }

    /** 拉起系统安装界面；没有「安装未知应用」权限时先引导去开 */
    public static void installApk(final Activity act, final java.io.File apk) {
        if (act == null || apk == null || !apk.isFile()) return;
        if (Build.VERSION.SDK_INT >= 26) {
            boolean allowed;
            try {
                allowed = act.getPackageManager().canRequestPackageInstalls();
            } catch (Throwable t) {
                allowed = true;
            }
            if (!allowed) {
                new AlertDialog.Builder(act)
                        .setTitle("还需要一步：允许安装")
                        .setMessage("系统默认不允许应用自己装应用。\n\n"
                                + "点「去开启」→ 找到「本地播放器」→ 打开「允许安装未知应用」，"
                                + "回来后菜单里再点一次「关于 → 检查更新」即可，安装包已经存在手机里，不会重新下载。")
                        .setPositiveButton("去开启", (d, w) -> {
                            try {
                                Intent i = new Intent(android.provider.Settings
                                        .ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                        Uri.parse("package:" + act.getPackageName()));
                                act.startActivity(i);
                            } catch (Throwable t) {
                                try {
                                    act.startActivity(new Intent(
                                            android.provider.Settings.ACTION_SECURITY_SETTINGS));
                                } catch (Throwable ignored) {
                                }
                            }
                        })
                        .setNegativeButton("关闭", null)
                        .show();
                return;
            }
        }
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(FileProviderLite.uriFor(apk),
                    "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(i);
        } catch (Throwable t) {
            new AlertDialog.Builder(act)
                    .setTitle("无法打开安装界面")
                    .setMessage("系统没有可用的安装器，或这台设备禁止侧载安装。\n安装包位置：\n"
                            + apk.getAbsolutePath())
                    .setPositiveButton("知道了", null)
                    .show();
        }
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