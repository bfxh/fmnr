package dev.fmnr.hub;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 「终」手机端：iOS 26 风格液态玻璃文件管理器。
 * 打开直接是「设备 + 搜索框」；下面浏览手机文件；长按文件可放入中转站、分享、移动、复制、重命名、删除；
 * 离线也能先放中转站；底部玻璃栏：文件 / 中转 / 手势 / 设置（设置放最后）。
 */
public class MainActivity extends Activity {
    private static final int REQ_OVERLAY = 12;
    private static final int REQ_STORAGE = 13;
    private static final int REQ_CAMERA_BG = 14;
    private static final int REQ_PICK_FILE = 15;
    private static final int REQ_PICKER_MOVE = 16;
    private static final int REQ_PICKER_COPY = 17;

    private Prefs prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final AtomicInteger searchGen = new AtomicInteger();
    private int tab = 0;

    // 底部导航
    private final TextView[] navIcons = new TextView[4];
    private final TextView[] navLabels = new TextView[4];
    private final LinearLayout[] navItems = new LinearLayout[4];
    private FrameLayout contentHost;

    // 文件页
    private LinearLayout filesPage;
    private TextView deviceBtn;
    private EditText searchInput;
    private LinearLayout permBanner;
    private LinearLayout overlayHint;
    private TextView pathLabel;
    private TextView upBtn;
    private TextView countLabel;
    private ListView fileList;
    private TextView emptyView;
    private TextView loadingView;
    private FileAdapter fileAdapter;
    private final List<Entry> entries = new ArrayList<>();
    private List<Storage.Volume> volumes = new ArrayList<>();
    private boolean scopeAll = false;
    private int volumeIndex = 0;
    private File currentDir;
    private boolean searching = false;
    private final Handler searchHandler = new Handler(Looper.getMainLooper());
    private Runnable pendingSearch;

    // 中转页
    private LinearLayout stagePage;
    private LinearLayout stageBox;
    private TextView stageConnDot;
    private TextView stageConnTitle;
    private TextView stageConnSub;
    private TextView stageConnectBtn;
    private TextView stageRemoteBtn;
    private TextView stageOfflineHint;

    // 手势页
    private LinearLayout gesturePage;
    private Switch swBgGesture;
    private boolean updatingGestureSwitch;
    private TextView gestureRunState;
    private TextView gestureFrontBtn;

    // 设置页
    private LinearLayout settingsPage;
    private TextView setConnDot;
    private TextView setConnTitle;
    private TextView setConnSub;
    private TextView setConnectBtn;
    private TextView setRemoteBtn;
    private TextView setUnpairBtn;
    private Switch swAuto;
    private Switch swOverlay;
    private boolean updatingSettings;

    // 待执行的移动/复制
    private File opFile;

    private final BroadcastReceiver uiReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refreshCurrentTab();
        }
    };

    private static final class Entry {
        File file;
        String title;
        String sub;
        boolean volumeRoot;
        int volIdx;
    }

    private int dp(float v) {
        return Glass.dp(this, v);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = Prefs.get(this);
        DeviceReg.get(this);
        volumes = Storage.volumes(this);
        volumeIndex = 0;
        for (int i = 0; i < volumes.size(); i++) {
            if ("手机存储".equals(volumes.get(i).label)) {
                volumeIndex = i;
                break;
            }
        }
        currentDir = volumes.get(volumeIndex).root;
        try {
            Window w = getWindow();
            w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            w.setStatusBarColor(0xFFEEF4FF);
            w.setNavigationBarColor(0xFFF3F5FA);
            int flags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= 26) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            w.getDecorView().setSystemUiVisibility(flags);
        } catch (Exception ignored) {
        }
        setContentView(buildRoot());
        startForegroundService(new Intent(this, HubService.class).setAction(HubService.ACTION_START));
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 9);
        }
        switchTab(0);
        loadDirectory(currentDir);
    }

    @Override
    protected void onStart() {
        super.onStart();
        IntentFilter f = new IntentFilter();
        f.addAction(HubService.ACTION_STATE);
        f.addAction(HubService.ACTION_STAGE);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(uiReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(uiReceiver, f);
        }
        refreshCurrentTab();
    }

    @Override
    protected void onStop() {
        try {
            unregisterReceiver(uiReceiver);
        } catch (Exception ignored) {
        }
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (permBanner != null) refreshFilesChrome();
        if (prefs.overlayEnabled() && !Settings.canDrawOverlays(this)) prefs.setOverlayEnabled(false);
        if (prefs.overlayEnabled() && HubService.shared != null) HubService.shared.applyOverlay();
        refreshCurrentTab();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        bg.shutdownNow();
    }

    @Override
    public void onBackPressed() {
        if (tab == 0) {
            if (searchInput != null && searchInput.length() > 0) {
                searchInput.setText("");
                return;
            }
            if (!scopeAll && currentDir != null && volumeIndex >= 0 && volumeIndex < volumes.size()) {
                File root = volumes.get(volumeIndex).root;
                if (!currentDir.getAbsolutePath().equals(root.getAbsolutePath())) {
                    File p = currentDir.getParentFile();
                    if (p != null) {
                        loadDirectory(p);
                        return;
                    }
                }
            }
            if (scopeAll) {
                switchTab(1);
                return;
            }
        } else if (tab != 0) {
            switchTab(0);
            return;
        }
        super.onBackPressed();
    }

    // ================= 根布局 + 底部玻璃导航 =================

    private View buildRoot() {
        FrameLayout root = new FrameLayout(this);
        root.setBackground(Glass.wallpaper(this));

        contentHost = new FrameLayout(this);
        root.addView(contentHost, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        filesPage = buildFilesPage();
        stagePage = buildStagePage();
        gesturePage = buildGesturePage();
        settingsPage = buildSettingsPage();
        contentHost.addView(filesPage);
        contentHost.addView(stagePage);
        contentHost.addView(gesturePage);
        contentHost.addView(settingsPage);

        LinearLayout nav = Glass.row(this);
        nav.setBackground(Glass.chrome(this, 30));
        nav.setElevation(dp(10));
        nav.setPadding(dp(8), dp(6), dp(8), dp(6));
        String[] icons = {"📁", "◫", "✋", "⚙"};
        String[] labels = {"文件", "中转", "手势", "设置"};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setPadding(dp(4), dp(6), dp(4), dp(5));
            TextView ic = Glass.tv(this, icons[i], 18, Glass.TEXT, false);
            ic.setGravity(Gravity.CENTER);
            TextView lb = Glass.tv(this, labels[i], 10.5f, Glass.SUB, true);
            lb.setGravity(Gravity.CENTER);
            item.addView(ic);
            item.addView(lb);
            item.setOnClickListener(v -> switchTab(idx));
            navItems[i] = item;
            navIcons[i] = ic;
            navLabels[i] = lb;
            nav.addView(item, Glass.weight(1f));
        }
        FrameLayout.LayoutParams nlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(64));
        nlp.gravity = Gravity.BOTTOM;
        nlp.leftMargin = dp(18);
        nlp.rightMargin = dp(18);
        nlp.bottomMargin = dp(14);
        root.addView(nav, nlp);
        return root;
    }

    private void switchTab(int idx) {
        tab = idx;
        filesPage.setVisibility(idx == 0 ? View.VISIBLE : View.GONE);
        stagePage.setVisibility(idx == 1 ? View.VISIBLE : View.GONE);
        gesturePage.setVisibility(idx == 2 ? View.VISIBLE : View.GONE);
        settingsPage.setVisibility(idx == 3 ? View.VISIBLE : View.GONE);
        for (int i = 0; i < 4; i++) {
            boolean on = i == idx;
            navIcons[i].setTextColor(on ? Glass.BLUE : Glass.TEXT);
            navLabels[i].setTextColor(on ? Glass.BLUE : Glass.SUB);
            navItems[i].setBackground(on ? Glass.pill(this, 22) : null);
        }
        refreshCurrentTab();
    }

    private void refreshCurrentTab() {
        if (tab == 0) {
            refreshFilesChrome();
        } else if (tab == 1) {
            renderStagePage();
        } else if (tab == 2) {
            refreshGesturePage();
        } else if (tab == 3) {
            refreshSettingsPage();
        }
    }

    // ================= 文件页 =================

    private LinearLayout pageShell() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(16), dp(12), dp(16), dp(92));
        return page;
    }

    private LinearLayout buildFilesPage() {
        LinearLayout page = pageShell();

        // 顶部：左设备，右搜索框
        LinearLayout top = Glass.row(this);
        deviceBtn = Glass.tv(this, "手机存储 ▾", 13, Glass.TEXT, true);
        deviceBtn.setGravity(Gravity.CENTER);
        deviceBtn.setPadding(dp(14), dp(11), dp(14), dp(11));
        deviceBtn.setBackground(Glass.pressable(Glass.chrome(this, 22)));
        deviceBtn.setSingleLine(true);
        deviceBtn.setOnClickListener(v -> showDevicePicker());
        top.addView(deviceBtn);

        FrameLayout searchWrap = new FrameLayout(this);
        LinearLayout.LayoutParams swlp = new LinearLayout.LayoutParams(0, dp(46), 1f);
        swlp.leftMargin = dp(8);
        top.addView(searchWrap, swlp);
        searchInput = new EditText(this);
        searchInput.setHint("搜索文件、照片、视频");
        searchInput.setHintTextColor(0xFF8E8E93);
        searchInput.setTextColor(Glass.TEXT);
        searchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        searchInput.setSingleLine(true);
        searchInput.setPadding(dp(36), 0, dp(12), 0);
        searchInput.setBackground(Glass.chrome(this, 23));
        searchInput.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        searchWrap.addView(searchInput, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        TextView mag = Glass.tv(this, "⌕", 21, Glass.SUB, false);
        mag.setPadding(dp(12), 0, 0, dp(2));
        mag.setGravity(Gravity.CENTER_VERTICAL);
        searchWrap.addView(mag, new FrameLayout.LayoutParams(dp(36),
                ViewGroup.LayoutParams.MATCH_PARENT));
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                scheduleSearch(s.toString());
            }
        });
        page.addView(top);

        // 权限门禁：未授权时显示
        permBanner = Glass.card(this);
        LinearLayout.LayoutParams pblp = Glass.matchWrap();
        pblp.topMargin = dp(10);
        page.addView(permBanner, pblp);
        permBanner.addView(Glass.tv(this, "允许访问手机文件", 14, Glass.TEXT, true));
        TextView pdesc = Glass.tv(this, "第一次需要授予「所有文件访问权限」，之后打开就是完整手机文件管理器；不会上传任何文件。",
                11.5f, Glass.SUB, false);
        pdesc.setPadding(0, dp(4), 0, dp(10));
        permBanner.addView(pdesc);
        TextView pbtn = Glass.tv(this, "去允许", 14, Color.WHITE, true);
        pbtn.setGravity(Gravity.CENTER);
        pbtn.setPadding(dp(14), dp(9), dp(14), dp(9));
        pbtn.setBackground(Glass.selectedPill(this, 20));
        pbtn.setOnClickListener(v -> requestStoragePermission());
        permBanner.addView(pbtn, Glass.wrap());

        // 悬浮中转站未开启提示（可一键开启）
        overlayHint = Glass.row(this);
        overlayHint.setBackground(Glass.pressable(Glass.panel(this, 20)));
        overlayHint.setPadding(dp(14), dp(9), dp(12), dp(9));
        LinearLayout.LayoutParams ohlp = Glass.matchWrap();
        ohlp.topMargin = dp(8);
        page.addView(overlayHint, ohlp);
        TextView ohText = Glass.tv(this, "悬浮中转站没开：在其他应用长按/拖文件可直接放进中转站", 11, Glass.SUB, false);
        ohText.setMaxLines(2);
        overlayHint.addView(ohText, Glass.weight(1f));
        TextView ohBtn = Glass.tv(this, "开启", 12.5f, Glass.BLUE, true);
        ohBtn.setPadding(dp(10), dp(4), dp(4), dp(4));
        ohBtn.setOnClickListener(v -> requestOverlayOn());
        overlayHint.addView(ohBtn);

        // 路径行
        LinearLayout pathRow = Glass.row(this);
        pathRow.setPadding(dp(2), dp(10), dp(2), dp(8));
        upBtn = Glass.tv(this, "← 上级", 12.5f, Glass.BLUE, true);
        upBtn.setPadding(dp(4), dp(6), dp(10), dp(6));
        upBtn.setOnClickListener(v -> {
            if (scopeAll || currentDir == null) return;
            File root = volumes.get(volumeIndex).root;
            if (currentDir.getAbsolutePath().equals(root.getAbsolutePath())) return;
            File p = currentDir.getParentFile();
            if (p != null) loadDirectory(p);
        });
        pathRow.addView(upBtn);
        pathLabel = Glass.tv(this, "", 12, Glass.SUB, false);
        pathLabel.setSingleLine(true);
        pathLabel.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        pathRow.addView(pathLabel, Glass.weight(1f));
        countLabel = Glass.tv(this, "", 11, Glass.FAINT, false);
        countLabel.setPadding(dp(8), 0, dp(8), 0);
        pathRow.addView(countLabel);
        TextView refresh = Glass.tv(this, "刷新", 12.5f, Glass.BLUE, true);
        refresh.setPadding(dp(8), dp(6), dp(6), dp(6));
        refresh.setOnClickListener(v -> reloadCurrent());
        pathRow.addView(refresh);
        page.addView(pathRow);

        // 列表区域
        FrameLayout listArea = new FrameLayout(this);
        page.addView(listArea, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        fileList = new ListView(this);
        fileList.setDivider(new ColorDrawable(0x00000000));
        fileList.setDividerHeight(dp(8));
        fileList.setClipToPadding(false);
        fileList.setPadding(0, 0, 0, dp(8));
        fileList.setSelector(android.R.color.transparent);
        fileList.setVerticalScrollBarEnabled(false);
        fileAdapter = new FileAdapter();
        fileList.setAdapter(fileAdapter);
        fileList.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= entries.size()) return;
            Entry e = entries.get(position);
            if (e.volumeRoot) {
                scopeAll = false;
                volumeIndex = e.volIdx;
                currentDir = e.file;
                if (searchInput.length() > 0) searchInput.setText("");
                updateDeviceLabel();
                loadDirectory(currentDir);
            } else if (e.file.isDirectory()) {
                if (searchInput.length() > 0) searchInput.setText("");
                loadDirectory(e.file);
            } else {
                Storage.open(this, e.file);
            }
        });
        fileList.setOnItemLongClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= entries.size()) return true;
            Entry e = entries.get(position);
            if (e.volumeRoot) return true;
            return false;
        });
        listArea.addView(fileList, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        loadingView = Glass.tv(this, "正在搜索…", 13, Glass.SUB, false);
        loadingView.setGravity(Gravity.CENTER);
        loadingView.setVisibility(View.GONE);
        listArea.addView(loadingView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        emptyView = Glass.tv(this, "这里没有文件", 13, Glass.SUB, false);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setVisibility(View.GONE);
        listArea.addView(emptyView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return page;
    }

    private void updateDeviceLabel() {
        if (deviceBtn == null) return;
        if (scopeAll) {
            deviceBtn.setText("全部 ▾");
        } else if (volumeIndex >= 0 && volumeIndex < volumes.size()) {
            String l = volumes.get(volumeIndex).label;
            if (l.length() > 5) l = l.substring(0, 5) + "…";
            deviceBtn.setText(l + " ▾");
        }
    }

    private void showDevicePicker() {
        List<String> labels = new ArrayList<>();
        labels.add("全部设备（搜索所有存储）");
        for (Storage.Volume v : volumes) labels.add(v.label + "  ·  " + Storage.humanPath(v.root));
        boolean hasPc = prefs.hasPeer();
        if (hasPc) labels.add("电脑文件 · " + prefs.peerName());
        new AlertDialog.Builder(this)
                .setTitle("选择设备")
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    if (which == 0) {
                        scopeAll = true;
                        updateDeviceLabel();
                        if (searchInput.length() > 0) {
                            doSearchNow(searchInput.getText().toString());
                        } else {
                            currentDir = null;
                            loadAllVolumes();
                        }
                    } else if (which <= volumes.size()) {
                        scopeAll = false;
                        volumeIndex = which - 1;
                        currentDir = volumes.get(volumeIndex).root;
                        updateDeviceLabel();
                        if (searchInput.length() > 0) {
                            doSearchNow(searchInput.getText().toString());
                        } else {
                            loadDirectory(currentDir);
                        }
                    } else if (hasPc) {
                        if (HubService.shared == null || !HubService.shared.isOnline()) {
                            toast("电脑还没连上，请到「设置」连接电脑");
                        } else {
                            startActivity(new Intent(this, RemoteActivity.class));
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void refreshFilesChrome() {
        if (permBanner == null) return;
        boolean hasPerm = Storage.hasPermission(this);
        permBanner.setVisibility(hasPerm ? View.GONE : View.VISIBLE);
        boolean overlayOk = Settings.canDrawOverlays(this) && prefs.overlayEnabled();
        overlayHint.setVisibility(overlayOk ? View.GONE : View.VISIBLE);
        updateDeviceLabel();
        if (!searching) {
            if (scopeAll && currentDir == null) {
                pathLabel.setText("全部设备");
                upBtn.setVisibility(View.GONE);
            } else if (currentDir != null) {
                pathLabel.setText(Storage.humanPath(currentDir));
                boolean atRoot = !scopeAll && volumeIndex < volumes.size()
                        && currentDir.getAbsolutePath().equals(volumes.get(volumeIndex).root.getAbsolutePath());
                upBtn.setVisibility(atRoot || scopeAll ? View.GONE : View.VISIBLE);
            }
        }
    }

    private void reloadCurrent() {
        if (searchInput.length() > 0) {
            doSearchNow(searchInput.getText().toString());
        } else if (scopeAll) {
            loadAllVolumes();
        } else if (currentDir != null) {
            loadDirectory(currentDir);
        }
    }

    private void loadAllVolumes() {
        searching = false;
        searchGen.incrementAndGet();
        entries.clear();
        for (int i = 0; i < volumes.size(); i++) {
            Storage.Volume v = volumes.get(i);
            Entry e = new Entry();
            e.file = v.root;
            e.title = v.label;
            e.sub = Storage.humanPath(v.root) + " · 点开进入";
            e.volumeRoot = true;
            e.volIdx = i;
            entries.add(e);
        }
        fileAdapter.notifyDataSetChanged();
        pathLabel.setText("全部设备");
        countLabel.setText(volumes.size() + " 个存储");
        upBtn.setVisibility(View.GONE);
        emptyView.setVisibility(View.GONE);
        loadingView.setVisibility(View.GONE);
        refreshFilesChrome();
    }

    private void loadDirectory(File dir) {
        if (dir == null) return;
        searching = false;
        searchGen.incrementAndGet();
        currentDir = dir;
        refreshFilesChrome();
        final boolean canRead = Storage.hasPermission(this);
        if (!canRead) {
            entries.clear();
            fileAdapter.notifyDataSetChanged();
            emptyView.setText("允许访问手机文件后，这里会列出所有照片、视频和文件");
            emptyView.setVisibility(View.VISIBLE);
            countLabel.setText("");
            loadingView.setVisibility(View.GONE);
            return;
        }
        fileList.setVisibility(View.VISIBLE);
        loadingView.setVisibility(View.VISIBLE);
        loadingView.setText("正在读取…");
        emptyView.setVisibility(View.GONE);
        bg.execute(() -> {
            final List<File> list = Storage.list(dir);
            main.post(() -> {
                if (isFinishing()) return;
                if (searching || !dir.equals(currentDir)) return;
                entries.clear();
                for (File f : list) {
                    Entry e = new Entry();
                    e.file = f;
                    e.title = f.getName();
                    e.sub = null;
                    entries.add(e);
                }
                loadingView.setVisibility(View.GONE);
                fileAdapter.notifyDataSetChanged();
                pathLabel.setText(Storage.humanPath(dir));
                countLabel.setText(list.size() + " 项");
                emptyView.setText("这个文件夹是空的");
                emptyView.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
                refreshFilesChrome();
            });
        });
    }

    private void scheduleSearch(String q) {
        if (pendingSearch != null) searchHandler.removeCallbacks(pendingSearch);
        final String query = q == null ? "" : q.trim();
        pendingSearch = () -> {
            if (query.isEmpty()) {
                if (scopeAll) loadAllVolumes();
                else if (currentDir != null) loadDirectory(currentDir);
            } else {
                doSearchNow(query);
            }
        };
        searchHandler.postDelayed(pendingSearch, 220);
    }

    private void doSearchNow(String raw) {
        final String q = raw == null ? "" : raw.trim();
        if (q.isEmpty()) return;
        searching = true;
        final int gen = searchGen.incrementAndGet();
        final List<Storage.Volume> scope = new ArrayList<>();
        if (scopeAll) {
            scope.addAll(volumes);
        } else if (volumeIndex >= 0 && volumeIndex < volumes.size()) {
            scope.add(volumes.get(volumeIndex));
        }
        pathLabel.setText("搜索「" + q + "」· " + (scopeAll ? "全部设备" : volumes.get(volumeIndex).label));
        upBtn.setVisibility(View.GONE);
        countLabel.setText("");
        if (!Storage.hasPermission(this)) {
            entries.clear();
            fileAdapter.notifyDataSetChanged();
            emptyView.setText("请先允许访问手机文件，再搜索");
            emptyView.setVisibility(View.VISIBLE);
            loadingView.setVisibility(View.GONE);
            return;
        }
        loadingView.setVisibility(View.VISIBLE);
        loadingView.setText("正在搜索…");
        emptyView.setVisibility(View.GONE);
        bg.execute(() -> {
            final List<File> res = Storage.search(scope, q, 300);
            main.post(() -> {
                if (isFinishing() || !searching || gen != searchGen.get()) return;
                entries.clear();
                for (File f : res) {
                    Entry e = new Entry();
                    e.file = f;
                    e.title = f.getName();
                    e.sub = Storage.parentLabel(f, volumes) + (f.isDirectory() ? " · 文件夹" : " · " + HubFiles.fmtSize(f.length()));
                    entries.add(e);
                }
                loadingView.setVisibility(View.GONE);
                fileAdapter.notifyDataSetChanged();
                countLabel.setText(res.size() + " 项");
                emptyView.setText("没有找到「" + q + "」\n试试更短的关键词，或换「全部设备」");
                emptyView.setVisibility(res.isEmpty() ? View.VISIBLE : View.GONE);
            });
        });
    }

    private void requestStoragePermission() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivityForResult(i, REQ_STORAGE);
            } catch (Exception e) {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                } catch (Exception e2) {
                    toast("无法打开权限设置");
                }
            }
        } else {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
        }
    }

    private void requestOverlayOn() {
        if (Settings.canDrawOverlays(this)) {
            prefs.setOverlayEnabled(true);
            if (HubService.shared != null) HubService.shared.applyOverlay();
            refreshFilesChrome();
            return;
        }
        prefs.setOverlayEnabled(true);
        toast("请允许「显示在其他应用上层」，返回后悬浮球出现");
        try {
            startActivityForResult(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())), REQ_OVERLAY);
        } catch (Exception e) {
            prefs.setOverlayEnabled(false);
            toast("无法打开悬浮窗权限页");
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_STORAGE) {
            if (Storage.hasPermission(this)) {
                if (scopeAll && currentDir == null) loadAllVolumes();
                else loadDirectory(currentDir);
            } else {
                toast("没有文件访问权限，只能看中转站和设置");
            }
        } else if (requestCode == REQ_CAMERA_BG) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startGestureBg();
            } else {
                updatingGestureSwitch = true;
                swBgGesture.setChecked(false);
                updatingGestureSwitch = false;
                toast("需要相机权限才能用手机手势");
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_OVERLAY) {
            if (Settings.canDrawOverlays(this) && prefs.overlayEnabled() && HubService.shared != null) {
                HubService.shared.applyOverlay();
            } else if (!Settings.canDrawOverlays(this)) {
                prefs.setOverlayEnabled(false);
            }
            refreshCurrentTab();
        } else if (requestCode == REQ_STORAGE) {
            refreshFilesChrome();
            reloadCurrent();
        } else if (requestCode == REQ_PICK_FILE && resultCode == RESULT_OK && data != null) {
            if (HubService.shared == null) {
                startForegroundService(new Intent(this, HubService.class).setAction(HubService.ACTION_START));
                toast("中转站刚启动，请再选一次文件");
                return;
            }
            ClipData clip = data.getClipData();
            if (clip != null && clip.getItemCount() > 0) {
                HubService.shared.dropClipData(clip);
            } else if (data.getData() != null) {
                HubService.shared.stageUriAsync(data.getData(), prefs.autoSend());
            }
        } else if ((requestCode == REQ_PICKER_MOVE || requestCode == REQ_PICKER_COPY)
                && resultCode == RESULT_OK && data != null && opFile != null) {
            String path = data.getStringExtra(FolderPickerActivity.EXTRA_RESULT_PATH);
            if (path == null || path.isEmpty()) return;
            final File src = opFile;
            final boolean move = requestCode == REQ_PICKER_MOVE;
            opFile = null;
            final File destDir = new File(path);
            bg.execute(() -> {
                try {
                    File dest = Storage.moveOrCopy(src, destDir, move);
                    final File parent = dest.getParentFile() == null ? destDir : dest.getParentFile();
                    main.post(() -> {
                        if (isFinishing()) return;
                        toast((move ? "已移动到 " : "已复制到 ") + Storage.humanPath(parent));
                        reloadCurrent();
                    });
                } catch (Exception e) {
                    main.post(() -> toast((move ? "移动失败：" : "复制失败：") + e.getMessage()));
                }
            });
        }
    }

    // ---------- 长按文件菜单（玻璃底部面板） ----------

    private void showFileMenu(final File f) {
        final boolean dir = f.isDirectory();
        String meta;
        if (dir) meta = "文件夹 · " + Storage.fmtTime(f.lastModified());
        else meta = HubFiles.fmtSize(f.length()) + " · " + Storage.fmtTime(f.lastModified());

        final Dialog dialog = new Dialog(this, android.R.style.Theme_Translucent_NoTitleBar);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(12), dp(12), dp(12), dp(18));
        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(Glass.chrome(this, 30));
        sheet.setElevation(dp(14));
        sheet.setPadding(dp(18), dp(16), dp(18), dp(12));

        LinearLayout head = Glass.row(this);
        int k = Storage.kind(f);
        int[] cs = Storage.colors(k);
        TextView badge = Glass.tv(this, Storage.glyph(k), 20, Color.WHITE, false);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(Glass.badge(this, cs[0], cs[1]));
        head.addView(badge, new LinearLayout.LayoutParams(dp(42), dp(42)));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(12);
        TextView name = Glass.tv(this, f.getName(), 15, Glass.TEXT, true);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        titles.addView(name);
        titles.addView(Glass.tv(this, meta, 11, Glass.SUB, false));
        head.addView(titles, tlp);
        sheet.addView(head);

        String[][] actions = {
                {"⇧", "放入中转站（离线也能先放）", "stage"},
                {"↗", "分享", "share"},
                {"→", "移动到…", "move"},
                {"⧉", "复制到…", "copy"},
                {"✎", "重命名", "rename"},
                {"⌫", "删除", "delete"}
        };
        for (final String[] a : actions) {
            if (dir && "stage".equals(a[2])) continue;
            LinearLayout row = Glass.row(this);
            row.setBackground(Glass.pressable(Glass.panel(this, 18)));
            row.setPadding(dp(14), dp(12), dp(14), dp(12));
            LinearLayout.LayoutParams rlp = Glass.matchWrap();
            rlp.topMargin = dp(7);
            TextView sym = Glass.tv(this, a[0], 16, "delete".equals(a[2]) ? Glass.RED : Glass.BLUE, true);
            sym.setGravity(Gravity.CENTER);
            row.addView(sym, new LinearLayout.LayoutParams(dp(26), ViewGroup.LayoutParams.WRAP_CONTENT));
            TextView label = Glass.tv(this, a[1], 14, "delete".equals(a[2]) ? Glass.RED : Glass.TEXT, false);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            llp.leftMargin = dp(8);
            row.addView(label, llp);
            row.setOnClickListener(v -> {
                dialog.dismiss();
                onFileAction(f, a[2]);
            });
            sheet.addView(row, rlp);
        }
        TextView cancel = Glass.tv(this, "取消", 14, Glass.SUB, true);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(0, dp(11), 0, dp(8));
        cancel.setOnClickListener(v -> dialog.dismiss());
        LinearLayout.LayoutParams clp = Glass.matchWrap();
        clp.topMargin = dp(4);
        sheet.addView(cancel, clp);

        wrap.addView(sheet, Glass.matchWrap());
        dialog.setContentView(wrap);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0x66000000));
            w.setGravity(Gravity.BOTTOM);
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dialog.show();
    }

    private void onFileAction(final File f, String action) {
        switch (action) {
            case "stage":
                if (HubService.shared != null) {
                    HubService.shared.stageLocalAsync(f, prefs.autoSend());
                } else {
                    startForegroundService(new Intent(this, HubService.class).setAction(HubService.ACTION_START));
                    toast("中转站刚启动，请再试一次");
                }
                break;
            case "share":
                Storage.share(this, f);
                break;
            case "move":
            case "copy":
                opFile = f;
                Intent pi = new Intent(this, FolderPickerActivity.class);
                File start = f.getParentFile();
                if (start != null) pi.putExtra(FolderPickerActivity.EXTRA_START, start.getAbsolutePath());
                try {
                    startActivityForResult(pi, "move".equals(action) ? REQ_PICKER_MOVE : REQ_PICKER_COPY);
                } catch (Exception e) {
                    toast("无法打开文件夹选择页");
                }
                break;
            case "rename":
                askRename(f);
                break;
            case "delete":
                confirmDelete(f);
                break;
            default:
                break;
        }
    }

    private void askRename(final File f) {
        EditText input = new EditText(this);
        input.setText(f.getName());
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setSelectAllOnFocus(true);
        LinearLayout box = Glass.card(this);
        box.setPadding(dp(14), dp(10), dp(14), dp(10));
        box.addView(input);
        new AlertDialog.Builder(this)
                .setTitle("重命名")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty() || name.contains("/") || name.equals(".") || name.equals("..")) {
                        toast("名称不合法");
                        return;
                    }
                    File dst = new File(f.getParentFile(), name);
                    if (dst.exists()) {
                        toast("已有同名文件");
                        return;
                    }
                    if (f.renameTo(dst)) {
                        toast("已重命名");
                        reloadCurrent();
                    } else {
                        toast("重命名失败");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmDelete(final File f) {
        new AlertDialog.Builder(this)
                .setTitle("删除？")
                .setMessage(f.getName() + (f.isDirectory() ? "\n文件夹里的内容也会一起删除，不可恢复。" : "\n删除后不可恢复。"))
                .setPositiveButton("删除", (d, w) -> bg.execute(() -> {
                    final boolean ok = Storage.deleteRecursive(f);
                    main.post(() -> {
                        if (isFinishing()) return;
                        toast(ok ? "已删除" : "删除失败");
                        reloadCurrent();
                    });
                }))
                .setNegativeButton("取消", null)
                .show();
    }

    private final class FileAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return entries.size();
        }

        @Override
        public Object getItem(int position) {
            return entries.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row;
            if (convertView instanceof LinearLayout) {
                row = (LinearLayout) convertView;
            } else {
                row = Glass.row(MainActivity.this);
                row.setBackground(Glass.pressable(Glass.panel(MainActivity.this, 22)));
                row.setPadding(dp(12), dp(10), dp(12), dp(10));
                TextView badge = Glass.tv(MainActivity.this, "", 20, Color.WHITE, false);
                badge.setGravity(Gravity.CENTER);
                row.addView(badge, new LinearLayout.LayoutParams(dp(44), dp(44)));
                LinearLayout col = new LinearLayout(MainActivity.this);
                col.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                clp.leftMargin = dp(12);
                TextView name = Glass.tv(MainActivity.this, "", 15, Glass.TEXT, true);
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                TextView meta = Glass.tv(MainActivity.this, "", 11, Glass.SUB, false);
                meta.setSingleLine(true);
                meta.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                meta.setPadding(0, dp(2), 0, 0);
                col.addView(name);
                col.addView(meta);
                row.addView(col, clp);
                TextView arrow = Glass.tv(MainActivity.this, "", 17, Glass.FAINT, false);
                row.addView(arrow);
            }
            Entry e = entries.get(position);
            File f = e.file;
            int k = Storage.kind(f);
            int[] cs = Storage.colors(k);
            TextView badge = (TextView) row.getChildAt(0);
            badge.setText(Storage.glyph(k));
            badge.setBackground(Glass.badge(MainActivity.this, cs[0], cs[1]));
            LinearLayout col = (LinearLayout) row.getChildAt(1);
            TextView name = (TextView) col.getChildAt(0);
            TextView meta = (TextView) col.getChildAt(1);
            TextView arrow = (TextView) row.getChildAt(2);
            name.setText(e.title);
            if (e.volumeRoot) {
                meta.setText(e.sub);
                arrow.setText("›");
            } else if (e.sub != null) {
                meta.setText(e.sub);
                arrow.setText("");
            } else if (f.isDirectory()) {
                int n = 0;
                try {
                    String[] arr = f.list();
                    n = arr == null ? 0 : arr.length;
                } catch (Exception ignored) {
                }
                meta.setText(n + " 项 · " + Storage.fmtTime(f.lastModified()));
                arrow.setText("›");
            } else {
                meta.setText(HubFiles.fmtSize(f.length()) + " · " + Storage.fmtTime(f.lastModified()));
                arrow.setText("⋯");
            }
            arrow.setTextColor(f.isDirectory() ? Glass.FAINT : Glass.BLUE);
            arrow.setTextSize(TypedValue.COMPLEX_UNIT_SP, f.isDirectory() ? 17 : 19);
            arrow.setPadding(dp(6), 0, dp(2), 0);
            if (!f.isDirectory() && !e.volumeRoot) {
                arrow.setClickable(true);
                arrow.setOnClickListener(v -> showFileMenu(f));
            } else {
                arrow.setClickable(false);
                arrow.setOnClickListener(null);
            }
            // 长按文件：悬浮中转站已开启时直接拖到小窗；否则弹出操作菜单
            row.setOnLongClickListener(v -> {
                if (e.volumeRoot) return true;
                boolean overlayReady = Settings.canDrawOverlays(MainActivity.this) && prefs.overlayEnabled();
                if (!overlayReady) {
                    toast("长按拖入需先开启悬浮中转站（顶部可一键开启），也可以先用菜单操作");
                    showFileMenu(f);
                    return true;
                }
                ClipData cd = ClipData.newUri(getContentResolver(), f.getName(), Storage.localUri(f));
                boolean started = v.startDragAndDrop(cd, new View.DragShadowBuilder(v), null, 0);
                if (started) toast("拖到悬浮的「终」小窗上松手，即可放入中转站");
                return true;
            });
            return row;
        }
    }

    // ================= 中转页 =================

    private LinearLayout buildStagePage() {
        LinearLayout page = pageShell();
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, 4, 0, dp(12));
        scroll.addView(box);

        LinearLayout conn = Glass.card(this);
        LinearLayout row = Glass.row(this);
        stageConnDot = Glass.tv(this, "●", 12, Glass.GRAY, false);
        row.addView(stageConnDot);
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(8);
        stageConnTitle = Glass.tv(this, "未连接电脑", 15, Glass.TEXT, true);
        stageConnSub = Glass.tv(this, "同一 Wi-Fi · 局域网后量子加密 · 配对一次自动连", 10.5f, Glass.SUB, false);
        titles.addView(stageConnTitle);
        titles.addView(stageConnSub);
        row.addView(titles, tlp);
        conn.addView(row);
        LinearLayout btns = Glass.row(this);
        btns.setPadding(0, dp(12), 0, 0);
        stageConnectBtn = Glass.tv(this, "连接电脑", 13.5f, Color.WHITE, true);
        stageConnectBtn.setGravity(Gravity.CENTER);
        stageConnectBtn.setPadding(dp(16), dp(10), dp(16), dp(10));
        stageConnectBtn.setBackground(Glass.pressable(Glass.selectedPill(this, 21)));
        stageConnectBtn.setOnClickListener(v -> beginConnectFlow());
        btns.addView(stageConnectBtn, Glass.weight(1f));
        stageRemoteBtn = Glass.tv(this, "打开电脑文件", 15, Glass.TEXT, true);
        stageRemoteBtn.setGravity(Gravity.CENTER);
        stageRemoteBtn.setPadding(dp(12), dp(10), dp(12), dp(10));
        stageRemoteBtn.setBackground(Glass.pressable(Glass.pill(this, 21)));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rlp.leftMargin = dp(8);
        stageRemoteBtn.setOnClickListener(v -> {
            if (HubService.shared == null || !HubService.shared.isOnline()) {
                toast("电脑还没连上");
                return;
            }
            startActivity(new Intent(this, RemoteActivity.class));
        });
        btns.addView(stageRemoteBtn, rlp);
        conn.addView(btns);
        box.addView(conn, Glass.matchWrap());

        LinearLayout head = Glass.row(this);
        head.setPadding(dp(4), dp(18), dp(2), dp(8));
        TextView title = Glass.tv(this, "中转站", 20, Glass.TEXT, true);
        head.addView(title, Glass.weight(1f));
        TextView add = Glass.tv(this, "＋ 文件", 13, Glass.BLUE, true);
        add.setPadding(dp(10), dp(6), dp(8), dp(6));
        add.setBackground(Glass.pressable(Glass.pill(this, 18)));
        add.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            try {
                startActivityForResult(i, REQ_PICK_FILE);
            } catch (Exception e) {
                toast("没有文件选择器");
            }
        });
        head.addView(add);
        TextView clear = Glass.tv(this, "清空", 13, Glass.SUB, true);
        clear.setPadding(dp(10), dp(6), dp(6), dp(6));
        clear.setOnClickListener(v -> {
            if (HubService.shared != null) HubService.shared.clearStage();
            renderStagePage();
        });
        head.addView(clear);
        box.addView(head);

        stageOfflineHint = Glass.tv(this, "没有连接电脑也能先把照片、视频、文件放进中转站；连上后自动发。\n在其他应用里长按文件拖进悬浮球，或分享给「终」也可以。",
                11, Glass.SUB, false);
        stageOfflineHint.setPadding(dp(2), 0, dp(2), dp(8));
        stageOfflineHint.setLineSpacing(dp(1.5f), 1f);
        box.addView(stageOfflineHint);

        stageBox = new LinearLayout(this);
        stageBox.setOrientation(LinearLayout.VERTICAL);
        box.addView(stageBox, Glass.matchWrap());

        page.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return page;
    }

    private void renderStagePage() {
        if (stageConnTitle == null) return;
        HubService svc = HubService.shared;
        boolean online = svc != null && svc.isOnline();
        boolean hasPeer = prefs.hasPeer();
        stageConnDot.setTextColor(online ? Glass.GREEN : Glass.GRAY);
        stageConnTitle.setText(online ? "已连接 " + prefs.peerName() : (hasPeer ? "已配对 · 等待电脑上线" : "未配对电脑"));
        stageConnSub.setText(online ? "同一 Wi-Fi · 本次连接已做后量子加密" : "同一 Wi-Fi · 配对一次自动连；离线也能先放中转站");
        stageConnectBtn.setText(hasPeer ? "重新连接" : "连接电脑");

        stageBox.removeAllViews();
        List<StageItem> items = svc != null ? svc.stages() : new ArrayList<>();
        if (items.isEmpty()) {
            LinearLayout empty = Glass.card(this);
            empty.addView(Glass.tv(this, "中转站是空的", 14, Glass.TEXT, true));
            TextView d = Glass.tv(this, "在「文件」里长按照片/视频/文件 → 放入中转站；\n或在其他应用长按文件拖进悬浮球、从分享菜单发给「终」。\n电脑没开、没配对也能先暂存，连上后自动发。",
                    11.5f, Glass.SUB, false);
            d.setPadding(0, dp(6), 0, 0);
            d.setLineSpacing(dp(2), 1f);
            empty.addView(d);
            stageBox.addView(empty, Glass.matchWrap());
            return;
        }
        for (final StageItem s : items) {
            LinearLayout row = Glass.row(this);
            row.setBackground(Glass.pressable(Glass.panel(this, 22)));
            row.setPadding(dp(12), dp(11), dp(12), dp(11));
            LinearLayout.LayoutParams rlp = Glass.matchWrap();
            rlp.bottomMargin = dp(8);
            row.setLayoutParams(rlp);

            String glyph = "✎";
            int[] cs = {0xFF9BC7FF, 0xFF4A90E2};
            if (s.isFile()) {
                int k = Storage.kind(s.isIncoming() ? new File(s.path) : new File(s.name));
                glyph = Storage.glyph(k);
                cs = Storage.colors(k);
            }
            TextView badge = Glass.tv(this, glyph, 19, Color.WHITE, false);
            badge.setGravity(Gravity.CENTER);
            badge.setBackground(Glass.badge(this, cs[0], cs[1]));
            row.addView(badge, new LinearLayout.LayoutParams(dp(42), dp(42)));

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            clp.leftMargin = dp(12);
            String title = s.title().replace('\n', ' ');
            if (!s.isFile() && title.length() > 80) title = title.substring(0, 80) + "…";
            TextView t = Glass.tv(this, title, 14, Glass.TEXT, true);
            t.setMaxLines(2);
            t.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(t);

            StringBuilder meta = new StringBuilder();
            if (s.isFile()) meta.append(HubFiles.fmtSize(s.size)).append(" · ");
            if (!s.isIncoming() && "待发".equals(s.status) && !online) {
                meta.append("离线暂存 · 连上电脑自动发");
            } else {
                meta.append(s.status);
            }
            meta.append(" · ").append(new SimpleDateFormat("HH:mm", Locale.ROOT).format(new Date(s.time)));
            if (s.isIncoming()) meta.append(" · 来自电脑");
            else if (s.keep && "已发".equals(s.status)) meta.append(" · 原文件保留");
            else if (!s.keep && "待发".equals(s.status) && online) meta.append(" · 点一下重发");
            else if ("失败".equals(s.status)) meta.append(" · 点一下重试");
            TextView m = Glass.tv(this, meta.toString(), 10.5f, Glass.SUB, false);
            m.setPadding(0, dp(3), 0, 0);
            m.setMaxLines(2);
            col.addView(m);
            row.addView(col, clp);

            row.setOnClickListener(v -> onStageClick(s));
            row.setOnLongClickListener(v -> {
                ClipData cd = ClipData.newPlainText("fmnr", HubOverlay.RESEND_PREFIX + s.time);
                v.startDragAndDrop(cd, new View.DragShadowBuilder(v), null, 0);
                toast("拖到悬浮的「终」气泡上松手即可处理");
                return true;
            });
            stageBox.addView(row);
        }
        int pending = 0;
        for (StageItem s : items) if (!s.isIncoming() && ("待发".equals(s.status) || "失败".equals(s.status))) pending++;
        if (pending > 0) {
            stageOfflineHint.setText((online ? "队列中还有 " : "离线暂存 ") + pending + " 项待发" +
                    (online ? " · 点条目可重发" : " · 连上电脑后自动发送") +
                    "\n没有连接电脑也能先放；在其他应用拖进悬浮球或分享过来也可以。");
        }
    }

    private void onStageClick(StageItem s) {
        if (s.isIncoming()) {
            if (s.isFile() && !s.path.isEmpty()) {
                HubFiles.openUri(this, Uri.parse(s.path), HubConn.guessMime(s.name));
            } else if (!s.isFile()) {
                android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("fmnr", s.text));
                toast("已复制电脑发来的文字");
            }
            return;
        }
        if (HubService.shared == null) return;
        if ("待发".equals(s.status) || "失败".equals(s.status)) {
            HubService.shared.enqueueItem(s);
            toast(prefs.hasPeer() ? "已加入发送队列" : "还没配对电脑，先留在中转站；配对连接后自动发");
        } else if ("已发".equals(s.status)) {
            toast(s.keep ? "已经发过；原文件仍保留" : "已经发到电脑了");
        }
    }

    // ================= 手势页 =================

    private LinearLayout buildGesturePage() {
        LinearLayout page = pageShell();
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(6), 0, dp(12));
        scroll.addView(box);

        box.addView(Glass.tv(this, "手机手势", 24, Glass.TEXT, true), Glass.matchWrap());
        TextView sub = Glass.tv(this, "手机摄像头对着手和电脑屏幕：张开手掌 = 抓起，握拳 = 放下。电脑不需要摄像头。",
                12, Glass.SUB, false);
        sub.setPadding(dp(2), dp(6), 0, dp(14));
        sub.setLineSpacing(dp(2), 1f);
        box.addView(sub);

        LinearLayout bgCard = Glass.card(this);
        LinearLayout row = Glass.row(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(Glass.tv(this, "后台手势", 15, Glass.TEXT, true));
        TextView bgDesc = Glass.tv(this, "开启后不用停在这个 App：切到相册、桌面或其他应用，摄像头仍在本机认手；顶部出现小玻璃状态条，点 × 停止。",
                11.5f, Glass.SUB, false);
        bgDesc.setPadding(0, dp(4), dp(10), 0);
        bgDesc.setLineSpacing(dp(1.5f), 1f);
        col.addView(bgDesc);
        row.addView(col, Glass.weight(1f));
        swBgGesture = new Switch(this);
        swBgGesture.setOnCheckedChangeListener((b, checked) -> {
            if (updatingGestureSwitch) return;
            if (checked) startGestureWithPermission();
            else stopGestureBg();
        });
        row.addView(swBgGesture);
        bgCard.addView(row);
        gestureRunState = Glass.tv(this, "", 11.5f, Glass.SUB, false);
        gestureRunState.setPadding(0, dp(10), 0, 0);
        bgCard.addView(gestureRunState);
        box.addView(bgCard, Glass.matchWrap());

        LinearLayout actions = Glass.card(this);
        actions.setLayoutParams(Glass.matchWrap());
        TextView fgDesc = Glass.tv(this, "前台手势页（会显示跟手小圆点，适合先把手机横放好）", 12, Glass.SUB, false);
        actions.addView(fgDesc);
        TextView fgBtn = Glass.tv(this, "打开前台手势页", 14, Color.WHITE, true);
        fgBtn.setGravity(Gravity.CENTER);
        fgBtn.setPadding(dp(14), dp(11), dp(14), dp(11));
        fgBtn.setBackground(Glass.pressable(Glass.selectedPill(this, 22)));
        fgBtn.setOnClickListener(v -> startActivity(new Intent(this, GestureActivity.class)));
        LinearLayout.LayoutParams flp = Glass.matchWrap();
        flp.topMargin = dp(10);
        actions.addView(fgBtn, flp);

        gestureFrontBtn = Glass.tv(this, "摄像头：后置", 13.5f, Glass.TEXT, true);
        gestureFrontBtn.setGravity(Gravity.CENTER);
        gestureFrontBtn.setPadding(dp(14), dp(11), dp(14), dp(11));
        gestureFrontBtn.setBackground(Glass.pressable(Glass.pill(this, 22)));
        gestureFrontBtn.setOnClickListener(v -> {
            prefs.setGestureFront(!prefs.gestureFront());
            boolean wasRunning = GestureOverlayService.running;
            if (wasRunning) stopService(new Intent(this, GestureOverlayService.class));
            main.postDelayed(() -> {
                if (wasRunning) startGestureBg();
                refreshGesturePage();
            }, 200);
        });
        LinearLayout.LayoutParams glp = Glass.matchWrap();
        glp.topMargin = dp(8);
        actions.addView(gestureFrontBtn, glp);
        box.addView(actions);

        LinearLayout privacy = Glass.card(this);
        LinearLayout.LayoutParams plpc = Glass.matchWrap();
        plpc.topMargin = dp(12);
        privacy.setLayoutParams(plpc);
        privacy.addView(Glass.tv(this, "隐私：只认手，不认脸", 14, Glass.TEXT, true));
        TextView pv = Glass.tv(this, "• 相机画面只在本机处理，不显示、不保存、不传电脑。\n• 识别前先把上半部中央的脸形区域逐像素清零，再从剩余像素找手。\n• 只经已配对的 FMH1 后量子加密连接发送状态和 0..1 位置标量。\n• 手离开约 1 秒自动松开，指针消失。",
                11.5f, Glass.SUB, false);
        pv.setPadding(0, dp(6), 0, 0);
        pv.setLineSpacing(dp(2), 1f);
        privacy.addView(pv);
        box.addView(privacy);

        page.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return page;
    }

    private void refreshGesturePage() {
        if (swBgGesture == null) return;
        updatingGestureSwitch = true;
        swBgGesture.setChecked(GestureOverlayService.running);
        updatingGestureSwitch = false;
        gestureFrontBtn.setText("摄像头：" + (prefs.gestureFront() ? "前置" : "后置") + "（点一下切换）");
        HubService svc = HubService.shared;
        boolean online = svc != null && svc.isOnline();
        if (GestureOverlayService.running) {
            gestureRunState.setText(online ? "状态：后台手势运行中 · 已连 " + prefs.peerName() + "，可在其他应用继续做手势"
                    : "状态：后台手势运行中 · 电脑未连接，手势暂不生效；先到「中转」连接电脑");
        } else {
            gestureRunState.setText(online ? "状态：未开启 · 电脑已连接 " + prefs.peerName()
                    : "状态：未开启 · 电脑还未连接");
        }
    }

    private void startGestureWithPermission() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA_BG);
            return;
        }
        startGestureBg();
    }

    private void startGestureBg() {
        try {
            startForegroundService(new Intent(this, GestureOverlayService.class));
            toast("后台手势已开启：切到其他应用也会继续；顶部状态条点 × 停止");
            main.postDelayed(this::refreshCurrentTab, 250);
        } catch (Exception e) {
            toast("后台手势启动失败：" + e.getMessage());
            refreshCurrentTab();
        }
    }

    private void stopGestureBg() {
        try {
            stopService(new Intent(this, GestureOverlayService.class));
        } catch (Exception ignored) {
        }
        main.postDelayed(this::refreshCurrentTab, 250);
    }

    // ================= 设置页 =================

    private LinearLayout buildSettingsPage() {
        LinearLayout page = pageShell();
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(6), 0, dp(12));
        scroll.addView(box);

        box.addView(Glass.tv(this, "设置", 24, Glass.TEXT, true), Glass.matchWrap());

        LinearLayout conn = Glass.card(this);
        LinearLayout.LayoutParams clp = Glass.matchWrap();
        clp.topMargin = dp(12);
        conn.setLayoutParams(clp);
        LinearLayout row = Glass.row(this);
        setConnDot = Glass.tv(this, "●", 12, Glass.GRAY, false);
        row.addView(setConnDot);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tl.leftMargin = dp(8);
        setConnTitle = Glass.tv(this, "未连接电脑", 15, Glass.TEXT, true);
        setConnSub = Glass.tv(this, "同一 Wi-Fi 下配对一次，以后自动连接", 11, Glass.SUB, false);
        col.addView(setConnTitle);
        col.addView(setConnSub);
        row.addView(col, tl);
        conn.addView(row);
        LinearLayout btns = Glass.row(this);
        btns.setPadding(0, dp(12), 0, 0);
        setConnectBtn = Glass.tv(this, "连接电脑", 13.5f, Color.WHITE, true);
        setConnectBtn.setGravity(Gravity.CENTER);
        setConnectBtn.setPadding(dp(14), dp(10), dp(14), dp(10));
        setConnectBtn.setBackground(Glass.pressable(Glass.selectedPill(this, 21)));
        setConnectBtn.setOnClickListener(v -> beginConnectFlow());
        btns.addView(setConnectBtn, Glass.weight(1f));
        setRemoteBtn = Glass.tv(this, "电脑文件", 13.5f, Glass.TEXT, true);
        setRemoteBtn.setGravity(Gravity.CENTER);
        setRemoteBtn.setPadding(dp(10), dp(10), dp(10), dp(10));
        setRemoteBtn.setBackground(Glass.pressable(Glass.pill(this, 21)));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rlp.leftMargin = dp(8);
        setRemoteBtn.setOnClickListener(v -> {
            if (HubService.shared == null || !HubService.shared.isOnline()) {
                toast("电脑还没连上");
                return;
            }
            startActivity(new Intent(this, RemoteActivity.class));
        });
        btns.addView(setRemoteBtn, rlp);
        conn.addView(btns);
        setUnpairBtn = Glass.tv(this, "取消配对", 12.5f, Glass.RED, true);
        setUnpairBtn.setPadding(0, dp(12), 0, 0);
        setUnpairBtn.setOnClickListener(v -> confirmUnpair());
        conn.addView(setUnpairBtn);
        box.addView(conn);

        LinearLayout prefCard = Glass.card(this);
        LinearLayout.LayoutParams plp = Glass.matchWrap();
        plp.topMargin = dp(12);
        prefCard.setLayoutParams(plp);
        prefCard.addView(Glass.tv(this, "中转站与悬浮窗", 12, Glass.SUB, true));

        swAuto = new Switch(this);
        swAuto.setText("收到分享/拖入后立刻发电脑（关闭则只暂存）");
        swAuto.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        swAuto.setTextColor(Glass.TEXT);
        swAuto.setPadding(0, dp(10), 0, dp(2));
        swAuto.setOnCheckedChangeListener((b, checked) -> {
            if (!updatingSettings) prefs.setAutoSend(checked);
        });
        prefCard.addView(swAuto);

        swOverlay = new Switch(this);
        swOverlay.setText("悬浮中转窗（其他应用可拖文件进来）");
        swOverlay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        swOverlay.setTextColor(Glass.TEXT);
        swOverlay.setPadding(0, dp(4), 0, dp(2));
        swOverlay.setOnCheckedChangeListener((b, checked) -> {
            if (updatingSettings) return;
            if (checked && !Settings.canDrawOverlays(this)) {
                prefs.setOverlayEnabled(true);
                toast("请允许「显示在其他应用上层」，返回后小窗出现");
                try {
                    startActivityForResult(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + getPackageName())), REQ_OVERLAY);
                } catch (Exception e) {
                    prefs.setOverlayEnabled(false);
                    toast("无法打开悬浮窗权限页");
                }
            } else {
                prefs.setOverlayEnabled(checked);
                if (HubService.shared != null) HubService.shared.applyOverlay();
            }
        });
        prefCard.addView(swOverlay);

        TextView nameRow = Glass.tv(this, "设备名：" + prefs.deviceName(), 13.5f, Glass.TEXT, false);
        nameRow.setOnClickListener(v -> askDeviceName());
        nameRow.setBackground(Glass.pressable(Glass.pill(this, 16)));
        nameRow.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams nlp = Glass.matchWrap();
        nlp.topMargin = dp(8);
        prefCard.addView(nameRow, nlp);

        TextView deviceNote = Glass.tv(this, "本机登记：" + DeviceReg.get(this).summary(), 10.5f, Glass.SUB, false);
        deviceNote.setTextIsSelectable(true);
        deviceNote.setPadding(dp(2), dp(10), 0, 0);
        prefCard.addView(deviceNote);
        box.addView(prefCard);

        LinearLayout about = Glass.card(this);
        LinearLayout.LayoutParams alp = Glass.matchWrap();
        alp.topMargin = dp(12);
        about.setLayoutParams(alp);
        about.addView(Glass.tv(this, "关于「终」", 12, Glass.SUB, true));
        TextView ab = Glass.tv(this, "终 · 手机文件管理器 & 中转站\nFMH1 · X25519 + ML-KEM-768 · AES-256-GCM · SHA-256 无损校验\n配对只需一次：首次连接双方确认 6 位确认码；电脑端运行 zhong →「手机中转站」。",
                11.5f, Glass.SUB, false);
        ab.setPadding(0, dp(8), 0, 0);
        ab.setLineSpacing(dp(2), 1f);
        about.addView(ab);
        box.addView(about);

        page.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return page;
    }

    private void refreshSettingsPage() {
        if (setConnTitle == null) return;
        HubService svc = HubService.shared;
        boolean online = svc != null && svc.isOnline();
        boolean hasPeer = prefs.hasPeer();
        setConnDot.setTextColor(online ? Glass.GREEN : Glass.GRAY);
        setConnTitle.setText(online ? "已连接 " + prefs.peerName()
                : (svc != null ? svc.stateText() : (hasPeer ? "未连接" : "未配对电脑")));
        setConnSub.setText(hasPeer ? "电脑：" + prefs.peerName() + " · 手机：" + prefs.deviceName()
                : "同一 Wi-Fi 下配对一次，以后自动连接");
        setConnectBtn.setText(hasPeer ? "重新连接" : "连接电脑");
        setRemoteBtn.setAlpha(online ? 1f : 0.45f);
        setUnpairBtn.setVisibility(hasPeer ? View.VISIBLE : View.GONE);
        updatingSettings = true;
        swAuto.setChecked(prefs.autoSend());
        swOverlay.setChecked(prefs.overlayEnabled() && Settings.canDrawOverlays(this));
        updatingSettings = false;
    }

    private void askDeviceName() {
        EditText input = new EditText(this);
        input.setText(prefs.deviceName());
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        LinearLayout box = Glass.card(this);
        box.setPadding(dp(14), dp(10), dp(14), dp(10));
        box.addView(input);
        new AlertDialog.Builder(this)
                .setTitle("手机在电脑上显示的名字")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    String n = input.getText().toString().trim();
                    if (n.isEmpty()) return;
                    prefs.setDeviceName(n);
                    toast("设备名已保存");
                    startService(new Intent(this, HubService.class).setAction(HubService.ACTION_RECONNECT));
                    refreshSettingsPage();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ================= 连接 / 配对 =================

    private void beginConnectFlow() {
        android.app.ProgressDialog pd = new android.app.ProgressDialog(this);
        pd.setMessage("正在找同一 Wi-Fi 下的电脑…");
        pd.setCancelable(false);
        pd.show();
        new Thread(() -> {
            List<HubDiscovery.Found> list = HubDiscovery.discover(this, 1700);
            runOnUiThread(() -> {
                dismissQuiet(pd);
                if (isFinishing()) return;
                showPickDialog(list);
            });
        }, "hub-discover").start();
    }

    private void dismissQuiet(android.app.Dialog d) {
        try {
            if (d != null && d.isShowing()) d.dismiss();
        } catch (Exception ignored) {
        }
    }

    private void showPickDialog(List<HubDiscovery.Found> list) {
        List<String> labels = new ArrayList<>();
        for (HubDiscovery.Found f : list) labels.add(f.name + "  ·  " + f.addr);
        labels.add("手动输入 IP…");
        new AlertDialog.Builder(this)
                .setTitle(list.isEmpty() ? "没找到电脑" : "选择电脑")
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    if (which == list.size()) {
                        manualIpDialog();
                    } else {
                        HubDiscovery.Found f = list.get(which);
                        pairTo(f.addr, f.port);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void manualIpDialog() {
        EditText input = new EditText(this);
        input.setHint("例如 192.168.1.5 或 192.168.1.5:47655");
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setSingleLine(true);
        LinearLayout box = Glass.card(this);
        box.setPadding(dp(14), dp(10), dp(14), dp(10));
        box.addView(input);
        new AlertDialog.Builder(this)
                .setTitle("电脑的 IP 地址")
                .setView(box)
                .setPositiveButton("连接", (d, w) -> {
                    String raw = input.getText().toString().trim();
                    if (raw.isEmpty()) return;
                    String host = raw;
                    int port = HubDiscovery.TCP_PORT;
                    int colon = raw.lastIndexOf(':');
                    if (colon > 0 && raw.indexOf(':') == colon) {
                        host = raw.substring(0, colon).trim();
                        try {
                            port = Integer.parseInt(raw.substring(colon + 1).trim());
                        } catch (Exception ignored) {
                        }
                    }
                    if (!host.isEmpty()) pairTo(host, port);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void pairTo(String host, int port) {
        final String oldHost = prefs.peerHost();
        final int oldPort = prefs.peerPort();
        final boolean hadPeer = prefs.hasPeer();
        final String oldId = prefs.peerId();
        prefs.setTarget(host, port);
        android.app.ProgressDialog wait = new android.app.ProgressDialog(this);
        wait.setMessage("正在连接 " + host + "…");
        wait.setCancelable(false);
        wait.show();
        new Thread(() -> {
            try {
                HubConn c = HubConn.connect(host, port, prefs.identity(), prefs.deviceName(), prefs, this::askPairBlocking);
                String name = c.serverName;
                boolean pairedNow = c.pairedNow;
                c.close();
                runOnUiThread(() -> {
                    dismissQuiet(wait);
                    toast((pairedNow ? "配对成功：" : "已连接：") + name);
                    refreshCurrentTab();
                });
                startService(new Intent(this, HubService.class).setAction(HubService.ACTION_RECONNECT));
            } catch (Exception e) {
                if (hadPeer && oldId.equals(prefs.peerId())) {
                    prefs.setTarget(oldHost, oldPort);
                }
                String msg = e.getMessage() == null ? "连接失败" : e.getMessage();
                runOnUiThread(() -> {
                    dismissQuiet(wait);
                    if (isFinishing()) return;
                    new AlertDialog.Builder(this)
                            .setTitle("连接失败")
                            .setMessage(msg)
                            .setPositiveButton("知道了", null)
                            .show();
                });
            }
        }, "hub-pair").start();
    }

    private boolean askPairBlocking(String name, String sas, String sid) {
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.atomic.AtomicBoolean ok = new java.util.concurrent.atomic.AtomicBoolean(false);
        runOnUiThread(() -> {
            if (isFinishing()) {
                latch.countDown();
                return;
            }
            AlertDialog d = new AlertDialog.Builder(this)
                    .setTitle("配对电脑")
                    .setMessage("电脑：" + name + "\n\n确认码：" + sas
                            + "\n\n请确认电脑屏幕上显示相同的 6 位数字。\n确认一次后会记住这台电脑，以后自动连接。")
                    .setPositiveButton("一致，配对", (dd, w) -> {
                        ok.set(true);
                        latch.countDown();
                    })
                    .setNegativeButton("取消", (dd, w) -> latch.countDown())
                    .setCancelable(false)
                    .create();
            d.setOnDismissListener(dd -> latch.countDown());
            d.show();
        });
        try {
            latch.await(180, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
        return ok.get();
    }

    private void confirmUnpair() {
        new AlertDialog.Builder(this)
                .setTitle("取消配对？")
                .setMessage("这台手机会忘记「" + prefs.peerName() + "」。电脑端若仍保留记录，下次连接时电脑会再问一次。")
                .setPositiveButton("取消配对", (d, w) -> {
                    prefs.clearPeer();
                    if (HubService.shared != null) HubService.shared.hideOverlay();
                    startService(new Intent(this, HubService.class).setAction(HubService.ACTION_RECONNECT));
                    refreshCurrentTab();
                })
                .setNegativeButton("算了", null)
                .show();
    }
}