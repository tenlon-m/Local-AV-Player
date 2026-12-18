package com.local.avplayer;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;

import java.io.File;

/**
 * 存储写入能力。
 *
 * 背景：Android 10（含）以上，应用即使有「读取媒体」权限，也**不能**再往
 * /storage/emulated/0/Music 这类公共目录里写文件（分区存储 Scoped Storage）。
 * 之前下载歌词时用 dir.canWrite() 判断，在这种系统上永远返回 false，
 * 于是每首歌都被判成“下载失败”，最终结果是「0 首」。
 *
 * 现在的策略：
 * 1. Android 11+ 申请「所有文件访问权限」(MANAGE_EXTERNAL_STORAGE)，授权后可直接写歌曲同目录；
 * 2. Android 6~9 申请运行时 WRITE_EXTERNAL_STORAGE；
 * 3. Android 10 无法申请两者的交集，此时歌词自动存到应用自己的目录，
 *    播放时照样能显示（只是不在歌曲文件夹里）。
 */
public final class StoragePerm {

    public static final int REQ_WRITE = 1002;

    private StoragePerm() {
    }

    /** 系统版本是否支持「所有文件访问权限」 */
    public static boolean supportAllFiles() {
        return Build.VERSION.SDK_INT >= 30;
    }

    /** 能否直接往歌曲所在文件夹写文件 */
    public static boolean canWritePublic(Context ctx) {
        if (ctx == null) return false;
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                return Environment.isExternalStorageManager();
            } catch (Throwable t) {
                return false;
            }
        }
        try {
            return ctx.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 去系统里打开写入授权 */
    public static void requestWrite(Activity act) {
        if (act == null || act.isFinishing()) return;
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + act.getPackageName()));
                act.startActivity(i);
                return;
            } catch (Throwable ignored) {
            }
            try {
                act.startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                return;
            } catch (Throwable ignored) {
            }
            openAppDetail(act);
            return;
        }
        try {
            act.requestPermissions(
                    new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_WRITE);
        } catch (Throwable ignored) {
        }
    }

    private static void openAppDetail(Activity act) {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + act.getPackageName()));
            act.startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    /** 申请写入授权时该说的话 */
    public static String requestHint() {
        if (Build.VERSION.SDK_INT >= 30) {
            return "需要开启「所有文件访问权限」，下载的歌词才能直接保存到歌曲所在文件夹。\n\n"
                    + "在接下来的页面里找到本应用，把开关打开即可。\n"
                    + "（不开启也能下载，歌词会存到应用自己的目录，播放时照样显示，只是不在歌曲文件旁边。）";
        }
        return "需要允许「存储」权限，下载的歌词才能保存到歌曲所在文件夹。";
    }

    /** 写不进歌曲目录时的备用位置：应用自己的目录，App 内可读 */
    public static File fallbackDir(Context ctx) {
        File d = null;
        try {
            d = ctx.getExternalFilesDir("lyrics");
        } catch (Throwable ignored) {
        }
        if (d == null) {
            try {
                d = new File(ctx.getFilesDir(), "lyrics");
            } catch (Throwable ignored) {
            }
        }
        try {
            if (d != null && !d.exists()) d.mkdirs();
        } catch (Throwable ignored) {
        }
        return d;
    }
}
