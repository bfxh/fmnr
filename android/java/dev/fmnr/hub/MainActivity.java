package dev.fmnr.hub;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.InsetDrawable;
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
import android.view.DragEvent;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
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
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 手机端「光流」文件管理器 v0.4.0。
 * 一条命令胶囊（设备 + 搜索/下载链接），一块连续玻璃文件板，一条流转条和一张流转控制台；
 * 长按文件拖出光环目标（电脑/暂存/移动/转格式/分享/删除），复杂动作在一个手势里完成。
 */
public class MainActivity extends Activity {
    private static final int REQ_STORAGE = 21;
    private static final int REQ_OVERLAY = 22;
    private static final int REQ_PICK_FILE = 23;
    private static final int REQ_PICKER_MOVE = 24;
    private static final int REQ_PICKER_COPY = 25;
    private static final int REQ_CAMERA_BG = 26;

    private Prefs prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final AtomicInteger queryGen = new AtomicInteger(0);
    private final List<Storage.Volume> volumes = new ArrayList<>();
    private int volumeIndex = 0;
    private boolean scopeAll = false;
    private boolean searching = false;
    private File currentDir;
    private final List<Entry> entries = new ArrayList<>();
    private Runnable searchDebounce;
    private boolean restoringText = false;
    private File opFile;

    // 根与各层
    private FrameLayout root;
    private View permBanner;
    private TextView deviceBtn;
    private EditText searchInput;
    private LinearLayout linkCard;
    private TextView linkTitle, linkSub;
    private LinearLayout headingRow;
    private TextView headingTitle, headingPath, headingCount, upBtn;
    private ListView fileList;
    private FileAdapter fileAdapter;
    private TextView emptyView;

    // 流转条
    private LinearLayout ribbon;
    private TextView ribbonDot, ribbonConnTitle, ribbonConnSub;
    private TextView ribbonMain, ribbonMeta, ribbonGesture;
    private View ribbonProgress;
    private FrameLayout ribbonProgressTrack;

    // 控制台
    private FrameLayout deckOverlay;
    private LinearLayout deckSheet;
    private ScrollView deckScroll;
    private LinearLayout deckBox;
    private int deckMode = 0;
    private boolean resetDeckScroll = false;
    private View deckDlFill;
    private TextView deckDlMeta;

    // 光环
    private FrameLayout haloOverlay;
    private File haloFile;
    private final List<HaloTarget> haloTargets = new ArrayList<>();
    private TextView haloHeroSub;

    // 格式转换浮层
    private FrameLayout formatOverlay;

    // 下载状态
    private long dlFinishedAt = 0;
    private int dlLastStatus = -1;
    private String dlLastUrl = "";

    private final BroadcastReceiver uiReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            updateRibbon();
            if (deckOverlay != null && deckOverlay.getVisibility() == View.VISIBLE) refreshDeck();
        }
    };

    private static final class Entry {
        File file;
        String title;
        String sub;
        boolean volumeRoot;
        int volIdx;
    }

    private final class HaloTarget {
        View box;
        TextView orb;
        TextView label;
        TextView sub;
        String action;
        boolean hero;
    }

    private int dp(float v) {
        return Glass.dp(this, v);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    // ================= 生命周期 =================

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = Prefs.get(this);
        DeviceReg.get(this);
        volumes.clear();
        volumes.addAll(Storage.volumes(this));
        volumeIndex = 0;
        for (int i = 0; i < volumes.size(); i++) {
            if ("手机存储".equals(volumes.get(i).label)) {
                volumeIndex = i;
                break;
            }
        }
        if (!volumes.isEmpty()) currentDir = volumes.get(volumeIndex).root;
        try {
            Window w = getWindow();
            w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            w.setStatusBarColor(0xFFF0F6FF);
            w.setNavigationBarColor(0xFFF4F7FC);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            int flags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= 26) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            w.getDecorView().setSystemUiVisibility(flags);
        } catch (Exception ignored) {
        }
        setContentView(buildRoot());
        FlowDownloads.setListener(this::onDownload);
        startForegroundService(new Intent(this, HubService.class).setAction(HubService.ACTION_START));
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 9);
        }
        if (scopeAll || currentDir == null) loadAllVolumes();
        else loadDirectory(currentDir);
        updateRibbon();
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
        refreshAll();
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
        if (prefs.overlayEnabled() && !Settings.canDrawOverlays(this)) prefs.setOverlayEnabled(false);
        if (prefs.overlayEnabled() && HubService.shared != null) HubService.shared.applyOverlay();
        refreshAll();
    }

    @Override
    protected void onDestroy() {
        FlowDownloads.setListener(null);
        main.removeCallbacksAndMessages(null);
        bg.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (formatOverlay != null && formatOverlay.getVisibility() == View.VISIBLE) {
            hideFormatOverlay();
            return;
        }
        if (deckOverlay != null && deckOverlay.getVisibility() == View.VISIBLE) {
            if (deckMode == 1) {
                deckMode = 0;
                resetDeckScroll = true;
                refreshDeck();
            } else {
                hideDeck();
            }
            return;
        }
        if (searchInput != null && searchInput.length() > 0) {
            restoringText = true;
            searchInput.setText("");
            restoringText = false;
            linkCard.setVisibility(View.GONE);
            searching = false;
            queryGen.incrementAndGet();
            reloadCurrent();
            return;
        }
        if (scopeAll && currentDir == null) {
            if (!volumes.isEmpty()) {
                scopeAll = false;
                volumeIndex = 0;
                currentDir = volumes.get(0).root;
                updateDeviceLabel();
                loadDirectory(currentDir);
            }
            return;
        }
        if (currentDir != null && !isAtRoot(currentDir)) {
            File p = currentDir.getParentFile();
            if (p != null) {
                navigateToDir(p);
                return;
            }
        }
        super.onBackPressed();
    }

    private boolean isAtRoot(File dir) {
        if (dir == null) return true;
        for (Storage.Volume v : volumes) {
            if (dir.getAbsolutePath().equals(v.root.getAbsolutePath())) return true;
        }
        return false;
    }

    // ================= 根布局 =================

    private View buildRoot() {
        root = new FrameLayout(this);
        root.setBackground(Glass.wallpaper(this));

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(18), dp(8), dp(18), 0);
        page.setClipChildren(false);

        page.addView(buildCommandBar(), Glass.matchWrap());

        permBanner = buildPermBanner();
        LinearLayout.LayoutParams plp = Glass.matchWrap();
        plp.topMargin = dp(10);
        page.addView(permBanner, plp);

        linkCard = buildLinkCard();
        LinearLayout.LayoutParams llp = Glass.matchWrap();
        llp.topMargin = dp(12);
        page.addView(linkCard, llp);

        headingRow = buildHeading();
        LinearLayout.LayoutParams hlp = Glass.matchWrap();
        hlp.topMargin = dp(16);
        hlp.leftMargin = dp(2);
        hlp.rightMargin = dp(2);
        page.addView(headingRow, hlp);

        FrameLayout listWrap = new FrameLayout(this);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        wlp.topMargin = dp(10);
        page.addView(listWrap, wlp);

        fileList = new ListView(this);
        fileList.setDivider(new InsetDrawable(new ColorDrawable(0x140E1116), dp(62), 0, 0, 0));
        fileList.setDividerHeight(Math.max(1, dp(0.5f)));
        fileList.setClipToPadding(false);
        fileList.setPadding(0, dp(6), 0, dp(98));
        fileList.setSelector(new ColorDrawable(0x00000000));
        fileList.setVerticalScrollBarEnabled(false);
        fileList.setBackground(Glass.panel(this, 26));
        fileList.setClipToOutline(true);
        fileList.setElevation(dp(2));
        fileAdapter = new FileAdapter();
        fileList.setAdapter(fileAdapter);
        fileList.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < entries.size()) openEntry(entries.get(position));
        });
        listWrap.addView(fileList, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        emptyView = Glass.tv(this, "正在读取…", 14, Glass.SUB, false);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setLineSpacing(dp(4), 1f);
        emptyView.setPadding(dp(24), dp(20), dp(24), dp(110));
        emptyView.setVisibility(View.GONE);
        listWrap.addView(emptyView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(page, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(buildRibbon(), ribbonLp());
        root.addView(buildDeckOverlay(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(buildHaloOverlay(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        formatOverlay = new FrameLayout(this);
        formatOverlay.setVisibility(View.GONE);
        root.addView(formatOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return root;
    }

    private LinearLayout buildCommandBar() {
        LinearLayout bar = Glass.row(this);
        bar.setBackground(Glass.chrome(this, 28));
        bar.setPadding(dp(6), dp(5), dp(5), dp(5));
        bar.setElevation(dp(7));

        LinearLayout dev = Glass.row(this);
        dev.setBackground(Glass.pressable(Glass.pill(this, 20)));
        dev.setPadding(dp(9), dp(7), dp(8), dp(7));
        View dot = new View(this);
        dot.setBackground(Glass.circle(this, Glass.CYAN));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(7), dp(7));
        dlp.rightMargin = dp(6);
        dev.addView(dot, dlp);
        deviceBtn = Glass.tv(this, "手机存储", 12.5f, Glass.TEXT, true);
        deviceBtn.setSingleLine(true);
        dev.addView(deviceBtn);
        dev.addView(Glass.tv(this, " ▾", 10, Glass.SUB, false));
        dev.setOnClickListener(v -> showDevicePicker());
        bar.addView(dev);

        searchInput = new EditText(this);
        searchInput.setBackground(null);
        searchInput.setHint("搜索，或粘贴链接…");
        searchInput.setHintTextColor(Glass.FAINT);
        searchInput.setTextColor(Glass.TEXT);
        searchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        searchInput.setSingleLine(true);
        searchInput.setInputType(InputType.TYPE_CLASS_TEXT);
        searchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchInput.setPadding(dp(8), dp(8), dp(5), dp(8));
        searchInput.setSelectAllOnFocus(false);
        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            hideKeyboard();
            String q = searchInput.getText().toString().trim();
            if (q.isEmpty()) {
                toast("输入关键词，或粘贴下载链接");
            } else if (isUrl(q)) {
                showLinkCard(q);
            } else {
                doSearchNow(q);
            }
            return true;
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        slp.leftMargin = dp(5);
        bar.addView(searchInput, slp);

        TextView go = Glass.tv(this, "搜", 12.5f, Color.WHITE, true);
        go.setGravity(Gravity.CENTER);
        go.setBackground(Glass.pressableAccent(this, 19));
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(dp(38), dp(38));
        bar.addView(go, glp);
        go.setOnClickListener(v -> {
            hideKeyboard();
            String q = searchInput.getText().toString().trim();
            if (q.isEmpty()) {
                toast("输入关键词，或粘贴下载链接");
            } else if (isUrl(q)) {
                showLinkCard(q);
            } else {
                doSearchNow(q);
            }
        });

        searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (restoringText) return;
                String q = s.toString().trim();
                if (searchDebounce != null) main.removeCallbacks(searchDebounce);
                if (isUrl(q)) {
                    showLinkCard(q);
                    return;
                }
                if (linkCard != null) linkCard.setVisibility(View.GONE);
                if (headingRow != null) headingRow.setVisibility(View.VISIBLE);
                if (q.isEmpty()) {
                    searching = false;
                    queryGen.incrementAndGet();
                    reloadCurrent();
                    return;
                }
                searchDebounce = () -> doSearchNow(q);
                main.postDelayed(searchDebounce, 200);
            }
        });
        return bar;
    }

    private View buildPermBanner() {
        LinearLayout card = Glass.row(this);
        card.setBackground(Glass.panel(this, 20));
        card.setPadding(dp(13), dp(10), dp(10), dp(10));
        card.setElevation(dp(2));
        TextView t = Glass.tv(this, "允许访问手机文件，才能浏览、拖拽与转格式", 12, Glass.TEXT, false);
        t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(t);
        TextView btn = pillButton("授权", true, Glass.BLUE);
        btn.setOnClickListener(v -> requestStoragePermission());
        card.addView(btn);
        card.setVisibility(Storage.hasPermission(this) ? View.GONE : View.VISIBLE);
        return card;
    }

    private LinearLayout buildLinkCard() {
        LinearLayout card = Glass.row(this);
        card.setBackground(Glass.panel(this, 22));
        card.setPadding(dp(13), dp(12), dp(12), dp(12));
        card.setElevation(dp(3));
        card.setVisibility(View.GONE);

        TextView badge = Glass.tv(this, "链", 17, Color.WHITE, true);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(Glass.accent(this, 13));
        card.addView(badge, new LinearLayout.LayoutParams(dp(42), dp(42)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = dp(12);
        clp.rightMargin = dp(8);
        linkTitle = Glass.tv(this, "下载链接", 13.5f, Glass.TEXT, true);
        linkTitle.setSingleLine(true);
        linkTitle.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        linkSub = Glass.tv(this, "", 10.5f, Glass.SUB, false);
        linkSub.setSingleLine(true);
        linkSub.setEllipsize(TextUtils.TruncateAt.END);
        linkSub.setPadding(0, dp(3), 0, 0);
        col.addView(linkTitle);
        col.addView(linkSub);
        card.addView(col, clp);

        TextView dl = pillButton("下载", true, Glass.BLUE);
        dl.setOnClickListener(v -> startLinkDownload());
        card.addView(dl);
        return card;
    }

    private LinearLayout buildHeading() {
        LinearLayout row = Glass.row(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        headingTitle = Glass.tv(this, "手机存储", 27, Glass.TEXT, true);
        headingTitle.setSingleLine(true);
        headingTitle.setEllipsize(TextUtils.TruncateAt.END);
        headingPath = Glass.tv(this, "", 11.5f, Glass.SUB, false);
        headingPath.setSingleLine(true);
        headingPath.setEllipsize(TextUtils.TruncateAt.START);
        headingPath.setPadding(0, dp(3), 0, 0);
        col.addView(headingTitle);
        col.addView(headingPath);
        row.addView(col, Glass.weight(1f));

        upBtn = Glass.tv(this, "↑", 17, Glass.TEXT, true);
        upBtn.setGravity(Gravity.CENTER);
        upBtn.setBackground(Glass.pressable(Glass.pill(this, 19)));
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(dp(36), dp(36));
        ulp.rightMargin = dp(8);
        row.addView(upBtn, ulp);
        upBtn.setOnClickListener(v -> goUp());

        headingCount = Glass.tv(this, "0 项", 11.5f, Glass.SUB, true);
        headingCount.setGravity(Gravity.CENTER);
        headingCount.setBackground(Glass.pill(this, 15));
        headingCount.setPadding(dp(10), dp(5), dp(10), dp(5));
        row.addView(headingCount);
        return row;
    }

    // ================= 文件浏览 =================

    private boolean isUrl(String q) {
        if (q == null) return false;
        String s = q.trim().toLowerCase(Locale.ROOT);
        return s.startsWith("http://") || s.startsWith("https://");
    }

    private void showLinkCard(String url) {
        if (linkCard == null) return;
        linkCard.setVisibility(View.VISIBLE);
        if (headingRow != null) headingRow.setVisibility(View.GONE);
        String name = url;
        try {
            int q = name.indexOf('?');
            if (q >= 0) name = name.substring(0, q);
            int slash = name.lastIndexOf('/');
            if (slash >= 0 && slash + 1 < name.length()) name = name.substring(slash + 1);
            name = Uri.decode(name);
        } catch (Exception ignored) {
        }
        if (name == null || name.trim().isEmpty()) name = "下载文件";
        String host = "";
        try {
            host = Uri.parse(url).getHost();
        } catch (Exception ignored) {
        }
        linkTitle.setText(name);
        linkSub.setText((host == null || host.isEmpty() ? "网络文件" : host)
                + " · 4 线程加速 · 存到 Download/终下载");
    }

    private void startLinkDownload() {
        String url = searchInput == null ? "" : searchInput.getText().toString().trim();
        if (!isUrl(url)) return;
        boolean ok = FlowDownloads.start(this, url, this::onDownload);
        if (!ok) {
            toast("已有一个下载在跑，先等它结束或到控制台取消");
            return;
        }
        hideKeyboard();
        searchInput.clearFocus();
        restoringText = true;
        searchInput.setText("");
        restoringText = false;
        linkCard.setVisibility(View.GONE);
        headingRow.setVisibility(View.VISIBLE);
        searching = false;
        queryGen.incrementAndGet();
        toast("开始下载 · 4 线程加速");
        reloadCurrent();
    }

    private void onDownload(FlowDownloads.State s) {
        if (s == null) return;
        boolean terminal = !s.running();
        if (terminal) {
            dlFinishedAt = System.currentTimeMillis();
            if (dlLastStatus != s.status || !dlLastUrl.equals(s.url)) {
                dlLastStatus = s.status;
                dlLastUrl = s.url;
                if (s.status == FlowDownloads.DONE) {
                    toast("下载完成：" + s.name);
                    String cur = currentDir == null ? "" : currentDir.getAbsolutePath();
                    if (cur.contains("终下载")) reloadCurrent();
                } else if (s.status == FlowDownloads.FAILED) {
                    toast("下载失败：" + (s.error == null ? "未知错误" : s.error));
                } else {
                    toast("下载已取消");
                }
            }
            main.postDelayed(this::updateRibbon, 6600);
        } else {
            dlLastStatus = FlowDownloads.RUNNING;
        }
        updateRibbon();
        if (deckOverlay != null && deckOverlay.getVisibility() == View.VISIBLE && deckMode == 0) {
            if (s.running() && deckDlFill != null) {
                updateDeckDownloadLive(s);
            } else {
                refreshDeck();
            }
        }
    }

    private void loadDirectory(final File dir) {
        if (dir == null) return;
        searching = false;
        final int gen = queryGen.incrementAndGet();
        currentDir = dir;
        entries.clear();
        if (fileAdapter != null) fileAdapter.notifyDataSetChanged();
        updateHeading();
        updateEmpty();
        bg.execute(() -> {
            final List<File> files = Storage.list(dir);
            final List<Entry> out = new ArrayList<>();
            for (File f : files) {
                Entry e = new Entry();
                e.file = f;
                e.title = f.getName();
                out.add(e);
            }
            main.post(() -> {
                if (isFinishing() || gen != queryGen.get()) return;
                entries.clear();
                entries.addAll(out);
                if (fileAdapter != null) fileAdapter.notifyDataSetChanged();
                if (fileList != null) fileList.setSelection(0);
                updateHeading();
                updateEmpty();
            });
        });
    }

    private void loadAllVolumes() {
        searching = false;
        queryGen.incrementAndGet();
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
        if (fileAdapter != null) fileAdapter.notifyDataSetChanged();
        updateHeading();
        updateEmpty();
    }

    private void reloadCurrent() {
        String q = searchInput == null ? "" : searchInput.getText().toString().trim();
        if (isUrl(q)) return;
        if (!q.isEmpty()) {
            doSearchNow(q);
        } else if (scopeAll) {
            if (currentDir != null) loadDirectory(currentDir);
            else loadAllVolumes();
        } else if (currentDir != null) {
            loadDirectory(currentDir);
        }
    }

    private void doSearchNow(final String q) {
        if (q == null || q.trim().isEmpty()) return;
        searching = true;
        linkCard.setVisibility(View.GONE);
        headingRow.setVisibility(View.VISIBLE);
        final int gen = queryGen.incrementAndGet();
        final List<Storage.Volume> scope = new ArrayList<>();
        if (scopeAll || volumeIndex < 0 || volumeIndex >= volumes.size()) scope.addAll(volumes);
        else scope.add(volumes.get(volumeIndex));
        updateHeading();
        updateEmpty();
        bg.execute(() -> {
            final List<File> res = Storage.search(scope, q, 500);
            final List<Entry> out = new ArrayList<>();
            List<String> labels = new ArrayList<>();
            for (Storage.Volume v : volumes) labels.add(v.label);
            for (File f : res) {
                Entry e = new Entry();
                e.file = f;
                e.title = f.getName();
                String parent = Storage.parentLabel(f, volumes);
                if (f.isDirectory()) e.sub = "文件夹 · " + parent;
                else e.sub = HubFiles.fmtSize(f.length()) + " · " + parent;
                out.add(e);
            }
            main.post(() -> {
                if (isFinishing() || gen != queryGen.get()) return;
                entries.clear();
                entries.addAll(out);
                if (fileAdapter != null) fileAdapter.notifyDataSetChanged();
                updateHeading();
                updateEmpty();
            });
        });
    }

    private void updateDeviceLabel() {
        if (deviceBtn == null) return;
        if (scopeAll) {
            deviceBtn.setText("全部");
        } else if (volumeIndex >= 0 && volumeIndex < volumes.size()) {
            String l = volumes.get(volumeIndex).label;
            if (l.length() > 5) l = l.substring(0, 5) + "…";
            deviceBtn.setText(l);
        }
    }

    private void updateHeading() {
        if (headingTitle == null) return;
        String q = searchInput == null ? "" : searchInput.getText().toString().trim();
        if (isUrl(q)) {
            headingRow.setVisibility(View.GONE);
            return;
        }
        headingRow.setVisibility(View.VISIBLE);
        String volLabel = (volumeIndex >= 0 && volumeIndex < volumes.size())
                ? volumes.get(volumeIndex).label : "存储";
        if (searching && !q.isEmpty()) {
            headingTitle.setText("搜索");
            headingPath.setText("「" + q + "」· " + (scopeAll ? "全部设备" : volLabel));
            headingCount.setText(entries.size() + " 项");
            upBtn.setVisibility(View.GONE);
        } else if (scopeAll && currentDir == null) {
            headingTitle.setText("全部设备");
            headingPath.setText("所有存储空间");
            headingCount.setText(volumes.size() + " 个");
            upBtn.setVisibility(View.GONE);
        } else if (currentDir != null) {
            String label = currentDir.getName();
            if (label.isEmpty()) label = volLabel;
            headingTitle.setText(label);
            headingPath.setText(Storage.humanPath(currentDir));
            headingCount.setText(entries.size() + " 项");
            upBtn.setVisibility(isAtRoot(currentDir) ? View.GONE : View.VISIBLE);
        }
    }

    private void updateEmpty() {
        if (emptyView == null) return;
        boolean empty = entries.isEmpty();
        emptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
        if (!empty) return;
        if (!Storage.hasPermission(this)) {
            emptyView.setText("还没有文件访问权限\n点上方「授权」后即可浏览、拖拽与转格式");
        } else if (searching) {
            String q = searchInput == null ? "" : searchInput.getText().toString().trim();
            emptyView.setText("没有找到「" + q + "」\n试试更短的关键词，或换「全部」设备");
        } else if (scopeAll && currentDir == null) {
            emptyView.setText("没有可用的存储设备");
        } else {
            emptyView.setText("这里还是空的\n长按文件可以拖进光环，或把下载链接粘贴到顶部");
        }
    }

    private void refreshAll() {
        updateDeviceLabel();
        if (permBanner != null) {
            permBanner.setVisibility(Storage.hasPermission(this) ? View.GONE : View.VISIBLE);
        }
        updateHeading();
        updateRibbon();
        if (deckOverlay != null && deckOverlay.getVisibility() == View.VISIBLE) refreshDeck();
    }

    private void showDevicePicker() {
        final List<String> labels = new ArrayList<>();
        labels.add("全部设备（搜索所有存储）");
        for (Storage.Volume v : volumes) labels.add(v.label + "  ·  " + Storage.humanPath(v.root));
        final boolean hasPc = prefs.hasPeer();
        if (hasPc) labels.add("电脑文件 · " + prefs.peerName());
        new AlertDialog.Builder(this)
                .setTitle("选择设备")
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    if (which == 0) {
                        scopeAll = true;
                        updateDeviceLabel();
                        String q = searchInput.getText().toString().trim();
                        if (!q.isEmpty() && !isUrl(q)) {
                            doSearchNow(q);
                        } else if (isUrl(q)) {
                            showLinkCard(q);
                        } else {
                            currentDir = null;
                            loadAllVolumes();
                        }
                    } else if (which <= volumes.size()) {
                        scopeAll = false;
                        volumeIndex = which - 1;
                        currentDir = volumes.get(volumeIndex).root;
                        updateDeviceLabel();
                        String q = searchInput.getText().toString().trim();
                        if (!q.isEmpty() && !isUrl(q)) {
                            doSearchNow(q);
                        } else if (isUrl(q)) {
                            showLinkCard(q);
                        } else {
                            loadDirectory(currentDir);
                        }
                    } else if (hasPc) {
                        if (HubService.shared == null || !HubService.shared.isOnline()) {
                            toast("电脑还没连上，请到流转控制台连接电脑");
                        } else {
                            startActivity(new Intent(MainActivity.this, RemoteActivity.class));
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void openEntry(Entry e) {
        File f = e.file;
        if (e.volumeRoot) {
            scopeAll = false;
            volumeIndex = e.volIdx;
            currentDir = volumes.get(e.volIdx).root;
            updateDeviceLabel();
            loadDirectory(currentDir);
            return;
        }
        if (f.isDirectory()) {
            navigateToDir(f);
            return;
        }
        Storage.open(this, f);
    }

    private void navigateToDir(File dir) {
        if (dir == null) return;
        if (searchInput != null && searchInput.length() > 0) {
            restoringText = true;
            searchInput.setText("");
            restoringText = false;
            if (linkCard != null) linkCard.setVisibility(View.GONE);
            if (headingRow != null) headingRow.setVisibility(View.VISIBLE);
            searching = false;
        }
        currentDir = dir;
        for (int i = 0; i < volumes.size(); i++) {
            String root = volumes.get(i).root.getAbsolutePath();
            if (dir.getAbsolutePath().equals(root) || dir.getAbsolutePath().startsWith(root + File.separator)) {
                volumeIndex = i;
                break;
            }
        }
        scopeAll = false;
        updateDeviceLabel();
        loadDirectory(dir);
    }

    private void goUp() {
        if (currentDir == null) return;
        if (isAtRoot(currentDir)) return;
        File p = currentDir.getParentFile();
        if (p != null) navigateToDir(p);
    }

    // ================= 文件行 =================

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
                row.setBackground(Glass.rowRipple());
                row.setPadding(dp(8), dp(10), dp(6), dp(10));
                TextView badge = Glass.tv(MainActivity.this, "", 19, Color.WHITE, false);
                badge.setGravity(Gravity.CENTER);
                row.addView(badge, new LinearLayout.LayoutParams(dp(42), dp(42)));
                LinearLayout col = new LinearLayout(MainActivity.this);
                col.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                clp.leftMargin = dp(12);
                TextView name = Glass.tv(MainActivity.this, "", 15, Glass.TEXT, true);
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                TextView meta = Glass.tv(MainActivity.this, "", 11.5f, Glass.SUB, false);
                meta.setSingleLine(true);
                meta.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                meta.setPadding(0, dp(2), 0, 0);
                col.addView(name);
                col.addView(meta);
                row.addView(col, clp);
                TextView trail = Glass.tv(MainActivity.this, "", 18, Glass.SUB, false);
                trail.setGravity(Gravity.CENTER);
                trail.setFocusable(false);
                row.addView(trail, new LinearLayout.LayoutParams(dp(34), dp(34)));
            }
            final Entry e = entries.get(position);
            final File f = e.file;
            int k = Storage.kind(f);
            int[] cs = Storage.colors(k);
            TextView badge = (TextView) row.getChildAt(0);
            badge.setText(Storage.glyph(k));
            badge.setBackground(Glass.badge(MainActivity.this, cs[0], cs[1]));
            LinearLayout col = (LinearLayout) row.getChildAt(1);
            TextView name = (TextView) col.getChildAt(0);
            TextView meta = (TextView) col.getChildAt(1);
            TextView trail = (TextView) row.getChildAt(2);
            name.setText(e.title);
            if (e.volumeRoot) {
                meta.setText(e.sub);
                trail.setText("›");
                trail.setTextColor(Glass.FAINT);
                trail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21);
                trail.setBackground(null);
                trail.setClickable(false);
                trail.setOnClickListener(null);
            } else if (e.sub != null) {
                meta.setText(e.sub);
                if (f.isDirectory()) {
                    trail.setText("›");
                    trail.setTextColor(Glass.FAINT);
                    trail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21);
                    trail.setBackground(null);
                    trail.setClickable(false);
                    trail.setOnClickListener(null);
                } else {
                    trail.setText("⋯");
                    trail.setTextColor(Glass.SUB);
                    trail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
                    trail.setBackground(Glass.pressable(Glass.pill(MainActivity.this, 18)));
                    trail.setClickable(true);
                    trail.setOnClickListener(v -> showFileMenu(f));
                }
            } else if (f.isDirectory()) {
                int n = 0;
                try {
                    String[] arr = f.list();
                    n = arr == null ? 0 : arr.length;
                } catch (Exception ignored) {
                }
                meta.setText(n + " 项 · " + Storage.fmtTime(f.lastModified()));
                trail.setText("›");
                trail.setTextColor(Glass.FAINT);
                trail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21);
                trail.setBackground(null);
                trail.setClickable(false);
                trail.setOnClickListener(null);
            } else {
                meta.setText(HubFiles.fmtSize(f.length()) + " · " + Storage.fmtTime(f.lastModified()));
                trail.setText("⋯");
                trail.setTextColor(Glass.SUB);
                trail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
                trail.setBackground(Glass.pressable(Glass.pill(MainActivity.this, 18)));
                trail.setClickable(true);
                trail.setOnClickListener(v -> showFileMenu(f));
            }
            row.setOnLongClickListener(v -> {
                if (e.volumeRoot) return true;
                if (f.isDirectory()) {
                    showFileMenu(f);
                    return true;
                }
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                showHaloFor(f);
                ClipData cd = ClipData.newUri(getContentResolver(), f.getName(), Storage.localUri(f));
                boolean started = v.startDragAndDrop(cd, new View.DragShadowBuilder(v), null, 0);
                if (!started) {
                    hideHalo();
                    toast("拖拽启动失败，用右侧 ⋯ 菜单操作");
                }
                return true;
            });
            return row;
        }
    }

    // ================= 光环拖拽 =================

    private FrameLayout buildHaloOverlay() {
        haloOverlay = new FrameLayout(this);
        haloOverlay.setBackground(Glass.scrim(this));
        haloOverlay.setVisibility(View.INVISIBLE);
        int screenW = getResources().getDisplayMetrics().widthPixels;

        addHaloTarget(screenW, "format", "转", "转格式", null, false, 58, -116, 328, 88);
        addHaloTarget(screenW, "share", "享", "分享", null, false, 58, 0, 352, 76);
        addHaloTarget(screenW, "delete", "删", "删除", null, false, 58, 116, 328, 80);
        addHaloTarget(screenW, "stage", "存", "暂存", null, false, 70, -100, 236, 84);
        addHaloTarget(screenW, "move", "移", "移动", null, false, 70, 100, 236, 84);
        HaloTarget hero = addHaloTarget(screenW, "pc", "传", "电脑", "松手即传", true, 96, 0, 96, 160);
        haloHeroSub = hero.sub;

        TextView hint = Glass.tv(this, "拖到光点上松手 · 松手即执行", 11.5f, 0xD9FFFFFF, false);
        hint.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        hlp.bottomMargin = dp(24);
        haloOverlay.addView(hint, hlp);
        return haloOverlay;
    }

    private HaloTarget addHaloTarget(int screenW, String action, String glyph, String label,
                                     String subText, boolean hero, int sizeDp,
                                     int centerDx, int bottomMarginDp, int widthDp) {
        final HaloTarget ht = new HaloTarget();
        ht.action = action;
        ht.hero = hero;

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        ht.box = box;

        TextView orb = Glass.tv(this, glyph, hero ? 26 : 18, Color.WHITE, true);
        orb.setGravity(Gravity.CENTER);
        orb.setBackground(hero ? Glass.haloCore(this, false) : Glass.haloOrb(this, false));
        box.addView(orb, new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        ht.orb = orb;

        TextView lab = Glass.tv(this, label, hero ? 12.5f : 11.5f, Color.WHITE, true);
        lab.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.topMargin = dp(5);
        box.addView(lab, llp);
        ht.label = lab;

        if (subText != null) {
            TextView sub = Glass.tv(this, subText, 9.5f, 0xCCFFFFFF, false);
            sub.setGravity(Gravity.CENTER);
            sub.setSingleLine(true);
            box.addView(sub);
            ht.sub = sub;
        }

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                dp(widthDp), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.LEFT);
        lp.leftMargin = screenW / 2 + dp(centerDx) - dp(widthDp) / 2;
        lp.bottomMargin = dp(bottomMarginDp);
        haloOverlay.addView(box, lp);
        haloTargets.add(ht);

        box.setOnDragListener((v, event) -> {
            switch (event.getAction()) {
                case DragEvent.ACTION_DRAG_STARTED:
                    return true;
                case DragEvent.ACTION_DRAG_ENTERED:
                    setHaloActive(ht, true);
                    return true;
                case DragEvent.ACTION_DRAG_EXITED:
                    setHaloActive(ht, false);
                    return true;
                case DragEvent.ACTION_DROP:
                    File f = haloFile;
                    hideHalo();
                    if (f != null) main.postDelayed(() -> doHaloAction(f, ht.action), 70);
                    return true;
                case DragEvent.ACTION_DRAG_ENDED:
                    setHaloActive(ht, false);
                    if (haloOverlay.getVisibility() == View.VISIBLE) hideHalo();
                    return true;
                default:
                    return true;
            }
        });
        return ht;
    }

    private void setHaloActive(HaloTarget ht, boolean active) {
        ht.box.setScaleX(active ? 1.10f : 1f);
        ht.box.setScaleY(active ? 1.10f : 1f);
        ht.orb.setBackground(ht.hero ? Glass.haloCore(this, active) : Glass.haloOrb(this, active));
    }

    private void resetHaloTargets() {
        for (HaloTarget ht : haloTargets) setHaloActive(ht, false);
    }

    private void showHaloFor(File f) {
        haloFile = f;
        if (haloOverlay == null) return;
        boolean online = HubService.shared != null && HubService.shared.isOnline();
        if (haloHeroSub != null) {
            haloHeroSub.setText(online ? "已连接 · 松手即传" : "离线 · 先入中转");
        }
        resetHaloTargets();
        haloOverlay.animate().cancel();
        haloOverlay.setAlpha(0f);
        haloOverlay.setVisibility(View.VISIBLE);
        haloOverlay.animate().alpha(1f).setDuration(120).start();
    }

    private void hideHalo() {
        if (haloOverlay == null) return;
        haloOverlay.animate().cancel();
        haloOverlay.setAlpha(0f);
        haloOverlay.setVisibility(View.INVISIBLE);
        resetHaloTargets();
        haloFile = null;
    }

    private void doHaloAction(final File f, String action) {
        if (f == null) return;
        switch (action) {
            case "pc": {
                HubService svc = HubService.shared;
                if (svc == null) {
                    startForegroundService(new Intent(this, HubService.class).setAction(HubService.ACTION_START));
                    toast("中转站正在启动，请再试一次");
                    return;
                }
                boolean online = svc.isOnline();
                svc.stageLocalAsync(f, true);
                toast(online ? "正在传电脑 · " + f.getName() : "已放入中转站，连上电脑自动发");
                break;
            }
            case "stage": {
                HubService svc = HubService.shared;
                if (svc == null) {
                    startForegroundService(new Intent(this, HubService.class).setAction(HubService.ACTION_START));
                    toast("中转站正在启动，请再试一次");
                    return;
                }
                svc.stageLocalAsync(f, false);
                toast("已暂存，稍后在流转控制台发送");
                break;
            }
            case "move":
                pickFolder(f, true);
                break;
            case "format":
                showFormatOverlay(f);
                break;
            case "share":
                Storage.share(this, f);
                break;
            case "delete":
                confirmDelete(f);
                break;
            default:
                break;
        }
    }

    // ================= 格式转换 =================

    private void showFormatOverlay(final File f) {
        final List<FlowConvert.Format> opts = FlowConvert.options(f);
        if (opts.isEmpty()) {
            toast("这类文件暂不支持转格式（支持图片和文本）");
            return;
        }
        formatOverlay.animate().cancel();
        formatOverlay.removeAllViews();
        View scrim = new View(this);
        scrim.setBackgroundColor(0x99081020);
        scrim.setOnClickListener(v -> hideFormatOverlay());
        formatOverlay.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(Glass.chrome(this, 28));
        sheet.setPadding(dp(18), dp(16), dp(18), dp(18));
        sheet.setElevation(dp(16));
        sheet.setClickable(true);

        LinearLayout head = Glass.row(this);
        head.addView(Glass.tv(this, "转格式", 20, Glass.TEXT, true), Glass.weight(1f));
        TextView cancel = pillButton("取消", false, Glass.SUB);
        cancel.setOnClickListener(v -> hideFormatOverlay());
        head.addView(cancel);
        sheet.addView(head, Glass.matchWrap());

        TextView sub = Glass.tv(this, f.getName() + " · 原文件不动，结果存同目录", 11.5f, Glass.SUB, false);
        sub.setPadding(0, dp(5), 0, 0);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        sheet.addView(sub, Glass.matchWrap());

        LinearLayout options = Glass.row(this);
        LinearLayout.LayoutParams olp = Glass.matchWrap();
        olp.topMargin = dp(14);
        sheet.addView(options, olp);
        for (int i = 0; i < opts.size(); i++) {
            final FlowConvert.Format fmt = opts.get(i);
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(Glass.pressable(Glass.panel(this, 20)));
            card.setPadding(dp(12), dp(13), dp(12), dp(13));
            card.setGravity(Gravity.CENTER);
            TextView label = Glass.tv(this, fmt.label, 16, Glass.TEXT, true);
            label.setGravity(Gravity.CENTER);
            TextView desc = Glass.tv(this, fmt.sub, 10.5f, Glass.SUB, false);
            desc.setGravity(Gravity.CENTER);
            desc.setPadding(0, dp(4), 0, 0);
            card.addView(label);
            card.addView(desc);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) clp.leftMargin = dp(8);
            card.setOnClickListener(v -> {
                hideFormatOverlay();
                convertAsync(f, fmt);
            });
            options.addView(card, clp);
        }

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM);
        lp.leftMargin = dp(10);
        lp.rightMargin = dp(10);
        lp.bottomMargin = dp(10);
        formatOverlay.addView(sheet, lp);
        formatOverlay.setVisibility(View.VISIBLE);
        formatOverlay.setAlpha(0f);
        formatOverlay.animate().alpha(1f).setDuration(160).start();
        sheet.setTranslationY(dp(40));
        sheet.animate().translationY(0).setDuration(220).start();
    }

    private void hideFormatOverlay() {
        if (formatOverlay == null || formatOverlay.getVisibility() != View.VISIBLE) return;
        formatOverlay.animate().cancel();
        formatOverlay.animate().alpha(0f).setDuration(120).withEndAction(() -> {
            if (formatOverlay != null) formatOverlay.setVisibility(View.GONE);
        }).start();
    }

    private void convertAsync(final File f, final FlowConvert.Format fmt) {
        toast("正在转成 " + fmt.label + "…");
        bg.execute(() -> {
            try {
                final File out = FlowConvert.convert(f, fmt);
                main.post(() -> {
                    if (isFinishing()) return;
                    toast("已生成：" + out.getName());
                    reloadCurrent();
                });
            } catch (Exception e) {
                final String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                main.post(() -> toast("转换失败：" + msg));
            }
        });
    }

    // ================= 文件菜单 / 操作 =================

    private void showFileMenu(final File f) {
        final boolean dir = f.isDirectory();
        String meta;
        if (dir) meta = "文件夹 · " + Storage.fmtTime(f.lastModified());
        else meta = HubFiles.fmtSize(f.length()) + " · " + Storage.fmtTime(f.lastModified());

        final Dialog dialog = new Dialog(this, android.R.style.Theme_Translucent_NoTitleBar);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(10), dp(10), dp(10), dp(16));
        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(Glass.chrome(this, 26));
        sheet.setElevation(dp(16));
        sheet.setPadding(dp(10), dp(12), dp(10), dp(10));

        LinearLayout head = Glass.row(this);
        LinearLayout hc = new LinearLayout(this);
        hc.setOrientation(LinearLayout.VERTICAL);
        TextView hn = Glass.tv(this, f.getName(), 15, Glass.TEXT, true);
        hn.setSingleLine(true);
        hn.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        TextView hm = Glass.tv(this, meta, 11, Glass.SUB, false);
        hm.setPadding(0, dp(2), 0, 0);
        hc.addView(hn);
        hc.addView(hm);
        LinearLayout.LayoutParams hcLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hcLp.leftMargin = dp(10);
        head.addView(hc, hcLp);
        sheet.addView(head, Glass.matchWrap());

        if (!dir) {
            addMenuRow(sheet, dialog, "传", "传到电脑", "没连接就先放进中转站", Glass.CYAN, () -> doHaloAction(f, "pc"));
            addMenuRow(sheet, dialog, "存", "只暂存到中转站", "不自动发送，稍后手动发", Glass.VIOLET, () -> doHaloAction(f, "stage"));
            if (!FlowConvert.options(f).isEmpty()) {
                addMenuRow(sheet, dialog, "转", "转格式", FlowConvert.summary(f), Glass.ORANGE, () -> showFormatOverlay(f));
            }
            addMenuRow(sheet, dialog, "享", "分享", "用其他应用打开或发送", Glass.GREEN, () -> Storage.share(this, f));
        }
        addMenuRow(sheet, dialog, "移", "移动到…", dir ? "选择目标文件夹" : "移到另一个文件夹", Glass.BLUE, () -> pickFolder(f, true));
        addMenuRow(sheet, dialog, "复", "复制到…", "生成一份副本", Glass.TEAL, () -> pickFolder(f, false));
        addMenuRow(sheet, dialog, "名", "重命名", "改个更好找的名字", Glass.INDIGO, () -> renameDialog(f));
        addMenuRow(sheet, dialog, "删", "删除", dir ? "连同里面的内容一起删" : "删掉这个文件", Glass.RED, () -> confirmDelete(f));

        TextView cancel = pillButton("取消", false, Glass.SUB);
        LinearLayout.LayoutParams clp = Glass.matchWrap();
        clp.topMargin = dp(8);
        cancel.setOnClickListener(v -> dialog.dismiss());
        sheet.addView(cancel, clp);
        wrap.addView(sheet, Glass.matchWrap());
        dialog.setContentView(wrap);
        dialog.show();
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.BOTTOM);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.dimAmount = 0.35f;
            w.setAttributes(lp);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
    }

    private void addMenuRow(LinearLayout sheet, final Dialog dialog, String glyph, String label,
                            String sub, int color, final Runnable action) {
        LinearLayout row = Glass.row(this);
        row.setBackground(Glass.rowRipple());
        row.setPadding(dp(8), dp(9), dp(8), dp(9));
        TextView badge = Glass.tv(this, glyph, 14, Color.WHITE, true);
        badge.setGravity(Gravity.CENTER);
        int c2 = color;
        try {
            int r = (Color.red(color) * 3 / 4) & 0xFF;
            int g = (Color.green(color) * 3 / 4) & 0xFF;
            int b = (Color.blue(color) * 3 / 4) & 0xFF;
            c2 = Color.rgb(r, g, b);
        } catch (Exception ignored) {
        }
        badge.setBackground(Glass.badge(this, color, c2));
        row.addView(badge, new LinearLayout.LayoutParams(dp(34), dp(34)));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t = Glass.tv(this, label, 14, label.equals("删除") ? Glass.RED : Glass.TEXT, true);
        TextView s = Glass.tv(this, sub, 10.5f, Glass.SUB, false);
        s.setPadding(0, dp(1), 0, 0);
        col.addView(t);
        col.addView(s);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = dp(10);
        row.addView(col, clp);
        row.setOnClickListener(v -> {
            dialog.dismiss();
            main.postDelayed(action, 80);
        });
        sheet.addView(row, Glass.matchWrap());
    }

    private void pickFolder(final File f, final boolean move) {
        opFile = f;
        Intent i = new Intent(this, FolderPickerActivity.class);
        File start = currentDir != null ? currentDir : f.getParentFile();
        if (start != null) i.putExtra(FolderPickerActivity.EXTRA_START, start.getAbsolutePath());
        try {
            startActivityForResult(i, move ? REQ_PICKER_MOVE : REQ_PICKER_COPY);
        } catch (Exception e) {
            opFile = null;
            toast("打不开文件夹选择器");
        }
    }

    private void renameDialog(final File f) {
        final EditText input = new EditText(this);
        input.setText(f.getName());
        input.setSelection(input.length());
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        LinearLayout box = Glass.card(this);
        box.setPadding(dp(14), dp(10), dp(14), dp(10));
        box.addView(input);
        new AlertDialog.Builder(this)
                .setTitle("重命名")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    String name = HubFiles.cleanName(input.getText().toString().trim());
                    if (name == null || name.isEmpty()) {
                        toast("名字不能为空");
                        return;
                    }
                    if (name.equals(f.getName())) return;
                    if (name.contains("/") || name.contains("\\")) {
                        toast("名字里不能有斜杠");
                        return;
                    }
                    File parent = f.getParentFile();
                    if (parent == null) return;
                    File dest = new File(parent, name);
                    if (dest.exists()) {
                        toast("同目录已有同名文件");
                        return;
                    }
                    if (f.renameTo(dest)) {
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
        final String name = f.getName();
        new AlertDialog.Builder(this)
                .setTitle("删除「" + name + "」？")
                .setMessage(f.isDirectory() ? "文件夹里的内容也会一起删除，不可恢复。" : "删除后不可恢复。")
                .setPositiveButton("删除", (d, w) -> bg.execute(() -> {
                    boolean ok = Storage.deleteRecursive(f);
                    main.post(() -> {
                        if (isFinishing()) return;
                        toast(ok ? "已删除 " + name : "删除失败");
                        reloadCurrent();
                    });
                }))
                .setNegativeButton("取消", null)
                .show();
    }

    // ================= 流转条 =================

    private FrameLayout.LayoutParams ribbonLp() {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM);
        lp.leftMargin = dp(14);
        lp.rightMargin = dp(14);
        lp.bottomMargin = dp(16);
        return lp;
    }

    private LinearLayout buildRibbon() {
        ribbon = Glass.row(this);
        ribbon.setBackground(Glass.chrome(this, 27));
        ribbon.setPadding(dp(10), dp(8), dp(8), dp(8));
        ribbon.setElevation(dp(12));
        ribbon.setOnClickListener(v -> showDeck());

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        LinearLayout top = Glass.row(this);
        ribbonDot = Glass.tv(this, "●", 11, Glass.FAINT, false);
        top.addView(ribbonDot);
        ribbonConnTitle = Glass.tv(this, "未连电脑", 12, Glass.TEXT, true);
        ribbonConnTitle.setPadding(dp(3), 0, 0, 0);
        ribbonConnTitle.setSingleLine(true);
        top.addView(ribbonConnTitle);
        left.addView(top, Glass.matchWrap());
        ribbonConnSub = Glass.tv(this, "同 Wi-Fi · 后量子", 8.5f, Glass.SUB, false);
        ribbonConnSub.setSingleLine(true);
        ribbonConnSub.setEllipsize(TextUtils.TruncateAt.END);
        left.addView(ribbonConnSub);
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(dp(82), ViewGroup.LayoutParams.WRAP_CONTENT);
        leftLp.rightMargin = dp(8);
        ribbon.addView(left, leftLp);

        LinearLayout center = new LinearLayout(this);
        center.setOrientation(LinearLayout.VERTICAL);
        ribbonMain = Glass.tv(this, "拖文件，就传", 13, Glass.TEXT, true);
        ribbonMain.setSingleLine(true);
        ribbonMain.setEllipsize(TextUtils.TruncateAt.END);
        ribbonMeta = Glass.tv(this, "点开管理排队与手势", 10, Glass.SUB, false);
        ribbonMeta.setSingleLine(true);
        ribbonMeta.setEllipsize(TextUtils.TruncateAt.END);
        ribbonMeta.setPadding(0, dp(2), 0, 0);
        center.addView(ribbonMain);
        center.addView(ribbonMeta);
        ribbonProgressTrack = new FrameLayout(this);
        ribbonProgressTrack.setBackground(Glass.circle(this, 0x1F0E1116));
        ribbonProgressTrack.setVisibility(View.INVISIBLE);
        ribbonProgress = new View(this);
        ribbonProgress.setBackground(Glass.progressFill(this));
        ribbonProgressTrack.addView(ribbonProgress, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3));
        trLp.topMargin = dp(4);
        center.addView(ribbonProgressTrack, trLp);
        ribbon.addView(center, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ribbonGesture = Glass.tv(this, "✋", 17, Glass.TEXT, false);
        ribbonGesture.setGravity(Gravity.CENTER);
        ribbonGesture.setBackground(Glass.pressable(Glass.pill(this, 20)));
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(dp(40), dp(40));
        glp.leftMargin = dp(8);
        ribbon.addView(ribbonGesture, glp);
        ribbonGesture.setOnClickListener(v -> {
            if (GestureOverlayService.running) {
                stopGestureBg();
            } else {
                startGestureWithPermission();
            }
        });
        return ribbon;
    }

    private void updateRibbon() {
        if (ribbon == null) return;
        HubService svc = HubService.shared;
        boolean online = svc != null && svc.isOnline();
        boolean paired = prefs.hasPeer();
        ribbonDot.setTextColor(online ? Glass.GREEN : (paired ? Glass.ORANGE : Glass.FAINT));
        ribbonConnTitle.setText(online ? "已连电脑" : (paired ? "等待电脑" : "未连电脑"));
        String peer = online && svc != null ? svc.peerName() : prefs.peerName();
        ribbonConnSub.setText(online ? (peer == null || peer.isEmpty() ? "局域网已连接" : peer) : "同 Wi-Fi · 后量子");

        boolean gest = GestureOverlayService.running;
        ribbonGesture.setBackground(Glass.pressable(gest
                ? Glass.accent(this, 20) : Glass.pill(this, 20)));
        ribbonGesture.setTextColor(gest ? Color.WHITE : Glass.TEXT);

        FlowDownloads.State dl = FlowDownloads.current();
        long now = System.currentTimeMillis();
        boolean showDl = dl != null && (dl.running() || now - dlFinishedAt < 6600);
        if (showDl) {
            if (dl.running()) {
                ribbonMain.setText("下载 · " + dl.name);
                int pct = dl.percent();
                String p = pct >= 0 ? pct + "%" : HubFiles.fmtSize(dl.done);
                String sp = HubFiles.fmtSize(dl.speed) + "/s";
                String th = dl.threads > 1 ? " · " + dl.threads + " 线程" : "";
                ribbonMeta.setText(p + " · " + sp + th);
                ribbonProgressTrack.setVisibility(View.VISIBLE);
                float frac = pct >= 0 ? Math.max(0.02f, pct / 100f) : 0.18f;
                ribbonProgress.setPivotX(0f);
                ribbonProgress.setScaleX(frac);
            } else if (dl.status == FlowDownloads.DONE) {
                ribbonMain.setText("下载完成 · " + dl.name);
                ribbonMeta.setText(HubFiles.fmtSize(dl.total) + " · 已存 Download/终下载");
                ribbonProgressTrack.setVisibility(View.VISIBLE);
                ribbonProgress.setPivotX(0f);
                ribbonProgress.setScaleX(1f);
            } else if (dl.status == FlowDownloads.FAILED) {
                ribbonMain.setText("下载失败 · " + dl.name);
                ribbonMeta.setText(dl.error == null ? "点开重试" : dl.error);
                ribbonProgressTrack.setVisibility(View.INVISIBLE);
            } else {
                ribbonMain.setText("下载已取消 · " + dl.name);
                ribbonMeta.setText("点开重新粘贴链接");
                ribbonProgressTrack.setVisibility(View.INVISIBLE);
            }
            return;
        }

        int pending = 0;
        String first = null;
        if (svc != null) {
            List<StageItem> st = svc.stages();
            for (StageItem it : st) {
                if ("待发".equals(it.status) || "失败".equals(it.status)) {
                    pending++;
                    if (first == null) first = it.title();
                }
            }
        }
        ribbonProgressTrack.setVisibility(View.INVISIBLE);
        if (pending > 0) {
            ribbonMain.setText("待流转 · " + first);
            ribbonMeta.setText(pending + " 项等待发送 · 点开控制台");
        } else if (online) {
            ribbonMain.setText("拖文件，就传");
            ribbonMeta.setText("点开管理排队与手势");
        } else {
            ribbonMain.setText("离线也能中转");
            ribbonMeta.setText("长按文件拖到「暂存」");
        }
    }

    // ================= 流转控制台 =================

    private FrameLayout buildDeckOverlay() {
        deckOverlay = new FrameLayout(this);
        deckOverlay.setVisibility(View.GONE);
        View scrim = new View(this);
        scrim.setBackgroundColor(0x73081020);
        scrim.setOnClickListener(v -> hideDeck());
        deckOverlay.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        deckSheet = new LinearLayout(this);
        deckSheet.setOrientation(LinearLayout.VERTICAL);
        deckSheet.setBackground(Glass.chrome(this, 28));
        deckSheet.setElevation(dp(18));
        deckSheet.setClickable(true);
        deckSheet.setPadding(dp(4), dp(4), dp(4), dp(4));

        deckScroll = new ScrollView(this);
        deckScroll.setVerticalScrollBarEnabled(false);
        deckScroll.setClipToPadding(false);
        deckBox = new LinearLayout(this);
        deckBox.setOrientation(LinearLayout.VERTICAL);
        deckBox.setPadding(dp(16), dp(14), dp(16), dp(18));
        deckScroll.addView(deckBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        deckSheet.addView(deckScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        int h = (int) (getResources().getDisplayMetrics().heightPixels * 0.78f);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, h, Gravity.BOTTOM);
        lp.leftMargin = dp(8);
        lp.rightMargin = dp(8);
        lp.bottomMargin = dp(10);
        deckOverlay.addView(deckSheet, lp);
        return deckOverlay;
    }

    private void showDeck() {
        if (deckOverlay == null) return;
        deckMode = 0;
        resetDeckScroll = true;
        deckOverlay.animate().cancel();
        deckSheet.animate().cancel();
        deckOverlay.setVisibility(View.VISIBLE);
        deckOverlay.setAlpha(0f);
        deckSheet.setTranslationY(dp(70));
        refreshDeck();
        deckOverlay.animate().alpha(1f).setDuration(180).start();
        deckSheet.animate().translationY(0f).setDuration(240).start();
    }

    private void hideDeck() {
        if (deckOverlay == null || deckOverlay.getVisibility() != View.VISIBLE) return;
        deckOverlay.animate().cancel();
        deckSheet.animate().cancel();
        deckOverlay.animate().alpha(0f).setDuration(140).withEndAction(() -> {
            if (deckOverlay != null) deckOverlay.setVisibility(View.GONE);
        }).start();
        deckSheet.animate().translationY(dp(50)).setDuration(140).start();
    }

    private void refreshDeck() {
        if (deckOverlay == null || deckOverlay.getVisibility() != View.VISIBLE) return;
        int sy = deckScroll.getScrollY();
        boolean reset = resetDeckScroll;
        resetDeckScroll = false;
        deckDlFill = null;
        deckDlMeta = null;
        deckBox.removeAllViews();
        if (deckMode == 0) buildDeckMain(); else buildDeckSettings();
        if (reset) deckScroll.scrollTo(0, 0);
        else deckScroll.post(() -> {
            if (deckScroll != null) deckScroll.scrollTo(0, sy);
        });
    }

    private TextView pillButton(String text, boolean accent, int textColor) {
        TextView t = Glass.tv(this, text, 12.5f, accent ? Color.WHITE : textColor, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(13), dp(8), dp(13), dp(8));
        t.setBackground(accent ? Glass.pressableAccent(this, 19) : Glass.pressable(Glass.pill(this, 19)));
        return t;
    }

    private void buildDeckHeader(LinearLayout box, String title, String action, Runnable onAction) {
        LinearLayout head = Glass.row(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView kicker = Glass.tv(this, "F L O W", 9.5f, Glass.BLUE, true);
        kicker.setLetterSpacing(0.16f);
        col.addView(kicker);
        TextView tv = Glass.tv(this, title, 22, Glass.TEXT, true);
        col.addView(tv);
        head.addView(col, Glass.weight(1f));
        if (action != null) {
            TextView btn = pillButton(action, false, Glass.TEXT);
            btn.setOnClickListener(v -> onAction.run());
            head.addView(btn);
        }
        box.addView(head, Glass.matchWrap());
    }

    private void buildDeckMain() {
        buildDeckHeader(deckBox, "流转控制台", "设置", () -> {
            deckMode = 1;
            resetDeckScroll = true;
            refreshDeck();
        });

        // 连接卡
        LinearLayout conn = Glass.panelCard(this);
        LinearLayout.LayoutParams clp = Glass.matchWrap();
        clp.topMargin = dp(14);
        conn.setLayoutParams(clp);
        HubService svc = HubService.shared;
        boolean online = svc != null && svc.isOnline();
        boolean paired = prefs.hasPeer();
        LinearLayout crow = Glass.row(this);
        TextView dot = Glass.tv(this, "●", 13, online ? Glass.GREEN : (paired ? Glass.ORANGE : Glass.GRAY), false);
        crow.addView(dot);
        LinearLayout ccol = new LinearLayout(this);
        ccol.setOrientation(LinearLayout.VERTICAL);
        String ct = online ? "已连接 · " + (svc.peerName() == null || svc.peerName().isEmpty() ? prefs.peerName() : svc.peerName())
                : (paired ? "等待电脑上线 · " + prefs.peerName() : "还没配对电脑");
        String cs = online ? "局域网 · 后量子加密 · 续传免确认"
                : (paired ? "上次：" + prefs.peerHost() + " · 同一 Wi-Fi 会自动重连"
                : "同一 Wi-Fi 下配对一次，以后自动连接");
        ccol.addView(Glass.tv(this, ct, 14.5f, Glass.TEXT, true));
        TextView csub = Glass.tv(this, cs, 11, Glass.SUB, false);
        csub.setPadding(0, dp(3), 0, 0);
        ccol.addView(csub);
        LinearLayout.LayoutParams cclp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cclp.leftMargin = dp(8);
        crow.addView(ccol, cclp);
        conn.addView(crow);

        LinearLayout cbtns = Glass.row(this);
        cbtns.setPadding(0, dp(12), 0, 0);
        TextView connect = pillButton("连接电脑", true, Glass.BLUE);
        connect.setOnClickListener(v -> {
            hideDeck();
            main.postDelayed(this::beginConnectFlow, 180);
        });
        cbtns.addView(connect, Glass.weight(1f));
        TextView remote = pillButton("电脑文件", false, Glass.TEXT);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rlp.leftMargin = dp(8);
        remote.setOnClickListener(v -> {
            if (HubService.shared == null || !HubService.shared.isOnline()) {
                toast("电脑还没连上");
                return;
            }
            hideDeck();
            startActivity(new Intent(MainActivity.this, RemoteActivity.class));
        });
        cbtns.addView(remote, rlp);
        conn.addView(cbtns);
        deckBox.addView(conn);

        // 正在流转
        List<StageItem> stages = svc == null ? new ArrayList<>() : svc.stages();
        int pendingCount = 0;
        for (StageItem it : stages) {
            if ("待发".equals(it.status) || "失败".equals(it.status)) pendingCount++;
        }
        FlowDownloads.State dl = FlowDownloads.current();
        LinearLayout fh = Glass.row(this);
        fh.setPadding(dp(2), dp(18), 0, dp(8));
        String countTxt = (dl != null && dl.running() ? "1 下载" : "") + (pendingCount > 0 ? (dl != null && dl.running() ? " · " : "") + pendingCount + " 待发" : "");
        TextView ft = Glass.tv(this, "正在流转" + (countTxt.isEmpty() ? "" : "  " + countTxt), 13, Glass.TEXT, true);
        fh.addView(ft, Glass.weight(1f));
        if (stages.size() > 0) {
            TextView clear = Glass.tv(this, "清空", 11.5f, Glass.SUB, true);
            clear.setPadding(dp(8), dp(6), dp(8), dp(6));
            clear.setOnClickListener(v -> {
                if (HubService.shared != null) HubService.shared.clearStage();
                refreshDeck();
            });
            fh.addView(clear);
        }
        TextView add = pillButton("＋ 文件", false, Glass.BLUE);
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
        fh.addView(add);
        deckBox.addView(fh);

        if (dl != null) addDeckDownloadCard(dl);
        if (!stages.isEmpty()) addDeckStageCard(stages);
        if (dl == null && stages.isEmpty()) {
            LinearLayout empty = Glass.panelCard(this);
            TextView et = Glass.tv(this, "现在很安静。\n长按文件拖到「电脑」，或把下载链接粘贴到顶部搜索框。", 12.5f, Glass.SUB, false);
            et.setLineSpacing(dp(3), 1f);
            empty.addView(et);
            deckBox.addView(empty, Glass.matchWrap());
        }

        // 一触即用
        TextView quickTitle = Glass.tv(this, "一触即用", 13, Glass.TEXT, true);
        quickTitle.setPadding(dp(2), dp(18), 0, dp(8));
        deckBox.addView(quickTitle);

        LinearLayout grid = Glass.row(this);
        grid.setGravity(Gravity.TOP);
        grid.addView(buildGestureQuickCard(), Glass.weight(1f));
        LinearLayout.LayoutParams g2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        g2.leftMargin = dp(8);
        grid.addView(buildOverlayQuickCard(), g2);
        deckBox.addView(grid, Glass.matchWrap());

        // 免确认实时发送
        LinearLayout auto = Glass.panelCard(this);
        LinearLayout.LayoutParams alp = Glass.matchWrap();
        alp.topMargin = dp(10);
        auto.setLayoutParams(alp);
        LinearLayout ar = Glass.row(this);
        LinearLayout ac = new LinearLayout(this);
        ac.setOrientation(LinearLayout.VERTICAL);
        ac.addView(Glass.tv(this, "免确认 · 实时发送", 13.5f, Glass.TEXT, true));
        TextView ad = Glass.tv(this, "配对后文件进中转站就自动传到电脑；关掉则先暂存，手动发送。", 10.5f, Glass.SUB, false);
        ad.setPadding(0, dp(3), dp(8), 0);
        ad.setLineSpacing(dp(1.5f), 1f);
        ac.addView(ad);
        ar.addView(ac, Glass.weight(1f));
        Switch sw = new Switch(this);
        sw.setChecked(prefs.autoSend());
        sw.setOnCheckedChangeListener((b, checked) -> {
            prefs.setAutoSend(checked);
            toast(checked ? "之后进中转站的文件会自动发送" : "之后进中转站的文件会先暂存");
        });
        ar.addView(sw);
        auto.addView(ar);
        deckBox.addView(auto);
    }

    private void addDeckDownloadCard(final FlowDownloads.State dl) {
        LinearLayout card = Glass.panelCard(this);
        LinearLayout row = Glass.row(this);
        TextView badge = Glass.tv(this, "↓", 18, Color.WHITE, true);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(Glass.accent(this, 13));
        row.addView(badge, new LinearLayout.LayoutParams(dp(38), dp(38)));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = dp(10);
        clp.rightMargin = dp(8);
        TextView name = Glass.tv(this, dl.name, 13.5f, Glass.TEXT, true);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        TextView meta = Glass.tv(this, "", 10.5f, Glass.SUB, false);
        meta.setPadding(0, dp(2), 0, 0);
        meta.setSingleLine(true);
        meta.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(name);
        col.addView(meta);
        row.addView(col, clp);
        deckDlMeta = meta;

        if (dl.running()) {
            TextView cancel = pillButton("取消", false, Glass.RED);
            cancel.setOnClickListener(v -> FlowDownloads.cancel());
            row.addView(cancel);
        } else if (dl.status == FlowDownloads.DONE) {
            TextView open = pillButton("打开", true, Glass.BLUE);
            open.setOnClickListener(v -> {
                File f = new File(dl.dest);
                if (!f.exists()) {
                    toast("文件已经不在了");
                    return;
                }
                hideDeck();
                Storage.open(MainActivity.this, f);
            });
            row.addView(open);
        } else if (dl.status == FlowDownloads.FAILED) {
            TextView retry = pillButton("重试", true, Glass.BLUE);
            retry.setOnClickListener(v -> {
                if (FlowDownloads.start(MainActivity.this, dl.url, MainActivity.this::onDownload)) {
                    toast("重新开始下载");
                    refreshDeck();
                } else {
                    toast("已有一个下载在跑");
                }
            });
            row.addView(retry);
        }
        card.addView(row);
        deckDlMeta.setText(downloadMeta(dl));

        FrameLayout track = new FrameLayout(this);
        track.setBackground(Glass.circle(this, 0x1F0E1116));
        View fill = new View(this);
        fill.setBackground(Glass.progressFill(this));
        track.addView(fill, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(4));
        tlp.topMargin = dp(10);
        card.addView(track, tlp);
        deckDlFill = fill;
        if (dl.running()) {
            int pct = dl.percent();
            fill.setPivotX(0f);
            fill.setScaleX(pct >= 0 ? Math.max(0.02f, pct / 100f) : 0.18f);
        } else if (dl.status == FlowDownloads.DONE) {
            fill.setPivotX(0f);
            fill.setScaleX(1f);
        } else {
            track.setVisibility(View.INVISIBLE);
        }
        deckBox.addView(card, Glass.matchWrap());
    }

    private String downloadMeta(FlowDownloads.State dl) {
        if (dl.running()) {
            int pct = dl.percent();
            String p = pct >= 0 ? pct + "%" : HubFiles.fmtSize(dl.done);
            String th = dl.threads > 1 ? " · " + dl.threads + " 线程" : " · 单线程";
            return p + " · " + HubFiles.fmtSize(dl.speed) + "/s" + th;
        }
        if (dl.status == FlowDownloads.DONE) {
            return "已完成 · " + HubFiles.fmtSize(dl.total) + " · 已存 Download/终下载";
        }
        if (dl.status == FlowDownloads.FAILED) {
            return "失败 · " + (dl.error == null ? "未知错误" : dl.error);
        }
        return "已取消";
    }

    private void updateDeckDownloadLive(FlowDownloads.State dl) {
        if (deckDlMeta != null) deckDlMeta.setText(downloadMeta(dl));
        if (deckDlFill != null) {
            int pct = dl.percent();
            deckDlFill.setPivotX(0f);
            deckDlFill.setScaleX(pct >= 0 ? Math.max(0.02f, pct / 100f) : 0.18f);
        }
    }

    private void addDeckStageCard(List<StageItem> stages) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Glass.panel(this, 22));
        card.setElevation(dp(2));
        card.setPadding(dp(4), dp(4), dp(4), dp(4));
        for (int i = 0; i < stages.size(); i++) {
            final StageItem s = stages.get(i);
            LinearLayout row = Glass.row(this);
            row.setBackground(Glass.rowRipple());
            row.setPadding(dp(9), dp(9), dp(7), dp(9));
            int bg1 = Glass.CYAN, bg2 = Glass.BLUE;
            String glyph;
            if (!s.isFile()) {
                glyph = s.isIncoming() ? "收" : "文";
                bg1 = Glass.VIOLET;
                bg2 = Glass.PURPLE;
            } else if (s.isIncoming()) {
                glyph = "收";
                bg1 = Glass.GREEN;
                bg2 = Glass.TEAL;
            } else {
                try {
                    int k = Storage.kind(new File(s.path));
                    int[] cs = Storage.colors(k);
                    bg1 = cs[0];
                    bg2 = cs[1];
                    glyph = Storage.glyph(k);
                } catch (Exception e) {
                    glyph = "发";
                }
            }
            TextView badge = Glass.tv(this, glyph, 14, Color.WHITE, true);
            badge.setGravity(Gravity.CENTER);
            badge.setBackground(Glass.badge(this, bg1, bg2));
            row.addView(badge, new LinearLayout.LayoutParams(dp(36), dp(36)));
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView name = Glass.tv(this, s.title(), 13, Glass.TEXT, true);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            String meta = s.isFile() ? HubFiles.fmtSize(s.size) + " · " + s.status : s.status;
            if (s.isIncoming() && s.isFile()) meta = "已收 · " + HubFiles.fmtSize(s.size);
            TextView mt = Glass.tv(this, meta, 10.5f, Glass.SUB, false);
            mt.setPadding(0, dp(1), 0, 0);
            col.addView(name);
            col.addView(mt);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            clp.leftMargin = dp(10);
            clp.rightMargin = dp(6);
            row.addView(col, clp);
            if ("待发".equals(s.status) || "失败".equals(s.status)) {
                TextView send = pillButton("发送", false, Glass.BLUE);
                send.setOnClickListener(v -> onStageTap(s));
                row.addView(send);
            }
            row.setOnClickListener(v -> onStageTap(s));
            card.addView(row, Glass.matchWrap());
            if (i < stages.size() - 1) {
                View line = new View(this);
                line.setBackgroundColor(0x140E1116);
                LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.5f)));
                llp.leftMargin = dp(52);
                card.addView(line, llp);
            }
        }
        LinearLayout.LayoutParams clp = Glass.matchWrap();
        clp.topMargin = dp(0);
        deckBox.addView(card, clp);
    }

    private void onStageTap(StageItem s) {
        if (s == null) return;
        if (!s.isFile()) {
            if (s.isIncoming()) {
                try {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("fmnr", s.text));
                    toast("已复制电脑发来的文字");
                } catch (Exception e) {
                    toast("复制失败");
                }
            } else if (HubService.shared != null) {
                HubService.shared.enqueueItem(s);
                toast("已加入发送队列");
                refreshDeck();
            }
            return;
        }
        if (s.isIncoming()) {
            if (s.path == null || s.path.isEmpty()) {
                toast("文件地址为空");
                return;
            }
            try {
                HubFiles.openUri(this, Uri.parse(s.path), HubConn.guessMime(s.name));
            } catch (Exception e) {
                toast("打不开这个文件");
            }
            return;
        }
        if (HubService.shared == null) return;
        if ("待发".equals(s.status) || "失败".equals(s.status)) {
            HubService.shared.enqueueItem(s);
            toast(prefs.hasPeer() ? "已加入发送队列" : "还没配对电脑，先留在中转站；配对连接后自动发");
            refreshDeck();
        } else if ("已发".equals(s.status)) {
            toast(s.keep ? "已经发过；原文件仍保留" : "已经发到电脑了");
        }
    }

    private LinearLayout buildGestureQuickCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Glass.panel(this, 20));
        card.setPadding(dp(12), dp(11), dp(12), dp(12));
        card.setElevation(dp(2));
        LinearLayout top = Glass.row(this);
        TextView ic = Glass.tv(this, "✋", 19, Glass.TEXT, false);
        top.addView(ic, Glass.weight(1f));
        Switch sw = new Switch(this);
        sw.setChecked(GestureOverlayService.running);
        sw.setOnCheckedChangeListener((b, checked) -> {
            if (checked) startGestureWithPermission();
            else stopGestureBg();
            main.postDelayed(this::refreshDeck, 280);
        });
        top.addView(sw);
        card.addView(top);
        card.addView(Glass.tv(this, "后台手势", 13.5f, Glass.TEXT, true));
        TextView sub = Glass.tv(this, "切到其他应用也能用", 10.5f, Glass.SUB, false);
        sub.setPadding(0, dp(3), 0, 0);
        card.addView(sub);
        return card;
    }

    private LinearLayout buildOverlayQuickCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Glass.panel(this, 20));
        card.setPadding(dp(12), dp(11), dp(12), dp(12));
        card.setElevation(dp(2));
        LinearLayout top = Glass.row(this);
        TextView ic = Glass.tv(this, "拖", 17, Glass.TEXT, true);
        top.addView(ic, Glass.weight(1f));
        Switch sw = new Switch(this);
        sw.setChecked(prefs.overlayEnabled() && Settings.canDrawOverlays(this));
        sw.setOnCheckedChangeListener((b, checked) -> {
            if (checked) {
                prefs.setOverlayEnabled(true);
                requestOverlayOn();
            } else {
                prefs.setOverlayEnabled(false);
                if (HubService.shared != null) HubService.shared.hideOverlay();
            }
            refreshDeck();
        });
        top.addView(sw);
        card.addView(top);
        card.addView(Glass.tv(this, "悬浮中转窗", 13.5f, Glass.TEXT, true));
        TextView sub = Glass.tv(this, "跨应用拖进来，也能丢电脑", 10.5f, Glass.SUB, false);
        sub.setPadding(0, dp(3), 0, 0);
        sub.setLineSpacing(dp(1), 1f);
        card.addView(sub);
        return card;
    }

    private void buildDeckSettings() {
        LinearLayout head = Glass.row(this);
        TextView back = pillButton("‹ 流转", false, Glass.TEXT);
        back.setOnClickListener(v -> {
            deckMode = 0;
            resetDeckScroll = true;
            refreshDeck();
        });
        head.addView(back);
        LinearLayout hc = new LinearLayout(this);
        hc.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams hclp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hclp.leftMargin = dp(12);
        TextView kicker = Glass.tv(this, "S E T T I N G S", 9.5f, Glass.BLUE, true);
        kicker.setLetterSpacing(0.16f);
        hc.addView(kicker);
        hc.addView(Glass.tv(this, "设置", 22, Glass.TEXT, true));
        head.addView(hc, hclp);
        deckBox.addView(head, Glass.matchWrap());

        HubService svc = HubService.shared;
        boolean online = svc != null && svc.isOnline();
        boolean paired = prefs.hasPeer();

        // 连接
        LinearLayout conn = Glass.panelCard(this);
        LinearLayout.LayoutParams clp = Glass.matchWrap();
        clp.topMargin = dp(14);
        conn.setLayoutParams(clp);
        conn.addView(Glass.tv(this, "连接电脑", 13, Glass.SUB, true));
        String title = online ? "已连接 · " + (svc.peerName() == null || svc.peerName().isEmpty() ? prefs.peerName() : svc.peerName())
                : (paired ? "等待电脑上线 · " + prefs.peerName() : "还没配对电脑");
        TextView ct = Glass.tv(this, title, 15, Glass.TEXT, true);
        ct.setPadding(0, dp(5), 0, 0);
        conn.addView(ct);
        TextView csub = Glass.tv(this, paired ? "上次地址 " + prefs.peerHost() + " · 配对信息保存在本机" : "同一 Wi-Fi 下配对一次，以后自动连接；文件只在你的设备之间传输",
                11, Glass.SUB, false);
        csub.setPadding(0, dp(3), 0, 0);
        csub.setLineSpacing(dp(2), 1f);
        conn.addView(csub);
        LinearLayout cbtns = Glass.row(this);
        cbtns.setPadding(0, dp(12), 0, 0);
        TextView connect = pillButton("连接电脑", true, Glass.BLUE);
        connect.setOnClickListener(v -> {
            hideDeck();
            main.postDelayed(this::beginConnectFlow, 180);
        });
        cbtns.addView(connect, Glass.weight(1f));
        TextView remote = pillButton("电脑文件", false, Glass.TEXT);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rlp.leftMargin = dp(8);
        remote.setOnClickListener(v -> {
            if (HubService.shared == null || !HubService.shared.isOnline()) {
                toast("电脑还没连上");
                return;
            }
            hideDeck();
            startActivity(new Intent(this, RemoteActivity.class));
        });
        cbtns.addView(remote, rlp);
        conn.addView(cbtns);
        if (paired) {
            TextView unpair = Glass.tv(this, "取消配对", 12.5f, Glass.RED, true);
            unpair.setGravity(Gravity.CENTER);
            unpair.setPadding(0, dp(10), 0, dp(4));
            unpair.setOnClickListener(v -> confirmUnpair());
            conn.addView(unpair);
        }
        deckBox.addView(conn);

        // 设备名
        LinearLayout dev = Glass.panelCard(this);
        LinearLayout.LayoutParams dlp = Glass.matchWrap();
        dlp.topMargin = dp(10);
        dev.setLayoutParams(dlp);
        LinearLayout dr = Glass.row(this);
        LinearLayout dc = new LinearLayout(this);
        dc.setOrientation(LinearLayout.VERTICAL);
        dc.addView(Glass.tv(this, "手机显示名", 13, Glass.TEXT, true));
        TextView dn = Glass.tv(this, prefs.deviceName(), 11.5f, Glass.SUB, false);
        dn.setPadding(0, dp(3), 0, 0);
        dc.addView(dn);
        dr.addView(dc, Glass.weight(1f));
        TextView edit = pillButton("修改", false, Glass.BLUE);
        edit.setOnClickListener(v -> askDeviceName());
        dr.addView(edit);
        dev.addView(dr);
        deckBox.addView(dev);

        // 手势
        LinearLayout gest = Glass.panelCard(this);
        LinearLayout.LayoutParams glp = Glass.matchWrap();
        glp.topMargin = dp(10);
        gest.setLayoutParams(glp);
        LinearLayout gr = Glass.row(this);
        LinearLayout gc = new LinearLayout(this);
        gc.setOrientation(LinearLayout.VERTICAL);
        gc.addView(Glass.tv(this, "后台手势", 13.5f, Glass.TEXT, true));
        TextView gs = Glass.tv(this, GestureOverlayService.running ? "运行中 · 切到其他应用也继续" : "开启后不用停在这个 App，顶部出现小状态条",
                11, Glass.SUB, false);
        gs.setPadding(0, dp(3), dp(8), 0);
        gs.setLineSpacing(dp(1.5f), 1f);
        gc.addView(gs);
        gr.addView(gc, Glass.weight(1f));
        Switch sw = new Switch(this);
        sw.setChecked(GestureOverlayService.running);
        sw.setOnCheckedChangeListener((b, checked) -> {
            if (checked) startGestureWithPermission();
            else stopGestureBg();
            main.postDelayed(this::refreshDeck, 280);
        });
        gr.addView(sw);
        gest.addView(gr);
        LinearLayout gbtns = Glass.row(this);
        gbtns.setPadding(0, dp(11), 0, 0);
        TextView front = pillButton("摄像头：" + (prefs.gestureFront() ? "前置" : "后置"), false, Glass.TEXT);
        front.setOnClickListener(v -> {
            prefs.setGestureFront(!prefs.gestureFront());
            boolean wasRunning = GestureOverlayService.running;
            if (wasRunning) stopService(new Intent(this, GestureOverlayService.class));
            main.postDelayed(() -> {
                if (wasRunning) startGestureBg();
                refreshDeck();
            }, 220);
        });
        gbtns.addView(front, Glass.weight(1f));
        TextView fg = pillButton("前台手势页", false, Glass.TEXT);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        flp.leftMargin = dp(8);
        fg.setOnClickListener(v -> {
            hideDeck();
            startActivity(new Intent(this, GestureActivity.class));
        });
        gbtns.addView(fg, flp);
        gest.addView(gbtns);
        TextView privacy = Glass.tv(this, "只认手不认脸：画面只在本机处理，不显示、不保存、不传电脑；识别前先把脸形区域清零。",
                10.5f, Glass.SUB, false);
        privacy.setPadding(0, dp(10), 0, 0);
        privacy.setLineSpacing(dp(2), 1f);
        gest.addView(privacy);
        deckBox.addView(gest);

        // 关于
        LinearLayout about = Glass.panelCard(this);
        LinearLayout.LayoutParams alp = Glass.matchWrap();
        alp.topMargin = dp(10);
        about.setLayoutParams(alp);
        DeviceReg reg = DeviceReg.get(this);
        about.addView(Glass.tv(this, "终 · 光流 " + reg.appVersion, 13.5f, Glass.TEXT, true));
        TextView ab = Glass.tv(this, "局域网 · 后量子加密 · 文件只在你的设备之间\n" + reg.summary()
                + "\nAPK " + reg.appVersion + " · 光流界面", 10.5f, Glass.SUB, false);
        ab.setPadding(0, dp(5), 0, 0);
        ab.setLineSpacing(dp(2), 1f);
        about.addView(ab);
        deckBox.addView(about);
    }

    // ================= 权限 / 手势 / 连接 =================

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
            refreshAll();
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
                reloadCurrent();
            } else {
                toast("没有文件访问权限，只能看流转和设置");
            }
            refreshAll();
        } else if (requestCode == REQ_CAMERA_BG) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startGestureBg();
            } else {
                toast("需要相机权限才能用手机手势");
                refreshAll();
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
            refreshAll();
        } else if (requestCode == REQ_STORAGE) {
            refreshAll();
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
                    final String msg = e.getMessage() == null ? "操作失败" : e.getMessage();
                    main.post(() -> toast((move ? "移动失败：" : "复制失败：") + msg));
                }
            });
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
            main.postDelayed(this::refreshAll, 280);
        } catch (Exception e) {
            toast("后台手势启动失败：" + e.getMessage());
            refreshAll();
        }
    }

    private void stopGestureBg() {
        try {
            stopService(new Intent(this, GestureOverlayService.class));
        } catch (Exception ignored) {
        }
        main.postDelayed(this::refreshAll, 280);
    }

    private void hideKeyboard() {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && getCurrentFocus() != null) {
                imm.hideSoftInputFromWindow(getCurrentFocus().getWindowToken(), 0);
            }
        } catch (Exception ignored) {
        }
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
                    refreshAll();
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
                    refreshAll();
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
                    refreshAll();
                })
                .setNegativeButton("算了", null)
                .show();
    }
}