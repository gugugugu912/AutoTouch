package com.example.autotouch.floatwin;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.IBinder;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.example.autotouch.core.A11y;
import com.example.autotouch.core.GesturePlayer;
import com.example.autotouch.model.Action;
import com.example.autotouch.model.Repo;
import com.example.autotouch.model.Script;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 悬浮窗服务：圆角淡蓝面板，整窗可拖动 */
public class FloatWindow extends Service {

    public static final String ACTION_CHANGED = "com.example.autotouch.SCRIPTS_CHANGED";
    private static FloatWindow inst;
    public static boolean showing() {
        return inst != null && (inst.panel != null || inst.ball != null);
    }

    private DragLayout panel;
    private WindowManager.LayoutParams panelLp;
    private TextView status;
    private Button bRecord, bPlay, bStop, bList;
    private RecordMask mask;
    private View listWin;
    private boolean recording;
    private View ball;                 // 收起后的小球
    private String lastStatus = "待机";
    private volatile boolean destroying; 

    public static void start(Context c) {
        Intent i = new Intent(c, FloatWindow.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Throwable t) { Ui.toast(c, "启动悬浮窗失败：" + t.getMessage()); }
    }

    public static void stopSelf(Context c) {
        try { c.stopService(new Intent(c, FloatWindow.class)); } catch (Throwable ignored) {}
    }

    /** 供主界面调用：开始录制 */
    public static void recordFromUi(Context c) {
        if (inst == null) { Ui.toast(c, "请先显示悬浮窗"); return; }
        inst.startRecord();
    }

    public static void stopAllFromUi() { if (inst != null) inst.stopAll(); }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        inst = this;
        startNotif();
        showPanel();
    }

        @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && "AT_FORCE_CLOSE".equals(intent.getAction())) {
            com.example.autotouch.floatwin.Win.removeAll();
            stopAll();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (panel == null && ball == null) showPanel();
        return START_STICKY;
    }


    @Override public void onDestroy() {
        destroying = true;                  // 新增字段，见下
        stopAll();
        com.example.autotouch.floatwin.Win.removeAll();
        panel = null; ball = null; listWin = null;
        status = null; mask = null; recording = false;
        inst = null;
        super.onDestroy();
    }


    private void startNotif() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            String ch = "auto_touch_float";
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel c = new NotificationChannel(ch, "悬浮窗运行中",
                        NotificationManager.IMPORTANCE_MIN);
                c.setShowBadge(false);
                nm.createNotificationChannel(c);
            }
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, ch) : new Notification.Builder(this);
            b.setContentTitle("AutoTouch 悬浮窗运行中")
             .setContentText("录制 / 执行 触摸脚本")
             .setSmallIcon(android.R.drawable.ic_menu_mylocation)
             .setOngoing(true);
                        android.content.Intent kill = new android.content.Intent(this, FloatWindow.class);
            kill.setAction("AT_FORCE_CLOSE");
            int fl = android.app.PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) fl |= android.app.PendingIntent.FLAG_IMMUTABLE;
            android.app.PendingIntent pi = android.app.PendingIntent.getService(this, 99, kill, fl);
            b.addAction(android.R.drawable.ic_menu_close_clear_cancel, "强制关闭所有悬浮窗", pi);

            startForeground(1001, b.build());
        } catch (Throwable ignored) {}
    }

    // ---------------- 主面板 ----------------
    private void showPanel() {
        if (destroying || panel != null) return;          // 防重复 addView
        Ui.remove(this, ball); ball = null;
        Context c = this;
        panel = new DragLayout(c);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(Ui.round(c, Ui.BG, 16, Ui.ACCENT, 1));
        panel.setPadding(Ui.dp(c, 10), Ui.dp(c, 8), Ui.dp(c, 10), Ui.dp(c, 10));
        panel.setAlpha(0.96f);

        status = Ui.text(c, lastStatus, 12, Ui.TXT, true);
        status.setGravity(Gravity.CENTER);
        panel.addView(status, Ui.lp(-1, -2, 0));

        LinearLayout r1 = Ui.row(c);
        bRecord = Ui.btn(c, "● 录制", Ui.DANGER, v -> startRecord());
        bPlay   = Ui.btn(c, "▶ 执行", Ui.OK, v -> showChooser());
        r1.addView(bRecord, Ui.lp(0, -2, 1));
        r1.addView(space(c, 6), Ui.lp(Ui.dp(c, 6), 1, 0));
        r1.addView(bPlay, Ui.lp(0, -2, 1));
        panel.addView(r1, Ui.lp(-1, -2, 0));

        LinearLayout r2 = Ui.row(c);
        bStop = Ui.btn(c, "■ 终止", 0xFF7F8C8D, v -> stopAll());
        bList = Ui.btn(c, "☰ 脚本", Ui.ACCENT, v -> showList());
        r2.addView(bStop, Ui.lp(0, -2, 1));
        r2.addView(space(c, 6), Ui.lp(Ui.dp(c, 6), 1, 0));
        r2.addView(bList, Ui.lp(0, -2, 1));
        LinearLayout.LayoutParams p2 = Ui.lp(-1, -2, 0);
        p2.topMargin = Ui.dp(c, 6);
        panel.addView(r2, p2);

        TextView hide = Ui.text(c, "长按任意处拖动 • 双击此处收起", 10, 0xFF5D6D7E, false);
        hide.setGravity(Gravity.CENTER);
        hide.setPadding(0, Ui.dp(c, 6), 0, 0);
        hide.setOnClickListener(v -> collapse());
        panel.addView(hide, Ui.lp(-1, -2, 0));

        panelLp = Ui.params(Ui.dp(c, 190), -2,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                Gravity.TOP | Gravity.START, Ui.dp(c, 12), Ui.dp(c, 220));

        panel.setDragListener((dx, dy) -> {
            panelLp.x += dx; panelLp.y += dy;
            Ui.update(this, panel, panelLp);
        });
        Ui.add(this, panel, panelLp);
    }

    private View space(Context c, int d) { View v = new View(c); return v; }

    /** 收起成一个小圆球，点一下展开 */
    private void collapse() {
        if (panel == null) return;
        Ui.remove(this, panel);
        panel = null;
        status = null;
        final TextView b = Ui.text(this, "AT", 14, Color.WHITE, true);
        b.setGravity(Gravity.CENTER);
        b.setBackground(Ui.round(this, Ui.ACCENT, 24, 0, 0));
        int s = Ui.dp(this, 46);
        b.setWidth(s); b.setHeight(s);
        final WindowManager.LayoutParams bp = Ui.params(s, s,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                Gravity.TOP | Gravity.START, panelLp.x, panelLp.y);
        b.setOnTouchListener(new View.OnTouchListener() {
            float sx, sy; int ox, oy; long down;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        sx = e.getRawX(); sy = e.getRawY(); ox = bp.x; oy = bp.y;
                        down = System.currentTimeMillis(); return true;
                    case MotionEvent.ACTION_MOVE:
                        bp.x = ox + (int) (e.getRawX() - sx);
                        bp.y = oy + (int) (e.getRawY() - sy);
                        Ui.update(FloatWindow.this, b, bp); return true;
                    case MotionEvent.ACTION_UP:
                        if (System.currentTimeMillis() - down < 250
                                && Math.abs(e.getRawX() - sx) < 10
                                && Math.abs(e.getRawY() - sy) < 10) {
                            Ui.remove(FloatWindow.this, b);
                            ball = null;
                            panelLp.x = bp.x; panelLp.y = bp.y;
                            showPanel();
                        }
                        return true;
                }
                return false;
            }
        });
        ball = b;
        Ui.add(this, b, bp);
    }

    private void setStatus(String s) {
        lastStatus = s;
        if (status != null) status.setText(s);
    }

    // ---------------- 录制 ----------------
    private void startRecord() {
        if (recording) return;
        if (!A11y.ready()) { Ui.toast(this, "请先在系统设置里开启无障碍服务"); return; }
        if (GesturePlayer.get().isRunning()) { Ui.toast(this, "正在执行脚本，先终止"); return; }
        recording = true;
        setStatus("录制中…");
        Ui.remove(this, panel); panel = null;   // 录制时收起面板，避免误录
        Ui.remove(this, ball); ball = null;     // 小球也要收起来
        Ui.remove(this, listWin); listWin = null;

        int mode = Repo.get(this).recordMode();
        mask = new RecordMask(this, mode, Repo.get(this).defaultPress(), new RecordMask.Cb() {
            @Override public void onStop(List<Action> actions) { finishRecord(actions); }
            @Override public void onCancel() { finishRecord(null); }
            @Override public void onCount(int n) { }
        });
        mask.show();
    }

    private void finishRecord(List<Action> actions) {
        if (mask != null) { mask.hide(); mask = null; }
        recording = false;
        if (actions != null && !actions.isEmpty()) {
            Script s = new Script();
            s.name = "录制_" + new SimpleDateFormat("MMdd_HHmmss", Locale.CHINA).format(new Date());
            s.actions.addAll(actions);
            s.repeat = 1;
            s.interval = 1000;
            Repo.get(this).save(s);
            Ui.toast(this, "已保存：" + s.name + "（" + actions.size() + " 步）");
            notifyChanged();
        } else {
            Ui.toast(this, actions == null ? "已取消录制" : "没有录到动作");
        }
        if (panel == null) showPanel();
        setStatus("待机");
    }

    // ---------------- 执行 ----------------
    private void showChooser() {
        if (!A11y.ready()) { Ui.toast(this, "请先开启无障碍服务"); return; }
        List<Script> list = Repo.get(this).all();
        if (list.isEmpty()) { Ui.toast(this, "还没有脚本，先录一个"); return; }
        LinearLayout box = Ui.col(this);
        final View[] holder = new View[1];
        for (final Script s : list) {
            LinearLayout r = Ui.row(this);
            TextView t = Ui.text(this, s.name + "  (" + s.actions.size() + "步)", 13, Ui.TXT, false);
            r.addView(t, Ui.lp(0, -2, 1));
            Button go = Ui.btn(this, "执行", Ui.OK, v -> {
                Ui.remove(this, holder[0]);
                run(s);
            });
            r.addView(go, Ui.lp(-2, -2, 0));
            r.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
            box.addView(r, Ui.lp(-1, -2, 0));
        }
        holder[0] = Ui.dialog(this, "选择要执行的脚本", Ui.scroll(this, box), 280);
    }

    private void run(final Script s) {
        GesturePlayer.get().play(s, new GesturePlayer.Cb() {
            @Override public void onStart(Script sc) { setStatus("执行：" + sc.name); }
            @Override public void onProgress(int loop, int total, int step, int stepCount) {
                setStatus("第" + loop + (total == Integer.MAX_VALUE ? "/∞" : "/" + total)
                        + "轮  " + (step + 1) + "/" + stepCount);
            }
            @Override public void onFinish(boolean cancelled) {
                setStatus(cancelled ? "已终止" : "执行完成");
            }
            @Override public void onError(String msg) { Ui.toast(FloatWindow.this, msg); setStatus("待机"); }
        });
    }

    private void stopAll() {
        GesturePlayer.get().stop();
        if (recording && mask != null) mask.cancel();
        setStatus("待机");
        Ui.toast(this, "已终止");
    }

    // ---------------- 悬浮脚本列表 ----------------
    private void showList() {
        Ui.remove(this, listWin);
        LinearLayout box = Ui.col(this);
        List<Script> list = Repo.get(this).all();
        if (list.isEmpty()) box.addView(Ui.text(this, "暂无脚本", 13, Ui.TXT, false));
        for (final Script s : list) {
            LinearLayout card = Ui.col(this);
            card.setBackground(Ui.round(this, Color.WHITE, 10, Ui.BG_DEEP, 1));
            card.setPadding(Ui.dp(this, 8), Ui.dp(this, 6), Ui.dp(this, 8), Ui.dp(this, 6));
            card.addView(Ui.text(this, s.name, 13, Ui.TXT, true), Ui.lp(-1, -2, 0));
            card.addView(Ui.text(this, s.actions.size() + " 步 • 次数 "
                    + (s.repeat <= 0 ? "∞" : s.repeat) + " • 间隔 " + s.interval + "ms",
                    11, 0xFF5D6D7E, false), Ui.lp(-1, -2, 0));
            LinearLayout r = Ui.row(this);
            r.addView(Ui.btn(this, "执行", Ui.OK, v -> { Ui.remove(this, listWin); listWin = null; run(s); }),
                    Ui.lp(0, -2, 1));
            r.addView(Ui.btn(this, "次数", Ui.ACCENT, v -> askRepeat(s)), Ui.lp(0, -2, 1));
            r.addView(Ui.btn(this, "间隔", Ui.ACCENT, v -> askInterval(s)), Ui.lp(0, -2, 1));
            card.addView(r, Ui.lp(-1, -2, 0));
            LinearLayout.LayoutParams cp = Ui.lp(-1, -2, 0);
            cp.bottomMargin = Ui.dp(this, 6);
            box.addView(card, cp);
        }
        listWin = Ui.dialog(this, "脚本列表", Ui.scroll(this, box), 300);
    }

    private void askRepeat(final Script s) {
        LinearLayout box = Ui.col(this);
        final android.widget.EditText e = Ui.input(this, "0=无限", String.valueOf(s.repeat), true);
        box.addView(e, Ui.lp(-1, -2, 0));
        final View[] h = new View[1];
        box.addView(Ui.btn(this, "保存", Ui.OK, v -> {
            try { s.repeat = Integer.parseInt(e.getText().toString().trim()); } catch (Exception ex) { s.repeat = 1; }
            Repo.get(this).save(s); notifyChanged(); Ui.remove(this, h[0]); showList();
        }), Ui.lp(-1, -2, 0));
        h[0] = Ui.dialog(this, "运行次数（0=无限）", box, 260);
    }

    private void askInterval(final Script s) {
        LinearLayout box = Ui.col(this);
        final android.widget.EditText e = Ui.input(this, "毫秒", String.valueOf(s.interval), true);
        box.addView(e, Ui.lp(-1, -2, 0));
        final View[] h = new View[1];
        box.addView(Ui.btn(this, "保存", Ui.OK, v -> {
            try { s.interval = Long.parseLong(e.getText().toString().trim()); } catch (Exception ex) { s.interval = 1000; }
            Repo.get(this).save(s); notifyChanged(); Ui.remove(this, h[0]); showList();
        }), Ui.lp(-1, -2, 0));
        h[0] = Ui.dialog(this, "每轮间隔（毫秒）", box, 260);
    }

    private void notifyChanged() {
        Intent i = new Intent(ACTION_CHANGED);
        i.setPackage(getPackageName());
        sendBroadcast(i);
    }

    // ---------------- 整窗拖动的容器 ----------------
    public static class DragLayout extends LinearLayout {
        public interface DragListener { void onDrag(int dx, int dy); }
        private DragListener listener;
        private float lastX, lastY, downX, downY;
        private boolean dragging;
        private int slop;

        public DragLayout(Context c) {
            super(c);
            slop = ViewConfiguration.get(c).getScaledTouchSlop();
        }
        public void setDragListener(DragListener l) { listener = l; }

        @Override public boolean onInterceptTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = lastX = e.getRawX(); downY = lastY = e.getRawY();
                    dragging = false;
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (!dragging && (Math.abs(e.getRawX() - downX) > slop
                            || Math.abs(e.getRawY() - downY) > slop)) {
                        dragging = true;
                        lastX = e.getRawX(); lastY = e.getRawY();
                    }
                    break;
            }
            return dragging;
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_MOVE:
                    if (dragging && listener != null) {
                        int dx = (int) (e.getRawX() - lastX);
                        int dy = (int) (e.getRawY() - lastY);
                        listener.onDrag(dx, dy);
                        lastX = e.getRawX(); lastY = e.getRawY();
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    return true;
            }
            return true;
        }
    }
}
