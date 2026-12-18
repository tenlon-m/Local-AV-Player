package com.local.avplayer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.IBinder;

/**
 * 后台播放保活服务（v2.4）。
 *
 * 作用有两个：
 * 1) 播放中只要界面离开前台（锁屏、按 Home、切到别处），就把本进程提升为前台服务，
 *    系统不再把它当"后台闲置进程"回收，声音可以一直播下去。
 * 2) 带一个 MediaSession，锁屏界面 / 蓝牙 / 车机方向盘上的播放暂停、上一首、下一首
 *    都能直接控制。
 *
 * 播放器仍然在 PlayerActivity 里（MediaPlayer 不动），这里只做保活和控制转发，
 * 不重新解码、不复制播放状态，所以不会出现两个声音。
 */
public class PlaybackService extends Service {

    public static final String ACTION_START = "com.local.avplayer.BG_START";
    public static final String ACTION_UPDATE = "com.local.avplayer.BG_UPDATE";
    public static final String ACTION_STOP = "com.local.avplayer.BG_STOP";
    public static final String ACTION_TOGGLE = "com.local.avplayer.BG_TOGGLE";
    public static final String ACTION_NEXT = "com.local.avplayer.BG_NEXT";
    public static final String ACTION_PREV = "com.local.avplayer.BG_PREV";

    private static final String CHANNEL = "playback";
    private static final int NOTI_ID = 1001;

    /** 由播放界面实现的回调，界面销毁后置空，服务不会去碰已经释放的播放器 */
    public interface Ctl {
        String title();

        String subtitle();

        boolean playing();

        int position();

        int duration();

        void onToggle();

        void onNext();

        void onPrev();

        void onSeek(long ms);
    }

    private static volatile Ctl ctl;
    private static volatile boolean running;

    private MediaSession session;
    private NotificationManager nm;

    public static void bindCtl(Ctl c) {
        ctl = c;
    }

    public static void unbindCtl(Ctl c) {
        if (ctl == c) ctl = null;
    }

    public static boolean isRunning() {
        return running;
    }

    // ------------------------------------------------------------ 对外入口

    public static void start(Context ctx, String title, String subtitle) {
        try {
            Intent i = new Intent(ctx, PlaybackService.class);
            i.setAction(ACTION_START);
            i.putExtra("title", title);
            i.putExtra("subtitle", subtitle);
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Throwable ignored) {
        }
    }

    /** 播放状态、进度变化时刷新通知和锁屏卡片 */
    public static void update(Context ctx) {
        if (!running || ctx == null) return;
        try {
            Intent i = new Intent(ctx, PlaybackService.class);
            i.setAction(ACTION_UPDATE);
            ctx.startService(i);
        } catch (Throwable ignored) {
        }
    }

    public static void stop(Context ctx) {
        if (ctx == null) return;
        try {
            Intent i = new Intent(ctx, PlaybackService.class);
            i.setAction(ACTION_STOP);
            ctx.startService(i);
        } catch (Throwable ignored) {
        }
        running = false;
    }

    // ------------------------------------------------------------ 生命周期

    @Override
    public void onCreate() {
        super.onCreate();
        nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "后台播放",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            try {
                nm.createNotificationChannel(ch);
            } catch (Throwable ignored) {
            }
        }
        try {
            session = new MediaSession(this, "LocalAVPlayer");
            session.setCallback(new MediaSession.Callback() {
                @Override
                public void onPlay() {
                    Ctl c = ctl;
                    if (c != null && !c.playing()) c.onToggle();
                }

                @Override
                public void onPause() {
                    Ctl c = ctl;
                    if (c != null && c.playing()) c.onToggle();
                }

                @Override
                public void onSkipToNext() {
                    Ctl c = ctl;
                    if (c != null) c.onNext();
                }

                @Override
                public void onSkipToPrevious() {
                    Ctl c = ctl;
                    if (c != null) c.onPrev();
                }

                @Override
                public void onSeekTo(long pos) {
                    Ctl c = ctl;
                    if (c != null) c.onSeek(pos);
                }
            });
            session.setActive(true);
        } catch (Throwable ignored) {
            session = null;
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            running = false;
            try {
                if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE);
                else stopForeground(true);
            } catch (Throwable ignored) {
            }
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_TOGGLE.equals(action)) {
            Ctl c = ctl;
            if (c != null) c.onToggle();
            return START_STICKY;
        }
        if (ACTION_NEXT.equals(action)) {
            Ctl c = ctl;
            if (c != null) c.onNext();
            return START_STICKY;
        }
        if (ACTION_PREV.equals(action)) {
            Ctl c = ctl;
            if (c != null) c.onPrev();
            return START_STICKY;
        }
        if (ACTION_UPDATE.equals(action)) {
            if (running) {
                refresh();
            } else {
                // 界面在前台时不会开服务，此时收到刷新请求直接忽略
                stopSelf();
            }
            return START_STICKY;
        }

        running = true;
        String title = intent == null ? null : intent.getStringExtra("title");
        String sub = intent == null ? null : intent.getStringExtra("subtitle");
        Notification n = buildNotification(title, sub);
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTI_ID, n, 2 /* FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK */);
            } else {
                startForeground(NOTI_ID, n);
            }
        } catch (Throwable ignored) {
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        try {
            if (session != null) {
                session.setActive(false);
                session.release();
            }
        } catch (Throwable ignored) {
        }
        session = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ------------------------------------------------------------ 通知 / 锁屏卡片

    private PendingIntent actionIntent(String action, int code) {
        Intent i = new Intent(this, PlaybackService.class);
        i.setAction(action);
        int flag = Build.VERSION.SDK_INT >= 23
                ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;
        return PendingIntent.getService(this, code, i, flag);
    }

    private Notification buildNotification(String title, String sub) {
        Ctl c = ctl;
        boolean playing = c != null && c.playing();
        if (title == null || title.length() == 0) title = c == null ? "本地播放器" : c.title();
        if (sub == null || sub.length() == 0) sub = c == null ? "" : c.subtitle();

        Intent open = new Intent(this, PlayerActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flag = Build.VERSION.SDK_INT >= 23
                ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, flag);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(title)
                .setContentText(sub == null ? "后台播放中" : sub)
                .setContentIntent(pi)
                .setOngoing(playing)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .addAction(android.R.drawable.ic_media_previous, "上一首", actionIntent(ACTION_PREV, 11))
                .addAction(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                        playing ? "暂停" : "播放", actionIntent(ACTION_TOGGLE, 12))
                .addAction(android.R.drawable.ic_media_next, "下一首", actionIntent(ACTION_NEXT, 13));

        if (session != null) {
            try {
                b.setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2));
                if (c != null) {
                    MediaMetadata md = new MediaMetadata.Builder()
                            .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                            .putString(MediaMetadata.METADATA_KEY_ARTIST, sub == null ? "" : sub)
                            .putLong(MediaMetadata.METADATA_KEY_DURATION, Math.max(0, c.duration()))
                            .build();
                    session.setMetadata(md);
                    long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                            | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SKIP_TO_NEXT
                            | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO;
                    session.setPlaybackState(new PlaybackState.Builder()
                            .setActions(actions)
                            .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                                    Math.max(0, c.position()), playing ? 1f : 0f)
                            .build());
                }
            } catch (Throwable ignored) {
            }
        }
        return b.build();
    }

    private void refresh() {
        if (!running) return;
        try {
            Ctl c = ctl;
            String title = c == null ? null : c.title();
            String sub = c == null ? null : c.subtitle();
            nm.notify(NOTI_ID, buildNotification(title, sub));
        } catch (Throwable ignored) {
        }
    }
}
