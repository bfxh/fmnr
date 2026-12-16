package dev.fmnr.hub;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import java.util.ArrayList;

/** 系统分享面板的目标：收到其他应用分享的文件/文字 → 塞进中转站（按设置实时发到电脑）。 */
public class ShareActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent src = getIntent();
        if (src != null) {
            try {
                Intent svc = new Intent(this, HubService.class);
                svc.setAction(HubService.ACTION_SHARE);
                String text = src.getStringExtra(Intent.EXTRA_TEXT);
                if (text != null) svc.putExtra(Intent.EXTRA_TEXT, text);

                ClipData clip = src.getClipData();
                if (clip == null || clip.getItemCount() == 0) {
                    ArrayList<ClipData.Item> items = new ArrayList<>();
                    Bundle extras = src.getExtras();
                    Object stream = extras != null ? extras.get(Intent.EXTRA_STREAM) : null;
                    if (stream instanceof Uri) {
                        items.add(new ClipData.Item((Uri) stream));
                    } else if (stream instanceof ArrayList) {
                        for (Object o : (ArrayList<?>) stream) {
                            if (o instanceof Uri) items.add(new ClipData.Item((Uri) o));
                        }
                    }
                    if (items.isEmpty() && text != null && !text.isEmpty()) {
                        items.add(new ClipData.Item(text));
                    }
                    if (!items.isEmpty()) {
                        ClipData built = new ClipData("fmnr", new String[]{"*/*"}, items.get(0));
                        for (int i = 1; i < items.size(); i++) built.addItem(items.get(i));
                        clip = built;
                    }
                }
                if (clip != null) svc.setClipData(clip);
                startForegroundService(svc);
                Toast.makeText(this, "已加入中转站", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, "加入中转站失败", Toast.LENGTH_SHORT).show();
            }
        }
        finish();
    }
}