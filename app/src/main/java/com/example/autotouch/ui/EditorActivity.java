package com.example.autotouch.ui;

import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.example.autotouch.core.A11y;
import com.example.autotouch.core.GesturePlayer;
import com.example.autotouch.floatwin.Ui;
import com.example.autotouch.model.Action;
import com.example.autotouch.model.Repo;
import com.example.autotouch.model.Script;

import java.util.ArrayList;
import java.util.List;

/** 脚本编辑：改名/次数/间隔/速度 + 动作增删改排序 + 试跑 + 执行 */
public class EditorActivity extends AppCompatActivity {

    private Script script;
    private Repo repo;
    private TextView head;
    private ArrayAdapter<String> adapter;
    private final List<String> rows = new ArrayList<>();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        repo = Repo.get(this);
        final String id = getIntent().getStringExtra("id");

        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(0xFFF2F7FB);
        int p = Ui.dp(this, 12);
        root.setPadding(p, p + Ui.dp(this, 26), p, p + Ui.dp(this, 10));
        root.setFitsSystemWindows(true);

        head = Ui.text(this, "加载中…", 16, Ui.TXT, true);
        root.addView(head, Ui.lp(-1, -2, 0));

        LinearLayout r1 = Ui.row(this);
        r1.addView(Ui.btn(this, "改名", Ui.ACCENT, v -> askName()), Ui.lp(0, -2, 1));
        r1.addView(gap(), Ui.lp(Ui.dp(this, 5), 1, 0));
        r1.addView(Ui.btn(this, "次数", Ui.ACCENT, v -> askRepeat()), Ui.lp(0, -2, 1));
        r1.addView(gap(), Ui.lp(Ui.dp(this, 5), 1, 0));
        r1.addView(Ui.btn(this, "间隔", Ui.ACCENT, v -> askInterval()), Ui.lp(0, -2, 1));
        r1.addView(gap(), Ui.lp(Ui.dp(this, 5), 1, 0));
        r1.addView(Ui.btn(this, "速度", Ui.ACCENT, v -> askSpeed()), Ui.lp(0, -2, 1));
        root.addView(r1, top(Ui.lp(-1, -2, 0), 8));

        LinearLayout r2 = Ui.row(this);
        r2.addView(Ui.btn(this, "＋点击", Ui.OK, v -> addAction(Action.TAP)), Ui.lp(0, -2, 1));
        r2.addView(gap(), Ui.lp(Ui.dp(this, 5), 1, 0));
        r2.addView(Ui.btn(this, "＋滑动", Ui.OK, v -> addAction(Action.SWIPE)), Ui.lp(0, -2, 1));
        r2.addView(gap(), Ui.lp(Ui.dp(this, 5), 1, 0));
        r2.addView(Ui.btn(this, "＋等待", Ui.OK, v -> addAction(Action.WAIT)), Ui.lp(0, -2, 1));
        root.addView(r2, top(Ui.lp(-1, -2, 0), 6));

        LinearLayout r3 = Ui.row(this);
        r3.addView(Ui.btn(this, "▶ 执行", Ui.OK, v -> run()), Ui.lp(0, -2, 1));
        r3.addView(gap(), Ui.lp(Ui.dp(this, 5), 1, 0));
        r3.addView(Ui.btn(this, "■ 终止", 0xFF7F8C8D, v ->
                GesturePlayer.get().stop()), Ui.lp(0, -2, 1));
        r3.addView(gap(), Ui.lp(Ui.dp(this, 5), 1, 0));
        r3.addView(Ui.btn(this, "追加脚本", Ui.ACCENT, v -> askAppend()), Ui.lp(0, -2, 1));
        root.addView(r3, top(Ui.lp(-1, -2, 0), 6));

        LinearLayout r4 = Ui.row(this);
        r4.addView(Ui.btn(this, "另存副本", Ui.ACCENT, v -> duplicate()), Ui.lp(0, -2, 1));
        r4.addView(gap(), Ui.lp(Ui.dp(this, 5), 1, 0));
        r4.addView(Ui.btn(this, "删除脚本", Ui.DANGER, v -> deleteScript()), Ui.lp(0, -2, 1));
        r4.addView(gap(), Ui.lp(Ui.dp(this, 5), 1, 0));
        r4.addView(Ui.btn(this, "保存返回", 0xFF5D6D7E, v -> { save(); finish(); }), Ui.lp(0, -2, 1));
        root.addView(r4, top(Ui.lp(-1, -2, 0), 6));

        adapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, rows) {
            @Override public View getView(int pos, View cv, ViewGroup parent) {
                TextView t = (TextView) super.getView(pos, cv, parent);
                t.setTextSize(13);
                t.setTextColor(Ui.TXT);
                return t;
            }
        };
        ListView lv = new ListView(this);
        lv.setAdapter(adapter);
        lv.setOnItemClickListener((pp, v, pos, id2) -> {
            if (script == null) return;
            if (pos >= 0 && pos < script.actions.size()) editAction(script.actions.get(pos));
        });
        root.addView(lv, top(Ui.lp(-1, 0, 1), 10));

        setContentView(root);

        repo.loadAsync(list -> {
            if (isFinishing() || isDestroyed()) return;
            Script s = id == null ? null : repo.byId(id);
            if (s == null) { s = new Script(); repo.save(s); }
            script = s;
            reload();
        });
    }

    private View gap() { return new View(this); }

    private LinearLayout.LayoutParams top(LinearLayout.LayoutParams p, int dp) {
        p.topMargin = Ui.dp(this, dp);
        return p;
    }

    private void save() {
        if (script == null) return;
        script.invalidateCache();
        repo.save(script);
    }

    private void reload() {
        if (script == null) return;
        script.invalidateCache();
        head.setText(script.name);
        rows.clear();
        for (int i = 0; i < script.actions.size(); i++) {
            Action a = script.actions.get(i);
            rows.add((i + 1) + ". [" + a.typeName() + "] " + a.desc() + "   前等待" + a.delay + "ms");
        }
        if (rows.isEmpty()) rows.add("（还没有动作，用上面的 ＋ 添加）");
        adapter.notifyDataSetChanged();
        setTitle(script.name + " · " + script.actions.size() + " 步");
    }

    // ---------- 脚本属性 ----------
    private void askName() {
        if (script == null) return;
        final EditText e = Ui.input(this, "脚本名", script.name, false);
        dialog("改名", e, () -> {
            String s = e.getText().toString().trim();
            if (!s.isEmpty()) script.name = s;
            save(); reload();
        });
    }

    private void askRepeat() {
        if (script == null) return;
        final EditText e = Ui.input(this, "0=无限", String.valueOf(script.repeat), true);
        dialog("运行次数（0=无限）", e, () -> {
            try { script.repeat = Math.max(0, Integer.parseInt(e.getText().toString().trim())); }
            catch (Exception ex) { script.repeat = 1; }
            save(); reload();
        });
    }

    private void askInterval() {
        if (script == null) return;
        final EditText e = Ui.input(this, "毫秒", String.valueOf(script.interval), true);
        dialog("每轮间隔(ms)", e, () -> {
            try { script.interval = Math.max(0, Long.parseLong(e.getText().toString().trim())); }
            catch (Exception ex) { script.interval = 1000; }
            save(); reload();
        });
    }

    private void askSpeed() {
        if (script == null) return;
        final EditText e = Ui.input(this, "10~1000", String.valueOf(script.speed), true);
        dialog("速度百分比（100=原速）", e, () -> {
            long v;
            try { v = Long.parseLong(e.getText().toString().trim()); } catch (Exception ex) { v = 100; }
            script.speed = Math.max(10, Math.min(1000, v));
            save(); reload();
        });
    }

    // ---------- 动作 ----------
    private void addAction(int type) {
        if (script == null) return;
        Action a;
        long press = repo.defaultPress();
        if (type == Action.SWIPE) a = Action.swipe(200, 800, 200, 400, 300, 300);
        else if (type == Action.WAIT) a = Action.waitMs(1000);
        else a = Action.tap(500, 500, press, 300);
        script.actions.add(a);
        save(); reload();
        editAction(a);
    }

    /** 直接持有 Action 引用，避免上移/下移后索引错位 */
    private void editAction(final Action a) {
        if (script == null || a == null) return;

        LinearLayout box = Ui.col(this);
        final EditText ex  = Ui.input(this, "X", String.valueOf((int) a.x), true);
        final EditText ey  = Ui.input(this, "Y", String.valueOf((int) a.y), true);
        final EditText ex2 = Ui.input(this, "终点X（滑动用）", String.valueOf((int) a.x2), true);
        final EditText ey2 = Ui.input(this, "终点Y（滑动用）", String.valueOf((int) a.y2), true);
        final EditText edu = Ui.input(this, "按下时长ms", String.valueOf(a.duration), true);
        final EditText ede = Ui.input(this, "本步前等待ms", String.valueOf(a.delay), true);

        final Spinner sp = new Spinner(this);
        String[] types = {"点击/长按", "滑动", "等待", "多指/轨迹(录制生成)"};
        sp.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, types));
        sp.setSelection(Math.max(0, Math.min(3, a.type)));
        box.addView(sp, Ui.lp(-1, -2, 0));

        box.addView(Ui.text(this, "起点坐标", 12, Ui.TXT, true), top(Ui.lp(-1, -2, 0), 6));
        LinearLayout r = Ui.row(this);
        r.addView(ex, Ui.lp(0, -2, 1));
        r.addView(gap(), Ui.lp(Ui.dp(this, 6), 1, 0));
        r.addView(ey, Ui.lp(0, -2, 1));
        box.addView(r, Ui.lp(-1, -2, 0));

        box.addView(Ui.text(this, "终点坐标（仅滑动）", 12, Ui.TXT, true), top(Ui.lp(-1, -2, 0), 6));
        LinearLayout r2 = Ui.row(this);
        r2.addView(ex2, Ui.lp(0, -2, 1));
        r2.addView(gap(), Ui.lp(Ui.dp(this, 6), 1, 0));
        r2.addView(ey2, Ui.lp(0, -2, 1));
        box.addView(r2, Ui.lp(-1, -2, 0));

        box.addView(Ui.text(this, "时长 / 等待", 12, Ui.TXT, true), top(Ui.lp(-1, -2, 0), 6));
        LinearLayout r3 = Ui.row(this);
        r3.addView(edu, Ui.lp(0, -2, 1));
        r3.addView(gap(), Ui.lp(Ui.dp(this, 6), 1, 0));
        r3.addView(ede, Ui.lp(0, -2, 1));
        box.addView(r3, Ui.lp(-1, -2, 0));

        LinearLayout ops = Ui.row(this);
        ops.addView(Ui.btn(this, "试跑", Ui.OK, v -> {
            if (!A11y.ready()) { Ui.toast(this, "请先开启无障碍"); return; }
            apply(a, sp, ex, ey, ex2, ey2, edu, ede);
            GesturePlayer.get().playOnce(a);
        }), Ui.lp(0, -2, 1));
        ops.addView(gap(), Ui.lp(Ui.dp(this, 5), 1, 0));
        ops.addView(Ui.btn(this, "上移", Ui.ACCENT, v -> {
            int i = script.actions.indexOf(a);
            if (i > 0) {
                script.actions.remove(i);
                script.actions.add(i - 1, a);
                save(); reload();
            }
        }), Ui.lp(0, -2, 1));
        ops.addView(gap(), Ui.lp(Ui.dp(this, 5), 1, 0));
        ops.addView(Ui.btn(this, "下移", Ui.ACCENT, v -> {
            int i = script.actions.indexOf(a);
            if (i >= 0 && i < script.actions.size() - 1) {
                script.actions.remove(i);
                script.actions.add(i + 1, a);
                save(); reload();
            }
        }), Ui.lp(0, -2, 1));
        box.addView(ops, top(Ui.lp(-1, -2, 0), 10));

        box.addView(Ui.btn(this, "复制此步", Ui.ACCENT, v -> {
            int i = script.actions.indexOf(a);
            script.actions.add(i < 0 ? script.actions.size() : i + 1, a.copy());
            save(); reload();
        }), top(Ui.lp(-1, -2, 0), 6));

        final AlertDialog[] dh = new AlertDialog[1];
        box.addView(Ui.btn(this, "删除此步", Ui.DANGER, v -> {
            script.actions.remove(a);
            save(); reload();
            if (dh[0] != null) dh[0].dismiss();
        }), top(Ui.lp(-1, -2, 0), 6));

        int idx = script.actions.indexOf(a);
        dh[0] = new AlertDialog.Builder(this)
                .setTitle("第 " + (idx + 1) + " 步")
                .setView(Ui.scroll(this, box))
                .setPositiveButton("确定", (d, w) -> {
                    apply(a, sp, ex, ey, ex2, ey2, edu, ede);
                    save(); reload();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void apply(Action a, Spinner sp, EditText ex, EditText ey,
                       EditText ex2, EditText ey2, EditText edu, EditText ede) {
        int old = a.type;
        a.type = sp.getSelectedItemPosition();
        if (old == Action.MULTI && a.type != Action.MULTI) a.strokes.clear();
        a.x = num(ex, a.x);
        a.y = num(ey, a.y);
        a.x2 = num(ex2, a.x2);
        a.y2 = num(ey2, a.y2);
        a.duration = a.type == Action.WAIT ? 0 : Math.max(1, (long) num(edu, a.duration));
        a.delay = Math.max(0, (long) num(ede, a.delay));
        a.sanitize();
    }

    private float num(EditText e, float def) {
        try { return Float.parseFloat(e.getText().toString().trim()); }
        catch (Exception ex) { return def; }
    }

    // ---------- 其它 ----------
    private void run() {
        if (script == null) return;
        save();
        GesturePlayer.get().play(script, new GesturePlayer.Cb() {
            @Override public void onStart(Script s) { Ui.toast(EditorActivity.this, "开始执行"); }
            @Override public void onProgress(int loop, int total, int step, int stepCount) { }
            @Override public void onFinish(boolean cancelled) {
                Ui.toast(EditorActivity.this, cancelled ? "已终止" : "执行完成");
            }
            @Override public void onError(String msg) { Ui.toast(EditorActivity.this, msg); }
        });
        moveTaskToBack(true);
    }

    private void askAppend() {
        if (script == null) return;
        repo.loadAsync(list -> {
            if (isFinishing() || isDestroyed()) return;
            final List<Script> cand = new ArrayList<>();
            final List<String> names = new ArrayList<>();
            for (Script s : list) {
                if (!s.id.equals(script.id)) { cand.add(s); names.add(s.name); }
            }
            if (names.isEmpty()) { Ui.toast(this, "没有其它脚本可追加"); return; }
            new AlertDialog.Builder(this)
                    .setTitle("把哪个脚本追加到末尾？")
                    .setItems(names.toArray(new String[0]), (d, which) -> {
                        Script src = cand.get(which);
                        if (repo.append(script.id, src.id)) {
                            Script re = repo.byId(script.id);
                            if (re != null) script = re;
                            reload();
                            Ui.toast(this, "已追加");
                        } else {
                            Ui.toast(this, "追加失败");
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
        });
    }

    private void duplicate() {
        if (script == null) return;
        save();
        Script s = script.copyAsNew(script.name + " 副本");
        repo.save(s);
        script = s;
        reload();
        Ui.toast(this, "已另存为：" + s.name);
    }

    private void deleteScript() {
        if (script == null) return;
        new AlertDialog.Builder(this)
                .setTitle("删除脚本")
                .setMessage("确定删除「" + script.name + "」？")
                .setPositiveButton("删除", (d, w) -> {
                    repo.delete(script.id);
                    finish();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void dialog(String title, View content, final Runnable ok) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(content)
                .setPositiveButton("确定", (d, w) -> ok.run())
                .setNegativeButton("取消", null)
                .show();
    }

    @Override protected void onPause() {
        super.onPause();
        save();
    }
}
