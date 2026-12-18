package com.local.avplayer;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * 极简文件分享 Provider（纯 framework，不引入 AndroidX）。
 * 作用：把本地音视频以 content:// 形式交给系统播放器/其他应用，
 * 避免 Android 7+ 对 file:// 的拦截，也绕开个别设备（如部分鸿蒙电视）
 * 对第三方应用直接用文件路径读取的限制。
 */
public class FileProviderLite extends ContentProvider {

    public static final String AUTHORITY = "com.local.avplayer.file";

    /** 允许分享/安装的扩展名：音视频 + 安装包（应用内更新用） */
    private static final String[] MEDIA_EXT = {
            "mp3", "m4a", "aac", "flac", "wav", "ogg", "oga", "amr", "wma", "ape", "opus",
            "mp4", "mkv", "avi", "mov", "3gp", "ts", "m2ts", "flv", "webm", "wmv", "rmvb",
            "rm", "mpg", "mpeg", "vob", "asf", "f4v", "m4v", "ogv",
            "apk"
    };

    public static Uri uriFor(File file) {
        return Uri.parse("content://" + AUTHORITY + "/"
                + Uri.encode(file.getAbsolutePath(), "/"));
    }

    public static Uri uriFor(String path) {
        return uriFor(new File(path));
    }

    private static boolean allowed(String path) {
        int dot = path.lastIndexOf('.');
        if (dot < 0) return false;
        String ext = path.substring(dot + 1).toLowerCase();
        for (String e : MEDIA_EXT) {
            if (e.equals(ext)) return true;
        }
        return false;
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        String path = uri.getPath();
        if (path == null) return "application/octet-stream";
        String lower = path.toLowerCase();
        if (lower.endsWith(".apk")) return "application/vnd.android.package-archive";
        return FileUtils.isVideoPath(path) ? "video/*" : "audio/*";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String path = uri.getPath();
        if (path == null || !allowed(path)) throw new FileNotFoundException("unsupported uri");
        File f = new File(path);
        if (!f.isFile()) throw new FileNotFoundException(path);
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }
}