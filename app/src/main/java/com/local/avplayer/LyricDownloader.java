package com.local.avplayer;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;

import java.util.List;

/**
 * 「下载缺失歌词」的界面流程：
 * 扫描曲库 → 报告缺多少首 → 检查写入权限 → 用户确认 → 逐首下载并显示进度（可取消）→ 汇总。
 */
public final class LyricDownloader {

    private LyricDownloader() {
    }

    public static void show(final Activity act, final List<MediaItem> items, final Runnable onDone) {
        if (act == null || act.isFinishing()) return;
        final Handler ui = new Handler(Looper.getMainLooper());

        final AlertDialog scan = new AlertDialog.Builder(act)
                .setTitle("下载歌词")
                .setMessage("正在检查曲库中的歌词…")
                .setCancelable(false)
                .create();
        scan.show();

        new Thread(() -> {
            final List<MediaItem> miss;
            try {
                miss = LyricFetcher.missing(items);
            } catch (Throwable t) {
                ui.post(() -> {
                    dismiss(scan);
                    if (act.isFinishing()) return;
                    new AlertDialog.Builder(act).setTitle("下载歌词")
                            .setMessage("检查曲库失败：" + t)
                            .setPositiveButton("好", null).show();
                });
                return;
            }
            final int scanned = items == null ? 0 : items.size();
            ui.post(() -> {
                dismiss(scan);
                if (act.isFinishing()) return;
                if (miss.isEmpty()) {
                    new AlertDialog.Builder(act)
                            .setTitle("下载歌词")
                            .setMessage("曲库里 " + scanned + " 个文件都已有歌词，无需下载。")
                            .setPositiveButton("好", null)
                            .show();
                    if (onDone != null) onDone.run();
                    return;
                }
                if (StoragePerm.canWritePublic(act)) {
                    confirm(act, items, miss, scanned, onDone);
                } else {
                    askPermission(act, items, miss, scanned, onDone);
                }
            });
        }, "lyric-scan").start();
    }

    /** 有写入权限：直接确认下载 */
    private static void confirm(final Activity act, final List<MediaItem> items,
                                final List<MediaItem> miss, int scanned, final Runnable onDone) {
        new AlertDialog.Builder(act)
                .setTitle("发现 " + miss.size() + " 首歌曲缺少歌词")
                .setMessage("曲库共 " + scanned + " 个文件（只处理音频，视频跳过）。\n\n"
                        + "只有「歌名完全对应且歌手一致」的歌词才会保存成同名 .lrc 放在歌曲所在文件夹；"
                        + "找不到或对不上就跳过，绝不用别的歌顶替。\n\n是否现在下载？")
                .setPositiveButton("开始下载", (d, w) -> start(act, items, onDone))
                .setNegativeButton("取消", null)
                .show();
    }

    /** 没有写入权限：先说明后果，让用户选是去开权限还是退回应用内保存 */
    private static void askPermission(final Activity act, final List<MediaItem> items,
                                      final List<MediaItem> miss, int scanned, final Runnable onDone) {
        new AlertDialog.Builder(act)
                .setTitle("发现 " + miss.size() + " 首歌曲缺少歌词")
                .setMessage("曲库共 " + scanned + " 个文件（只处理音频，视频跳过）。\n\n"
                        + "注意：当前系统不允许本应用往歌曲文件夹里写文件（Android 10 以上系统的限制），"
                        + "直接下载的话歌词不会出现在歌曲文件旁边。\n\n"
                        + "选择「开启权限」可以授权本应用写入存储，歌词就能保存到歌曲所在文件夹；\n"
                        + "选择「直接下载」则把歌词存到应用自己的目录，播放时照样会显示歌词。")
                .setPositiveButton("开启权限", (d, w) -> {
                    new AlertDialog.Builder(act)
                            .setTitle("开启存储写入权限")
                            .setMessage(StoragePerm.requestHint())
                            .setPositiveButton("去开启", (d2, w2) -> StoragePerm.requestWrite(act))
                            .setNegativeButton("取消", null)
                            .show();
                })
                .setNeutralButton("直接下载", (d, w) -> start(act, items, onDone))
                .setNegativeButton("取消", null)
                .show();
    }

    private static void start(final Activity act, final List<MediaItem> items, final Runnable onDone) {
        final Handler ui = new Handler(Looper.getMainLooper());
        final boolean[] cancel = new boolean[]{false};

        final AlertDialog[] holder = new AlertDialog[1];
        holder[0] = new AlertDialog.Builder(act)
                .setTitle("正在下载歌词")
                .setMessage("准备中…")
                .setCancelable(false)
                .setNegativeButton("取消", (d, w) -> cancel[0] = true)
                .create();
        holder[0].show();

        LyricFetcher.download(items, cancel, new LyricFetcher.Listener() {
            @Override
            public void onTotal(int total, int scanned) {
                // 已在确认框里展示过数量，这里不再提示
            }

            @Override
            public void onProgress(final int done, final int total, final String name) {
                ui.post(() -> {
                    if (holder[0].isShowing()) {
                        holder[0].setMessage((done + 1) + " / " + total + " · " + name);
                    }
                });
            }

            @Override
            public void onDone(final boolean cancelled, final int[] counts) {
                final List<String> notes = LyricFetcher.notes();
                ui.post(() -> {
                    dismiss(holder[0]);
                    if (act.isFinishing()) return;
                    int ok = counts.length > 0 ? counts[0] : 0;
                    int priv = counts.length > 1 ? counts[1] : 0;
                    int none = counts.length > 2 ? counts[2] : 0;
                    int fail = counts.length > 3 ? counts[3] : 0;

                    StringBuilder sb = new StringBuilder();
                    if (ok > 0) {
                        sb.append("已保存到歌曲文件夹：").append(ok).append(" 首");
                    }
                    if (priv > 0) {
                        if (sb.length() > 0) sb.append('\n');
                        sb.append("已保存到应用内部：").append(priv)
                                .append(" 首（没有存储写入权限，播放时仍会显示歌词）");
                    }
                    if (ok == 0 && priv == 0) {
                        sb.append("没有保存成功任何歌词");
                    }
                    if (none > 0) {
                        sb.append("\n未找到匹配歌词：").append(none).append(" 首（已跳过，未用别的歌顶替）");
                    }
                    if (fail > 0) {
                        sb.append("\n下载失败：").append(fail).append(" 首（多为网络不通或接口受限）");
                    }
                    if (!notes.isEmpty()) {
                        sb.append("\n\n—— 具体情况 ——");
                        int n = Math.min(notes.size(), 6);
                        for (int i = 0; i < n; i++) {
                            sb.append('\n').append(notes.get(i));
                        }
                        if (notes.size() > n) {
                            sb.append("\n…");
                        }
                    }
                    if (cancelled) {
                        sb.append("\n\n已按你的操作中止。");
                    }
                    if (ok > 0) {
                        sb.append("\n\n歌词与歌曲同目录同名（.lrc），播放时会自动显示；以后新增歌曲再执行一次即可补上。");
                    }
                    new AlertDialog.Builder(act)
                            .setTitle(cancelled ? "已中止" : "歌词下载完成")
                            .setMessage(sb.toString())
                            .setPositiveButton("好", null)
                            .show();
                    if (onDone != null) onDone.run();
                });
            }
        });
    }

    private static void dismiss(AlertDialog d) {
        try {
            if (d != null && d.isShowing()) d.dismiss();
        } catch (Throwable ignored) {
        }
    }
}
