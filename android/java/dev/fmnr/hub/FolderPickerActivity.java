package dev.fmnr.hub;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** 玻璃风格的文件夹选择页：用于「移动到…」「复制到…」。返回所选目录的绝对路径。 */
public class FolderPickerActivity extends Activity {
    public static final String EXTRA_START = "start";
    public static final String EXTRA_RESULT_PATH = "path";

    private File current;
    private File startRoot;
    private TextView crumb;
    private TextView empty;
    private ListView list;
    private final List<File> items = new ArrayList<>();
    private DirAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String start = getIntent() != null ? getIntent().getStringExtra(EXTRA_START) : null;
        List<Storage.Volume> vols = Storage.volumes(this);
        startRoot = vols.isEmpty() ? new File("/") : vols.get(0).root;
        current = start != null && new File(start).isDirectory() ? new File(start) : startRoot;
        if (startRoot == null) startRoot = current;
        setContentView(build());
        load(current);
    }

    private int dp(float v) {
        return Glass.dp(this, v);
    }

    private View build() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(Glass.wallpaper(this));
        root.setPadding(dp(16), dp(18), dp(16), dp(18));

        LinearLayout head = Glass.row(this);
        TextView back = Glass.tv(this, "取消", 14, Glass.BLUE, false);
        back.setPadding(dp(4), dp(8), dp(14), dp(8));
        back.setOnClickListener(v -> finish());
        head.addView(back);
        TextView title = Glass.tv(this, "选择文件夹", 17, Glass.TEXT, true);
        head.addView(title, Glass.weight(1f));
        root.addView(head);

        LinearLayout bar = Glass.card(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams blp = Glass.matchWrap();
        blp.topMargin = dp(12);
        root.addView(bar, blp);
        crumb = Glass.tv(this, "", 12, Glass.SUB, false);
        crumb.setSingleLine(true);
        crumb.setEllipsize(android.text.TextUtils.TruncateAt.START);
        bar.addView(crumb);
        LinearLayout ops = Glass.row(this);
        ops.setPadding(0, dp(8), 0, 0);
        TextView up = Glass.tv(this, "↑ 上一级", 13, Glass.BLUE, true);
        up.setPadding(dp(2), dp(6), dp(16), dp(6));
        up.setOnClickListener(v -> {
            File p = current.getParentFile();
            if (p != null && current.getAbsolutePath().startsWith(startRoot.getAbsolutePath())) {
                load(p);
            }
        });
        ops.addView(up);
        TextView newDir = Glass.tv(this, "＋ 新建文件夹", 13, Glass.BLUE, true);
        newDir.setPadding(dp(8), dp(6), dp(8), dp(6));
        newDir.setOnClickListener(v -> askNewDir());
        ops.addView(newDir);
        bar.addView(ops);
        root.addView(bar, Glass.matchWrap());

        list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setClipToPadding(false);
        list.setPadding(0, dp(8), 0, dp(8));
        list.setSelector(android.R.color.transparent);
        adapter = new DirAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < items.size()) load(items.get(position));
        });
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        empty = Glass.tv(this, "这里没有子文件夹，可以直接选择当前文件夹", 12, Glass.SUB, false);
        empty.setGravity(Gravity.CENTER);
        empty.setVisibility(View.GONE);

        TextView choose = Glass.tv(this, "移到这里 / 选这个文件夹", 15, 0xFFFFFFFF, true);
        choose.setGravity(Gravity.CENTER);
        choose.setPadding(0, dp(14), 0, dp(14));
        choose.setBackground(Glass.selectedPill(this, 24));
        choose.setOnClickListener(v -> {
            Intent data = new Intent();
            data.putExtra(EXTRA_RESULT_PATH, current.getAbsolutePath());
            setResult(RESULT_OK, data);
            finish();
        });
        LinearLayout.LayoutParams clp = Glass.matchWrap();
        clp.topMargin = dp(8);
        root.addView(choose, clp);
        return root;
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
            list.setVisibility(View.GONE);
        } else {
            empty.setVisibility(View.GONE);
            list.setVisibility(View.VISIBLE);
        }
    }

    private void askNewDir() {
        EditText input = new EditText(this);
        input.setHint("新文件夹名称");
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        LinearLayout box = Glass.card(this);
        box.addView(input);
        AlertDialog d = new AlertDialog.Builder(this)
                .setTitle("新建文件夹")
                .setView(box)
                .setPositiveButton("创建", null)
                .setNegativeButton("取消", null)
                .create();
        d.setOnShowListener(dd -> d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String name = HubFiles.cleanName(input.getText().toString().trim());
            if (name.isEmpty() || name.equals("file")) {
                Toast.makeText(this, "请输入文件夹名", Toast.LENGTH_SHORT).show();
                return;
            }
            File n = new File(current, name);
            if (n.exists()) {
                Toast.makeText(this, "已有同名文件夹", Toast.LENGTH_SHORT).show();
                return;
            }
            if (n.mkdirs()) {
                d.dismiss();
                load(current);
            } else {
                Toast.makeText(this, "创建失败", Toast.LENGTH_SHORT).show();
            }
        }));
        d.show();
    }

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
                row.setBackground(Glass.pressable(Glass.panel(FolderPickerActivity.this, 20)));
                row.setPadding(dp(14), dp(11), dp(14), dp(11));
                TextView badge = Glass.tv(FolderPickerActivity.this, "📁", 20, Glass.TEXT, false);
                badge.setGravity(Gravity.CENTER);
                badge.setBackground(Glass.badge(FolderPickerActivity.this, 0xFF7BC8FF, 0xFF0A84FF));
                row.addView(badge, new LinearLayout.LayoutParams(dp(40), dp(40)));
                TextView name = Glass.tv(FolderPickerActivity.this, "", 15, Glass.TEXT, true);
                LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                nlp.leftMargin = dp(12);
                row.addView(name, nlp);
                TextView arrow = Glass.tv(FolderPickerActivity.this, "›", 20, Glass.FAINT, false);
                row.addView(arrow);
            }
            TextView name = (TextView) row.getChildAt(1);
            File f = items.get(position);
            name.setText(f.getName());
            return row;
        }
    }
}