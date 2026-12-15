package com.local.avplayer;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;

import java.util.List;

/**
 * 「下载缺失歌词」的界面流程：
 * 扫描曲库 → 报告缺多少首 → 用户确认 → 逐首下载并显示进度（可取消）→ 汇总。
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
                new AlertDialog.Builder(act)
                        .setTitle("发现 " + miss.size() + " 首歌曲缺少歌词")
                        .setMessage("曲库共 " + scanned + " 个文件（只处理音频，视频跳过）。\n\n"
                                + "只有「歌名完全对应且歌手一致」的歌词才会保存成同名 .lrc 放在歌曲所在文件夹；"
                                + "找不到或对不上就跳过，绝不用别的歌顶替。\n\n是否现在下载？")
                        .setPositiveButton("开始下载", (d, w) -> start(act, items, onDone))
                        .setNegativeButton("取消", null)
                        .show();
            });
        }, "lyric-scan").start();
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
            public void onDone(final boolean cancelled, final int ok, final int none, final int fail) {
                ui.post(() -> {
                    dismiss(holder[0]);
                    if (act.isFinishing()) return;
                    StringBuilder sb = new StringBuilder();
                    sb.append("已保存 ").append(ok).append(" 首歌词");
                    if (none > 0) {
                        sb.append("\n没有找到匹配的歌词：").append(none).append(" 首（已跳过，未使用其他歌曲顶替）");
                    }
                    if (fail > 0) {
                        sb.append("\n网络不通或请求失败：").append(fail).append(" 首（连不上音乐网站时会出现，检查网络后重试即可）");
                    }
                    if (cancelled) {
                        sb.append("\n\n已按你的操作中止。");
                    }
                    sb.append("\n\n歌词与歌曲同目录同名（.lrc），播放时会自动显示；以后新增歌曲再执行一次即可补上。");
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