package dev.fmnr.hub;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** 透明玻璃文件夹选择页：用于「移动到…」「复制到…」。返回所选目录的绝对路径。 */
public class FolderPickerActivity extends Activity implements FlowNotice.Host {
    public static final String EXTRA_START = "start";
    public static final String EXTRA_RESULT_PATH = "path";

    private File current;
    private File startRoot;
    private FrameLayout frame;
    private TextView crumb;
    private TextView empty;
    private ListView list;
    private final List<File> items = new ArrayList<>();
    private DirAdapter adapter;
    private final Handler main = new Handler(Looper.getMainLooper());

    // 新建文件夹玻璃弹层
    private FrameLayout modal;
    private ImageView modalBackdrop;
    private View modalSheet;
    private EditText modalInput;
    private boolean modalOpen = false;

    // 玻璃提示
    private TextView toastView;
    private Runnable toastHide;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        applyWindow();
        String start = getIntent() != null ? getIntent().getStringExtra(EXTRA_START) : null;
        List<Storage.Volume> vols = Storage.volumes(this);
        File chosen = start != null && new File(start).isDirectory() ? new File(start) : null;
        startRoot = vols.isEmpty() ? new File("/") : vols.get(0).root;
        if (chosen != null) {
            // 以「当前起始目录所在的存储卷」为根，SD 卡等第二存储也能正常向上返回
            for (Storage.Volume v : vols) {
                if (chosen.getAbsolutePath().equals(v.root.getAbsolutePath())
                        || chosen.getAbsolutePath().startsWith(v.root.getAbsolutePath() + File.separator)) {
                    startRoot = v.root;
                    break;
                }
            }
        }
        current = chosen != null ? chosen : startRoot;
        if (startRoot == null) startRoot = current;
        setContentView(build());
        load(current);
    }

    private void applyWindow() {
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
    }

    @Override
    protected void onResume() {
        super.onResume();
        FlowNotice.setHost(this);
    }

    @Override
    protected void onPause() {
        FlowNotice.clearHost(this);
        super.onPause();
    }

    @Override
    public void showNotice(String msg) {
        showToast(msg);
    }

    private int dp(float v) {
        return Glass.dp(this, v);
    }

    private Drawable cursorDrawable() {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setColor(Glass.BLUE);
        g.setSize(Math.max(2, dp(2)), dp(22));
        return g;
    }

    private View build() {
        frame = new FrameLayout(this);
        frame.addView(new FlowBackgroundView(this), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(8), dp(16), dp(14));

        LinearLayout head = Glass.row(this);
        TextView back = Glass.tv(this, "←", 17, Glass.TEXT, true);
        back.setGravity(Gravity.CENTER);
        back.setBackground(Glass.glass(this, 19, 0.34f));
        FlowPress.attach(back, 0.88f);
        back.setOnClickListener(v -> finish());
        head.addView(back, new LinearLayout.LayoutParams(dp(38), dp(38)));
        TextView title = Glass.tv(this, "选择文件夹", 22, Glass.TEXT, true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(12);
        head.addView(title, tlp);
        TextView newDir = Glass.tv(this, "＋ 新建", 12.5f, Glass.TEXT, true);
        newDir.setGravity(Gravity.CENTER);
        newDir.setPadding(dp(13), dp(9), dp(13), dp(9));
        newDir.setBackground(Glass.glass(this, 19, 0.34f));
        FlowPress.attach(newDir, 0.92f);
        newDir.setOnClickListener(v -> showNewDirSheet());
        head.addView(newDir);
        root.addView(head, Glass.matchWrap());

        LinearLayout pathBar = Glass.row(this);
        pathBar.setBackground(Glass.glass(this, 20, 0.28f));
        pathBar.setPadding(dp(12), dp(8), dp(8), dp(8));
        LinearLayout.LayoutParams plp = Glass.matchWrap();
        plp.topMargin = dp(12);
        root.addView(pathBar, plp);
        crumb = Glass.tv(this, "", 11.5f, Glass.SUB, false);
        crumb.setSingleLine(true);
        crumb.setEllipsize(TextUtils.TruncateAt.START);
        pathBar.addView(crumb, Glass.weight(1f));
        TextView up = Glass.tv(this, "↑ 上一级", 12, Glass.TEXT, true);
        up.setGravity(Gravity.CENTER);
        up.setPadding(dp(10), dp(6), dp(10), dp(6));
        up.setBackground(Glass.glass(this, 15, 0.30f));
        FlowPress.attach(up, 0.9f);
        up.setOnClickListener(v -> {
            File p = current == null ? null : current.getParentFile();
            if (p != null && current.getAbsolutePath().startsWith(startRoot.getAbsolutePath())
                    && !current.getAbsolutePath().equals(startRoot.getAbsolutePath())) {
                load(p);
            }
        });
        pathBar.addView(up);
        root.addView(pathBar, Glass.matchWrap());

        FrameLayout listBox = new FrameLayout(this);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        llp.topMargin = dp(6);
        root.addView(listBox, llp);

        list = new ListView(this);
        list.setDivider(new android.graphics.drawable.InsetDrawable(
                new android.graphics.drawable.ColorDrawable(0x1A0B1220), dp(62), 0, 0, 0));
        list.setDividerHeight(Math.max(1, dp(0.5f)));
        list.setClipToPadding(false);
        list.setPadding(0, dp(4), 0, dp(8));
        list.setSelector(new android.graphics.drawable.ColorDrawable(0x00000000));
        list.setVerticalScrollBarEnabled(false);
        list.setOverScrollMode(View.OVER_SCROLL_NEVER);
        list.setBackground(null);
        list.setCacheColorHint(0x00000000);
        adapter = new DirAdapter();
        list.setAdapter(adapter);
        listBox.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        empty = Glass.tv(this, "这里没有子文件夹\n可以直接选择当前文件夹", 13, Glass.SUB, false);
        empty.setGravity(Gravity.CENTER);
        empty.setLineSpacing(dp(4), 1f);
        empty.setBackground(Glass.glass(this, 24, 0.26f));
        empty.setPadding(dp(22), dp(18), dp(22), dp(18));
        empty.setVisibility(View.GONE);
        FrameLayout.LayoutParams elp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        elp.leftMargin = dp(8);
        elp.rightMargin = dp(8);
        empty.setLayoutParams(elp);
        listBox.addView(empty);

        TextView choose = Glass.tv(this, "选这个文件夹", 15, 0xFFFFFFFF, true);
        choose.setGravity(Gravity.CENTER);
        choose.setPadding(0, dp(14), 0, dp(14));
        choose.setBackground(Glass.accent(this, 24));
        FlowPress.attach(choose, 0.96f);
        choose.setOnClickListener(v -> {
            Intent data = new Intent();
            data.putExtra(EXTRA_RESULT_PATH, current.getAbsolutePath());
            setResult(RESULT_OK, data);
            finish();
        });
        LinearLayout.LayoutParams clp = Glass.matchWrap();
        clp.topMargin = dp(10);
        root.addView(choose, clp);

        frame.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        buildModal();
        buildToast();
        return frame;
    }

    private void load(File dir) {
        if (dir == null || !dir.isDirectory()) return;
        current = dir;
        crumb.setText(Storage.humanPath(dir));
        items.clear();
        items.addAll(Storage.childDirs(dir));
        adapter.notifyDataSetChanged();
        if (items.isEmpty()) {
            empty.setVisibility(View.VISIBLE);
            list.setVisibility(View.INVISIBLE);
        } else {
            empty.setVisibility(View.GONE);
            list.setVisibility(View.VISIBLE);
            list.setSelection(0);
        }
    }

    // ================= 新建文件夹弹层 =================

    private void buildModal() {
        modal = new FrameLayout(this);
        modal.setVisibility(View.GONE);
        modalBackdrop = new ImageView(this);
        modalBackdrop.setScaleType(ImageView.ScaleType.CENTER_CROP);
        modal.addView(modalBackdrop, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        View scrim = new View(this);
        scrim.setBackgroundColor(0x360B1220);
        scrim.setOnClickListener(v -> dismissNewDir());
        modal.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        frame.addView(modal, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void showNewDirSheet() {
        if (modalOpen) return;
        modalOpen = true;
        modal.removeAllViews();
        modal.addView(modalBackdrop, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        View scrim = new View(this);
        scrim.setBackgroundColor(0x360B1220);
        scrim.setOnClickListener(v -> dismissNewDir());
        modal.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        Bitmap snap = FlowBlur.snapshot(frame);
        Bitmap frosted = FlowBlur.frost(snap, 7);
        if (snap != null && snap != frosted) snap.recycle();
        if (frosted != null) modalBackdrop.setImageBitmap(frosted);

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

        TextView title = Glass.tv(this, "新建文件夹", 20, Glass.TEXT, true);
        sheet.addView(title, Glass.matchWrap());
        TextView sub = Glass.tv(this, "建在当前：", 11.5f, Glass.SUB, false);
        sub.setPadding(0, dp(4), 0, 0);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.START);
        sub.setText("建在当前：" + Storage.humanPath(current));
        sheet.addView(sub, Glass.matchWrap());

        modalInput = new EditText(this);
        modalInput.setBackground(Glass.glass(this, 18, 0.26f));
        modalInput.setPadding(dp(14), dp(12), dp(14), dp(12));
        modalInput.setTextColor(Glass.TEXT);
        modalInput.setHintTextColor(Glass.FAINT);
        modalInput.setHint("新文件夹名称");
        modalInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        modalInput.setSingleLine(true);
        modalInput.setInputType(InputType.TYPE_CLASS_TEXT);
        modalInput.setHighlightColor(0x330A84FF);
        if (Build.VERSION.SDK_INT >= 29) modalInput.setTextCursorDrawable(cursorDrawable());
        LinearLayout.LayoutParams ilp = Glass.matchWrap();
        ilp.topMargin = dp(14);
        sheet.addView(modalInput, ilp);

        TextView ok = Glass.tv(this, "创建", 14, 0xFFFFFFFF, true);
        ok.setGravity(Gravity.CENTER);
        ok.setPadding(dp(14), dp(13), dp(14), dp(13));
        ok.setBackground(Glass.accent(this, 20));
        FlowPress.attach(ok, 0.94f);
        ok.setOnClickListener(v -> createFolder());
        LinearLayout.LayoutParams olp = Glass.matchWrap();
        olp.topMargin = dp(12);
        sheet.addView(ok, olp);

        TextView cancel = Glass.tv(this, "取消", 13, Glass.TEXT, true);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(dp(14), dp(11), dp(14), dp(11));
        cancel.setBackground(Glass.glass(this, 19, 0.32f));
        FlowPress.attach(cancel, 0.94f);
        cancel.setOnClickListener(v -> dismissNewDir());
        LinearLayout.LayoutParams clp = Glass.matchWrap();
        clp.topMargin = dp(8);
        sheet.addView(cancel, clp);

        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        slp.leftMargin = dp(8);
        slp.rightMargin = dp(8);
        slp.bottomMargin = dp(10);
        modal.addView(sheet, slp);
        modalSheet = sheet;
        modal.setVisibility(View.VISIBLE);
        modal.setAlpha(0f);
        modal.animate().alpha(1f).setDuration(170).setInterpolator(FlowInterpolators.smooth()).start();
        sheet.setTranslationY(dp(90));
        sheet.setAlpha(0.65f);
        sheet.animate().translationY(0f).alpha(1f).setDuration(400)
                .setInterpolator(FlowInterpolators.spring()).start();
        modalInput.requestFocus();
        main.postDelayed(() -> {
            try {
                InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(modalInput, InputMethodManager.SHOW_IMPLICIT);
            } catch (Exception ignored) {
            }
        }, 260);
    }

    private void dismissNewDir() {
        if (!modalOpen) return;
        modalOpen = false;
        hideKeyboard();
        final View sheet = modalSheet;
        if (sheet != null) {
            sheet.animate().translationY(dp(60)).alpha(0f).setDuration(170)
                    .setInterpolator(FlowInterpolators.quick()).start();
        }
        modal.animate().alpha(0f).setDuration(170).setInterpolator(FlowInterpolators.quick())
                .withEndAction(() -> {
                    if (modal != null && !modalOpen) {
                        modal.setVisibility(View.GONE);
                        modal.removeAllViews();
                    }
                }).start();
    }

    private void createFolder() {
        if (modalInput == null || current == null) return;
        String name = HubFiles.cleanName(modalInput.getText().toString().trim());
        if (name == null || name.isEmpty() || name.equals("file")) {
            showToast("请输入文件夹名");
            return;
        }
        File n = new File(current, name);
        if (n.exists()) {
            showToast("已有同名文件夹");
            return;
        }
        if (n.mkdirs()) {
            dismissNewDir();
            main.postDelayed(() -> {
                load(current);
                showToast("已创建 " + name);
            }, 200);
        } else {
            showToast("创建失败");
        }
    }

    private void hideKeyboard() {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null && getCurrentFocus() != null) {
                imm.hideSoftInputFromWindow(getCurrentFocus().getWindowToken(), 0);
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onBackPressed() {
        if (modalOpen) {
            dismissNewDir();
            return;
        }
        super.onBackPressed();
    }

    // ================= 玻璃提示 =================

    private void buildToast() {
        toastView = Glass.tv(this, "", 13, Glass.TEXT, true);
        toastView.setGravity(Gravity.CENTER);
        toastView.setBackground(Glass.glass(this, 24, 0.62f));
        toastView.setPadding(dp(16), dp(10), dp(16), dp(10));
        toastView.setElevation(dp(14));
        toastView.setVisibility(View.INVISIBLE);
        toastView.setAlpha(0f);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = dp(54);
        lp.leftMargin = dp(20);
        lp.rightMargin = dp(20);
        frame.addView(toastView, lp);
    }

    private void showToast(String msg) {
        if (toastView == null || msg == null) return;
        if (toastHide != null) main.removeCallbacks(toastHide);
        toastView.animate().cancel();
        toastView.setText(msg);
        toastView.setVisibility(View.VISIBLE);
        toastView.setAlpha(0f);
        toastView.setTranslationY(-dp(14));
        toastView.setScaleX(0.9f);
        toastView.setScaleY(0.9f);
        toastView.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                .setDuration(360).setInterpolator(FlowInterpolators.spring()).start();
        toastHide = () -> {
            if (toastView == null) return;
            toastView.animate().alpha(0f).translationY(-dp(10)).setDuration(190)
                    .setInterpolator(FlowInterpolators.quick())
                    .withEndAction(() -> {
                        if (toastView != null) toastView.setVisibility(View.INVISIBLE);
                    }).start();
        };
        main.postDelayed(toastHide, 2300);
    }

    // ================= 列表 =================

    private final class DirAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Object getItem(int position) {
            return items.get(position);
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
                row = Glass.row(FolderPickerActivity.this);
                row.setBackground(null);
                row.setPadding(dp(8), dp(9), dp(8), dp(9));
                row.setClickable(true);
                FlowPress.attach(row, 0.985f);
                TextView badge = Glass.tv(FolderPickerActivity.this, "", 17, android.graphics.Color.WHITE, true);
                badge.setGravity(Gravity.CENTER);
                int[] cs = Storage.colors(Storage.K_FOLDER);
                badge.setBackground(Glass.badge(FolderPickerActivity.this, cs[0], cs[1]));
                row.addView(badge, new LinearLayout.LayoutParams(dp(40), dp(40)));
                LinearLayout col = new LinearLayout(FolderPickerActivity.this);
                col.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                clp.leftMargin = dp(12);
                TextView name = Glass.tv(FolderPickerActivity.this, "", 15, Glass.TEXT, true);
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                TextView meta = Glass.tv(FolderPickerActivity.this, "", 11, Glass.SUB, false);
                meta.setPadding(0, dp(2), 0, 0);
                col.addView(name);
                col.addView(meta);
                row.addView(col, clp);
                TextView arrow = Glass.tv(FolderPickerActivity.this, "›", 21, Glass.FAINT, false);
                arrow.setGravity(Gravity.CENTER);
                row.addView(arrow, new LinearLayout.LayoutParams(dp(30), dp(30)));
            }
            final File f = items.get(position);
            TextView badge = (TextView) row.getChildAt(0);
            badge.setText(Storage.glyph(Storage.K_FOLDER));
            LinearLayout col = (LinearLayout) row.getChildAt(1);
            ((TextView) col.getChildAt(0)).setText(f.getName());
            int n = 0;
            try {
                String[] arr = f.list();
                n = arr == null ? 0 : arr.length;
            } catch (Exception ignored) {
            }
            ((TextView) col.getChildAt(1)).setText(n + " 项 · " + Storage.fmtTime(f.lastModified()));
            row.setOnClickListener(v -> load(f));
            // 重置复用行可能残留的缩放
            row.setScaleX(1f);
            row.setScaleY(1f);
            return row;
        }
    }
}