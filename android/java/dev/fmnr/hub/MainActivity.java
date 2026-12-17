package dev.fmnr.hub;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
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
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 手机端「光流」文件管理器 v0.5.0（Liquid Glass）。
 * 透明文件列表直接浮在流动极光上；命令条、流转条、控制台和弹层用真实模糊 + 半透明玻璃；
 * 不使用任何系统 AlertDialog / ProgressDialog / Switch / Toast / 水波纹；
 * 动画采用弹簧缓动：列表转场、滚动收起流转条、光环错峰弹出、弹层从触发处展开。
 */
public class MainActivity extends Activity implements FlowNotice.Host {
    private static final int REQ_STORAGE = 21;
    private static final int REQ_OVERLAY = 22;
    private static final int REQ_PICK_FILE = 23;
    private static final int REQ_PICKER_MOVE = 24;
    private static final int REQ_PICKER_COPY = 25;
    private static final int REQ_CAMERA_BG = 26;

    private static final int MODAL_NONE = 0;
    private static final int MODAL_LOADING = 1;
    private static final int MODAL_CONTENT = 2;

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
    private boolean wasStorageGranted = false;

    // 根与页面
    private FrameLayout root;
    private View permBanner;
    private TextView deviceBtn;
    private EditText searchInput;
    private TextView clearBtn;
    private TextView goBtn;
    private LinearLayout linkCard;
    private TextView linkTitle, linkSub;
    private LinearLayout headingRow;
    private TextView headingTitle, headingPath, headingCount, upBtn;
    private FrameLayout listWrap;
    private ListView fileList;
    private FileAdapter fileAdapter;
    private TextView emptyView;
    private int lastFirstVisible = 0;

    // 流转条
    private LinearLayout ribbon;
    private TextView ribbonDot, ribbonConnTitle, ribbonConnSub;
    private TextView ribbonMain, ribbonMeta, ribbonGesture;
    private View ribbonProgress;
    private FrameLayout ribbonProgressTrack;
    private FrameLayout ribbonMini;
    private TextView miniGlyph;
    private View miniDot;
    private boolean ribbonCollapsed = false;

    // 控制台
    private FrameLayout deckOverlay;
    private ImageView deckBackdrop;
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

    // 玻璃弹层（操作单 / 输入 / 确认 / 配对 / 格式转换 / 加载）
    private FrameLayout modalOverlay;
    private ImageView modalBackdrop;
    private View modalScrim;
    private View modalCurrent;
    private int modalKind = MODAL_NONE;
    private String modalTag = "";
    private boolean modalCancelable = false;
    private Runnable modalDismissAction;

    // 自绘提示
    private FrameLayout toastLayer;
    private TextView flowToast;
    private Runnable toastHide;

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

    private static final class SheetRow {
        final String glyph;
        final String label;
        final String sub;
        final int color;
        final Runnable action;

        SheetRow(String glyph, String label, String sub, int color, Runnable action) {
            this.glyph = glyph;
            this.label = label;
            this.sub = sub;
            this.color = color;
            this.action = action;
        }
    }

    private interface TextSubmit {
        void onText(String text);
    }

    private int dp(float v) {
        return Glass.dp(this, v);
    }

    private void toast(String s) {
        showToast(s);
    }

    @Override
    public void showNotice(String msg) {
        showToast(msg);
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
        wasStorageGranted = Storage.hasPermission(this);
        try {
            Window w = getWindow();
            w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            w.setStatusBarColor(0xFFDCEBFF);
            w.setNavigationBarColor(0xFFE7E4FF);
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
        else loadDirectory(currentDir, 0);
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
        FlowNotice.setHost(this);
        if (prefs.overlayEnabled() && !Settings.canDrawOverlays(this)) prefs.setOverlayEnabled(false);
        if (prefs.overlayEnabled() && HubService.shared != null) HubService.shared.applyOverlay();
        boolean granted = Storage.hasPermission(this);
        if (granted && !wasStorageGranted) {
            // 从系统「所有文件访问」页返回后自动刷新，不用杀掉 App 重进
            reloadCurrent();
        }
        wasStorageGranted = granted;
        refreshAll();
    }

    @Override
    protected void onPause() {
        FlowNotice.clearHost(this);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        FlowNotice.clearHost(this);
        FlowDownloads.setListener(null);
        main.removeCallbacksAndMessages(null);
        bg.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (modalOverlay != null && modalKind != MODAL_NONE) {
            if (modalKind != MODAL_LOADING) dismissModal(true);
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
        if (haloOverlay != null && haloOverlay.getVisibility() == View.VISIBLE) {
            hideHalo();
            return;
        }
        if (searchInput != null && searchInput.length() > 0) {
            clearSearch();
            return;
        }
        if (scopeAll && currentDir == null) {
            if (!volumes.isEmpty()) {
                scopeAll = false;
                volumeIndex = 0;
                currentDir = volumes.get(0).root;
                updateDeviceLabel();
                loadDirectory(currentDir, -1);
            }
            return;
        }
        if (currentDir != null && !isAtRoot(currentDir)) {
            File p = currentDir.getParentFile();
            if (p != null) {
                navigateToDir(p, -1);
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

        FlowBackgroundView bgView = new FlowBackgroundView(this);
        root.addView(bgView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(18), dp(6), dp(18), 0);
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
        hlp.topMargin = dp(14);
        hlp.leftMargin = dp(2);
        hlp.rightMargin = dp(2);
        page.addView(headingRow, hlp);

        listWrap = new FrameLayout(this);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        wlp.topMargin = dp(6);
        page.addView(listWrap, wlp);

        fileList = new ListView(this);
        fileList.setDivider(new InsetDrawable(new ColorDrawable(0x1A0B1220), dp(62), 0, 0, 0));
        fileList.setDividerHeight(Math.max(1, dp(0.5f)));
        fileList.setClipToPadding(false);
        fileList.setPadding(0, dp(4), 0, dp(112));
        fileList.setSelector(new ColorDrawable(0x00000000));
        fileList.setVerticalScrollBarEnabled(false);
        fileList.setScrollbarFadingEnabled(false);
        fileList.setOverScrollMode(View.OVER_SCROLL_NEVER);
        fileList.setVerticalFadingEdgeEnabled(false);
        fileList.setBackground(null);
        fileList.setCacheColorHint(0x00000000);
        fileAdapter = new FileAdapter();
        fileList.setAdapter(fileAdapter);
        fileList.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int scrollState) {
            }

            @Override
            public void onScroll(AbsListView view, int first, int visible, int total) {
                if (deckOverlay != null && deckOverlay.getVisibility() == View.VISIBLE) return;
                if (total <= 5) {
                    if (ribbonCollapsed) expandRibbon(true);
                    lastFirstVisible = first;
                    return;
                }
                if (first > lastFirstVisible + 1) {
                    collapseRibbon(true);
                } else if (first < lastFirstVisible) {
                    expandRibbon(true);
                }
                lastFirstVisible = first;
            }
        });
        listWrap.addView(fileList, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        emptyView = Glass.tv(this, "正在读取…", 14, Glass.SUB, false);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setLineSpacing(dp(4), 1f);
        emptyView.setBackground(Glass.glass(this, 24, 0.26f));
        emptyView.setPadding(dp(24), dp(20), dp(24), dp(20));
        emptyView.setVisibility(View.GONE);
        FrameLayout.LayoutParams elp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER);
        elp.leftMargin = dp(10);
        elp.rightMargin = dp(10);
        elp.bottomMargin = dp(70);
        listWrap.addView(emptyView, elp);

        root.addView(page, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(buildRibbon(), ribbonLp());
        root.addView(buildRibbonMini(), ribbonMiniLp());
        root.addView(buildDeckOverlay(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(buildHaloOverlay(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(buildModalOverlay(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(buildToastLayer(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return root;
    }

    private Drawable cursorDrawable() {
        GradientDrawable g = new GradientDrawable();
        g.setColor(Glass.BLUE);
        g.setSize(Math.max(2, dp(2)), dp(22));
        return g;
    }

    private LinearLayout buildCommandBar() {
        LinearLayout bar = Glass.row(this);
        bar.setBackground(Glass.glass(this, 28, 0.40f));
        bar.setPadding(dp(6), dp(5), dp(5), dp(5));
        bar.setElevation(dp(8));

        LinearLayout dev = Glass.row(this);
        dev.setBackground(Glass.glass(this, 20, 0.30f));
        dev.setPadding(dp(9), dp(7), dp(8), dp(7));
        FlowPress.attach(dev, 0.92f);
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
        searchInput.setPadding(dp(8), dp(8), dp(4), dp(8));
        searchInput.setSelectAllOnFocus(false);
        searchInput.setHighlightColor(0x330A84FF);
        if (Build.VERSION.SDK_INT >= 29) searchInput.setTextCursorDrawable(cursorDrawable());
        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            hideKeyboard();
            submitSearch();
            return true;
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        slp.leftMargin = dp(5);
        bar.addView(searchInput, slp);

        clearBtn = Glass.tv(this, "×", 16, Glass.SUB, false);
        clearBtn.setGravity(Gravity.CENTER);
        clearBtn.setBackground(Glass.glass(this, 15, 0.28f));
        clearBtn.setAlpha(0f);
        clearBtn.setScaleX(0.5f);
        clearBtn.setScaleY(0.5f);
        clearBtn.setClickable(false);
        FlowPress.attach(clearBtn, 0.86f);
        clearBtn.setOnClickListener(v -> clearSearch());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(30), dp(30));
        clp.leftMargin = dp(2);
        bar.addView(clearBtn, clp);

        goBtn = Glass.tv(this, "搜", 12.5f, Color.WHITE, true);
        goBtn.setGravity(Gravity.CENTER);
        goBtn.setBackground(Glass.accent(this, 19));
        FlowPress.attach(goBtn, 0.9f);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(dp(38), dp(38));
        glp.leftMargin = dp(4);
        bar.addView(goBtn, glp);
        goBtn.setOnClickListener(v -> {
            hideKeyboard();
            submitSearch();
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
                updateClearState(!q.isEmpty());
                boolean url = isUrl(q);
                goBtn.setText(url ? "↓" : "搜");
                if (searchDebounce != null) main.removeCallbacks(searchDebounce);
                if (url) {
                    showLinkCard(q);
                    return;
                }
                if (linkCard != null && linkCard.getVisibility() == View.VISIBLE) linkCard.setVisibility(View.GONE);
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

    private void updateClearState(boolean show) {
        if (clearBtn == null) return;
        clearBtn.setClickable(show);
        clearBtn.animate().cancel();
        clearBtn.animate()
                .alpha(show ? 1f : 0f)
                .scaleX(show ? 1f : 0.5f)
                .scaleY(show ? 1f : 0.5f)
                .setDuration(show ? 300 : 140)
                .setInterpolator(show ? FlowInterpolators.spring() : FlowInterpolators.quick())
                .start();
    }

    private void submitSearch() {
        String q = searchInput == null ? "" : searchInput.getText().toString().trim();
        if (q.isEmpty()) {
            toast("输入关键词，或粘贴下载链接");
        } else if (isUrl(q)) {
            showLinkCard(q);
        } else {
            doSearchNow(q);
        }
    }

    private void clearSearch() {
        if (searchInput == null) return;
        restoringText = true;
        searchInput.setText("");
        restoringText = false;
        updateClearState(false);
        if (goBtn != null) goBtn.setText("搜");
        if (linkCard != null) linkCard.setVisibility(View.GONE);
        if (headingRow != null) headingRow.setVisibility(View.VISIBLE);
        searching = false;
        queryGen.incrementAndGet();
        hideKeyboard();
        reloadCurrent();
    }

    private View buildPermBanner() {
        LinearLayout card = Glass.row(this);
        card.setBackground(Glass.glass(this, 20, 0.34f));
        card.setPadding(dp(13), dp(10), dp(10), dp(10));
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
        card.setBackground(Glass.glass(this, 22, 0.32f));
        card.setPadding(dp(13), dp(12), dp(12), dp(12));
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
        headingTitle = Glass.tv(this, "手机存储", 28, Glass.TEXT, true);
        headingTitle.setSingleLine(true);
        headingTitle.setEllipsize(TextUtils.TruncateAt.END);
        headingPath = Glass.tv(this, "", 11.5f, Glass.SUB, false);
        headingPath.setSingleLine(true);
        headingPath.setEllipsize(TextUtils.TruncateAt.START);
        headingPath.setPadding(0, dp(2), 0, 0);
        col.addView(headingTitle);
        col.addView(headingPath);
        row.addView(col, Glass.weight(1f));

        upBtn = Glass.tv(this, "↑", 17, Glass.TEXT, true);
        upBtn.setGravity(Gravity.CENTER);
        upBtn.setBackground(Glass.glass(this, 19, 0.34f));
        FlowPress.attach(upBtn, 0.88f);
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(dp(38), dp(38));
        ulp.rightMargin = dp(8);
        row.addView(upBtn, ulp);
        upBtn.setOnClickListener(v -> goUp());

        headingCount = Glass.tv(this, "0 项", 11.5f, Glass.SUB, true);
        headingCount.setGravity(Gravity.CENTER);
        headingCount.setBackground(Glass.glass(this, 15, 0.34f));
        headingCount.setPadding(dp(10), dp(6), dp(10), dp(6));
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
        if (linkCard.getVisibility() != View.VISIBLE) {
            linkCard.animate().cancel();
            linkCard.setVisibility(View.VISIBLE);
            linkCard.setAlpha(0f);
            linkCard.setTranslationY(-dp(10));
            linkCard.setScaleX(0.96f);
            linkCard.setScaleY(0.96f);
            linkCard.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                    .setDuration(360).setInterpolator(FlowInterpolators.spring()).start();
        }
        if (headingRow != null) headingRow.setVisibility(View.GONE);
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
        updateClearState(false);
        if (goBtn != null) goBtn.setText("搜");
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

    private void animateListIn(int navDir) {
        if (listWrap == null) return;
        listWrap.animate().cancel();
        lastFirstVisible = 0;
        if (navDir == 0) {
            listWrap.setTranslationX(0f);
            listWrap.setScaleX(1f);
            listWrap.setScaleY(1f);
            listWrap.setTranslationY(dp(8));
            listWrap.setAlpha(0f);
            listWrap.animate().alpha(1f).translationY(0f)
                    .setDuration(300).setInterpolator(FlowInterpolators.smooth()).start();
        } else {
            listWrap.setTranslationY(0f);
            listWrap.setTranslationX(dp(26 * navDir));
            listWrap.setScaleX(0.985f);
            listWrap.setScaleY(0.985f);
            listWrap.setAlpha(0f);
            listWrap.animate().alpha(1f).translationX(0f).scaleX(1f).scaleY(1f)
                    .setDuration(380).setInterpolator(FlowInterpolators.spring()).start();
        }
    }

    private void loadDirectory(final File dir, final int navDir) {
        if (dir == null) return;
        searching = false;
        final int gen = queryGen.incrementAndGet();
        currentDir = dir;
        entries.clear();
        if (fileAdapter != null) fileAdapter.notifyDataSetChanged();
        updateHeading();
        if (emptyView != null) {
            // 正在读取时不要先闪一下「这里还是空的」
            emptyView.setText("正在读取…");
            emptyView.setVisibility(View.VISIBLE);
        }
        if (navDir != 0 && listWrap != null) {
            listWrap.animate().cancel();
            listWrap.animate().alpha(0.3f).translationX(-dp(14 * navDir))
                    .setDuration(110).setInterpolator(FlowInterpolators.quick()).start();
        }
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
                animateListIn(navDir);
                if (ribbonCollapsed) expandRibbon(true);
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
        animateListIn(0);
    }

    private void reloadCurrent() {
        String q = searchInput == null ? "" : searchInput.getText().toString().trim();
        if (isUrl(q)) return;
        if (!q.isEmpty()) {
            doSearchNow(q);
        } else if (scopeAll) {
            if (currentDir != null) loadDirectory(currentDir, 0);
            else loadAllVolumes();
        } else if (currentDir != null) {
            loadDirectory(currentDir, 0);
        }
    }

    private void doSearchNow(final String q) {
        if (q == null || q.trim().isEmpty()) return;
        searching = true;
        if (linkCard != null) linkCard.setVisibility(View.GONE);
        if (headingRow != null) headingRow.setVisibility(View.VISIBLE);
        final int gen = queryGen.incrementAndGet();
        final List<Storage.Volume> scope = new ArrayList<>();
        if (scopeAll || volumeIndex < 0 || volumeIndex >= volumes.size()) scope.addAll(volumes);
        else scope.add(volumes.get(volumeIndex));
        updateHeading();
        updateEmpty();
        updateClearState(true);
        bg.execute(() -> {
            final List<File> res = Storage.search(scope, q, 500);
            final List<Entry> out = new ArrayList<>();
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
                animateListIn(0);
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
        updateEmpty();
        updateRibbon();
        if (deckOverlay != null && deckOverlay.getVisibility() == View.VISIBLE) refreshDeck();
    }

    private void pickScope(int which) {
        String q = searchInput == null ? "" : searchInput.getText().toString().trim();
        if (which == 0) {
            scopeAll = true;
            updateDeviceLabel();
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
            if (!q.isEmpty() && !isUrl(q)) {
                doSearchNow(q);
            } else if (isUrl(q)) {
                showLinkCard(q);
            } else {
                loadDirectory(currentDir, 1);
            }
        } else if (prefs.hasPeer()) {
            if (HubService.shared == null || !HubService.shared.isOnline()) {
                toast("电脑还没连上，请到流转控制台连接电脑");
            } else {
                startActivity(new Intent(MainActivity.this, RemoteActivity.class));
            }
        }
    }

    private void showDevicePicker() {
        hideKeyboard();
        final List<SheetRow> rows = new ArrayList<>();
        rows.add(new SheetRow("全", "全部设备", "搜索所有存储空间", Glass.INDIGO, () -> pickScope(0)));
        for (int i = 0; i < volumes.size(); i++) {
            final int idx = i + 1;
            Storage.Volume v = volumes.get(i);
            rows.add(new SheetRow(i == 0 ? "机" : "卡", v.label, Storage.humanPath(v.root),
                    i == 0 ? Glass.BLUE : Glass.TEAL, () -> pickScope(idx)));
        }
        final boolean hasPc = prefs.hasPeer();
        if (hasPc) {
            rows.add(new SheetRow("脑", "电脑文件", prefs.peerName() + " · 只读浏览", Glass.VIOLET,
                    () -> pickScope(volumes.size() + 1)));
        }
        showActionSheet("选择位置", "在哪个设备里找文件", rows);
    }

    private void openEntry(Entry e) {
        File f = e.file;
        if (e.volumeRoot) {
            scopeAll = false;
            volumeIndex = e.volIdx;
            currentDir = volumes.get(e.volIdx).root;
            updateDeviceLabel();
            loadDirectory(currentDir, 1);
            return;
        }
        if (f.isDirectory()) {
            navigateToDir(f, 1);
            return;
        }
        Storage.open(this, f);
    }

    private void navigateToDir(File dir, int navDir) {
        if (dir == null) return;
        if (searchInput != null && searchInput.length() > 0) {
            restoringText = true;
            searchInput.setText("");
            restoringText = false;
            updateClearState(false);
            if (goBtn != null) goBtn.setText("搜");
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
        loadDirectory(dir, navDir);
    }

    private void goUp() {
        if (currentDir == null) return;
        if (isAtRoot(currentDir)) return;
        File p = currentDir.getParentFile();
        if (p != null) navigateToDir(p, -1);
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
                row.setBackground(null);
                row.setPadding(dp(8), dp(9), dp(6), dp(9));
                row.setClickable(true);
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
            boolean menuable = false;
            if (e.volumeRoot) {
                meta.setText(e.sub);
                trail.setText("›");
                trail.setTextColor(Glass.FAINT);
                trail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21);
                trail.setBackground(null);
                trail.setClickable(false);
                trail.setOnClickListener(null);
                trail.setOnTouchListener(null);
            } else if (e.sub != null) {
                meta.setText(e.sub);
                if (f.isDirectory()) {
                    trail.setText("›");
                    trail.setTextColor(Glass.FAINT);
                    trail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21);
                    trail.setBackground(null);
                    trail.setClickable(false);
                    trail.setOnClickListener(null);
                    trail.setOnTouchListener(null);
                } else {
                    menuable = true;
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
                trail.setOnTouchListener(null);
            } else {
                meta.setText(HubFiles.fmtSize(f.length()) + " · " + Storage.fmtTime(f.lastModified()));
                menuable = true;
            }
            if (menuable) {
                trail.setText("⋯");
                trail.setTextColor(Glass.TEXT);
                trail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
                trail.setBackground(Glass.glass(MainActivity.this, 17, 0.30f));
                trail.setClickable(true);
                FlowPress.attach(trail, 0.86f);
                trail.setOnClickListener(v -> showFileMenu(f));
            }

            // 整行直接处理点击：即使行尾有可点的 ⋯，也不会出现「点文件名打不开」
            row.setBackground(null);
            row.setScaleX(1f);
            row.setScaleY(1f);
            row.setOnClickListener(v -> openEntry(e));
            row.setOnTouchListener((v, ev) -> {
                int a = ev.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    v.animate().cancel();
                    v.animate().scaleX(0.985f).scaleY(0.985f)
                            .setDuration(100).setInterpolator(FlowInterpolators.quick()).start();
                    v.setBackground(Glass.pressedRow(MainActivity.this));
                } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    v.animate().cancel();
                    v.animate().scaleX(1f).scaleY(1f)
                            .setDuration(300).setInterpolator(FlowInterpolators.spring()).start();
                    v.setBackground(null);
                }
                return false;
            });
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

    // ================= 流转条 / 迷你条 =================

    private FrameLayout.LayoutParams ribbonLp() {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM);
        lp.leftMargin = dp(14);
        lp.rightMargin = dp(14);
        lp.bottomMargin = dp(16);
        return lp;
    }

    private FrameLayout.LayoutParams ribbonMiniLp() {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                dp(52), dp(52), Gravity.BOTTOM | Gravity.END);
        lp.rightMargin = dp(18);
        lp.bottomMargin = dp(16);
        return lp;
    }

    private LinearLayout buildRibbon() {
        ribbon = Glass.row(this);
        ribbon.setBackground(Glass.glass(this, 27, 0.54f));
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
        ribbonProgressTrack.setBackground(Glass.circle(this, 0x260B1220));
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
        ribbonGesture.setBackground(Glass.glass(this, 20, 0.30f));
        FlowPress.attach(ribbonGesture, 0.86f);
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

    private FrameLayout buildRibbonMini() {
        ribbonMini = new FrameLayout(this);
        ribbonMini.setBackground(Glass.glass(this, 26, 0.56f));
        ribbonMini.setElevation(dp(12));
        ribbonMini.setVisibility(View.INVISIBLE);
        ribbonMini.setAlpha(0f);
        ribbonMini.setScaleX(0.5f);
        ribbonMini.setScaleY(0.5f);
        FlowPress.attach(ribbonMini, 0.88f);
        ribbonMini.setOnClickListener(v -> expandRibbon(true));

        miniGlyph = Glass.tv(this, "✋", 18, Glass.TEXT, true);
        miniGlyph.setGravity(Gravity.CENTER);
        ribbonMini.addView(miniGlyph, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        miniDot = new View(this);
        miniDot.setBackground(Glass.circle(this, Glass.FAINT));
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(dp(9), dp(9), Gravity.TOP | Gravity.END);
        dlp.topMargin = dp(10);
        dlp.rightMargin = dp(9);
        ribbonMini.addView(miniDot, dlp);
        return ribbonMini;
    }

    private void collapseRibbon(boolean animate) {
        if (ribbonCollapsed || ribbon == null || ribbonMini == null) return;
        if (modalKind != MODAL_NONE) return;
        ribbonCollapsed = true;
        ribbon.animate().cancel();
        ribbonMini.animate().cancel();
        if (!animate) {
            ribbon.setVisibility(View.INVISIBLE);
            ribbonMini.setVisibility(View.VISIBLE);
            ribbonMini.setAlpha(1f);
            ribbonMini.setScaleX(1f);
            ribbonMini.setScaleY(1f);
            return;
        }
        ribbon.animate().alpha(0f).translationY(dp(26)).scaleX(0.94f).scaleY(0.94f)
                .setDuration(170).setInterpolator(FlowInterpolators.quick())
                .withEndAction(() -> {
                    if (ribbon != null && ribbonCollapsed) ribbon.setVisibility(View.INVISIBLE);
                }).start();
        ribbonMini.setVisibility(View.VISIBLE);
        ribbonMini.setAlpha(0f);
        ribbonMini.setScaleX(0.45f);
        ribbonMini.setScaleY(0.45f);
        ribbonMini.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(340).setInterpolator(FlowInterpolators.spring()).start();
    }

    private void expandRibbon(boolean animate) {
        if (!ribbonCollapsed || ribbon == null || ribbonMini == null) return;
        ribbonCollapsed = false;
        ribbon.animate().cancel();
        ribbonMini.animate().cancel();
        if (!animate) {
            ribbonMini.setVisibility(View.INVISIBLE);
            ribbon.setVisibility(View.VISIBLE);
            ribbon.setAlpha(1f);
            ribbon.setTranslationY(0f);
            ribbon.setScaleX(1f);
            ribbon.setScaleY(1f);
            return;
        }
        ribbonMini.animate().alpha(0f).scaleX(0.6f).scaleY(0.6f)
                .setDuration(120).setInterpolator(FlowInterpolators.quick())
                .withEndAction(() -> {
                    if (ribbonMini != null && !ribbonCollapsed) ribbonMini.setVisibility(View.INVISIBLE);
                }).start();
        ribbon.setVisibility(View.VISIBLE);
        ribbon.setAlpha(0f);
        ribbon.setTranslationY(dp(24));
        ribbon.setScaleX(0.93f);
        ribbon.setScaleY(0.93f);
        ribbon.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                .setDuration(380).setInterpolator(FlowInterpolators.spring()).start();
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
        ribbonGesture.setBackground(gest ? Glass.accent(this, 20) : Glass.glass(this, 20, 0.30f));
        ribbonGesture.setTextColor(gest ? Color.WHITE : Glass.TEXT);

        FlowDownloads.State dl = FlowDownloads.current();
        long now = System.currentTimeMillis();
        boolean showDl = dl != null && (dl.running() || now - dlFinishedAt < 6600);
        String miniText = "✋";
        int miniColor = gest ? Glass.BLUE : Glass.FAINT;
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
                ribbonProgress.animate().scaleX(frac).setDuration(220).setInterpolator(FlowInterpolators.smooth()).start();
                miniText = "↓";
                miniColor = Glass.BLUE;
            } else if (dl.status == FlowDownloads.DONE) {
                ribbonMain.setText("下载完成 · " + dl.name);
                ribbonMeta.setText(HubFiles.fmtSize(dl.total) + " · 已存 Download/终下载");
                ribbonProgressTrack.setVisibility(View.VISIBLE);
                ribbonProgress.setPivotX(0f);
                ribbonProgress.animate().scaleX(1f).setDuration(220).start();
                miniText = "✓";
                miniColor = Glass.GREEN;
            } else if (dl.status == FlowDownloads.FAILED) {
                ribbonMain.setText("下载失败 · " + dl.name);
                ribbonMeta.setText(dl.error == null ? "点开重试" : dl.error);
                ribbonProgressTrack.setVisibility(View.INVISIBLE);
                miniText = "!";
                miniColor = Glass.RED;
            } else {
                ribbonMain.setText("下载已取消 · " + dl.name);
                ribbonMeta.setText("点开重新粘贴链接");
                ribbonProgressTrack.setVisibility(View.INVISIBLE);
                miniText = "↓";
                miniColor = Glass.FAINT;
            }
            applyMini(miniText, miniColor);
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
            miniText = "↑";
            miniColor = Glass.ORANGE;
        } else if (online) {
            ribbonMain.setText("拖文件，就传");
            ribbonMeta.setText("点开管理排队与手势");
            miniText = "↗";
            miniColor = Glass.GREEN;
        } else {
            ribbonMain.setText("离线也能中转");
            ribbonMeta.setText("长按文件拖到「暂存」");
            miniText = "✋";
            miniColor = gest ? Glass.BLUE : Glass.FAINT;
        }
        applyMini(miniText, miniColor);
    }

    private void applyMini(String text, int dotColor) {
        if (miniGlyph != null) miniGlyph.setText(text);
        if (miniDot != null) miniDot.setBackground(Glass.circle(this, dotColor));
    }

    // ================= 格式转换 / 文件菜单 =================

    private void showFormatOverlay(final File f) {
        final List<FlowConvert.Format> opts = FlowConvert.options(f);
        if (opts.isEmpty()) {
            toast("这类文件暂不支持转格式（支持图片和文本）");
            return;
        }
        hideKeyboard();
        LinearLayout sheet = newSheet();
        addSheetHeader(sheet, "转格式", f.getName() + " · 原文件不动，结果存同目录");

        LinearLayout options = Glass.row(this);
        options.setPadding(0, dp(8), 0, 0);
        LinearLayout.LayoutParams olp = Glass.matchWrap();
        olp.topMargin = dp(12);
        sheet.addView(options, olp);
        final List<View> tiles = new ArrayList<>();
        for (int i = 0; i < opts.size(); i++) {
            final FlowConvert.Format fmt = opts.get(i);
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(Glass.glass(this, 22, 0.28f));
            card.setPadding(dp(12), dp(14), dp(12), dp(14));
            card.setGravity(Gravity.CENTER);
            FlowPress.attach(card, 0.92f);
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
                dismissModal(false);
                main.postDelayed(() -> convertAsync(f, fmt), 210);
            });
            options.addView(card, clp);
            tiles.add(card);
        }
        TextView cancel = pillButton("取消", false, Glass.TEXT);
        LinearLayout.LayoutParams clp = Glass.matchWrap();
        clp.topMargin = dp(12);
        cancel.setOnClickListener(v -> dismissModal(true));
        sheet.addView(cancel, clp);

        openModal(sheet, true, true, MODAL_CONTENT, "format", null);
        for (int i = 0; i < tiles.size(); i++) {
            View tile = tiles.get(i);
            tile.setAlpha(0f);
            tile.setTranslationY(dp(16));
            tile.setScaleX(0.90f);
            tile.setScaleY(0.90f);
            tile.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                    .setStartDelay(110 + i * 55L)
                    .setDuration(360).setInterpolator(FlowInterpolators.spring()).start();
        }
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

    private int darker(int color) {
        int r = Color.red(color) * 3 / 4;
        int g = Color.green(color) * 3 / 4;
        int b = Color.blue(color) * 3 / 4;
        return Color.rgb(Math.min(255, r), Math.min(255, g), Math.min(255, b));
    }

    private void showFileMenu(final File f) {
        final boolean dir = f.isDirectory();
        String meta = dir ? ("文件夹 · " + Storage.fmtTime(f.lastModified()))
                : (HubFiles.fmtSize(f.length()) + " · " + Storage.fmtTime(f.lastModified()));
        final List<SheetRow> rows = new ArrayList<>();
        if (!dir) {
            rows.add(new SheetRow("传", "传到电脑", "没连接就先放进中转站", Glass.CYAN, () -> doHaloAction(f, "pc")));
            rows.add(new SheetRow("存", "只暂存到中转站", "不自动发送，稍后手动发", Glass.VIOLET, () -> doHaloAction(f, "stage")));
            if (!FlowConvert.options(f).isEmpty()) {
                rows.add(new SheetRow("转", "转格式", FlowConvert.summary(f), Glass.ORANGE, () -> showFormatOverlay(f)));
            }
            rows.add(new SheetRow("享", "分享", "用其他应用打开或发送", Glass.GREEN, () -> Storage.share(this, f)));
        }
        rows.add(new SheetRow("移", "移动到…", dir ? "选择目标文件夹" : "移到另一个文件夹", Glass.BLUE, () -> pickFolder(f, true)));
        rows.add(new SheetRow("复", "复制到…", "生成一份副本", Glass.TEAL, () -> pickFolder(f, false)));
        rows.add(new SheetRow("名", "重命名", "改个更好找的名字", Glass.INDIGO, () -> renameDialog(f)));
        rows.add(new SheetRow("删", "删除", dir ? "连同里面的内容一起删" : "删掉这个文件", Glass.RED, () -> confirmDelete(f)));
        showActionSheet(f.getName(), meta, rows);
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
        showPrompt("重命名", "给「" + f.getName() + "」换个名字", f.getName(), "新名字", "保存", text -> {
            String name = HubFiles.cleanName(text.trim());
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
        });
    }

    private void confirmDelete(final File f) {
        final String name = f.getName();
        showConfirm("删除「" + name + "」？",
                f.isDirectory() ? "文件夹里的内容也会一起删除，不可恢复。" : "删除后不可恢复。",
                "删除", true, "取消", () -> bg.execute(() -> {
                    boolean ok = Storage.deleteRecursive(f);
                    main.post(() -> {
                        if (isFinishing()) return;
                        toast(ok ? "已删除 " + name : "删除失败");
                        reloadCurrent();
                    });
                }));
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

        TextView hint = Glass.tv(this, "拖到光点上松手 · 松手即执行", 11.5f, 0xE6FFFFFF, false);
        hint.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        hlp.bottomMargin = dp(26);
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
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    return true;
                case DragEvent.ACTION_DRAG_EXITED:
                    setHaloActive(ht, false);
                    return true;
                case DragEvent.ACTION_DROP:
                    File f = haloFile;
                    hideHalo();
                    if (f != null) main.postDelayed(() -> doHaloAction(f, ht.action), 80);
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
        ht.box.animate().cancel();
        ht.box.animate().scaleX(active ? 1.14f : 1f).scaleY(active ? 1.14f : 1f)
                .setDuration(active ? 240 : 320)
                .setInterpolator(FlowInterpolators.spring()).start();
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
        haloOverlay.animate().cancel();
        haloOverlay.setVisibility(View.VISIBLE);
        haloOverlay.setAlpha(0f);
        haloOverlay.animate().alpha(1f).setDuration(150).setInterpolator(FlowInterpolators.smooth()).start();
        for (int i = 0; i < haloTargets.size(); i++) {
            HaloTarget ht = haloTargets.get(i);
            setHaloActive(ht, false);
            ht.box.animate().cancel();
            ht.box.setAlpha(0f);
            ht.box.setScaleX(0.35f);
            ht.box.setScaleY(0.35f);
            int delay = ht.hero ? 0 : 55 + i * 28;
            ht.box.animate().alpha(1f).scaleX(1f).scaleY(1f)
                    .setStartDelay(delay).setDuration(400)
                    .setInterpolator(FlowInterpolators.spring()).start();
        }
    }

    private void hideHalo() {
        if (haloOverlay == null) return;
        haloOverlay.animate().cancel();
        haloOverlay.animate().alpha(0f).setDuration(150).setInterpolator(FlowInterpolators.quick())
                .withEndAction(() -> {
                    if (haloOverlay != null) haloOverlay.setVisibility(View.INVISIBLE);
                }).start();
        for (HaloTarget ht : haloTargets) {
            ht.box.animate().cancel();
            ht.box.animate().scaleX(0.86f).scaleY(0.86f).alpha(0f)
                    .setDuration(140).setInterpolator(FlowInterpolators.quick()).start();
            setHaloActive(ht, false);
        }
        haloFile = null;
        if (fileAdapter != null) fileAdapter.notifyDataSetChanged();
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

    // ================= 玻璃弹层基础设施 =================

    private FrameLayout buildModalOverlay() {
        modalOverlay = new FrameLayout(this);
        modalOverlay.setVisibility(View.GONE);
        modalBackdrop = new ImageView(this);
        modalBackdrop.setScaleType(ImageView.ScaleType.CENTER_CROP);
        modalOverlay.addView(modalBackdrop, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        modalScrim = new View(this);
        modalScrim.setBackgroundColor(0x300B1220);
        modalScrim.setOnClickListener(v -> {
            if (modalKind == MODAL_LOADING || !modalCancelable) return;
            dismissModal(true);
        });
        modalOverlay.addView(modalScrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return modalOverlay;
    }

    /** 打开玻璃弹层：底部单/卡片用 bottom=true（弹簧上滑），提示/确认用居中弹簧展开。 */
    private void openModal(View content, boolean bottom, boolean cancelable,
                           int kind, String tag, Runnable onDismiss) {
        if (modalOverlay == null || root == null) return;
        modalOverlay.animate().cancel();
        if (modalCurrent != null) modalCurrent.animate().cancel();

        // 先把当前真实画面（含极光与文件）抓下来做磨砂，叠在弹层后面 —— 弹层里能透出真实模糊内容
        // 若上一个弹层还在淡出，抓图前先把它藏掉，避免把旧弹层的残影烤进磨砂里
        boolean oldVisible = modalOverlay.getVisibility() == View.VISIBLE;
        if (oldVisible) modalOverlay.setVisibility(View.GONE);
        Bitmap snap = FlowBlur.snapshot(root);
        Bitmap frosted = FlowBlur.frost(snap, 7);
        if (snap != null && snap != frosted) snap.recycle();
        if (frosted != null && modalBackdrop != null) modalBackdrop.setImageBitmap(frosted);

        modalOverlay.removeAllViews();
        if (modalBackdrop != null) {
            modalBackdrop.setAlpha(1f);
            modalOverlay.addView(modalBackdrop, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        if (modalScrim != null) {
            modalOverlay.addView(modalScrim, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        content.setClickable(true);
        FrameLayout.LayoutParams lp;
        if (bottom) {
            lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM);
            lp.leftMargin = dp(8);
            lp.rightMargin = dp(8);
            lp.bottomMargin = dp(10);
        } else {
            lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER);
            lp.leftMargin = dp(22);
            lp.rightMargin = dp(22);
        }
        modalOverlay.addView(content, lp);

        modalCurrent = content;
        modalKind = kind;
        modalTag = tag == null ? "" : tag;
        modalCancelable = cancelable;
        modalDismissAction = onDismiss;

        modalOverlay.setVisibility(View.VISIBLE);
        modalOverlay.setAlpha(0f);
        modalOverlay.animate().alpha(1f).setDuration(170)
                .setInterpolator(FlowInterpolators.smooth()).start();
        content.animate().cancel();
        if (bottom) {
            content.setTranslationY(dp(96));
            content.setAlpha(0.65f);
            content.animate().translationY(0f).alpha(1f)
                    .setDuration(420).setInterpolator(FlowInterpolators.spring()).start();
        } else {
            content.setScaleX(0.84f);
            content.setScaleY(0.84f);
            content.setAlpha(0f);
            content.animate().scaleX(1f).scaleY(1f).alpha(1f)
                    .setDuration(400).setInterpolator(FlowInterpolators.spring()).start();
        }
    }

    private void dismissModal(boolean notifyDismiss) {
        if (modalOverlay == null || modalKind == MODAL_NONE) return;
        final View content = modalCurrent;
        final Runnable cb = notifyDismiss ? modalDismissAction : null;
        modalKind = MODAL_NONE;
        modalTag = "";
        modalCancelable = false;
        modalDismissAction = null;
        modalCurrent = null;
        hideKeyboard();
        if (content != null) {
            content.animate().cancel();
            content.animate().alpha(0f).translationY(dp(optionalBottomShift(content)))
                    .scaleX(0.96f).scaleY(0.96f)
                    .setDuration(160).setInterpolator(FlowInterpolators.quick()).start();
        }
        modalOverlay.animate().cancel();
        modalOverlay.animate().alpha(0f).setDuration(170).setInterpolator(FlowInterpolators.quick())
                .withEndAction(() -> {
                    if (modalOverlay != null && modalKind == MODAL_NONE) {
                        modalOverlay.setVisibility(View.GONE);
                        modalOverlay.removeAllViews();
                    }
                }).start();
        if (cb != null) main.post(cb);
    }

    private int optionalBottomShift(View content) {
        ViewGroup.LayoutParams p = content.getLayoutParams();
        if (p instanceof FrameLayout.LayoutParams) {
            int g = ((FrameLayout.LayoutParams) p).gravity;
            if ((g & Gravity.BOTTOM) == Gravity.BOTTOM) return dp(40);
        }
        return 0;
    }

    private LinearLayout newSheet() {
        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(Glass.glass(this, 30, 0.44f));
        sheet.setPadding(dp(16), dp(9), dp(16), dp(18));
        sheet.setClickable(true);
        sheet.setElevation(dp(18));
        View grab = new View(this);
        grab.setBackground(Glass.circle(this, 0x520B1220));
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(dp(38), dp(4));
        glp.gravity = Gravity.CENTER_HORIZONTAL;
        glp.bottomMargin = dp(10);
        sheet.addView(grab, glp);
        return sheet;
    }

    private void addSheetHeader(LinearLayout sheet, String title, String sub) {
        TextView t = Glass.tv(this, title, 20, Glass.TEXT, true);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        sheet.addView(t, Glass.matchWrap());
        if (sub != null && !sub.isEmpty()) {
            TextView s = Glass.tv(this, sub, 11.5f, Glass.SUB, false);
            s.setPadding(0, dp(4), 0, 0);
            s.setSingleLine(true);
            s.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            sheet.addView(s, Glass.matchWrap());
        }
    }

    private void showActionSheet(String title, String sub, List<SheetRow> rows) {
        hideKeyboard();
        LinearLayout sheet = newSheet();
        addSheetHeader(sheet, title, sub);
        View spacer = new View(this);
        sheet.addView(spacer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(8)));
        for (SheetRow sr : rows) {
            final Runnable act = sr.action;
            LinearLayout row = Glass.row(this);
            row.setBackground(null);
            row.setPadding(dp(8), dp(9), dp(8), dp(9));
            FlowPress.attach(row, 0.985f);
            TextView badge = Glass.tv(this, sr.glyph, 14, Color.WHITE, true);
            badge.setGravity(Gravity.CENTER);
            badge.setBackground(Glass.badge(this, sr.color, darker(sr.color)));
            row.addView(badge, new LinearLayout.LayoutParams(dp(36), dp(36)));
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView t = Glass.tv(this, sr.label, 14, "删除".equals(sr.label) ? Glass.RED : Glass.TEXT, true);
            TextView s = Glass.tv(this, sr.sub, 10.5f, Glass.SUB, false);
            s.setPadding(0, dp(1), 0, 0);
            col.addView(t);
            col.addView(s);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            clp.leftMargin = dp(10);
            row.addView(col, clp);
            row.setOnClickListener(v -> {
                dismissModal(false);
                main.postDelayed(act, 210);
            });
            sheet.addView(row, Glass.matchWrap());
        }
        TextView cancel = pillButton("取消", false, Glass.TEXT);
        LinearLayout.LayoutParams clp = Glass.matchWrap();
        clp.topMargin = dp(10);
        cancel.setOnClickListener(v -> dismissModal(true));
        sheet.addView(cancel, clp);
        openModal(sheet, true, true, MODAL_CONTENT, "sheet", null);
    }

    private EditText flowEdit(String hint, String initial) {
        EditText e = new EditText(this);
        e.setBackground(Glass.glass(this, 18, 0.26f));
        e.setPadding(dp(14), dp(12), dp(14), dp(12));
        e.setTextColor(Glass.TEXT);
        e.setHintTextColor(Glass.FAINT);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT);
        e.setHint(hint);
        if (initial != null) {
            e.setText(initial);
            e.setSelection(e.length());
        }
        e.setHighlightColor(0x330A84FF);
        if (Build.VERSION.SDK_INT >= 29) e.setTextCursorDrawable(cursorDrawable());
        return e;
    }

    private void showPrompt(String title, String sub, String initial, String hint,
                            String positive, TextSubmit cb) {
        LinearLayout sheet = newSheet();
        addSheetHeader(sheet, title, sub);
        final EditText input = flowEdit(hint, initial);
        LinearLayout.LayoutParams ilp = Glass.matchWrap();
        ilp.topMargin = dp(14);
        sheet.addView(input, ilp);
        TextView ok = pillButton(positive, true, Glass.BLUE);
        ok.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        ok.setPadding(dp(16), dp(13), dp(16), dp(13));
        LinearLayout.LayoutParams olp = Glass.matchWrap();
        olp.topMargin = dp(12);
        ok.setOnClickListener(v -> {
            String text = input.getText().toString();
            hideKeyboard();
            dismissModal(false);
            main.postDelayed(() -> cb.onText(text), 200);
        });
        sheet.addView(ok, olp);
        TextView cancel = pillButton("取消", false, Glass.TEXT);
        LinearLayout.LayoutParams clp = Glass.matchWrap();
        clp.topMargin = dp(8);
        cancel.setOnClickListener(v -> dismissModal(true));
        sheet.addView(cancel, clp);
        openModal(sheet, true, true, MODAL_CONTENT, "prompt", null);
        input.requestFocus();
        main.postDelayed(() -> {
            try {
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
            } catch (Exception ignored) {
            }
        }, 280);
    }

    private void showConfirm(String title, String message, String positive, boolean destructive,
                             String cancelLabel, Runnable onOk) {
        hideKeyboard();
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Glass.glass(this, 30, 0.46f));
        card.setPadding(dp(22), dp(20), dp(22), dp(18));
        card.setClickable(true);
        card.setElevation(dp(18));

        TextView t = Glass.tv(this, title, 18, Glass.TEXT, true);
        t.setLineSpacing(dp(1), 1f);
        card.addView(t, Glass.matchWrap());
        TextView m = Glass.tv(this, message, 13, Glass.SUB, false);
        m.setPadding(0, dp(8), 0, 0);
        m.setLineSpacing(dp(3), 1f);
        card.addView(m, Glass.matchWrap());

        LinearLayout btns = Glass.row(this);
        LinearLayout.LayoutParams blp = Glass.matchWrap();
        blp.topMargin = dp(18);
        card.addView(btns, blp);

        if (cancelLabel != null) {
            TextView cancel = pillButton(cancelLabel, false, Glass.TEXT);
            cancel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            cancel.setPadding(dp(14), dp(12), dp(14), dp(12));
            cancel.setOnClickListener(v -> dismissModal(true));
            btns.addView(cancel, Glass.weight(1f));
        }
        TextView ok = Glass.tv(this, positive, 13.5f, Color.WHITE, true);
        ok.setGravity(Gravity.CENTER);
        ok.setPadding(dp(14), dp(12), dp(14), dp(12));
        ok.setBackground(destructive ? Glass.tinted(this, 20, Glass.RED, 0.78f) : Glass.accent(this, 20));
        FlowPress.attach(ok, 0.93f);
        ok.setOnClickListener(v -> {
            dismissModal(false);
            if (onOk != null) main.postDelayed(onOk, 180);
        });
        LinearLayout.LayoutParams okLp = cancelLabel != null
                ? new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                : Glass.matchWrap();
        if (cancelLabel != null) okLp.leftMargin = dp(8);
        btns.addView(ok, okLp);
        openModal(card, false, true, MODAL_CONTENT, "confirm", null);
    }

    private void showAlert(String title, String message) {
        showConfirm(title, message, "知道了", false, null, null);
    }

    private void showLoading(String message) {
        hideKeyboard();
        LinearLayout capsule = Glass.row(this);
        capsule.setBackground(Glass.glass(this, 26, 0.52f));
        capsule.setPadding(dp(18), dp(14), dp(20), dp(14));
        capsule.setElevation(dp(18));
        FlowSpinner sp = new FlowSpinner(this);
        capsule.addView(sp, new LinearLayout.LayoutParams(dp(24), dp(24)));
        TextView tv = Glass.tv(this, message, 13.5f, Glass.TEXT, true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.leftMargin = dp(10);
        capsule.addView(tv, tlp);
        openModal(capsule, false, false, MODAL_LOADING, "loading", null);
    }

    private void hideLoading() {
        if (modalKind == MODAL_LOADING) dismissModal(false);
    }

    private int findViewIndex(LinearLayout parent, View child) {
        for (int i = 0; i < parent.getChildCount(); i++) {
            if (parent.getChildAt(i) == child) return i;
        }
        return -1;
    }

    // ================= 流转控制台 =================

    private FrameLayout buildDeckOverlay() {
        deckOverlay = new FrameLayout(this);
        deckOverlay.setVisibility(View.GONE);
        deckBackdrop = new ImageView(this);
        deckBackdrop.setScaleType(ImageView.ScaleType.CENTER_CROP);
        deckOverlay.addView(deckBackdrop, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        View scrim = new View(this);
        scrim.setBackgroundColor(0x330B1220);
        scrim.setOnClickListener(v -> hideDeck());
        deckOverlay.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        deckSheet = new LinearLayout(this);
        deckSheet.setOrientation(LinearLayout.VERTICAL);
        deckSheet.setBackground(Glass.glass(this, 32, 0.44f));
        deckSheet.setElevation(dp(18));
        deckSheet.setClickable(true);
        deckSheet.setPadding(dp(4), dp(9), dp(4), dp(4));

        View grab = new View(this);
        grab.setBackground(Glass.circle(this, 0x520B1220));
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(dp(38), dp(4));
        glp.gravity = Gravity.CENTER_HORIZONTAL;
        glp.bottomMargin = dp(6);
        deckSheet.addView(grab, glp);

        deckScroll = new ScrollView(this);
        deckScroll.setVerticalScrollBarEnabled(false);
        deckScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        deckScroll.setClipToPadding(false);
        deckBox = new LinearLayout(this);
        deckBox.setOrientation(LinearLayout.VERTICAL);
        deckBox.setPadding(dp(16), dp(8), dp(16), dp(20));
        deckScroll.addView(deckBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        deckSheet.addView(deckScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        int h = (int) (getResources().getDisplayMetrics().heightPixels * 0.80f);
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
        Bitmap snap = FlowBlur.snapshot(root);
        Bitmap frosted = FlowBlur.frost(snap, 7);
        if (snap != null && snap != frosted) snap.recycle();
        if (frosted != null && deckBackdrop != null) deckBackdrop.setImageBitmap(frosted);
        deckOverlay.animate().cancel();
        deckSheet.animate().cancel();
        deckOverlay.setVisibility(View.VISIBLE);
        deckOverlay.setAlpha(0f);
        deckSheet.setTranslationY(dp(94));
        deckSheet.setAlpha(0.65f);
        refreshDeck();
        deckOverlay.animate().alpha(1f).setDuration(190)
                .setInterpolator(FlowInterpolators.smooth()).start();
        deckSheet.animate().translationY(0f).alpha(1f).setDuration(430)
                .setInterpolator(FlowInterpolators.spring()).start();
    }

    private void hideDeck() {
        if (deckOverlay == null || deckOverlay.getVisibility() != View.VISIBLE) return;
        deckOverlay.animate().cancel();
        deckSheet.animate().cancel();
        deckOverlay.animate().alpha(0f).setDuration(160).setInterpolator(FlowInterpolators.quick())
                .withEndAction(() -> {
                    if (deckOverlay != null) deckOverlay.setVisibility(View.GONE);
                }).start();
        deckSheet.animate().translationY(dp(70)).alpha(0.7f).setDuration(200)
                .setInterpolator(FlowInterpolators.quick()).start();
        main.postDelayed(this::refreshAll, 220);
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
        TextView t = Glass.tv(this, text, 13f, accent ? Color.WHITE : textColor, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(14), dp(9), dp(14), dp(9));
        t.setBackground(accent ? Glass.accent(this, 19) : Glass.glass(this, 19, 0.32f));
        FlowPress.attach(t, 0.93f);
        return t;
    }

    private void buildDeckHeader(LinearLayout box, String title, String action, Runnable onAction) {
        LinearLayout head = Glass.row(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView kicker = Glass.tv(this, "F L O W", 9.5f, Glass.BLUE, true);
        kicker.setLetterSpacing(0.16f);
        col.addView(kicker);
        TextView tv = Glass.tv(this, title, 23, Glass.TEXT, true);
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
            main.postDelayed(this::beginConnectFlow, 220);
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
            main.postDelayed(() -> startActivity(new Intent(MainActivity.this, RemoteActivity.class)), 220);
        });
        cbtns.addView(remote, rlp);
        conn.addView(cbtns);
        deckBox.addView(conn);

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
        FlowSwitch sw = new FlowSwitch(this);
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
                main.postDelayed(() -> Storage.open(MainActivity.this, f), 220);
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
        track.setBackground(Glass.circle(this, 0x260B1220));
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
            deckDlFill.animate().scaleX(pct >= 0 ? Math.max(0.02f, pct / 100f) : 0.18f)
                    .setDuration(220).setInterpolator(FlowInterpolators.smooth()).start();
        }
    }

    private void addDeckStageCard(List<StageItem> stages) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Glass.glass(this, 22, 0.26f));
        card.setPadding(dp(4), dp(4), dp(4), dp(4));
        for (int i = 0; i < stages.size(); i++) {
            final StageItem s = stages.get(i);
            LinearLayout row = Glass.row(this);
            row.setBackground(null);
            row.setPadding(dp(9), dp(9), dp(7), dp(9));
            FlowPress.attach(row, 0.985f);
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
                line.setBackgroundColor(0x1A0B1220);
                LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.5f)));
                llp.leftMargin = dp(52);
                card.addView(line, llp);
            }
        }
        deckBox.addView(card, Glass.matchWrap());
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
        card.setBackground(Glass.glass(this, 22, 0.24f));
        card.setPadding(dp(12), dp(11), dp(12), dp(12));
        LinearLayout top = Glass.row(this);
        TextView ic = Glass.tv(this, "✋", 19, Glass.TEXT, false);
        top.addView(ic, Glass.weight(1f));
        FlowSwitch sw = new FlowSwitch(this);
        sw.setChecked(GestureOverlayService.running);
        sw.setOnCheckedChangeListener((b, checked) -> {
            if (checked) startGestureWithPermission();
            else stopGestureBg();
            main.postDelayed(this::refreshDeck, 300);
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
        card.setBackground(Glass.glass(this, 22, 0.24f));
        card.setPadding(dp(12), dp(11), dp(12), dp(12));
        LinearLayout top = Glass.row(this);
        TextView ic = Glass.tv(this, "拖", 17, Glass.TEXT, true);
        top.addView(ic, Glass.weight(1f));
        FlowSwitch sw = new FlowSwitch(this);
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
        hc.addView(Glass.tv(this, "设置", 23, Glass.TEXT, true));
        head.addView(hc, hclp);
        deckBox.addView(head, Glass.matchWrap());

        HubService svc = HubService.shared;
        boolean online = svc != null && svc.isOnline();
        boolean paired = prefs.hasPeer();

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
            main.postDelayed(this::beginConnectFlow, 220);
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
            main.postDelayed(() -> startActivity(new Intent(MainActivity.this, RemoteActivity.class)), 220);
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
        FlowSwitch sw = new FlowSwitch(this);
        sw.setChecked(GestureOverlayService.running);
        sw.setOnCheckedChangeListener((b, checked) -> {
            if (checked) startGestureWithPermission();
            else stopGestureBg();
            main.postDelayed(this::refreshDeck, 300);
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
            main.postDelayed(() -> startActivity(new Intent(MainActivity.this, GestureActivity.class)), 220);
        });
        gbtns.addView(fg, flp);
        gest.addView(gbtns);
        TextView privacy = Glass.tv(this, "只认手不认脸：画面只在本机处理，不显示、不保存、不传电脑；识别前先把脸形区域清零。",
                10.5f, Glass.SUB, false);
        privacy.setPadding(0, dp(10), 0, 0);
        privacy.setLineSpacing(dp(2), 1f);
        gest.addView(privacy);
        deckBox.addView(gest);

        LinearLayout about = Glass.panelCard(this);
        LinearLayout.LayoutParams alp = Glass.matchWrap();
        alp.topMargin = dp(10);
        about.setLayoutParams(alp);
        DeviceReg reg = DeviceReg.get(this);
        about.addView(Glass.tv(this, "终 · 光流 " + reg.appVersion, 13.5f, Glass.TEXT, true));
        TextView ab = Glass.tv(this, "局域网 · 后量子加密 · 文件只在你的设备之间\n" + reg.summary()
                + "\nAPK " + reg.appVersion + " · 透明液态玻璃界面", 10.5f, Glass.SUB, false);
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
                    startActivityForResult(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION), REQ_STORAGE);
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
            main.postDelayed(this::refreshAll, 300);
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
        main.postDelayed(this::refreshAll, 300);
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
        showPrompt("手机在电脑上显示的名字", "配对后电脑端会这样称呼这台手机",
                prefs.deviceName(), "手机名字", "保存", text -> {
                    String n = text.trim();
                    if (n.isEmpty()) {
                        toast("名字不能为空");
                        return;
                    }
                    prefs.setDeviceName(n);
                    toast("设备名已保存");
                    startService(new Intent(this, HubService.class).setAction(HubService.ACTION_RECONNECT));
                    refreshAll();
                });
    }

    // ================= 连接 / 配对 =================

    private void beginConnectFlow() {
        showLoading("正在找同一 Wi-Fi 下的电脑…");
        new Thread(() -> {
            List<HubDiscovery.Found> list = HubDiscovery.discover(this, 1700);
            runOnUiThread(() -> {
                hideLoading();
                if (isFinishing()) return;
                showPickDialog(list);
            });
        }, "hub-discover").start();
    }

    private void showPickDialog(List<HubDiscovery.Found> list) {
        final List<SheetRow> rows = new ArrayList<>();
        for (HubDiscovery.Found f : list) {
            rows.add(new SheetRow("脑", f.name, f.addr + " · 局域网", Glass.VIOLET,
                    () -> pairTo(f.addr, f.port)));
        }
        rows.add(new SheetRow("IP", "手动输入 IP…", "找不到时直接填电脑地址", Glass.BLUE, this::manualIpDialog));
        String sub = list.isEmpty() ? "没找到电脑，可手动输入 IP 或确认同一 Wi-Fi" : "同一 Wi-Fi · 后量子加密 · 配对一次自动连";
        showActionSheet(list.isEmpty() ? "没找到电脑" : "选择电脑", sub, rows);
    }

    private void manualIpDialog() {
        showPrompt("电脑的 IP 地址", "例如 192.168.1.5 或 192.168.1.5:47655",
                "", "192.168.1.5", "连接", raw -> {
                    String text = raw.trim();
                    if (text.isEmpty()) {
                        toast("IP 不能为空");
                        return;
                    }
                    String host = text;
                    int port = HubDiscovery.TCP_PORT;
                    int colon = text.lastIndexOf(':');
                    if (colon > 0 && text.indexOf(':') == colon) {
                        host = text.substring(0, colon).trim();
                        try {
                            port = Integer.parseInt(text.substring(colon + 1).trim());
                        } catch (Exception ignored) {
                        }
                    }
                    if (!host.isEmpty()) pairTo(host, port);
                });
    }

    private void pairTo(String host, int port) {
        final String oldHost = prefs.peerHost();
        final int oldPort = prefs.peerPort();
        final boolean hadPeer = prefs.hasPeer();
        final String oldId = prefs.peerId();
        prefs.setTarget(host, port);
        showLoading("正在连接 " + host + "…");
        new Thread(() -> {
            try {
                HubConn c = HubConn.connect(host, port, prefs.identity(), prefs.deviceName(), prefs, this::askPairBlocking);
                String name = c.serverName;
                boolean pairedNow = c.pairedNow;
                c.close();
                runOnUiThread(() -> {
                    hideLoading();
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
                    hideLoading();
                    if (isFinishing()) return;
                    showAlert("连接失败", msg);
                });
            }
        }, "hub-pair").start();
    }

    private boolean askPairBlocking(String name, String sas, String sid) {
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        final AtomicBoolean ok = new AtomicBoolean(false);
        final AtomicBoolean done = new AtomicBoolean(false);
        final String code;
        if (sas != null && sas.length() == 6) code = sas.substring(0, 3) + " " + sas.substring(3);
        else code = sas == null ? "------" : sas;
        runOnUiThread(() -> {
            if (isFinishing()) {
                latch.countDown();
                return;
            }
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(Glass.glass(this, 30, 0.46f));
            card.setPadding(dp(22), dp(20), dp(22), dp(18));
            card.setClickable(true);
            card.setElevation(dp(18));
            TextView kicker = Glass.tv(this, "P A I R · 后量子配对", 9.5f, Glass.BLUE, true);
            kicker.setLetterSpacing(0.08f);
            card.addView(kicker);
            TextView title = Glass.tv(this, "配对电脑", 20, Glass.TEXT, true);
            title.setPadding(0, dp(4), 0, 0);
            card.addView(title);
            TextView comp = Glass.tv(this, "电脑：" + name, 13.5f, Glass.TEXT, true);
            comp.setPadding(0, dp(10), 0, 0);
            card.addView(comp);
            TextView codeView = Glass.tv(this, code, 30, Glass.BLUE, true);
            codeView.setGravity(Gravity.CENTER);
            codeView.setLetterSpacing(0.12f);
            codeView.setBackground(Glass.glass(this, 22, 0.26f));
            codeView.setPadding(dp(14), dp(14), dp(14), dp(14));
            LinearLayout.LayoutParams clp = Glass.matchWrap();
            clp.topMargin = dp(12);
            card.addView(codeView, clp);
            TextView msg = Glass.tv(this, "请确认电脑屏幕上显示相同的 6 位数字。\n确认一次后会记住这台电脑，以后自动连接。",
                    12.5f, Glass.SUB, false);
            msg.setPadding(0, dp(10), 0, 0);
            msg.setLineSpacing(dp(3), 1f);
            card.addView(msg, Glass.matchWrap());
            LinearLayout btns = Glass.row(this);
            LinearLayout.LayoutParams blp = Glass.matchWrap();
            blp.topMargin = dp(16);
            card.addView(btns, blp);
            TextView cancel = pillButton("取消", false, Glass.TEXT);
            cancel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            cancel.setPadding(dp(12), dp(12), dp(12), dp(12));
            cancel.setOnClickListener(v -> {
                if (done.compareAndSet(false, true)) latch.countDown();
                dismissModal(false);
            });
            btns.addView(cancel, Glass.weight(1f));
            TextView okBtn = pillButton("一致，配对", true, Glass.BLUE);
            okBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            okBtn.setPadding(dp(12), dp(12), dp(12), dp(12));
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.25f);
            olp.leftMargin = dp(8);
            okBtn.setOnClickListener(v -> {
                if (done.compareAndSet(false, true)) {
                    ok.set(true);
                    latch.countDown();
                }
                dismissModal(false);
            });
            btns.addView(okBtn, olp);
            openModal(card, false, false, MODAL_CONTENT, "pair", () -> {
                if (done.compareAndSet(false, true)) latch.countDown();
            });
        });
        try {
            latch.await(180, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
        return ok.get();
    }

    private void confirmUnpair() {
        showConfirm("取消配对？",
                "这台手机会忘记「" + prefs.peerName() + "」。电脑端若仍保留记录，下次连接时电脑会再问一次。",
                "取消配对", true, "算了", () -> {
                    prefs.clearPeer();
                    if (HubService.shared != null) HubService.shared.hideOverlay();
                    startService(new Intent(this, HubService.class).setAction(HubService.ACTION_RECONNECT));
                    refreshAll();
                });
    }

    // ================= 自绘玻璃提示 =================

    private FrameLayout buildToastLayer() {
        toastLayer = new FrameLayout(this);
        toastLayer.setClickable(false);
        toastLayer.setFocusable(false);
        flowToast = Glass.tv(this, "", 13, Glass.TEXT, true);
        flowToast.setGravity(Gravity.CENTER);
        flowToast.setBackground(Glass.glass(this, 24, 0.62f));
        flowToast.setPadding(dp(16), dp(10), dp(16), dp(10));
        flowToast.setElevation(dp(14));
        flowToast.setMaxWidth(dp(330));
        flowToast.setVisibility(View.INVISIBLE);
        flowToast.setAlpha(0f);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = dp(54);
        lp.leftMargin = dp(20);
        lp.rightMargin = dp(20);
        toastLayer.addView(flowToast, lp);
        return toastLayer;
    }

    private void showToast(String msg) {
        if (flowToast == null || msg == null || msg.isEmpty()) return;
        if (toastHide != null) main.removeCallbacks(toastHide);
        flowToast.animate().cancel();
        flowToast.setText(msg);
        flowToast.setVisibility(View.VISIBLE);
        flowToast.setAlpha(0f);
        flowToast.setTranslationY(-dp(14));
        flowToast.setScaleX(0.90f);
        flowToast.setScaleY(0.90f);
        flowToast.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                .setDuration(360).setInterpolator(FlowInterpolators.spring()).start();
        toastHide = () -> {
            if (flowToast == null) return;
            flowToast.animate().cancel();
            flowToast.animate().alpha(0f).translationY(-dp(10)).scaleX(0.94f).scaleY(0.94f)
                    .setDuration(190).setInterpolator(FlowInterpolators.quick())
                    .withEndAction(() -> {
                        if (flowToast != null) flowToast.setVisibility(View.INVISIBLE);
                    }).start();
        };
        main.postDelayed(toastHide, 2400);
    }
}