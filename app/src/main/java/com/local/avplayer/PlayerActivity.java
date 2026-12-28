package com.local.avplayer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.media.audiofx.Visualizer;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * 播放器：音频（封面 + 频谱）与视频（按原始比例）共用一套控制逻辑。
 */
public class PlayerActivity extends Activity implements SurfaceHolder.Callback, GestureLayer.Listener,
        PlaybackService.Ctl {

    private static final String PREF_LYRIC = "show_lyric";
    public static final String EXTRA_PATHS = "paths";
    public static final String EXTRA_SOURCE = "source";
    public static final String EXTRA_INDEX = "index";
    public static final String EXTRA_URI = "single_uri";
    public static final String EXTRA_URI_TITLE = "single_title";

    private static final String TAG = "PlayerActivity";
    private static final String PREFS = "avplayer_prefs";

    // 断点续播：退出时记录曲目/位置/队列，下次从原处接着播
    static final String KEY_LAST_PATH = "last_path";
    static final String KEY_LAST_NAME = "last_name";
    static final String KEY_LAST_POS = "last_pos";
    static final String KEY_LAST_DUR = "last_dur";
    static final String KEY_LAST_PATHS = "last_paths";
    static final String KEY_LAST_INDEX = "last_index";
    static final String KEY_LAST_SOURCE = "last_source";

    private static final int LOOP_ALL = 0;
    private static final int LOOP_ORDER = 1;
    private static final int LOOP_SINGLE = 2;
    private static final int LOOP_RANDOM = 3;

    private static final int SCALE_FIT = 0;
    private static final int SCALE_CROP = 1;
    private static final int SCALE_STRETCH = 2;

    private static final int ACT_SPEED = 0;
    private static final int ACT_LOOP = 1;
    private static final int ACT_RATIO = 2;
    private static final int ACT_ORIENT = 3;
    private static final int ACT_FAV = 4;
    private static final int ACT_RELOAD = 5;
    private static final int ACT_INFO = 6;
    private static final int ACT_QUEUE = 7;
    private static final int ACT_LIBRARY = 8;
    private static final int ACT_SYSTEM_PLAYER = 9;
    private static final int ACT_ABOUT = 10;
    private static final int ACT_LYRIC_DOWNLOAD = 11;
    private static final int ACT_VOL_UP = 12;
    private static final int ACT_VOL_DOWN = 13;

    private static final float[] SPEEDS = {0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f};
    private static final String[] SPEED_LABELS = {"0.75x", "1.0x", "1.25x", "1.5x", "1.75x", "2.0x"};
    private static final String[] LOOP_LABELS = {"列表循环", "顺序播放", "单曲循环", "随机播放"};
    private static final String[] LOOP_SHORT = {"循环", "顺序", "单曲", "随机"};
    private static final String[] RATIO_LABELS = {"适应屏幕（原始比例）", "裁剪填满", "拉伸铺满"};

    private MediaPlayer player;
    private Visualizer visualizer;
    private AudioFftAnalyzer fftAnalyzer;
    private int fftFrames = 0;
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private SurfaceView surfaceView;
    private FrameLayout videoBox;
    private LinearLayout audioPanel;
    private LinearLayout audioTop;
    private LinearLayout audioInfo;
    private FrameLayout audioMid;
    private int ctrlPadTop = -1;
    private int ctrlPadBottom = -1;
    private LinearLayout controls;
    private LinearLayout ctrlBottom;
    private LinearLayout ctrlSeekRow;
    private HorizontalScrollView ctrlBtnScroll;
    private boolean ctrlLayoutDone = false;
    private boolean ctrlLayoutLand = false;
    private CoverView cover;
    private SpectrumView spectrum;
    private LyricView lyricView;
    private View rootView;
    private GestureLayer gesture;
    private SeekBar seekBar;
    private TextView tvCur;
    private TextView tvDur;
    private TextView tvNow;
    private TextView tvSong;
    private TextView tvArtist;
    private TextView tvMeta;
    private TextView tvToast;
    private TextView tvLoading;
    private TextView btnLoop;
    private TextView btnSpeed;
    private TextView btnQueue;
    private TextView btnRatio;
    private TextView btnOrient;
    private TextView btnLyric;
    private ImageButton btnPlay;
    private ImageButton btnFav;
    private ImageButton btnBack;
    private View topBar;

    private String[] paths;
    private int index;
    private String currentPath = "";
    private Uri singleUri;
    private String singleTitle;
    private boolean isVideo;
    private boolean prepared;
    private boolean surfaceReady;
    private boolean showLyric;
    private boolean playWhenPrepared = true;
    private int duration;
    private int rawVideoW;
    private int rawVideoH;
    private int videoW;
    private int videoH;
    private int videoRotation;
    private int scaleMode = SCALE_FIT;
    private int loopMode = LOOP_ALL;
    private float speed = 1f;
    private float holdSavedSpeed = -1f;
    private boolean controlsVisible = true;
    private boolean dragging;
    private boolean userPaused;
    private boolean playOnResume;
    private int lastNotiPos = -10000;
    private boolean focusLossPaused;
    private int errorStreak;
    /** 当前用的数据源方式，出问题时方便判断（媒体库 URI / 文件描述符 / 文件路径） */
    private String dataSourceKind = "";
    private android.content.res.AssetFileDescriptor fdHolder;
    private int lastErrorWhat = 0;
    private int lastErrorExtra = 0;
    private long gestureSeekBase = -1;
    private long gestureSeekTarget = -1;
    private float volumeAccum;
    private String queueSource;

    private AudioManager audioManager;
    private MediaLibrary lib;
    private SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Random random = new Random();

    // ------------------------------------------------------------ 生命周期

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_player);
        hideSystemUi();

        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        lib = MediaLibrary.get(this);
        audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
        Lyrics.setFallbackDir(StoragePerm.fallbackDir(this));
        LyricFetcher.setFallbackDir(StoragePerm.fallbackDir(this));

        initViews();
        loadState();
        if (!applyIntent()) {
            finish();
            return;
        }
        prepare(index);
        askNotificationPermission();
    }

    /** Android 13+ 后台播放要显示通知，先问一次通知权限（拒绝也只影响通知条，不影响出声） */
    private void askNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) return;
        try {
            if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED) return;
            if (prefs != null && prefs.getBoolean("ask_noti", false)) return;
            if (prefs != null) prefs.edit().putBoolean("ask_noti", true).apply();
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 1004);
        } catch (Throwable ignored) {
        }
    }

    private void initViews() {
        videoBox = (FrameLayout) findViewById(R.id.video_box);
        surfaceView = (SurfaceView) findViewById(R.id.surface);
        audioPanel = (LinearLayout) findViewById(R.id.audio_panel);
        audioTop = (LinearLayout) findViewById(R.id.audio_top);
        audioInfo = (LinearLayout) findViewById(R.id.audio_info);
        audioMid = (FrameLayout) findViewById(R.id.audio_mid);
        controls = (LinearLayout) findViewById(R.id.controls);
        if (controls != null) {
            ctrlPadTop = controls.getPaddingTop();
            ctrlPadBottom = controls.getPaddingBottom();
        }
        cover = (CoverView) findViewById(R.id.cover);
        spectrum = (SpectrumView) findViewById(R.id.spectrum);
        lyricView = (LyricView) findViewById(R.id.lyric);
        rootView = findViewById(R.id.root);
        gesture = (GestureLayer) findViewById(R.id.gesture);
        seekBar = (SeekBar) findViewById(R.id.seek);
        tvCur = (TextView) findViewById(R.id.tv_cur);
        tvDur = (TextView) findViewById(R.id.tv_dur);
        tvNow = null; // 文件名行已移除：文件名在封面旁的歌曲信息里显示
        tvSong = (TextView) findViewById(R.id.tv_song);
        tvArtist = (TextView) findViewById(R.id.tv_artist);
        tvMeta = (TextView) findViewById(R.id.tv_meta);
        tvToast = (TextView) findViewById(R.id.tv_toast);
        tvLoading = (TextView) findViewById(R.id.tv_loading);
        btnLoop = (TextView) findViewById(R.id.btn_loop);
        btnSpeed = (TextView) findViewById(R.id.btn_speed);
        btnQueue = (TextView) findViewById(R.id.btn_queue);
        btnRatio = (TextView) findViewById(R.id.btn_ratio);
        btnOrient = (TextView) findViewById(R.id.btn_orient);
        btnLyric = (TextView) findViewById(R.id.btn_lyric);
        btnPlay = (ImageButton) findViewById(R.id.btn_play);
        btnFav = (ImageButton) findViewById(R.id.btn_fav);
        btnBack = (ImageButton) findViewById(R.id.btn_back);
        topBar = findViewById(R.id.top_bar);
        ctrlBottom = (LinearLayout) findViewById(R.id.ctrl_bottom);
        ctrlSeekRow = (LinearLayout) findViewById(R.id.ctrl_seek_row);
        ctrlBtnScroll = (HorizontalScrollView) findViewById(R.id.ctrl_btn_scroll);

        tvSong.setSelected(true);
        // 拦截控制栏空白区域的触摸，避免事件穿透到手势层导致误操作
        controls.setOnTouchListener((v, e) -> true);
        if (topBar != null) topBar.setOnTouchListener((v, e) -> true);
        surfaceView.getHolder().addCallback(this);
        gesture.setListener(this);
        applyControlLayout(getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE);

        btnPlay.setOnClickListener(v -> {
            togglePlay();
            showControls();
        });
        findViewById(R.id.btn_prev).setOnClickListener(v -> {
            playPrev();
            showControls();
        });
        findViewById(R.id.btn_next).setOnClickListener(v -> {
            playNext();
            showControls();
        });
        findViewById(R.id.btn_rew).setOnClickListener(v -> seekBy(-10000));
        findViewById(R.id.btn_fwd).setOnClickListener(v -> seekBy(10000));
        btnLoop.setOnClickListener(v -> showLoopDialog());
        btnSpeed.setOnClickListener(v -> showSpeedDialog());
        if (btnQueue != null) btnQueue.setOnClickListener(v -> showQueueDialog());
        btnRatio.setOnClickListener(v -> showRatioDialog());
        btnOrient.setOnClickListener(v -> toggleOrientation());
        btnLyric.setOnClickListener(v -> toggleLyric(!showLyric));
        lyricView.setOnLineSeek(ms -> {
            if (player != null && prepared) {
                try {
                    player.seekTo((int) Math.max(0, ms));
                } catch (Throwable ignored) {
                }
                startProgress();
            }
        });
        btnFav.setOnClickListener(v -> toggleFav());
        findViewById(R.id.btn_more).setOnClickListener(v -> showOptions());
        btnBack.setOnClickListener(v -> goBack());

        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser && duration > 0) {
                    tvCur.setText(FileUtils.formatDuration(progress * (long) duration / 1000));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                dragging = true;
                showControls();
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                dragging = false;
                if (duration > 0) {
                    seekTo((int) (sb.getProgress() * (long) duration / 1000));
                }
            }
        });

        videoBox.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> layoutVideo());

        // 进度条刻度必须是 1000（所有 setProgress 都按 pos*1000/duration 算），
        // SeekBar 默认 max=100，几小时的音频播到 1/10 就顶到头了。
        seekBar.setMax(1000);
        initRemoteFocus();
    }

    /**
     * 遥控器焦点体系（电视 / 车机 / 盒子）：
     * 焦点在画面上：左右=快退/快进，确认=播放暂停；上=进顶栏，下=进播控按钮行。
     * 焦点在按钮上：方向键在按钮间移动，确认键触发按钮，返回键先退回画面。
     * 音量交给遥控器音量键（系统级），菜单里另有「音量 + / −」兜底。
     */
    private void initRemoteFocus() {
        // 手势层当「舞台」焦点：默认焦点在这里，方向键用于快进快退
        gesture.setFocusable(true);
        gesture.setFocusableInTouchMode(true);

        int[] topIds = {R.id.btn_fav, R.id.btn_ratio, R.id.btn_lyric,
                R.id.btn_orient, R.id.btn_queue, R.id.btn_more};
        int[] rowIds = {R.id.btn_prev, R.id.btn_rew, R.id.btn_play, R.id.btn_fwd,
                R.id.btn_next, R.id.btn_loop, R.id.btn_speed};

        // 焦点链：顶栏 ↓ 落进度条；按钮行 ↑ 回进度条；返回键 ↓ 落进度条、→ 进顶栏
        for (int id : topIds) {
            View v = findViewById(id);
            if (v != null) v.setNextFocusDownId(R.id.seek);
        }
        for (int id : rowIds) {
            View v = findViewById(id);
            if (v != null) v.setNextFocusUpId(R.id.seek);
        }
        btnBack.setNextFocusDownId(R.id.seek);
        btnBack.setNextFocusRightId(R.id.btn_fav);
        seekBar.setNextFocusUpId(R.id.btn_more);
        seekBar.setNextFocusDownId(R.id.btn_play);

        // SeekBar 自己按左右只会挪刻度、不落地，这里直接接管成 ±10 秒
        seekBar.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    seekBy(-10000);
                    return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    seekBy(10000);
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_NUMPAD_ENTER:
                    togglePlay();
                    showControls();
                    return true;
                default:
                    return false;
            }
        });

        // 焦点一动就续命控制栏；离开按钮区回到画面后恢复自动隐藏
        View.OnFocusChangeListener keep = (v, hasFocus) -> {
            if (hasFocus) {
                showControls();
            } else if (!focusInControls()) {
                scheduleHide();
            }
        };
        for (int id : topIds) {
            View v = findViewById(id);
            if (v != null) v.setOnFocusChangeListener(keep);
        }
        for (int id : rowIds) {
            View v = findViewById(id);
            if (v != null) v.setOnFocusChangeListener(keep);
        }
        seekBar.setOnFocusChangeListener(keep);
        btnBack.setOnFocusChangeListener(keep);

        gesture.requestFocus();
    }

    /** 焦点是否落在「画面舞台」上（此时左右键=快退快进） */
    private boolean isStageFocused() {
        View f = getCurrentFocus();
        return f == null || f == gesture || f == rootView;
    }

    /** 焦点是否在顶栏 / 播控栏 / 返回键里 */
    private boolean focusInControls() {
        View f = getCurrentFocus();
        if (f == null) return false;
        View p = f;
        while (p != null) {
            if (p == controls || p == topBar || p == btnBack) return true;
            android.view.ViewParent vp = p.getParent();
            p = (vp instanceof View) ? (View) vp : null;
        }
        return false;
    }

    /** 焦点交还画面 */
    private void focusStage() {
        if (gesture != null) gesture.requestFocus();
    }

    /** 焦点移到顶栏（优先「列表」，否则第一个可见按钮） */
    private void focusTopBar() {
        if (btnQueue != null && btnQueue.getVisibility() == View.VISIBLE) {
            btnQueue.requestFocus();
            return;
        }
        if (!(topBar instanceof android.view.ViewGroup)) return;
        android.view.ViewGroup tg = (android.view.ViewGroup) topBar;
        for (int i = 0; i < tg.getChildCount(); i++) {
            View c = tg.getChildAt(i);
            if (c.getVisibility() == View.VISIBLE && c.isFocusable()) {
                c.requestFocus();
                return;
            }
        }
    }

    private void loadState() {
        scaleMode = prefs.getInt("scale_mode", SCALE_FIT);
        loopMode = prefs.getInt("loop_mode", LOOP_ALL);
        speed = prefs.getFloat("speed", 1f);
        if (speed < 0.5f || speed > 2.01f) speed = 1f;
        showLyric = prefs.getBoolean(PREF_LYRIC, false);
    }

    private boolean applyIntent() {
        // 1) 从系统"用其他应用打开"进入：单文件 URI
        Uri data = getIntent() != null ? getIntent().getData() : null;
        if (data != null) {
            String path = resolveUriToPath(data);
            String title = getIntent().getStringExtra(EXTRA_URI_TITLE);
            singleUri = data;
            singleTitle = TextUtils.isEmpty(title) ? displayNameOf(data) : title;
            paths = new String[]{path != null ? path : singleTitle};
            index = 0;
            return true;
        }
        // 2) 应用内列表进入
        String[] p = getIntent().getStringArrayExtra(EXTRA_PATHS);
        if (p == null || p.length == 0) return false;
        paths = p;
        queueSource = getIntent().getStringExtra(EXTRA_SOURCE);
        index = getIntent().getIntExtra(EXTRA_INDEX, 0);
        if (index < 0 || index >= paths.length) index = 0;
        return true;
    }

    /** content:// 尽量解析成真实路径，失败时返回 null（改为直接用 URI 播放） */
    private String resolveUriToPath(Uri uri) {
        try {
            if ("file".equalsIgnoreCase(uri.getScheme())) {
                String p = uri.getPath();
                if (p != null && new File(p).exists()) return p;
                return p;
            }
            Cursor c = getContentResolver().query(uri,
                    new String[]{MediaStore.MediaColumns.DATA}, null, null, null);
            if (c != null) {
                try {
                    if (c.moveToFirst()) {
                        String p = c.getString(0);
                        if (!TextUtils.isEmpty(p) && new File(p).exists()) return p;
                    }
                } finally {
                    c.close();
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "resolve uri failed", t);
        }
        return null;
    }

    private String displayNameOf(Uri uri) {
        try {
            Cursor c = getContentResolver().query(uri, null, null, null, null);
            if (c != null) {
                try {
                    if (c.moveToFirst()) {
                        int idx = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME);
                        if (idx >= 0) {
                            String n = c.getString(idx);
                            if (!TextUtils.isEmpty(n)) return n;
                        }
                    }
                } finally {
                    c.close();
                }
            }
        } catch (Throwable ignored) {
        }
        String last = uri.getLastPathSegment();
        return TextUtils.isEmpty(last) ? getString(R.string.app_name) : last;
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemUi();
        // 回到前台：把保活服务收掉，通知栏不留多余图标
        if (PlaybackService.isRunning()) PlaybackService.stop(this);
        if (isVideo && playOnResume && prepared && !userPaused) {
            try {
                player.start();
            } catch (Throwable ignored) {
            }
            playOnResume = false;
            updatePlayIcon();
        }
        if (prepared) startProgress();
        scheduleHide();
    }

    @Override
    protected void onPause() {
        super.onPause();
        saveResume();
        // v2.4：锁屏 / 切到后台不再停播，继续出声（视频也只是没有画面）。
        // 同时把进程升为前台服务，避免被系统当后台闲置进程清理掉。
        if (prepared && isPlaying()) {
            startBackground();
        }
        stopProgress();
    }

    /** 离开界面前启动保活服务，锁屏、蓝牙、车机方向盘都能继续控制 */
    private void startBackground() {
        try {
            PlaybackService.bindCtl(this);
            PlaybackService.start(this, titleText(), subtitleText());
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onStop() {
        saveResume();
        if (prepared && isPlaying() && !PlaybackService.isRunning()) startBackground();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        PlaybackService.unbindCtl(this);
        if (PlaybackService.isRunning()) PlaybackService.stop(this);
        ui.removeCallbacksAndMessages(null);
        handler.removeCallbacks(fftWatchdog);
        stopVisualizer();
        releasePlayer();
        super.onDestroy();
    }

    // ------------------------------------------------------------ 后台服务回调

    @Override
    public String title() {
        return titleText();
    }

    @Override
    public String subtitle() {
        return subtitleText();
    }

    private String titleText() {
        try {
            if (tvSong != null) {
                CharSequence cs = tvSong.getText();
                if (cs != null && cs.length() > 0) return cs.toString();
            }
        } catch (Throwable ignored) {
        }
        return currentPath == null ? "本地播放器" : FileUtils.fileName(currentPath);
    }

    private String subtitleText() {
        if (isVideo) return "视频";
        try {
            if (tvArtist != null) {
                CharSequence cs = tvArtist.getText();
                if (cs != null && cs.length() > 0) return cs.toString();
            }
        } catch (Throwable ignored) {
        }
        return "本地音乐";
    }

    @Override
    public boolean playing() {
        return isPlaying();
    }

    @Override
    public int position() {
        return currentPosition();
    }

    @Override
    public int duration() {
        return duration;
    }

    @Override
    public void onToggle() {
        ui.post(this::togglePlay);
    }

    @Override
    public void onNext() {
        ui.post(this::playNext);
    }

    @Override
    public void onPrev() {
        ui.post(this::playPrev);
    }

    @Override
    public void onSeek(long ms) {
        ui.post(() -> {
            if (player == null) return;
            try {
                player.seekTo((int) ms);
            } catch (Throwable ignored) {
            }
            startProgress();
        });
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        hideSystemUi();
        videoBox.post(this::layoutVideo);
        layoutAudio();
        updateOrientLabel();
        applyControlLayout(getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE);
    }

    private void hideSystemUi() {
        View decor = getWindow().getDecorView();
        decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    // ------------------------------------------------------------ 准备播放

    private void prepare(int i) {
        if (paths == null || paths.length == 0) return;
        index = ((i % paths.length) + paths.length) % paths.length;
        currentPath = paths[index];
        boolean fromUri = singleUri != null && !(new File(currentPath).isFile());
        isVideo = FileUtils.isVideoPath(fromUri ? singleTitle : currentPath);
        prepared = false;
        duration = 0;
        rawVideoW = rawVideoH = videoW = videoH = 0;
        videoRotation = 0;
        playWhenPrepared = true;
        userPaused = false;
        dragging = false;
        gestureSeekBase = -1;
        gestureSeekTarget = -1;

        stopVisualizer();
        releasePlayer();

        if (tvNow != null) tvNow.setText(fromUri ? singleTitle : FileUtils.fileName(currentPath));
        tvCur.setText("00:00");
        tvDur.setText("--:--");
        seekBar.setProgress(0);
        seekBar.setSecondaryProgress(0);
        tvSong.setText(fromUri ? FileUtils.stripExt(singleTitle)
                : FileUtils.stripExt(FileUtils.fileName(currentPath)));
        tvArtist.setText("");
        tvMeta.setText("");
        cover.setCover(null);
        tvLoading.setText(R.string.loading);
        showLoading(true);
        updateUiMode();
        updateFavIcon();
        updateSpeedLabel();
        updateLoopLabel();
        updateRatioLabel();
        updateOrientLabel();

        player = new MediaPlayer();
        try {
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(isVideo
                            ? AudioAttributes.CONTENT_TYPE_MOVIE
                            : AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
        } catch (Throwable t) {
            Log.w(TAG, "audio attributes failed", t);
        }
        player.setOnPreparedListener(mp -> onPrepared());
        player.setOnCompletionListener(mp -> onCompleted());
        player.setOnErrorListener((mp, what, extra) -> {
            lastErrorWhat = what;
            lastErrorExtra = extra;
            onPlayError();
            return true;
        });
        player.setOnVideoSizeChangedListener((mp, w, h) -> {
            rawVideoW = w;
            rawVideoH = h;
            applyVideoSize();
        });
        try {
            if (fromUri) {
                player.setDataSource(this, singleUri);
                dataSourceKind = "外部 URI";
            } else {
                bindDataSource(player, currentPath);
            }
            try {
                player.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
            } catch (Throwable ignored) {
            }
            if (isVideo && surfaceReady) {
                attachDisplay(surfaceView.getHolder());
            }
            player.prepareAsync();
            if (fromUri) {
                lyricView.setLyrics(null);
            } else if (!isVideo) {
                loadSongInfo(currentPath);
            } else {
                readVideoRotation(currentPath);
            }
        } catch (Throwable t) {
            Log.w(TAG, "prepare failed", t);
            onPlayError();
        }
    }

    /**
     * 绑定数据源：媒体库 content URI → 文件描述符 → 文件路径，逐级回退。
     * 鸿蒙电视、Android 11+ 部分机型会限制第三方应用直接按路径读存储，
     * 前两种方式走系统授权通道，能显著提高「扫到但播不了」的成功率。
     */
    private void bindDataSource(MediaPlayer mp, String path) throws Exception {
        closeFdHolder();
        Uri contentUri = MediaLibrary.findContentUri(this, path);
        if (contentUri != null) {
            try {
                mp.setDataSource(this, contentUri);
                dataSourceKind = "媒体库 URI";
                return;
            } catch (Throwable t) {
                Log.w(TAG, "setDataSource(content uri) failed, fallback to fd", t);
            }
        }
        try {
            android.content.res.AssetFileDescriptor afd = getContentResolver()
                    .openAssetFileDescriptor(Uri.fromFile(new File(path)), "r");
            if (afd != null && afd.getFileDescriptor() != null) {
                fdHolder = afd;
                mp.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
                dataSourceKind = "文件描述符";
                return;
            }
        } catch (Throwable t) {
            Log.w(TAG, "setDataSource(fd) failed, fallback to path", t);
        }
        mp.setDataSource(path);
        dataSourceKind = "文件路径";
    }

    private void closeFdHolder() {
        if (fdHolder != null) {
            try {
                fdHolder.close();
            } catch (Throwable ignored) {
            }
            fdHolder = null;
        }
    }

    private void onPrepared() {
        prepared = true;
        errorStreak = 0;
        showLoading(false);
        duration = player.getDuration();
        if (duration < 0) duration = 0;
        tvDur.setText(FileUtils.formatDuration(duration));
        writeBackDuration(duration);

        if (playWhenPrepared) {
            try {
                player.start();
            } catch (Throwable ignored) {
            }
        }
        applySpeedInternal(speed);
        updatePlayIcon();
        spectrum.setPlaying(true);
        startProgress();
        if (!isVideo) {
            setupVisualizer();
            updateAudioMetaLine();
        }
        requestFocusGain();
        scheduleHide();
        resumeFromLastStop();
    }

    /** 同一个文件如果上次没看完/听完，自动跳到上次位置继续（位置太靠近开头或结尾时不跳） */
    private void resumeFromLastStop() {
        if (prefs == null || TextUtils.isEmpty(currentPath)) return;
        String lp = prefs.getString(KEY_LAST_PATH, null);
        int pos = prefs.getInt(KEY_LAST_POS, 0);
        if (lp == null || !lp.equals(currentPath)) return;
        if (pos < 5000) return;
        if (duration > 0 && pos > duration - 3000) return;
        try {
            player.seekTo(pos);
            startProgress();
        } catch (Throwable ignored) {
        }
        showToast("已从 " + FileUtils.formatDuration(pos) + " 继续播放");
    }

    /** 记录退出时的曲目、位置和当时的播放列表，供下次「继续播放」 */
    private void saveResume() {
        if (prefs == null || !prepared || TextUtils.isEmpty(currentPath)) return;
        int pos = 0;
        try {
            pos = Math.max(0, player.getCurrentPosition());
        } catch (Throwable ignored) {
        }
        SharedPreferences.Editor ed = prefs.edit()
                .putString(KEY_LAST_PATH, currentPath)
                .putString(KEY_LAST_NAME, FileUtils.fileName(currentPath))
                .putInt(KEY_LAST_POS, pos)
                .putInt(KEY_LAST_DUR, duration)
                .putString(KEY_LAST_SOURCE, queueSource == null ? "" : queueSource)
                .putInt(KEY_LAST_INDEX, index);
        if (paths != null && paths.length > 0) {
            StringBuilder sb = new StringBuilder();
            int n = Math.min(paths.length, 800);
            for (int i = 0; i < n; i++) {
                if (i > 0) sb.append('\n');
                sb.append(paths[i]);
            }
            ed.putString(KEY_LAST_PATHS, sb.toString());
            ed.putString(KEY_LAST_SOURCE, queueSource == null ? "" : queueSource);
        }
        ed.apply();
    }

    /** 把播放器给出的真实时长回写到曲库条目，列表下次显示更完整 */
    private void writeBackDuration(int dur) {
        if (dur <= 0 || lib == null || currentPath == null) return;
        try {
            List<MediaItem> all = lib.items();
            if (all == null) return;
            for (int i = 0; i < all.size(); i++) {
                MediaItem m = all.get(i);
                if (m != null && m.path.equals(currentPath)) {
                    if (m.duration <= 0) m.duration = dur;
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void releasePlayer() {
        if (player == null) return;
        try {
            player.reset();
        } catch (Throwable ignored) {
        }
        try {
            player.release();
        } catch (Throwable ignored) {
        }
        player = null;
        prepared = false;
        closeFdHolder();
    }

    private void onPlayError() {
        showLoading(false);
        errorStreak++;
        final String reason = errorReason();
        Log.w(TAG, "playback error(" + lastErrorWhat + "/" + lastErrorExtra + ") via "
                + dataSourceKind + ": " + reason);
        boolean canSkip = paths != null && paths.length > 1 && errorStreak < 3;
        if (canSkip) {
            showToast("这一首播不了，已跳过");
            ui.postDelayed(() -> {
                if (!isFinishing() && !isDestroyed()) prepare(index + 1);
            }, 700);
        } else {
            showPlayErrorDialog(reason);
        }
    }

    /** 把系统给的错误码翻译成人能看懂的原因 */
    private String errorReason() {
        int extra = lastErrorExtra;
        if (extra == MediaPlayer.MEDIA_ERROR_UNSUPPORTED) {
            return "系统解码器不支持这个文件的编码或封装（常见于 H.265 10bit、AV1、VC-1、RMVB、部分 MKV）。";
        }
        if (extra == MediaPlayer.MEDIA_ERROR_MALFORMED) {
            return "文件封装异常或已损坏，播放器解析不了。";
        }
        if (extra == MediaPlayer.MEDIA_ERROR_IO) {
            return "读不到文件内容：文件可能在外接 U 盘/移动硬盘上，或系统限制第三方应用读取该目录。";
        }
        if (extra == MediaPlayer.MEDIA_ERROR_TIMED_OUT) {
            return "读取超时，文件可能在 U 盘、移动硬盘或网络盘上。";
        }
        return "系统播放组件报错（" + lastErrorWhat + "/" + extra + "）。";
    }

    private void showPlayErrorDialog(String reason) {
        showControls();
        if (isFinishing() || isDestroyed()) return;
        String name = singleUri != null ? singleTitle : FileUtils.fileName(currentPath);
        new AlertDialog.Builder(this)
                .setTitle("无法播放：" + name)
                .setMessage(reason
                        + "\n\n可以这样处理：\n"
                        + "· 点「用系统播放器打开」，交给电视自带媒体中心解码（能力通常更全）\n"
                        + "· 视频在外接 U 盘时，先复制到电视内部存储再播放\n"
                        + "· 换成 H.264 编码的 MP4 版本最通用")
                .setPositiveButton("用系统播放器打开", (d, w) -> openWithSystemPlayer())
                .setNeutralButton("重试", (d, w) -> prepare(index))
                .setNegativeButton("关闭", null)
                .show();
    }

    /** 交给系统播放器/媒体中心播放（content URI，避免 file:// 被拦） */
    private void openWithSystemPlayer() {
        Uri u;
        if (singleUri != null) {
            u = singleUri;
        } else {
            u = MediaLibrary.findContentUri(this, currentPath);
            if (u == null) u = FileProviderLite.uriFor(currentPath);
        }
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(u, isVideo ? "video/*" : "audio/*");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(i);
        } catch (Throwable t) {
            Log.w(TAG, "open system player failed", t);
            showToast("这台设备没有可用的系统播放器");
        }
    }

    // ------------------------------------------------------------ 播放控制

    private boolean isPlaying() {
        try {
            return player != null && prepared && player.isPlaying();
        } catch (Throwable t) {
            return false;
        }
    }

    private int currentPosition() {
        try {
            return player != null && prepared ? player.getCurrentPosition() : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    private void togglePlay() {
        if (player == null) return;
        if (!prepared) {
            playWhenPrepared = true;
            showLoading(true);
            return;
        }
        boolean playing = isPlaying();
        try {
            if (playing) {
                player.pause();
                userPaused = true;
                spectrum.setPlaying(false);
            } else {
                if (duration > 0 && currentPosition() >= duration - 400) {
                    player.seekTo(0);
                }
                player.start();
                userPaused = false;
                spectrum.setPlaying(true);
                requestFocusGain();
            }
        } catch (Throwable t) {
            Log.w(TAG, "toggle play failed", t);
        }
        updatePlayIcon();
    }

    private void updatePlayIcon() {
        if (btnPlay != null) {
            btnPlay.setImageResource(isPlaying() ? R.drawable.ic_pause : R.drawable.ic_play);
        }
        // 后台播放中：播放/暂停状态变了要立刻同步到通知与锁屏卡片
        if (PlaybackService.isRunning()) PlaybackService.update(this);
    }

    private void playNext() {
        if (paths == null || paths.length == 0) return;
        if (loopMode == LOOP_RANDOM) {
            prepare(randomIndex());
        } else {
            prepare(index + 1);
        }
    }

    private void playPrev() {
        if (paths == null || paths.length == 0) return;
        if (loopMode == LOOP_RANDOM) {
            prepare(randomIndex());
        } else {
            prepare(index - 1);
        }
    }

    private int randomIndex() {
        if (paths.length <= 1) return 0;
        int r;
        int guard = 0;
        do {
            r = random.nextInt(paths.length);
            guard++;
        } while (r == index && guard < 20);
        return r;
    }

    private void onCompleted() {
        if (paths == null || paths.length == 0) return;
        switch (loopMode) {
            case LOOP_SINGLE:
                seekTo(0);
                try {
                    player.start();
                } catch (Throwable ignored) {
                }
                updatePlayIcon();
                break;
            case LOOP_ORDER:
                if (index + 1 < paths.length) {
                    prepare(index + 1);
                } else {
                    stopAtEnd();
                }
                break;
            case LOOP_RANDOM:
                prepare(randomIndex());
                break;
            default:
                prepare(index + 1);
                break;
        }
    }

    private void stopAtEnd() {
        try {
            if (player != null && prepared) player.pause();
        } catch (Throwable ignored) {
        }
        tvCur.setText(FileUtils.formatDuration(duration));
        seekBar.setProgress(1000);
        updatePlayIcon();
        showControls();
        showToast("播放结束");
    }

    private void seekTo(int ms) {
        if (player == null || !prepared) return;
        if (duration > 0) {
            ms = Math.max(0, Math.min(duration, ms));
        } else {
            ms = Math.max(0, ms);
        }
        try {
            player.seekTo(ms);
        } catch (Throwable ignored) {
        }
        tvCur.setText(FileUtils.formatDuration(ms));
        if (duration > 0) {
            seekBar.setProgress((int) (ms * 1000L / duration));
        }
    }

    private void seekBy(int delta) {
        if (!prepared) return;
        int pos = currentPosition();
        seekTo(pos + delta);
        showControls();
        showToast((delta > 0 ? "快进 " : "快退 ") + (Math.abs(delta) / 1000) + " 秒");
    }

    // ------------------------------------------------------------ 倍速

    private void applySpeed(float s) {
        speed = s;
        holdSavedSpeed = -1f;
        prefs.edit().putFloat("speed", s).apply();
        applySpeedInternal(s);
        updateSpeedLabel();
    }

    private void applySpeedInternal(float s) {
        if (player == null || !prepared) return;
        boolean wasPlaying = isPlaying();
        try {
            PlaybackParams params = new PlaybackParams();
            params.setSpeed(s);
            params.setPitch(1f);
            player.setPlaybackParams(params);
        } catch (Throwable t) {
            Log.w(TAG, "setPlaybackParams failed: " + s, t);
            return;
        }
        if (!wasPlaying) {
            try {
                player.pause();
            } catch (Throwable ignored) {
            }
        }
    }

    private void beginHoldSpeed() {
        if (holdSavedSpeed >= 0) return;
        holdSavedSpeed = speed;
        applySpeedInternal(2f);
        btnSpeed.setText("2.0x");
        showToast("2.0x 快速播放");
    }

    private void endHoldSpeed() {
        if (holdSavedSpeed < 0) return;
        float restore = holdSavedSpeed;
        holdSavedSpeed = -1f;
        applySpeedInternal(restore);
        updateSpeedLabel();
        hideToast();
    }

    private static String speedLabel(float s) {
        if (Math.abs(s - Math.round(s)) < 0.001f) {
            return String.format(Locale.US, "%.0fx", s);
        }
        String t = String.format(Locale.US, "%.2f", s);
        if (t.endsWith("0")) t = t.substring(0, t.length() - 1);
        return t + "x";
    }

    private void updateSpeedLabel() {
        btnSpeed.setText(speedLabel(speed));
    }

    // ------------------------------------------------------------ 循环

    private void setLoopMode(int m) {
        loopMode = m;
        prefs.edit().putInt("loop_mode", m).apply();
        updateLoopLabel();
        showToast("循环方式：" + loopLabel());
    }

    private String loopLabel() {
        return LOOP_LABELS[Math.max(0, Math.min(LOOP_LABELS.length - 1, loopMode))];
    }

    private String loopShort() {
        return LOOP_SHORT[Math.max(0, Math.min(LOOP_SHORT.length - 1, loopMode))];
    }

    private void updateLoopLabel() {
        btnLoop.setText(loopShort());
    }

    // ------------------------------------------------------------ 画面

    private void setScaleMode(int m) {
        scaleMode = m;
        prefs.edit().putInt("scale_mode", m).apply();
        updateRatioLabel();
        layoutVideo();
        showToast("画面：" + ratioLabel());
    }

    private String ratioLabel() {
        if (scaleMode == SCALE_CROP) return "裁剪";
        if (scaleMode == SCALE_STRETCH) return "拉伸";
        return "适应";
    }

    private void updateRatioLabel() {
        btnRatio.setText(ratioLabel());
    }

    private void updateUiMode() {
        if (isVideo) {
            audioPanel.setVisibility(View.GONE);
            videoBox.setVisibility(View.VISIBLE);
            btnRatio.setVisibility(View.VISIBLE);
            btnOrient.setVisibility(View.VISIBLE);
            cover.setSpinning(false);
            spectrum.setPlaying(false);
            videoBox.post(this::layoutVideo);
        } else {
            audioPanel.setVisibility(View.VISIBLE);
            btnRatio.setVisibility(View.GONE);
            btnOrient.setVisibility(View.VISIBLE);
            cover.setSpinning(true);
            spectrum.setPlaying(true);
            layoutAudio();
        }
        applyLyricVisibility();
    }

    private void applyVideoSize() {
        if (rawVideoW <= 0 || rawVideoH <= 0) return;
        int w = rawVideoW;
        int h = rawVideoH;
        if (videoRotation == 90 || videoRotation == 270) {
            int t = w;
            w = h;
            h = t;
        }
        videoW = w;
        videoH = h;
        layoutVideo();
    }

    private void layoutVideo() {
        if (!isVideo || surfaceView == null) return;
        int cw = videoBox.getWidth();
        int ch = videoBox.getHeight();
        if (cw <= 0 || ch <= 0) return;
        int vw = videoW > 0 ? videoW : 16;
        int vh = videoH > 0 ? videoH : 9;
        int w;
        int h;
        if (scaleMode == SCALE_STRETCH) {
            w = cw;
            h = ch;
        } else {
            float scale = scaleMode == SCALE_CROP
                    ? Math.max(cw / (float) vw, ch / (float) vh)
                    : Math.min(cw / (float) vw, ch / (float) vh);
            w = Math.max(1, Math.round(vw * scale));
            h = Math.max(1, Math.round(vh * scale));
        }
        ViewGroup.LayoutParams lp = surfaceView.getLayoutParams();
        if (lp instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) lp;
            flp.width = w;
            flp.height = h;
            flp.gravity = Gravity.CENTER;
            surfaceView.setLayoutParams(flp);
        } else {
            FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(w, h);
            flp.gravity = Gravity.CENTER;
            surfaceView.setLayoutParams(flp);
        }
    }

    private void layoutAudio() {
        if (isVideo || audioPanel == null) return;
        final boolean land = getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        // 横屏底部整块让给控制栏，顶部避开返回键；竖屏保持原留白
        int padBottom = land ? dp(126) : dp(148);
        int padTop = land ? dp(58) : dp(74);
        if (audioPanel.getPaddingBottom() != padBottom
                || audioPanel.getPaddingTop() != padTop) {
            audioPanel.setPadding(audioPanel.getPaddingLeft(), padTop,
                    audioPanel.getPaddingRight(), padBottom);
        }
        applyAudioStructure(land);
        applyAudioTextSize(land);
        audioPanel.post(() -> {
            int pw = audioPanel.getWidth() - audioPanel.getPaddingLeft()
                    - audioPanel.getPaddingRight();
            int ph = audioPanel.getHeight() - audioPanel.getPaddingTop()
                    - audioPanel.getPaddingBottom();
            if (pw <= 0 || ph <= 0) return;
            // 封面是"唱片"：竖屏占上方一行，横屏缩到左列，保证频谱/歌词和控制栏都有空间
            int size;
            if (land) {
                int leftW = (int) (pw * LEFT_COL_RATIO);
                size = Math.min((int) (leftW * 0.62f), (int) (ph * 0.70f));
                size = Math.min(size, dp(170));
            } else {
                size = Math.min((int) (pw * 0.38f), (int) (ph * 0.30f));
                size = Math.min(size, dp(180));
            }
            size = Math.max(size, dp(72));
            ViewGroup.LayoutParams lp = cover.getLayoutParams();
            if (lp != null && (lp.width != size || lp.height != size)) {
                lp.width = size;
                lp.height = size;
                cover.setLayoutParams(lp);
            }
        });
    }

    /** 左列（唱片 + 歌曲信息）占横屏宽度的比例 */
    private static final float LEFT_COL_RATIO = 0.42f;

    /**
     * 按屏幕方向重排音频页：
     * 竖屏 = 上方「左唱片 + 右信息」一行，下方整宽频谱/歌词；
     * 横屏 = 左侧「唱片 + 歌曲信息」一列，右侧频谱/歌词（车机、平板横放、电视、手机横屏通用）。
     */
    private void applyAudioStructure(boolean land) {
        if (audioPanel == null || audioTop == null || audioMid == null) return;
        audioPanel.setOrientation(land ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);

        LinearLayout.LayoutParams topLp = (LinearLayout.LayoutParams) audioTop.getLayoutParams();
        LinearLayout.LayoutParams midLp = (LinearLayout.LayoutParams) audioMid.getLayoutParams();
        if (land) {
            topLp.width = 0;
            topLp.height = LinearLayout.LayoutParams.MATCH_PARENT;
            topLp.weight = LEFT_COL_RATIO;
            midLp.width = 0;
            midLp.height = LinearLayout.LayoutParams.MATCH_PARENT;
            midLp.weight = 1f - LEFT_COL_RATIO;
            midLp.topMargin = 0;
            midLp.leftMargin = dp(20);
        } else {
            topLp.width = LinearLayout.LayoutParams.MATCH_PARENT;
            topLp.height = LinearLayout.LayoutParams.WRAP_CONTENT;
            topLp.weight = 0f;
            midLp.width = LinearLayout.LayoutParams.MATCH_PARENT;
            midLp.height = 0;
            midLp.weight = 1f;
            midLp.topMargin = dp(10);
            midLp.leftMargin = 0;
        }
        audioTop.setLayoutParams(topLp);
        audioMid.setLayoutParams(midLp);

        // 两种方向都是唱片在左、文字在右，横屏只是把整组收进窄一列
        audioTop.setOrientation(LinearLayout.HORIZONTAL);
        audioTop.setGravity(Gravity.CENTER_VERTICAL);
        if (tvSong != null) tvSong.setGravity(Gravity.LEFT);
        if (tvArtist != null) tvArtist.setGravity(Gravity.LEFT);
        if (tvMeta != null) tvMeta.setGravity(Gravity.LEFT);

        if (audioInfo != null) {
            LinearLayout.LayoutParams infoLp =
                    (LinearLayout.LayoutParams) audioInfo.getLayoutParams();
            infoLp.width = 0;
            infoLp.height = LinearLayout.LayoutParams.WRAP_CONTENT;
            infoLp.weight = 1f;
            infoLp.leftMargin = dp(land ? 14 : 16);
            infoLp.topMargin = 0;
            audioInfo.setLayoutParams(infoLp);
        }

        // 横屏控制栏压扁成一行，把高度腾给频谱/歌词
        applyControlLayout(land);
    }

    /**
     * 控制栏排布：
     * 竖屏 = 文件名行 / 进度条行 / 按钮行（三行，手指好按）；
     * 横屏 = 文件名行 /「按钮行在左 + 进度条在最右侧一行」，把中间画面区让出来。
     */
    private void applyControlLayout(boolean land) {
        if (controls == null) return;
        if (!ctrlLayoutDone || land != ctrlLayoutLand) {
            ctrlLayoutDone = true;
            ctrlLayoutLand = land;
            if (ctrlBottom != null && ctrlSeekRow != null && ctrlBtnScroll != null) {
                ctrlBottom.removeAllViews();
                if (land) {
                    ctrlBottom.setOrientation(LinearLayout.HORIZONTAL);
                    LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                    btnLp.gravity = Gravity.CENTER_VERTICAL;
                    btnLp.rightMargin = dp(12);
                    ctrlBottom.addView(ctrlBtnScroll, btnLp);

                    int seekW = Math.min(dp(320),
                            Math.round(getResources().getDisplayMetrics().widthPixels * 0.34f));
                    LinearLayout.LayoutParams seekLp = new LinearLayout.LayoutParams(
                            seekW, LinearLayout.LayoutParams.WRAP_CONTENT);
                    seekLp.gravity = Gravity.CENTER_VERTICAL;
                    ctrlBottom.addView(ctrlSeekRow, seekLp);
                    if (seekBar != null) seekBar.setPadding(seekBar.getPaddingLeft(),
                            dp(6), seekBar.getPaddingRight(), dp(6));
                } else {
                    ctrlBottom.setOrientation(LinearLayout.VERTICAL);
                    LinearLayout.LayoutParams seekLp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT);
                    seekLp.topMargin = dp(2);
                    ctrlBottom.addView(ctrlSeekRow, seekLp);
                    ctrlBottom.addView(ctrlBtnScroll, new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT));
                }
                // 进度条行的 margin 交给 LayoutParams 管，避免重复叠加
                if (ctrlSeekRow.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                    ((LinearLayout.LayoutParams) ctrlSeekRow.getLayoutParams()).leftMargin = 0;
                }
            }
        }
        controls.setPadding(controls.getPaddingLeft(),
                land ? dp(14) : ctrlPadTop,
                controls.getPaddingRight(),
                land ? dp(12) : ctrlPadBottom);
    }

    /** 横屏空间小，歌名等信息字号相应缩小 */
    private void applyAudioTextSize(boolean land) {
        if (tvSong != null) tvSong.setTextSize(land ? 16 : 20);
        if (tvArtist != null) tvArtist.setTextSize(land ? 11 : 12);
        if (tvMeta != null) tvMeta.setTextSize(land ? 11 : 12);
    }

    private void toggleOrientation() {
        try {
            int o = getResources().getConfiguration().orientation;
            if (o == Configuration.ORIENTATION_LANDSCAPE) {
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            } else {
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
            }
            ui.postDelayed(this::updateOrientLabel, 400);
        } catch (Throwable t) {
            showToast("该设备不支持切换方向");
        }
    }

    private void updateOrientLabel() {
        int o = getResources().getConfiguration().orientation;
        btnOrient.setText(o == Configuration.ORIENTATION_LANDSCAPE
                ? R.string.orient_land : R.string.orient_port);
    }

    // ------------------------------------------------------------ 收藏

    private void toggleFav() {
        if (TextUtils.isEmpty(currentPath)) return;
        boolean added = lib.toggleFavorite(currentPath);
        updateFavIcon();
        showToast(added ? "已加入收藏" : "已取消收藏");
    }

    private void updateFavIcon() {
        boolean fav = lib.isFavorite(currentPath);
        btnFav.setColorFilter(fav ? 0xFFFFC15E : 0xFFDDE7F7);
    }

    // ------------------------------------------------------------ 频谱

    private void setupVisualizer() {
        stopVisualizer();
        if (isVideo || player == null) return;
        fftFrames = 0;
        // 第一优先：系统 Visualizer（最省电，音质零影响）
        if (tryVisualizer(player.getAudioSessionId())) {
            spectrum.setSimulated(false);
        } else if (tryVisualizer(0)) {
            // 部分车机/电视只支持全局输出混音的可视化
            spectrum.setSimulated(false);
        } else {
            Log.w(TAG, "visualizer unavailable on this build");
            spectrum.setSimulated(true);
        }
        // 1.6 秒后如果还没有任何 FFT 回调，说明这套系统没实现可视化，改用本地解码分析
        handler.postDelayed(fftWatchdog, 1600);
        handler.postDelayed(fftWatchdog, 3600);
    }

    private boolean tryVisualizer(int sessionId) {
        try {
            visualizer = new Visualizer(sessionId);
            int[] range = Visualizer.getCaptureSizeRange();
            int size = Math.min(1024, range[1]);
            if (size < range[0]) size = range[0];
            visualizer.setCaptureSize(size);
            visualizer.setDataCaptureListener(new Visualizer.OnDataCaptureListener() {
                @Override
                public void onWaveFormDataCapture(Visualizer v, byte[] data, int rate) {
                }

                @Override
                public void onFftDataCapture(Visualizer v, byte[] data, int rate) {
                    if (data != null) {
                        fftFrames++;
                        if (spectrum != null) spectrum.feedFft(data.clone());
                    }
                }
            }, Visualizer.getMaxCaptureRate() / 2, false, true);
            visualizer.setEnabled(true);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "visualizer session " + sessionId + " failed", t);
            if (visualizer != null) {
                try {
                    visualizer.release();
                } catch (Throwable ignored) {
                }
                visualizer = null;
            }
            return false;
        }
    }

    private final Runnable fftWatchdog = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || isVideo) return;
            if (fftFrames > 0) {
                // 系统可视化正常，不用本地解码
                stopFftAnalyzer();
                return;
            }
            startFftAnalyzer();
        }
    };

    /** 本地解码 + FFT：系统没有 Visualizer 时的兜底，效果仍然跟随音乐 */
    private void startFftAnalyzer() {
        if (isVideo || player == null) return;
        final String p = localFileForAnalyzer(currentPath);
        if (p == null) return;
        if (fftAnalyzer != null && fftAnalyzer.isRunning()) return;
        fftAnalyzer = new AudioFftAnalyzer(new AudioFftAnalyzer.Callback() {
            @Override
            public long positionMs() {
                try {
                    return player == null ? 0 : player.getCurrentPosition();
                } catch (Throwable t) {
                    return 0;
                }
            }

            @Override
            public boolean isPlaying() {
                try {
                    return player != null && player.isPlaying();
                } catch (Throwable t) {
                    return false;
                }
            }

            @Override
            public void onBands(float[] bands) {
                if (spectrum != null) spectrum.feedBands(bands);
            }
        });
        fftAnalyzer.start(p);
    }

    /** 把 file:// 或 content:// 解析成本机文件路径，给频谱分析用；解析不到返回 null */
    private String localFileForAnalyzer(String p) {
        if (p == null || p.length() == 0) return null;
        try {
            if (p.startsWith("file://")) {
                Uri u = Uri.parse(p);
                p = u.getPath();
            } else if (p.startsWith("content://")) {
                android.database.Cursor c = getContentResolver().query(
                        Uri.parse(p), new String[]{"_data"}, null, null, null);
                if (c != null) {
                    try {
                        if (c.moveToFirst()) p = c.getString(0);
                    } finally {
                        c.close();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (p == null || p.length() == 0) return null;
        return new java.io.File(p).isFile() ? p : null;
    }

    private void stopFftAnalyzer() {
        if (fftAnalyzer != null) {
            fftAnalyzer.stop();
            fftAnalyzer = null;
        }
    }

    private void stopVisualizer() {
        if (visualizer != null) {
            try {
                visualizer.setEnabled(false);
            } catch (Throwable ignored) {
            }
            try {
                visualizer.release();
            } catch (Throwable ignored) {
            }
            visualizer = null;
        }
        stopFftAnalyzer();
        if (spectrum != null) spectrum.setSimulated(true);
    }

    // ------------------------------------------------------------ 音频信息

    private void updateAudioMetaLine() {
        StringBuilder sb = new StringBuilder();
        sb.append(FileUtils.ext(currentPath).toUpperCase(Locale.US));
        File f = new File(currentPath);
        sb.append("  ·  ").append(FileUtils.formatSize(f.length()));
        if (duration > 0) {
            sb.append("  ·  ").append(FileUtils.formatDuration(duration));
        }
        sb.append("  ·  ").append(FileUtils.folderLabel(FileUtils.parentOf(currentPath)));
        tvMeta.setText(sb.toString());
    }

    private void loadSongInfo(final String path) {
        new Thread(() -> {
            String title = null;
            String artist = null;
            String album = null;
            Bitmap bmp = null;
            MediaMetadataRetriever r = new MediaMetadataRetriever();
            try {
                r.setDataSource(path);
                title = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
                artist = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
                album = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM);
                byte[] art = r.getEmbeddedPicture();
                if (art != null && art.length > 0) {
                    bmp = decodeSampled(art, 720);
                }
            } catch (Throwable ignored) {
            } finally {
                try {
                    r.release();
                } catch (Throwable ignored) {
                }
            }
            if (bmp == null) {
                bmp = loadFolderCover(path);
            }
            Lyrics lyr = Lyrics.load(path, 0);
            final String ft = title;
            final String fa = artist;
            final String fb = album;
            final Bitmap fbm = bmp;
            final Lyrics flyr = lyr;
            runOnUiThread(() -> {
                if (!path.equals(currentPath)) return;
                if (!TextUtils.isEmpty(ft)) tvSong.setText(ft);
                String sub = !TextUtils.isEmpty(fa) ? fa : "未知艺术家";
                if (!TextUtils.isEmpty(fb)) sub = sub + "  ·  " + fb;
                tvArtist.setText(sub);
                if (fbm != null) cover.setCover(fbm);
                lyricView.setLyrics(flyr);
                // 用户从未手动选择过时：有歌词就显示歌词，没有就显示频谱
                if (prefs != null && !prefs.contains(PREF_LYRIC)) {
                    showLyric = flyr != null && !flyr.isEmpty();
                }
                applyLyricVisibility();
                updateAudioMetaLine();
            });
        }, "audio-meta").start();
    }

    private void readVideoRotation(final String path) {
        new Thread(() -> {
            int rot = 0;
            MediaMetadataRetriever r = new MediaMetadataRetriever();
            try {
                r.setDataSource(path);
                String v = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
                if (v != null) rot = Integer.parseInt(v.trim());
            } catch (Throwable ignored) {
            } finally {
                try {
                    r.release();
                } catch (Throwable ignored) {
                }
            }
            final int fr = rot;
            runOnUiThread(() -> {
                if (!path.equals(currentPath)) return;
                videoRotation = fr;
                applyVideoSize();
            });
        }, "video-rotation").start();
    }

    private Bitmap loadFolderCover(String path) {
        String base = path;
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);
        String[] suffixes = {".jpg", ".jpeg", ".png", ".webp"};
        for (String s : suffixes) {
            File f = new File(base + s);
            if (f.exists()) {
                Bitmap b = decodeSampled(f.getAbsolutePath(), 720);
                if (b != null) return b;
            }
        }
        String[] names = {"folder.jpg", "cover.jpg", "Folder.jpg", "Cover.jpg", "albumart.jpg"};
        File dir = new File(FileUtils.parentOf(path));
        for (String n : names) {
            File f = new File(dir, n);
            if (f.exists()) {
                Bitmap b = decodeSampled(f.getAbsolutePath(), 720);
                if (b != null) return b;
            }
        }
        return null;
    }

    private Bitmap decodeSampled(String file, int maxSize) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file, o);
            o.inSampleSize = sampleSize(o.outWidth, o.outHeight, maxSize);
            o.inJustDecodeBounds = false;
            return BitmapFactory.decodeFile(file, o);
        } catch (Throwable t) {
            return null;
        }
    }

    private Bitmap decodeSampled(byte[] data, int maxSize) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            o.inSampleSize = sampleSize(o.outWidth, o.outHeight, maxSize);
            o.inJustDecodeBounds = false;
            return BitmapFactory.decodeByteArray(data, 0, data.length, o);
        } catch (Throwable t) {
            return null;
        }
    }

    private static int sampleSize(int w, int h, int maxSize) {
        int scale = 1;
        while (w / scale > maxSize || h / scale > maxSize) {
            scale *= 2;
            if (scale > 16) break;
        }
        return scale;
    }

    // ------------------------------------------------------------ 音频焦点

    private final AudioManager.OnAudioFocusChangeListener focusListener =
            new AudioManager.OnAudioFocusChangeListener() {
                @Override
                public void onAudioFocusChange(int focusChange) {
                    if (focusChange == AudioManager.AUDIOFOCUS_LOSS
                            || focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        if (isPlaying()) {
                            focusLossPaused = true;
                            try {
                                player.pause();
                            } catch (Throwable ignored) {
                            }
                            updatePlayIcon();
                            spectrum.setPlaying(false);
                        }
                    } else if (focusChange == AudioManager.AUDIOFOCUS_GAIN) {
                        if (focusLossPaused) {
                            focusLossPaused = false;
                            try {
                                player.start();
                            } catch (Throwable ignored) {
                            }
                            updatePlayIcon();
                            spectrum.setPlaying(true);
                        }
                    }
                }
            };

    private void requestFocusGain() {
        try {
            audioManager.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------ 进度

    private final Runnable progressRunnable = new Runnable() {
        @Override
        public void run() {
            updateProgress();
            ui.postDelayed(this, 500);
        }
    };

    /** 歌词滚动需要更高的刷新频率 */
    private final Runnable lyricRunnable = new Runnable() {
        @Override
        public void run() {
            if (prepared && lyricView != null && lyricView.getVisibility() == View.VISIBLE) {
                lyricView.setPosition(currentPosition());
            }
            ui.postDelayed(this, 150);
        }
    };

    private void startProgress() {
        ui.removeCallbacks(progressRunnable);
        ui.post(progressRunnable);
        ui.removeCallbacks(lyricRunnable);
        ui.post(lyricRunnable);
    }

    private void stopProgress() {
        ui.removeCallbacks(progressRunnable);
        ui.removeCallbacks(lyricRunnable);
    }

    private void updateProgress() {
        if (!prepared || dragging) return;
        int pos = currentPosition();
        tvCur.setText(FileUtils.formatDuration(pos));
        // 后台播放时顺带刷新通知栏/锁屏卡片的进度（每 5 秒一次，避免频繁刷新）
        if (PlaybackService.isRunning() && Math.abs(pos - lastNotiPos) >= 5000) {
            lastNotiPos = pos;
            PlaybackService.update(this);
        }
        if (duration > 0) {
            seekBar.setProgress((int) Math.min(1000, pos * 1000L / duration));
        }
    }

    // ------------------------------------------------------------ 歌词

    private void toggleLyric(boolean on) {
        showLyric = on;
        if (prefs != null) prefs.edit().putBoolean(PREF_LYRIC, on).apply();
        applyLyricVisibility();
        if (lyricView != null && on && !lyricView.hasLyrics()) {
            showToast(getString(R.string.lyric_none));
        }
    }

    private void applyLyricVisibility() {
        if (lyricView == null || spectrum == null) return;
        boolean lyricMode = !isVideo && showLyric;
        lyricView.setVisibility(lyricMode ? View.VISIBLE : View.GONE);
        spectrum.setVisibility(lyricMode ? View.GONE : View.VISIBLE);
        if (btnLyric != null) {
            btnLyric.setVisibility(isVideo ? View.GONE : View.VISIBLE);
            btnLyric.setText(lyricMode ? R.string.btn_spectrum : R.string.btn_lyric);
        }
        if (!isVideo) spectrum.setPlaying(!lyricMode);
        if (lyricMode) {
            lyricView.setPosition(currentPosition());
        }
    }

    // ------------------------------------------------------------ 控制栏

    private final Runnable hideControlsRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isVideo) {
                setControlsVisible(true);
                return;
            }
            // 焦点停在按钮上时不自动隐藏，否则遥控器正操作着控制栏就消失了
            if (focusInControls()) {
                ui.postDelayed(this, 4000);
                return;
            }
            setControlsVisible(false);
        }
    };

    private void scheduleHide() {
        ui.removeCallbacks(hideControlsRunnable);
        // 音频没有画面要露出来，播控栏常显，方便遥控器/触摸直接操作
        if (!isVideo) {
            if (!controlsVisible) setControlsVisible(true);
            return;
        }
        if (prepared) {
            ui.postDelayed(hideControlsRunnable, DeviceProfile.hideDelay(this));
        }
    }

    private void showControls() {
        setControlsVisible(true);
        scheduleHide();
    }

    private void toggleControls() {
        if (controlsVisible) {
            ui.removeCallbacks(hideControlsRunnable);
            setControlsVisible(false);
        } else {
            showControls();
        }
    }

    private void setControlsVisible(boolean visible) {
        if (controlsVisible == visible && controls.getVisibility() == (visible ? View.VISIBLE : View.INVISIBLE)) {
            return;
        }
        controlsVisible = visible;
        if (visible) {
            controls.setVisibility(View.VISIBLE);
            btnBack.setVisibility(View.VISIBLE);
            if (topBar != null) topBar.setVisibility(View.VISIBLE);
        }
        controls.animate().alpha(visible ? 1f : 0f).setDuration(180).start();
        btnBack.animate().alpha(visible ? 1f : 0f).setDuration(180).start();
        if (topBar != null) topBar.animate().alpha(visible ? 1f : 0f).setDuration(180).start();
        if (!visible) {
            // 隐藏前把焦点交还画面，避免焦点停在不可见控件上
            if (!isStageFocused()) focusStage();
            ui.postDelayed(() -> {
                if (!controlsVisible) {
                    controls.setVisibility(View.INVISIBLE);
                    btnBack.setVisibility(View.INVISIBLE);
                    if (topBar != null) topBar.setVisibility(View.INVISIBLE);
                }
            }, 200);
        }
    }

    private final Runnable hideToastRunnable = new Runnable() {
        @Override
        public void run() {
            tvToast.setVisibility(View.GONE);
        }
    };

    private void showToast(String msg) {
        tvToast.setText(msg);
        tvToast.setVisibility(View.VISIBLE);
        tvToast.setAlpha(1f);
        ui.removeCallbacks(hideToastRunnable);
        ui.postDelayed(hideToastRunnable, 1700);
    }

    private void hideToast() {
        ui.removeCallbacks(hideToastRunnable);
        tvToast.setVisibility(View.GONE);
    }

    private void showLoading(boolean show) {
        tvLoading.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    // ------------------------------------------------------------ 手势

    @Override
    public void onSeekBegin() {
        if (!prepared || duration <= 0) return;
        gestureSeekBase = currentPosition();
        gestureSeekTarget = gestureSeekBase;
        showControls();
    }

    @Override
    public void onSeekDelta(float ratio) {
        if (gestureSeekBase < 0 || duration <= 0) return;
        gestureSeekTarget += Math.round(ratio * duration);
        gestureSeekTarget = Math.max(0, Math.min(duration, gestureSeekTarget));
        tvCur.setText(FileUtils.formatDuration(gestureSeekTarget));
        seekBar.setProgress((int) (gestureSeekTarget * 1000L / duration));
        showToast(FileUtils.formatDuration(gestureSeekTarget)
                + " / " + FileUtils.formatDuration(duration));
    }

    @Override
    public void onSeekEnd() {
        if (gestureSeekTarget >= 0) {
            seekTo((int) gestureSeekTarget);
        }
        gestureSeekBase = -1;
        gestureSeekTarget = -1;
    }

    @Override
    public void onBrightnessDelta(float delta) {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        float cur = lp.screenBrightness;
        if (cur < 0f) cur = systemBrightness();
        cur = Math.max(0.02f, Math.min(1f, cur + delta));
        lp.screenBrightness = cur;
        try {
            getWindow().setAttributes(lp);
        } catch (Throwable ignored) {
        }
        showToast("亮度 " + Math.round(cur * 100) + "%");
    }

    private float systemBrightness() {
        try {
            int v = Settings.System.getInt(getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS);
            return Math.max(0.05f, Math.min(1f, v / 255f));
        } catch (Throwable t) {
            return 0.5f;
        }
    }

    @Override
    public void onVolumeDelta(float delta) {
        int max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        volumeAccum += delta * max * 1.3f;
        int step = (int) volumeAccum;
        if (step != 0) {
            volumeAccum -= step;
            int cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
            int target = Math.max(0, Math.min(max, cur + step));
            try {
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
            } catch (Throwable ignored) {
            }
        }
        int now = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
        showToast("音量 " + (max > 0 ? Math.round(now * 100f / max) : 0) + "%");
    }

    @Override
    public void onHoldBegin() {
        beginHoldSpeed();
    }

    @Override
    public void onHoldEnd() {
        endHoldSpeed();
    }

    @Override
    public void onTap(float x, float y) {
        int w = rootView != null ? rootView.getWidth() : 0;
        // 控制栏隐藏时，第一下先唤出控制栏
        if (!controlsVisible) {
            showControls();
            return;
        }
        // 音频页：点击右侧区域在 歌词 / 频谱 之间切换
        if (!isVideo && w > 0 && x > w * 0.44f) {
            toggleLyric(!showLyric);
            scheduleHide();
            return;
        }
        toggleControls();
    }

    @Override
    public void onLongPressEmpty() {
        showControls();
    }

    // ------------------------------------------------------------ Surface

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        attachDisplay(holder);
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        surfaceReady = true;
        attachDisplay(holder);
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        // 锁屏 / 切后台时画面载体被系统收回：把显示从播放器上摘掉，
        // 让 MediaPlayer 继续只播声音，回来后再重新挂上。
        if (player != null && isVideo) {
            try {
                player.setDisplay(null);
            } catch (Throwable ignored) {
            }
        }
    }

    private void attachDisplay(SurfaceHolder holder) {
        if (player == null || !isVideo) return;
        try {
            player.setDisplay(holder);
        } catch (Throwable t) {
            Log.w(TAG, "attach display failed", t);
        }
    }

    // ------------------------------------------------------------ 按键

    /**
     * 遥控器 OK 键兜底（2.4.2）。
     * 有些电视/盒子把 OK 直接派给当前焦点的控件，控件不认就整个丢了 —— 表现就是"按 OK 没反应"。
     * 这里在分发阶段先接住：只要焦点不在控制栏按钮上（画面里、进度条上、或者干脆没有焦点），
     * OK / 播放暂停键一律当"播放/暂停"，并保证控制栏同时可见。
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int k = event.getKeyCode();
        boolean isOk = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER
                || k == KeyEvent.KEYCODE_NUMPAD_ENTER || k == KeyEvent.KEYCODE_BUTTON_A
                || k == KeyEvent.KEYCODE_SPACE || k == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                || k == KeyEvent.KEYCODE_HEADSETHOOK;
        if (isOk) {
            View cur = getCurrentFocus();
            boolean onButton = focusInControls() && cur != null && cur != seekBar && cur != gesture;
            if (!onButton) {
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    if (!controlsVisible) showControls();
                    togglePlay();
                    showControls();
                }
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        final boolean stage = isStageFocused();
        final View cur = getCurrentFocus();

        // 控制栏隐藏时，方向键/确认键先把它唤出来（遥控器上更符合直觉）
        if (!controlsVisible && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                || keyCode == KeyEvent.KEYCODE_DPAD_UP
                || keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                || keyCode == KeyEvent.KEYCODE_DPAD_CENTER)) {
            showControls();
        }

        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_SPACE:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_HEADSETHOOK:
                // 焦点在画面/进度条：确认=播放暂停；焦点在按钮：交给按钮自己响应
                if (stage || cur == seekBar) {
                    togglePlay();
                    showControls();
                    return true;
                }
                return super.onKeyDown(keyCode, event);
            case KeyEvent.KEYCODE_DPAD_LEFT:
                // 画面或进度条上：快退 10 秒；焦点在按钮上：左右移动焦点（不拦）
                if (stage || cur == seekBar) {
                    seekBy(-10000);
                    return true;
                }
                return super.onKeyDown(keyCode, event);
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (stage || cur == seekBar) {
                    seekBy(10000);
                    return true;
                }
                return super.onKeyDown(keyCode, event);
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                seekBy(-10000);
                return true;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                seekBy(10000);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                // 画面上按上：焦点交给顶栏（音量用遥控器音量键，菜单里也有兜底）
                if (stage) {
                    showControls();
                    focusTopBar();
                    return true;
                }
                return super.onKeyDown(keyCode, event);
            case KeyEvent.KEYCODE_DPAD_DOWN:
                // 画面上按下：焦点交给播控按钮行
                if (stage) {
                    showControls();
                    if (btnPlay != null) btnPlay.requestFocus();
                    return true;
                }
                return super.onKeyDown(keyCode, event);
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                playNext();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                playPrev();
                return true;
            case KeyEvent.KEYCODE_MENU:
                showOptions();
                return true;
            // 遥控器「列表 / 信息 / GUIDE / Y 键」直接打开播放列表
            case KeyEvent.KEYCODE_INFO:
            case KeyEvent.KEYCODE_GUIDE:
            case KeyEvent.KEYCODE_BOOKMARK:
            case KeyEvent.KEYCODE_BUTTON_Y:
                showQueueDialog();
                return true;
            case KeyEvent.KEYCODE_BACK:
                // 焦点还在按钮上时，先退回画面；再按一次才退出
                if (!stage && controlsVisible) {
                    focusStage();
                    showControls();
                    return true;
                }
                goBack();
                return true;
            case KeyEvent.KEYCODE_CHANNEL_UP:
                playNext();
                return true;
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
                playPrev();
                return true;
            default:
                break;
        }
        return super.onKeyDown(keyCode, event);
    }

    /** 从外部文件打开时，返回回到主界面而不是直接退出 */
    private void goBack() {
        if (singleUri != null && isTaskRoot()) {
            try {
                startActivity(new Intent(this, MainActivity.class));
            } catch (Throwable ignored) {
            }
        }
        finish();
    }

    private void volumeStep(int dir) {
        int max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
        int target = Math.max(0, Math.min(max, cur + dir));
        try {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
        } catch (Throwable ignored) {
        }
        showToast("音量 " + (max > 0 ? Math.round(target * 100f / max) : 0) + "%");
        showControls();
    }

    // ------------------------------------------------------------ 菜单

    private void showOptions() {
        ArrayList<String> labels = new ArrayList<>();
        ArrayList<Integer> actions = new ArrayList<>();
        labels.add("播放列表（" + (paths == null ? 0 : paths.length) + " 项）");
        actions.add(ACT_QUEUE);
        labels.add("打开曲库（返回媒体库）");
        actions.add(ACT_LIBRARY);
        labels.add(getString(R.string.menu_speed) + "（" + speedLabel(speed) + "）");
        actions.add(ACT_SPEED);
        labels.add(getString(R.string.menu_loop) + "（" + loopLabel() + "）");
        actions.add(ACT_LOOP);
        labels.add("音量 +");
        actions.add(ACT_VOL_UP);
        labels.add("音量 −");
        actions.add(ACT_VOL_DOWN);
        if (isVideo) {
            labels.add(getString(R.string.menu_ratio) + "（" + ratioLabel() + "）");
            actions.add(ACT_RATIO);
        }
        labels.add(getString(R.string.menu_orient));
        actions.add(ACT_ORIENT);
        labels.add(lib.isFavorite(currentPath)
                ? getString(R.string.menu_fav_del) : getString(R.string.menu_fav_add));
        actions.add(ACT_FAV);
        labels.add(getString(R.string.menu_reload));
        actions.add(ACT_RELOAD);
        labels.add(getString(R.string.menu_info));
        actions.add(ACT_INFO);
        labels.add("用系统播放器打开");
        actions.add(ACT_SYSTEM_PLAYER);
        labels.add("下载缺失歌词（批量）");
        actions.add(ACT_LYRIC_DOWNLOAD);
        labels.add("关于 / 检查更新（v" + versionName() + "）");
        actions.add(ACT_ABOUT);

        final String[] arr = labels.toArray(new String[0]);
        final Integer[] acts = actions.toArray(new Integer[0]);
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.menu_options) + " · " + DeviceProfile.name(this))
                .setItems(arr, (d, which) -> handleAction(acts[which]))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void handleAction(int action) {
        switch (action) {
            case ACT_SPEED:
                showSpeedDialog();
                break;
            case ACT_LOOP:
                showLoopDialog();
                break;
            case ACT_RATIO:
                showRatioDialog();
                break;
            case ACT_ORIENT:
                toggleOrientation();
                break;
            case ACT_FAV:
                toggleFav();
                break;
            case ACT_RELOAD:
                prepare(index);
                break;
            case ACT_INFO:
                showInfoDialog();
                break;
            case ACT_QUEUE:
                showQueueDialog();
                break;
            case ACT_LIBRARY:
                goBack();
                break;
            case ACT_SYSTEM_PLAYER:
                openWithSystemPlayer();
                break;
            case ACT_ABOUT:
                showAboutDialog();
                break;
            case ACT_LYRIC_DOWNLOAD:
                downloadMissingLyrics();
                break;
            case ACT_VOL_UP:
                volumeStep(1);
                showControls();
                break;
            case ACT_VOL_DOWN:
                volumeStep(-1);
                showControls();
                break;
            default:
                break;
        }
    }

    private String versionName() {
        return About.versionName(this);
    }

    /** 关于：版本号、设备、数据源方式，并可直接检查在线更新 */
    private void showAboutDialog() {
        About.show(this, dataSourceKind);
    }

    /** 批量下载缺失歌词（只处理音频，找不到匹配就跳过） */
    private void downloadMissingLyrics() {
        java.util.List<MediaItem> list = new java.util.ArrayList<>();
        MediaLibrary lib = MediaLibrary.get(this);
        java.util.HashMap<String, MediaItem> known = new java.util.HashMap<>();
        for (MediaItem m : lib.items()) {
            if (m != null) known.put(m.path, m);
        }
        if (paths != null && paths.length > 0) {
            for (String p : paths) {
                if (p == null || p.length() == 0) continue;
                MediaItem m = known.get(p);
                if (m == null) {
                    m = new MediaItem();
                    m.path = p;
                    m.name = FileUtils.fileName(p);
                    m.video = FileUtils.isVideoPath(p);
                }
                if (p.equals(currentPath) && m.duration <= 0 && player != null) {
                    try {
                        m.duration = player.getDuration();
                    } catch (Throwable ignored) {
                    }
                }
                list.add(m);
            }
        } else {
            list.addAll(lib.items());
        }
        LyricDownloader.show(this, list, () -> {
            if (!isVideo && currentPath != null && currentPath.length() > 0) {
                loadSongInfo(currentPath);
            }
        });
    }

    private void showSpeedDialog() {
        int checked = 1;
        for (int i = 0; i < SPEEDS.length; i++) {
            if (Math.abs(SPEEDS[i] - speed) < 0.01f) checked = i;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.menu_speed)
                .setSingleChoiceItems(SPEED_LABELS, checked, (d, which) -> {
                    applySpeed(SPEEDS[which]);
                    d.dismiss();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void showLoopDialog() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.menu_loop)
                .setSingleChoiceItems(LOOP_LABELS, loopMode, (d, which) -> {
                    setLoopMode(which);
                    d.dismiss();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void showRatioDialog() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.menu_ratio)
                .setSingleChoiceItems(RATIO_LABELS, scaleMode, (d, which) -> {
                    setScaleMode(which);
                    d.dismiss();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** 当前播放列表（进入播放器时那一组文件）：可查看、点选跳播，循环方式对它生效 */
    private void showQueueDialog() {
        if (paths == null || paths.length == 0) {
            showToast("当前没有播放列表");
            return;
        }
        String[] labels = new String[paths.length];
        for (int i = 0; i < paths.length; i++) {
            String name = FileUtils.fileName(paths[i]);
            labels[i] = (i == index ? "▶ " : "     ") + (i + 1) + ". " + name;
        }
        String title = "播放列表 · " + (TextUtils.isEmpty(queueSource) ? "本地" : queueSource)
                + " · 共 " + paths.length + " 项";
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setItems(labels, (d, which) -> {
                    d.dismiss();
                    if (which != index) {
                        prepare(which);
                    }
                })
                .setNeutralButton("从列表移除…", (d, w) -> showQueueRemove())
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** 选择要剔除的条目：只从当前播放列表里删，不动文件 */
    private void showQueueRemove() {
        if (paths == null || paths.length == 0) {
            showToast("当前没有播放列表");
            return;
        }
        String[] labels = new String[paths.length];
        for (int i = 0; i < paths.length; i++) {
            String name = FileUtils.fileName(paths[i]);
            labels[i] = (i + 1) + ". " + name + (i == index ? "（正在播放）" : "");
        }
        new AlertDialog.Builder(this)
                .setTitle("从播放列表移除 · 只删条目，不删文件")
                .setItems(labels, (d, which) -> removeFromQueue(which))
                .setNegativeButton("关闭", null)
                .show();
    }

    private void removeFromQueue(final int pos) {
        if (paths == null || pos < 0 || pos >= paths.length) return;
        String removed = FileUtils.fileName(paths[pos]);
        if (paths.length == 1) {
            showToast("列表里只剩这一项，移除后会退出播放");
            paths = new String[0];
            finish();
            return;
        }
        String[] np = new String[paths.length - 1];
        for (int i = 0, k = 0; i < paths.length; i++) {
            if (i == pos) continue;
            np[k++] = paths[i];
        }
        boolean wasCurrent = (pos == index);
        paths = np;
        if (pos < index) index--;
        if (index >= paths.length) index = paths.length - 1;
        if (index < 0) index = 0;
        showToast("已移除：" + removed);
        if (wasCurrent) {
            // 正在播的那一项被删掉，接着播列表里顶上来的这一项
            prepare(index);
        } else {
            saveResume();
            showQueueDialog();
        }
    }

    private void showInfoDialog() {
        StringBuilder sb = new StringBuilder();
        sb.append("文件：").append(FileUtils.fileName(currentPath)).append("\n\n");
        sb.append("路径：").append(currentPath).append("\n\n");
        File f = new File(currentPath);
        sb.append("大小：").append(FileUtils.formatSize(f.length())).append("\n");
        sb.append("时长：").append(FileUtils.formatDuration(duration)).append("\n");
        if (isVideo && videoW > 0) {
            sb.append("分辨率：").append(videoW).append(" × ").append(videoH).append("\n");
        }
        sb.append("倍速：").append(speedLabel(speed)).append("    循环：").append(loopLabel());
        sb.append("\n\n界面：").append(DeviceProfile.describe(this));
        new AlertDialog.Builder(this)
                .setTitle(R.string.file_info)
                .setMessage(sb.toString())
                .setPositiveButton("确定", null)
                .show();
    }
}