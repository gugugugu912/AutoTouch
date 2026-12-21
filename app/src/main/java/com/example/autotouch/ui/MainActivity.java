package com.example.autotouch.ui;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.example.autotouch.core.A11y;
import com.example.autotouch.floatwin.FloatWindow;
import com.example.autotouch.floatwin.PickMask;
import com.example.autotouch.floatwin.Ui;
import com.example.autotouch.model.Repo;
import com.example.autotouch.model.Script;

import java.util.List;

/** 主界面：权限引导 + 悬浮窗开关 + 录制 + 找坐标 + 脚本列表 + 录制设置 */
public class MainActivity extends AppCompatActivity {

    private static final int ID_LIST = 1001;

    private TextView tvA11y, tvOverlay, tvCount;
    private ScriptAdapter adapter;
    private PickMask pick;
    private BroadcastReceiver receiver;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(buildRoot());

        adapter = new ScriptAdapter(this, Repo.get(this).all());
        ListView lv = findViewById(ID_LIST);
        lv.setAdapter(adapter);
        lv.setOnItemClickListener((p, v, pos, id) -> {
            Script s = adapter.item(pos);
            if (s == null) return;
            Intent i = new Intent(this, EditorActivity.class);
            i.putExtra("id", s.id);
            startActivity(i);
        });

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }

        receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) { refresh(); }
        };
    }

    @Override protected void onResume() {
        super.onResume();
        IntentFilter f = new IntentFilter(FloatWindow.ACTION_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(receiver, f);
        }
        refresh();
    }

    @Override protected void onPause() {
        super.onPause();
        try { unregisterReceiver(receiver); } catch (Throwable ignored) {}
    }

    private void refresh() {
        boolean a = A11y.ready();
        boolean o = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this);
        tvA11y.setText("无障碍服务：" + (a ? "已开启 ✓" : "未开启 ✗"));
        tvA11y.setTextColor(a ? Ui.OK : Ui.DANGER);
        tvOverlay.setText("悬浮窗权限：" + (o ? "已授予 ✓" : "未授予 ✗"));
        tvOverlay.setTextColor(o ? Ui.OK : Ui.DANGER);
        List<Script> list = Repo.get(this).all();
        adapter.set(list);
        tvCount.setText("共 " + list.size() + " 个脚本（点一项进入编辑）");
    }

    // ---------------- 界面 ----------------
    private View buildRoot() {
        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(0xFFF2F7FB);
        int pad = Ui.dp(this, 14);
        root.setPadding(pad, pad, pad, pad);

        root.addView(Ui.text(this, "AutoTouch", 22, Ui.TXT, true), Ui.lp(-1, -2, 0));
        root.addView(Ui.text(this, "无 root 录制 / 回放触摸手势", 12, 0xFF5D6D7E, false),
                Ui.lp(-1, -2, 0));

        LinearLayout card = Ui.col(this);
        card.setBackground(Ui.round(this, Ui.BG, 14, Ui.ACCENT, 1));
        int p = Ui.dp(this, 10);
        card.setPadding(p, p, p, p);

        tvA11y = Ui.text(this, "无障碍服务：", 13, Ui.TXT, true);
        tvOverlay = Ui.text(this, "悬浮窗权限：", 13, Ui.TXT, true);
        card.addView(tvA11y, Ui.lp(-1, -2, 0));
        card.addView(tvOverlay, Ui.lp(-1, -2, 0));

        LinearLayout r1 = Ui.row(this);
        r1.addView(Ui.btn(this, "开启无障碍", Ui.ACCENT, v -> openA11y()), Ui.lp(0, -2, 1));
        r1.addView(gap(), Ui.lp(Ui.dp(this, 6), 1, 0));
        r1.addView(Ui.btn(this, "悬浮窗权限", Ui.ACCENT, v -> askOverlay()), Ui.lp(0, -2, 1));
        card.addView(r1, top(Ui.lp(-1, -2, 0), 8));

        LinearLayout r2 = Ui.row(this);
        r2.addView(Ui.btn(this, "显示悬浮窗", Ui.OK, v -> showFloat()), Ui.lp(0, -2, 1));
        r2.addView(gap(), Ui.lp(Ui.dp(this, 6), 1, 0));
        r2.addView(Ui.btn(this, "关闭悬浮窗", 0xFF7F8C8D, v ->
                FloatWindow.stopSelf(this)), Ui.lp(0, -2, 1));
        card.addView(r2, top(Ui.lp(-1, -2, 0), 6));

        LinearLayout r3 = Ui.row(this);
        r3.addView(Ui.btn(this, "● 开始录制", Ui.DANGER, v -> {
            if (!FloatWindow.showing()) { Ui.toast(this, "请先显示悬浮窗"); return; }
            FloatWindow.recordFromUi(this);
            moveTaskToBack(true);
        }), Ui.lp(0, -2, 1));
        r3.addView(gap(), Ui.lp(Ui.dp(this, 6), 1, 0));
        r3.addView(Ui.btn(this, "■ 全部终止", 0xFF7F8C8D, v ->
                FloatWindow.stopAllFromUi()), Ui.lp(0, -2, 1));
        card.addView(r3, top(Ui.lp(-1, -2, 0), 6));

        LinearLayout r4 = Ui.row(this);
        r4.addView(Ui.btn(this, "找坐标·冻结", Ui.ACCENT, v -> pick(true)), Ui.lp(0, -2, 1));
        r4.addView(gap(), Ui.lp(Ui.dp(this, 6), 1, 0));
        r4.addView(Ui.btn(this, "找坐标·穿透", Ui.ACCENT, v -> pick(false)), Ui.lp(0, -2, 1));
        card.addView(r4, top(Ui.lp(-1, -2, 0), 6));

        card.addView(Ui.btn(this, "⚙ 录制设置", 0xFF5D6D7E, v -> settings()),
                top(Ui.lp(-1, -2, 0), 6));
        root.addView(card, top(Ui.lp(-1, -2, 0), 12));

        LinearLayout r5 = Ui.row(this);
        tvCount = Ui.text(this, "共 0 个脚本", 13, Ui.TXT, true);
        r5.addView(tvCount, Ui.lp(0, -2, 1));
        r5.addView(Ui.btn(this, "＋ 新建", Ui.OK, v -> {
            Script s = new Script();
            Repo.get(this).save(s);
            refresh();
            Intent i = new Intent(this, EditorActivity.class);
            i.putExtra("id", s.id);
            startActivity(i);
        }), Ui.lp(-2, -2, 0));
        root.addView(r5, top(Ui.lp(-1, -2, 0), 14));

        ListView lv = new ListView(this);
        lv.setId(ID_LIST);
        lv.setDivider(null);
        lv.setDividerHeight(Ui.dp(this, 6));
        root.addView(lv, Ui.lp(-1, 0, 1));   // 列表自身可滚动，别再套 ScrollView

        return root;
    }

    private View gap() { return new View(this); }

    private LinearLayout.LayoutParams top(LinearLayout.LayoutParams p, int dp) {
        p.topMargin = Ui.dp(this, dp);
        return p;
    }

    // ---------------- 功能 ----------------
    private void openA11y() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            Ui.toast(this, "找到 AutoTouch 并开启");
        } catch (Throwable t) {
            Ui.toast(this, "请手动到 设置→无障碍 里开启");
        }
    }

    private void askOverlay() {
        if (Build.VERSION.SDK_INT < 23) return;
        if (Settings.canDrawOverlays(this)) { Ui.toast(this, "已授予"); return; }
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } catch (Throwable t) {
            Ui.toast(this, "请到 设置→应用→AutoTouch→显示在其他应用上层");
        }
    }

    private void showFloat() {
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this) && !A11y.ready()) {
            Ui.toast(this, "先授予悬浮窗权限或开启无障碍");
            return;
        }
        FloatWindow.start(this);
        Ui.toast(this, "悬浮窗已启动，可拖动");
    }

    private void pick(boolean freeze) {
        if (!A11y.ready()) { Ui.toast(this, "请先开启无障碍服务"); return; }
        if (pick == null) pick = new PickMask(this);
        pick.start(freeze);
        moveTaskToBack(true);
    }

    private void settings() {
        final Repo repo = Repo.get(this);
        LinearLayout box = Ui.col(this);

        box.addView(Ui.text(this, "录制模式", 14, Ui.TXT, true), Ui.lp(-1, -2, 0));
        RadioGroup rg = new RadioGroup(this);
        String[] names = {"拦截 + 转发（能录时长/轨迹/多指）",
                          "真穿透（零延迟，只录按下坐标）",
                          "静默拦截（只录不转发）"};
        for (int i = 0; i < 3; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setText(names[i]);
            rb.setTextSize(12);
            rb.setTextColor(Ui.TXT);
            rb.setId(2000 + i);
            rg.addView(rb);
        }
        int m = repo.recordMode();
        rg.check(2000 + (m < 0 || m > 2 ? 0 : m));
        box.addView(rg, Ui.lp(-1, -2, 0));

        box.addView(Ui.text(this, "默认按下时长(ms)", 14, Ui.TXT, true),
                top(Ui.lp(-1, -2, 0), 8));
        final android.widget.EditText press =
                Ui.input(this, "60", String.valueOf(repo.defaultPress()), true);
        box.addView(press, Ui.lp(-1, -2, 0));

        final android.widget.CheckBox mark = new android.widget.CheckBox(this);
        mark.setText("录制时显示触摸标记");
        mark.setTextColor(Ui.TXT);
        mark.setChecked(repo.showTouchMark());
        box.addView(mark, top(Ui.lp(-1, -2, 0), 8));

        box.addView(Ui.btn(this, "保存", Ui.OK, v -> {
            int id = rg.getCheckedRadioButtonId() - 2000;
            repo.setRecordMode(id < 0 || id > 2 ? 0 : id);
            long pv;
            try { pv = Long.parseLong(press.getText().toString().trim()); }
            catch (Exception e) { pv = 60; }
            repo.setDefaultPress(Math.max(1, Math.min(10000, pv)));
            repo.setShowTouchMark(mark.isChecked());
            Ui.toast(this, "已保存");
            refresh();
        }), top(Ui.lp(-1, -2, 0), 10));

        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("录制设置")
                .setView(Ui.scroll(this, box))
                .setPositiveButton("关闭", null)
                .show();
    }
}
