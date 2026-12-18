package com.local.avplayer;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 主界面：分类浏览、文件夹、收藏、扫描。
 */
public class MainActivity extends Activity implements AdapterView.OnItemClickListener,
        AdapterView.OnItemLongClickListener, AdapterView.OnItemSelectedListener {

    private static final String[] TAB_NAMES = {"全部", "视频", "音频", "文件夹", "收藏"};

    private static final int MODE_ALL = 0;
    private static final int MODE_VIDEO = 1;
    private static final int MODE_AUDIO = 2;
    private static final int MODE_FOLDER = 3;
    private static final int MODE_FAV = 4;
    private static final int MODE_FOLDER_CONTENT = 5;

    private static final int REQ_PERMISSION = 1001;
    private static final int REQ_DELETE = 1003;
    private static final String PREFS = "avplayer_prefs";

    private MediaLibrary lib;
    private MediaAdapter adapter;

    private ListView listView;
    private LinearLayout emptyBox;
    private TextView emptyTitle;
    private TextView emptySub;
    private TextView btnEmpty;
    private TextView tvStatus;
    private TextView tvHint;
    private TextView btnScan;
    private TextView btnSort;
    private ProgressBar scanBar;
    private TextView btnResume;
    private final List<TextView> tabViews = new ArrayList<>();

    private int mode = MODE_ALL;
    private String currentFolder;
    private boolean scanning;
    private long lastProgressUi;
    /** 正在等待系统确认删除的条目 */
    private MediaItem pendingDelete;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        lib = MediaLibrary.get(this);
        Lyrics.setFallbackDir(StoragePerm.fallbackDir(this));
        LyricFetcher.setFallbackDir(StoragePerm.fallbackDir(this));

        listView = (ListView) findViewById(R.id.list);
        emptyBox = (LinearLayout) findViewById(R.id.empty_box);
        emptyTitle = (TextView) findViewById(R.id.empty_title);
        emptySub = (TextView) findViewById(R.id.empty_sub);
        btnEmpty = (TextView) findViewById(R.id.btn_empty_action);
        tvStatus = (TextView) findViewById(R.id.tv_status);
        tvHint = (TextView) findViewById(R.id.tv_hint);
        btnScan = (TextView) findViewById(R.id.btn_scan);
        btnSort = (TextView) findViewById(R.id.btn_sort);
        scanBar = (ProgressBar) findViewById(R.id.scan_bar);

        buildTabs();

        adapter = new MediaAdapter();
        listView.setAdapter(adapter);
        listView.setOnItemClickListener(this);
        listView.setOnItemLongClickListener(this);
        listView.setOnItemSelectedListener(this);
        listView.setDivider(new android.graphics.drawable.ColorDrawable(0x00000000));
        listView.setDividerHeight(dp(6));

        btnScan.setOnClickListener(v -> startScan());
        btnSort.setOnClickListener(v -> {
            int next = (lib.sortMode() + 1) % 3;
            lib.setSortMode(next);
            applySortLabel();
            refresh();
        });
        btnEmpty.setOnClickListener(v -> {
            if (hasPermission()) {
                startScan();
            } else if (getPreferences(MODE_PRIVATE).getBoolean("asked", false)
                    && !shouldShowRequestPermissionRationale(permissionName())) {
                openAppSettings();
            } else {
                requestPermission();
            }
        });

        View defBtn = findViewById(R.id.btn_default_player);
        if (defBtn != null) defBtn.setOnClickListener(v -> showDefaultPlayerHelp());

        btnResume = (TextView) findViewById(R.id.btn_resume);
        if (btnResume != null) btnResume.setOnClickListener(v -> resumeLast());

        TextView aboutBtn = (TextView) findViewById(R.id.btn_about);
        if (aboutBtn != null) {
            aboutBtn.setOnClickListener(v -> About.show(this, null));
        }

        applySortLabel();

        if (hasPermission()) {
            refresh();
            if (lib.isEmpty()) {
                startScan();
            }
            listView.postDelayed(this::maybeAskStorage, 1200);
        } else {
            showEmptyState(true);
            tvStatus.setText(R.string.no_permission);
            requestPermission();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateResumeBar();
        if (adapter != null && hasPermission()) {
            refresh();
            listView.requestFocus();
        }
    }

    /** 主界面顶部「继续播放」条：显示上次退出时的曲目和位置 */
    private void updateResumeBar() {
        if (btnResume == null) return;
        android.content.SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        String path = sp.getString(PlayerActivity.KEY_LAST_PATH, null);
        if (path == null || path.length() == 0 || !new java.io.File(path).isFile()) {
            btnResume.setVisibility(View.GONE);
            return;
        }
        int pos = sp.getInt(PlayerActivity.KEY_LAST_POS, 0);
        int dur = sp.getInt(PlayerActivity.KEY_LAST_DUR, 0);
        String name = sp.getString(PlayerActivity.KEY_LAST_NAME, null);
        if (name == null || name.length() == 0) name = FileUtils.fileName(path);
        String text = "▶ 继续播放：" + FileUtils.stripExt(name)
                + "  ·  " + FileUtils.formatDuration(pos)
                + (dur > 0 ? " / " + FileUtils.formatDuration(dur) : "");
        btnResume.setText(text);
        btnResume.setVisibility(View.VISIBLE);
    }

    /** 一键回到上次的播放列表与位置 */
    private void resumeLast() {
        android.content.SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        String path = sp.getString(PlayerActivity.KEY_LAST_PATH, null);
        if (path == null || !new java.io.File(path).isFile()) {
            updateResumeBar();
            return;
        }
        String joined = sp.getString(PlayerActivity.KEY_LAST_PATHS, null);
        ArrayList<String> list = new ArrayList<>();
        if (joined != null && joined.length() > 0) {
            for (String s : joined.split("\n")) {
                if (s != null && s.length() > 0) list.add(s);
            }
        }
        if (list.isEmpty()) list.add(path);
        int start = list.indexOf(path);
        if (start < 0) {
            list.add(0, path);
            start = 0;
        }
        Intent it = new Intent(this, PlayerActivity.class);
        it.putExtra(PlayerActivity.EXTRA_PATHS, list.toArray(new String[0]));
        it.putExtra(PlayerActivity.EXTRA_INDEX, start);
        it.putExtra(PlayerActivity.EXTRA_SOURCE,
                sp.getString(PlayerActivity.KEY_LAST_SOURCE, ""));
        try {
            startActivity(it);
        } catch (Throwable t) {
            android.widget.Toast.makeText(this, "无法打开播放器",
                    android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    // ------------------------------------------------------------ 分类标签

    private void buildTabs() {
        LinearLayout box = (LinearLayout) findViewById(R.id.tabs);
        tabViews.clear();
        for (int i = 0; i < TAB_NAMES.length; i++) {
            final int index = i;
            TextView tv = new TextView(this);
            tv.setText(TAB_NAMES[i]);
            tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,
                    getResources().getDimension(R.dimen.tab_text));
            tv.setGravity(android.view.Gravity.CENTER);
            int ph = (int) getResources().getDimension(R.dimen.tab_padding);
            tv.setPadding(ph, 0, ph, 0);
            tv.setHeight((int) getResources().getDimension(R.dimen.tab_height));
            tv.setTextColor(getResources().getColorStateList(R.color.tab_text));
            tv.setBackgroundResource(R.drawable.bg_tab);
            tv.setSingleLine(true);
            tv.setFocusable(true);
            tv.setClickable(true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    (int) getResources().getDimension(R.dimen.tab_height));
            lp.rightMargin = (int) getResources().getDimension(R.dimen.tab_gap);
            tv.setLayoutParams(lp);
            tv.setOnClickListener(v -> setMode(index));
            tv.setOnFocusChangeListener((v, hasFocus) -> {
                if (hasFocus) {
                    listView.clearFocus();
                }
            });
            box.addView(tv);
            tabViews.add(tv);
        }
    }

    private void updateTabState() {
        int active = mode == MODE_FOLDER_CONTENT ? MODE_FOLDER : mode;
        for (int i = 0; i < tabViews.size(); i++) {
            tabViews.get(i).setSelected(i == active);
        }
    }

    private void setMode(int m) {
        if (m == mode && m != MODE_FOLDER_CONTENT) {
            listView.requestFocus();
            return;
        }
        mode = m;
        currentFolder = null;
        refresh();
        listView.setSelection(0);
        listView.requestFocus();
    }

    // ------------------------------------------------------------ 列表数据

    private static class Row {
        boolean isBack;
        boolean isFolder;
        String folderPath;
        int count;
        MediaItem item;

        static Row back() {
            Row r = new Row();
            r.isBack = true;
            return r;
        }

        static Row folder(String path, int count) {
            Row r = new Row();
            r.isFolder = true;
            r.folderPath = path;
            r.count = count;
            return r;
        }

        static Row of(MediaItem m) {
            Row r = new Row();
            r.item = m;
            return r;
        }
    }

    private static class Holder {
        TextView badge;
        TextView name;
        TextView sub;
        TextView star;
    }

    private List<Row> buildRows() {
        List<Row> rows = new ArrayList<>();
        List<MediaItem> all = lib.items();
        switch (mode) {
            case MODE_VIDEO:
                for (MediaItem m : all) {
                    if (m.video) rows.add(Row.of(m));
                }
                break;
            case MODE_AUDIO:
                for (MediaItem m : all) {
                    if (!m.video) rows.add(Row.of(m));
                }
                break;
            case MODE_FAV:
                for (MediaItem m : lib.favoritesItems()) {
                    rows.add(Row.of(m));
                }
                break;
            case MODE_FOLDER: {
                Map<String, Integer> counter = new LinkedHashMap<>();
                for (MediaItem m : all) {
                    Integer c = counter.get(m.folder);
                    counter.put(m.folder, c == null ? 1 : c + 1);
                }
                List<String> folders = new ArrayList<>(counter.keySet());
                java.util.Collections.sort(folders, (a, b) ->
                        FileUtils.naturalCompare(FileUtils.folderLabel(a), FileUtils.folderLabel(b)));
                for (String f : folders) {
                    rows.add(Row.folder(f, counter.get(f)));
                }
                break;
            }
            case MODE_FOLDER_CONTENT: {
                rows.add(Row.back());
                for (MediaItem m : all) {
                    if (TextUtils.equals(m.folder, currentFolder)) {
                        rows.add(Row.of(m));
                    }
                }
                break;
            }
            default:
                for (MediaItem m : all) {
                    rows.add(Row.of(m));
                }
                break;
        }
        return rows;
    }

    private void refresh() {
        if (adapter == null) return;
        adapter.setRows(buildRows());
        updateTabState();
        updateStatus();
        showEmptyState(adapter.getCount() == 0);
    }

    private void updateStatus() {
        int total = lib.items().size();
        int video = 0;
        for (MediaItem m : lib.items()) {
            if (m.video) video++;
        }
        String where;
        if (mode == MODE_FOLDER_CONTENT) {
            where = FileUtils.folderLabel(currentFolder) + " · " + adapter.getCount() + " 个文件";
        } else {
            where = "共 " + total + " 个文件（视频 " + video + " · 音频 " + (total - video) + "）"
                    + " · 收藏 " + lib.favoriteCount();
        }
        tvStatus.setText(where);
    }

    private void showEmptyState(boolean show) {
        emptyBox.setVisibility(show ? View.VISIBLE : View.GONE);
        listView.setVisibility(show ? View.GONE : View.VISIBLE);
        if (!show) return;
        if (!hasPermission()) {
            emptyTitle.setText(R.string.no_permission);
            emptySub.setText(R.string.empty_sub);
            btnEmpty.setText(R.string.grant);
            btnEmpty.setVisibility(View.VISIBLE);
        } else if (mode == MODE_FOLDER_CONTENT) {
            emptyTitle.setText(R.string.folder_empty);
            emptySub.setText(currentFolder == null ? "" : currentFolder);
            btnEmpty.setVisibility(View.GONE);
        } else if (mode == MODE_FAV) {
            emptyTitle.setText("还没有收藏");
            emptySub.setText("播放时点击星标，或在列表长按加入收藏");
            btnEmpty.setVisibility(View.GONE);
        } else {
            emptyTitle.setText(R.string.empty_title);
            emptySub.setText(R.string.empty_sub);
            btnEmpty.setText(R.string.scan_now);
            btnEmpty.setVisibility(View.VISIBLE);
        }
    }

    private void applySortLabel() {
        int m = lib.sortMode();
        btnSort.setText("排序·" + MediaLibrary.sortLabel(m));
    }

    // ------------------------------------------------------------ 扫描

    private String permissionName() {
        return Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.READ_MEDIA_AUDIO
                : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    private boolean hasPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            return checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
                    || checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED;
        }
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void requestPermission() {
        getPreferences(MODE_PRIVATE).edit().putBoolean("asked", true).apply();
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{
                    Manifest.permission.READ_MEDIA_AUDIO,
                    Manifest.permission.READ_MEDIA_VIDEO
            }, REQ_PERMISSION);
        } else if (Build.VERSION.SDK_INT >= 29) {
            requestPermissions(new String[]{
                    Manifest.permission.READ_EXTERNAL_STORAGE
            }, REQ_PERMISSION);
        } else {
            // Android 6~9：连写入权限一起要，歌词才能直接存到歌曲文件夹
            requestPermissions(new String[]{
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
            }, REQ_PERMISSION);
        }
    }

    private void openAppSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------ 设为默认播放器

    private void showDefaultPlayerHelp() {
        StringBuilder msg = new StringBuilder();
        msg.append(getString(R.string.default_desc)).append("\n\n");
        msg.append(getString(R.string.default_step1)).append("\n\n");
        msg.append(getString(R.string.default_step2)).append("\n\n");
        msg.append(getString(R.string.default_step3));
        new AlertDialog.Builder(this)
                .setTitle(R.string.default_title)
                .setMessage(msg.toString())
                .setPositiveButton(R.string.default_open, (d, w) -> openDefaultAppsSettings())
                .setNegativeButton(R.string.default_ok, null)
                .show();
    }

    private void openDefaultAppsSettings() {
        try {
            if (Build.VERSION.SDK_INT >= 24) {
                startActivity(new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS));
                return;
            }
        } catch (Throwable ignored) {
        }
        try {
            // 老系统 / 部分车机：退回到应用详情页，用户可在此清除或设置默认
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
            return;
        } catch (Throwable ignored) {
        }
        try {
            startActivity(new Intent(Settings.ACTION_SETTINGS));
        } catch (Throwable t) {
            tvStatus.setText(R.string.default_none);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERMISSION) return;
        if (hasPermission()) {
            refresh();
            startScan();
        } else {
            showEmptyState(true);
            tvStatus.setText(R.string.no_permission);
        }
    }

    private void startScan() {
        if (scanning) return;
        if (!hasPermission()) {
            requestPermission();
            return;
        }
        scanning = true;
        scanBar.setVisibility(View.VISIBLE);
        btnScan.setText(R.string.scanning);
        tvStatus.setText("正在扫描…");
        new Thread(() -> {
            lib.scan(new MediaLibrary.ScanListener() {
                @Override
                public void onStage(final String stage) {
                    runOnUiThread(() -> {
                        tvStatus.setText(stage);
                        if (!lib.isEmpty()) refresh();
                    });
                }

                @Override
                public void onProgress(final int count, final String path) {
                    long now = System.currentTimeMillis();
                    if (now - lastProgressUi < 260) return;
                    lastProgressUi = now;
                    runOnUiThread(() -> {
                        if (path == null) {
                            tvStatus.setText("已找到 " + count + " 个文件…");
                        } else {
                            tvStatus.setText("已找到 " + count + " 个文件  ·  " + path);
                        }
                    });
                }
            });
            runOnUiThread(() -> {
                scanning = false;
                scanBar.setVisibility(View.GONE);
                btnScan.setText(R.string.scan);
                refresh();
                tvStatus.setText("扫描完成，共 " + lib.items().size() + " 个文件");
            });
        }, "media-scan").start();
    }

    // ------------------------------------------------------------ 点击

    @Override
    public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
        Row r = adapter.rowAt(position);
        if (r == null) return;
        if (r.isBack) {
            setMode(MODE_FOLDER);
            return;
        }
        if (r.isFolder) {
            currentFolder = r.folderPath;
            mode = MODE_FOLDER_CONTENT;
            refresh();
            listView.setSelection(0);
            listView.requestFocus();
            return;
        }
        if (r.item != null) {
            openPlayer(r.item);
        }
    }

    @Override
    public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
        final Row r = adapter.rowAt(position);
        if (r == null || r.item == null) return false;
        final boolean fav = lib.isFavorite(r.item.path);
        String[] ops = {fav ? getString(R.string.menu_fav_del) : getString(R.string.menu_fav_add),
                "从曲库隐藏（不删文件）",
                "删除文件…",
                getString(R.string.file_info)};
        new AlertDialog.Builder(this)
                .setTitle(r.item.name)
                .setItems(ops, (d, which) -> {
                    if (which == 0) {
                        boolean added = lib.toggleFavorite(r.item.path);
                        android.widget.Toast.makeText(this,
                                added ? R.string.fav_add : R.string.fav_remove,
                                android.widget.Toast.LENGTH_SHORT).show();
                        refresh();
                    } else if (which == 1) {
                        lib.hide(r.item.path);
                        android.widget.Toast.makeText(this, "已从曲库隐藏，文件仍在原处",
                                android.widget.Toast.LENGTH_SHORT).show();
                        refresh();
                    } else if (which == 2) {
                        confirmDelete(r.item);
                    } else {
                        showInfo(r.item);
                    }
                })
                .show();
        return true;
    }

    /** 删除前确认：这是真的删存储里的文件 */
    private void confirmDelete(final MediaItem m) {
        new AlertDialog.Builder(this)
                .setTitle("删除文件")
                .setMessage("会把这个文件从存储中永久删除：\n\n" + m.name + "\n" + m.path
                        + "\n\n同名的 .lrc 歌词文件会一起删掉。删除后不可恢复。\n"
                        + "如果只是想让它不出现在曲库里，选「从曲库隐藏」更安全。")
                .setPositiveButton("确认删除", (d, w) -> doDelete(m))
                .setNegativeButton("取消", null)
                .show();
    }

    private void doDelete(final MediaItem m) {
        // Android 11 及以上：走系统的「删除请求」，系统会弹一次确认框，
        // 用户点「允许」就能删掉，不需要「所有文件访问」权限。
        if (Build.VERSION.SDK_INT >= 30) {
            Uri uri = MediaLibrary.findContentUri(this, m.path);
            if (uri != null) {
                startSystemDelete(uri, m);
                return;
            }
            // 系统媒体库里还没登记（例如刚拷进来的文件）：先让它登记一遍再删
            try {
                MediaScannerConnection.scanFile(this, new String[]{m.path}, null,
                        (path, u) -> runOnUiThread(() -> {
                            if (u != null) startSystemDelete(u, m);
                            else directDelete(m);
                        }));
                return;
            } catch (Throwable ignored) {
            }
        }
        directDelete(m);
    }

    /** 交给系统弹确认框删除（Android 11+，不需要「所有文件访问」权限） */
    private void startSystemDelete(Uri uri, final MediaItem m) {
        if (isFinishing()) return;
        try {
            PendingIntent pi = MediaStore.createDeleteRequest(getContentResolver(),
                    java.util.Collections.singletonList(uri));
            pendingDelete = m;
            startIntentSenderForResult(pi.getIntentSender(), REQ_DELETE, null, 0, 0, 0);
        } catch (Throwable t) {
            directDelete(m);
        }
    }

    /** 直接删文件（Android 9 及以下，或已获得「所有文件访问」权限时可行） */
    private void directDelete(final MediaItem m) {
        boolean ok = false;
        try {
            ok = new File(m.path).delete();
        } catch (Throwable ignored) {
        }
        if (!ok) {
            new AlertDialog.Builder(this)
                    .setTitle("删除失败")
                    .setMessage("系统不允许本应用直接删除这个文件。\n\n"
                            + "可以点「去开启」拿到「所有文件访问权限」后再删；"
                            + "也可以改用「从曲库隐藏」，文件留着但不显示。")
                    .setPositiveButton("去开启", (d, w) -> StoragePerm.requestWrite(this))
                    .setNegativeButton("好", null)
                    .show();
            return;
        }
        afterDelete(m);
    }

    private void afterDelete(final MediaItem m) {
        // 同名歌词一并清掉，免得留下一个孤立的 lrc
        try {
            String base = FileUtils.stripExt(m.path);
            String[] exts = {".lrc", ".LRC", ".Lrc", ".txt", ".TXT"};
            for (String e : exts) new File(base + e).delete();
        } catch (Throwable ignored) {
        }
        File fb = Lyrics.fallbackFile(m.path);
        if (fb != null) {
            try {
                fb.delete();
            } catch (Throwable ignored) {
            }
        }
        lib.removeFavorite(m.path);
        lib.forget(m.path);
        // 如果删掉的正是"继续播放"记录里的文件，清掉这条记录
        try {
            SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
            if (m.path.equals(sp.getString(PlayerActivity.KEY_LAST_PATH, null))) {
                sp.edit().remove(PlayerActivity.KEY_LAST_PATH).apply();
            }
        } catch (Throwable ignored) {
        }
        android.widget.Toast.makeText(this, "已删除", android.widget.Toast.LENGTH_SHORT).show();
        refresh();
        updateResumeBar();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_DELETE) return;
        MediaItem m = pendingDelete;
        pendingDelete = null;
        if (m == null) return;
        if (resultCode == RESULT_OK) {
            afterDelete(m);
        } else {
            android.widget.Toast.makeText(this, "已取消删除", android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    private void showInfo(MediaItem m) {
        StringBuilder sb = new StringBuilder();
        sb.append("路径：").append(m.path).append("\n\n");
        sb.append("类型：").append(m.video ? "视频" : "音频")
                .append("  (").append(FileUtils.ext(m.path).toUpperCase()).append(")\n");
        sb.append("大小：").append(FileUtils.formatSize(m.size)).append("\n");
        if (m.duration > 0) {
            sb.append("时长：").append(FileUtils.formatDuration(m.duration)).append("\n");
        }
        sb.append("目录：").append(m.folder);
        new AlertDialog.Builder(this)
                .setTitle(R.string.file_info)
                .setMessage(sb.toString())
                .setPositiveButton("确定", null)
                .show();
    }

    private void openPlayer(MediaItem target) {
        ArrayList<String> paths = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < adapter.getCount(); i++) {
            Row r = adapter.rowAt(i);
            if (r == null || r.item == null) continue;
            if (r.item.path.equals(target.path)) {
                start = paths.size();
            }
            paths.add(r.item.path);
        }
        if (paths.isEmpty()) return;
        if (paths.size() > 3000) {
            // 防止 Intent 数据过大
            ArrayList<String> cut = new ArrayList<>(paths.subList(0, 3000));
            if (start >= cut.size()) start = cut.size() - 1;
            paths = cut;
        }
        Intent it = new Intent(this, PlayerActivity.class);
        it.putExtra(PlayerActivity.EXTRA_PATHS, paths.toArray(new String[0]));
        it.putExtra(PlayerActivity.EXTRA_INDEX, start);
        it.putExtra(PlayerActivity.EXTRA_SOURCE,
                mode == MODE_FOLDER_CONTENT ? "文件夹" : TAB_NAMES[Math.min(mode, TAB_NAMES.length - 1)]);
        try {
            startActivity(it);
        } catch (Throwable t) {
            android.widget.Toast.makeText(this, "无法打开播放器", android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
        adapter.setSelectedPos(position);
    }

    @Override
    public void onNothingSelected(AdapterView<?> parent) {
        adapter.setSelectedPos(-1);
    }

    // ------------------------------------------------------------ 遥控按键

    /** 遥控「菜单」键：电视/车机上没有触摸，所有功能都要能从这里到达 */
    private void showMainMenu() {
        final String[] items = new String[]{
                "重新扫描本地文件",
                "切换排序（当前：" + MediaLibrary.sortLabel(lib.sortMode()) + "）",
                "设为系统默认播放器（方法说明）",
                "下载缺失歌词（批量）",
                "已隐藏的文件（" + lib.hiddenCount() + "）",
                "歌词保存位置与写入权限",
                "关于 / 检查更新（v" + About.versionName(this) + "）"
        };
        new AlertDialog.Builder(this)
                .setTitle("本地播放器")
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0:
                            startScan();
                            break;
                        case 1:
                            lib.setSortMode((lib.sortMode() + 1) % 3);
                            applySortLabel();
                            refresh();
                            break;
                        case 2:
                            showDefaultPlayerHelp();
                            break;
                        case 3:
                            LyricDownloader.show(this, lib.items(), null);
                            break;
                        case 4:
                            showHiddenDialog();
                            break;
                        case 5:
                            showStorageHelp();
                            break;
                        case 6:
                            About.show(this, null);
                            break;
                        default:
                            break;
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    /** 管理被隐藏的文件：可以逐个恢复，也可以一次全部恢复 */
    private void showHiddenDialog() {
        final java.util.List<String> list = new ArrayList<>(lib.hidden());
        java.util.Collections.sort(list);
        if (list.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle("已隐藏的文件")
                    .setMessage("没有隐藏的文件。\n\n在曲库里长按某个文件选「从曲库隐藏」，它就不会再出现在列表中，"
                            + "但文件本身还在原处，随时可以在这里恢复。")
                    .setPositiveButton("好", null)
                    .show();
            return;
        }
        String[] labels = new String[list.size()];
        for (int i = 0; i < list.size(); i++) {
            String p = list.get(i);
            File f = new File(p);
            labels[i] = FileUtils.fileName(p) + (f.exists() ? "" : "（文件已不存在）");
        }
        new AlertDialog.Builder(this)
                .setTitle("已隐藏的文件 · 共 " + list.size() + " 个（点击恢复）")
                .setItems(labels, (d, which) -> {
                    lib.unhide(list.get(which));
                    lib.forget(list.get(which));
                    android.widget.Toast.makeText(this, "已恢复，重新扫描后出现",
                            android.widget.Toast.LENGTH_SHORT).show();
                    startScan();
                })
                .setPositiveButton("全部恢复", (d, w) -> {
                    lib.unhideAll();
                    android.widget.Toast.makeText(this, "已全部恢复，重新扫描后出现",
                            android.widget.Toast.LENGTH_SHORT).show();
                    startScan();
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    /**
     * 第一次运行时问一次存储写入权限。
     * 只问一次（记在 prefs 里），以后可在菜单「歌词保存位置与写入权限」里再开。
     * 不授予也能用，只是下载的歌词只能存到应用自己的目录。
     */
    private void maybeAskStorage() {
        try {
            if (isFinishing() || StoragePerm.canWritePublic(this)) return;
            SharedPreferences sp = getPreferences(MODE_PRIVATE);
            if (sp.getBoolean("storage_hint", false)) return;
            sp.edit().putBoolean("storage_hint", true).apply();
            new AlertDialog.Builder(this)
                    .setTitle("允许把歌词存到歌曲文件夹？")
                    .setMessage("下载的歌词会保存成和歌曲同名的 .lrc 文件，放在歌曲所在文件夹里。\n\n"
                            + StoragePerm.requestHint())
                    .setPositiveButton("去开启", (d, w) -> StoragePerm.requestWrite(this))
                    .setNegativeButton("暂时不用", null)
                    .show();
        } catch (Throwable ignored) {
        }
    }

    /** 说明歌词存到哪里、需要什么权限 */
    private void showStorageHelp() {
        boolean can = StoragePerm.canWritePublic(this);
        StringBuilder sb = new StringBuilder();
        sb.append("当前状态：");
        sb.append(can ? "已允许写入存储 —— 下载的歌词会存到歌曲所在文件夹，文件名与歌曲同名（.lrc）。"
                : "未允许写入存储 —— 下载的歌词会存到应用自己的目录，播放时照样显示，但不会出现在歌曲文件旁边。");
        sb.append("\n\nAndroid 10 及更高版本不允许普通应用往公共目录写文件，需要额外开启「所有文件访问权限」；"
                + "Android 9 及更低版本只要授予「存储」权限即可。");
        sb.append("\n\n系统版本：Android ").append(android.os.Build.VERSION.RELEASE)
                .append("（API ").append(android.os.Build.VERSION.SDK_INT).append("）");
        new AlertDialog.Builder(this)
                .setTitle("歌词保存位置与写入权限")
                .setMessage(sb.toString())
                .setPositiveButton(can ? "好" : "去开启", (d, w) -> {
                    if (!can) StoragePerm.requestWrite(this);
                })
                .setNegativeButton(can ? null : "好", null)
                .show();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_1:
            case KeyEvent.KEYCODE_NUMPAD_1:
                setMode(MODE_ALL);
                return true;
            case KeyEvent.KEYCODE_2:
            case KeyEvent.KEYCODE_NUMPAD_2:
                setMode(MODE_VIDEO);
                return true;
            case KeyEvent.KEYCODE_3:
            case KeyEvent.KEYCODE_NUMPAD_3:
                setMode(MODE_AUDIO);
                return true;
            case KeyEvent.KEYCODE_4:
            case KeyEvent.KEYCODE_NUMPAD_4:
                setMode(MODE_FOLDER);
                return true;
            case KeyEvent.KEYCODE_5:
            case KeyEvent.KEYCODE_NUMPAD_5:
                setMode(MODE_FAV);
                return true;
            case KeyEvent.KEYCODE_MENU:
                showMainMenu();
                return true;
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_SPACE:
            case KeyEvent.KEYCODE_S: {
                int pos = listView.getSelectedItemPosition();
                if (pos >= 0 && pos < adapter.getCount()) {
                    onItemClick(listView, null, pos, pos);
                }
                return true;
            }
            case KeyEvent.KEYCODE_BACK:
                if (mode == MODE_FOLDER_CONTENT) {
                    setMode(MODE_FOLDER);
                    return true;
                }
                break;
            default:
                break;
        }
        return super.onKeyDown(keyCode, event);
    }

    // ------------------------------------------------------------ 适配器

    private class MediaAdapter extends BaseAdapter {

        private List<Row> rows = new ArrayList<>();
        private java.util.Set<String> favSet = new java.util.HashSet<>();
        private int selected = -1;

        void setRows(List<Row> r) {
            rows = r;
            favSet = lib.favorites();
            selected = -1;
            notifyDataSetChanged();
        }

        void setSelectedPos(int pos) {
            selected = pos;
            int firstPos = listView.getFirstVisiblePosition();
            for (int i = 0; i < listView.getChildCount(); i++) {
                View v = listView.getChildAt(i);
                if (v != null) {
                    v.setSelected(firstPos + i == pos);
                }
            }
        }

        Row rowAt(int position) {
            if (position < 0 || position >= rows.size()) return null;
            return rows.get(position);
        }

        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public Object getItem(int position) {
            return rowAt(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Holder h;
            if (convertView == null) {
                convertView = getLayoutInflater().inflate(R.layout.item_media, parent, false);
                h = new Holder();
                h.badge = (TextView) convertView.findViewById(R.id.tv_badge);
                h.name = (TextView) convertView.findViewById(R.id.tv_name);
                h.sub = (TextView) convertView.findViewById(R.id.tv_sub);
                h.star = (TextView) convertView.findViewById(R.id.tv_star);
                convertView.setTag(h);
            } else {
                h = (Holder) convertView.getTag();
            }
            Row r = rows.get(position);
            if (r.isBack) {
                h.badge.setText("返回");
                h.badge.setBackgroundResource(R.drawable.bg_badge_folder);
                h.name.setText("返回上级目录");
                h.sub.setText(currentFolder == null ? "" : currentFolder);
                h.star.setVisibility(View.GONE);
            } else if (r.isFolder) {
                h.badge.setText("目录");
                h.badge.setBackgroundResource(R.drawable.bg_badge_folder);
                h.name.setText(FileUtils.folderLabel(r.folderPath));
                h.sub.setText(r.count + " 个文件  ·  " + r.folderPath);
                h.star.setVisibility(View.GONE);
            } else if (r.item != null) {
                MediaItem m = r.item;
                if (m.video) {
                    h.badge.setText(R.string.badge_video);
                    h.badge.setBackgroundResource(R.drawable.bg_badge_video);
                } else {
                    h.badge.setText(R.string.badge_audio);
                    h.badge.setBackgroundResource(R.drawable.bg_badge_audio);
                }
                h.name.setText(m.name);
                h.sub.setText(m.subtitle());
                h.star.setVisibility(favSet.contains(m.path) ? View.VISIBLE : View.GONE);
            }
            convertView.setSelected(position == selected);
            return convertView;
        }
    }
}