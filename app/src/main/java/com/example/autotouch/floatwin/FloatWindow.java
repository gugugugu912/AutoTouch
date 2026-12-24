package com.example.autotouch.floatwin;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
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

/**
 * 悬浮窗服务：圆角淡蓝面板，整窗可拖动
 *
 * 相比原版的关键修复：
 *  1 destroying 标志：销毁过程中绝不再 addView（原版 onDestroy→stopAll→showPanel 会 WindowLeaked）
 *  2 保存脚本走 Repo 异步，主线程零 I/O（原版 finishRecord 主线程全量 JSON → ANR）
 *  3 拖动限频 16ms：updateViewLayout 是同步 Binder，原版每个 MOVE 都调
 *  4 去掉面板的 FLAG_LAYOUT_NO_LIMITS + 边界钳制，防止拖出屏幕再也点不回来
 *  5 通知栏「强制关闭所有悬浮窗」：屏幕被挡住时的救命入口
 *  6 所有窗口走 Ui→Win 登记制，无障碍掉线也能正确移除
 *  7 列表异步加载 + 最多渲染 40 项，脚本多时不卡
 */
public class FloatWindow extends Service {

    public static final String ACTION_CHANGED = "com.example.autotouch.SCRIPTS_CHANGED";
    private static final String ACTION_FORCE_CLOSE = "AT_FORCE_CLOSE";

    private static volatile FloatWindow inst;

    public static boolean showing() {
        FloatWindow i = inst;
        return i != null && (i.panel != null || i.ball != null);
    }

    private DragLayout panel;
    private WindowManager.LayoutParams panelLp;
    private TextView status;
    private RecordMask mask;
    private View listWin;
    private View ball;
    private volatile boolean recording;
    private volatile boolean destroying;
    private String lastStatus = "待机";

    private final Handler ui = new Handler(Looper.getMainLooper());

    public static void start(Context c) {
        Intent i = new Intent(c, FloatWindow.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Throwable t) {
            Ui.toast(c, "启动悬浮窗失败：" + t.getMessage());
        }
    }

    public static void stopSelf(Context c) {
        try { c.stopService(new Intent(c, FloatWindow.class)); } catch (Throwable ignored) {}
    }

    public static void recordFromUi(Context c) {
        FloatWindow i = inst;
        if (i == null) { Ui.toast(c, "请先显示悬浮窗"); return; }
        i.startRecord();
    }

    public static void stopAllFromUi() {
        FloatWindow i = inst;
        if (i != null) i.stopAll();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        inst = this;
        startNotif();
        showPanel();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_FORCE_CLOSE.equals(intent.getAction())) {
            Win.removeAll();
            GesturePlayer.get().stop();
            if (mask != null) { mask.hide(); mask = null; }
            recording = false;
            panel = null; ball = null; listWin = null; status = null;
            Ui.toast(this, "已强制关闭所有悬浮窗");
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (panel == null && ball == null) showPanel();
        return START_STICKY;
    }

    @Override public void onDestroy() {
        destroying = true;                 // ★ 先置位，防止后续链路里 addView
        GesturePlayer.get().stop();
        if (mask != null) { mask.hide(); mask = null; }
        recording = false;
        Win.removeAll();
        panel = null; ball = null; listWin = null; status = null;
        inst = null;
        super.onDestroy();
    }

    // ---------------- 通知栏 ----------------

    private void startNotif() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            String ch = "auto_touch_float";
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel c = new NotificationChannel(ch, "悬浮窗运行中",
                        NotificationManager.IMPORTANCE_LOW);   // MIN 会被折叠，看不到救命按钮
                c.setShowBadge(false);
                nm.createNotificationChannel(c);
            }

            Intent kill = new Intent(this, FloatWindow.class);
            kill.setAction(ACTION_FORCE_CLOSE);
            int fl = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) fl |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getService(this, 99, kill, fl);

            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, ch) : new Notification.Builder(this);
            b.setContentTitle("AutoTouch 运行中")
             .setContentText("屏幕若点不动，点「强制关闭」")
             .setSmallIcon(android.R.drawable.ic_menu_mylocation)
             .setOngoing(true)
             .addAction(android.R.drawable.ic_menu_close_clear_cancel, "强制关闭所有悬浮窗", pi);

            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(1001, b.build(),
                        android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(1001, b.build());
            }
        } catch (Throwable t) {
            android.util.Log.e("AT_FW", "startNotif fail", t);
        }
    }

    // ---------------- 主面板 ----------------

    private void showPanel() {
        if (destroying || panel != null) return;
        Win.remove(ball); ball = null;
        final Context c = this;

        panel = new DragLayout(c);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(Ui.round(c, Ui.BG, 16, Ui.ACCENT, 1));
        panel.setPadding(Ui.dp(c, 10), Ui.dp(c, 8), Ui.dp(c, 10), Ui.dp(c, 10));
        panel.setAlpha(0.96f);

        status = Ui.text(c, lastStatus, 12, Ui.TXT, true);
        status.setGravity(Gravity.CENTER);
        panel.addView(status, Ui.lp(-1, -2, 0));

        LinearLayout r1 = Ui.row(c);
        r1.addView(Ui.btn(c, "● 录制", Ui.DANGER, v -> startRecord()), Ui.lp(0, -2, 1));
        r1.addView(new View(c), Ui.lp(Ui.dp(c, 6), 1, 0));
        r1.addView(Ui.btn(c, "▶ 执行", Ui.OK, v -> showChooser()), Ui.lp(0, -2, 1));
        panel.addView(r1, Ui.lp(-1, -2, 0));

        LinearLayout r2 = Ui.row(c);
        r2.addView(Ui.btn(c, "■ 终止", 0xFF7F8C8D, v -> stopAll()), Ui.lp(0, -2, 1));
        r2.addView(new View(c), Ui.lp(Ui.dp(c, 6), 1, 0));
        r2.addView(Ui.btn(c, "☰ 脚本", Ui.ACCENT, v -> showList()), Ui.lp(0, -2, 1));
        LinearLayout.LayoutParams p2 = Ui.lp(-1, -2, 0);
        p2.topMargin = Ui.dp(c, 6);
        panel.addView(r2, p2);

        TextView hide = Ui.text(c, "拖动移动 • 点此收起", 10, 0xFF5D6D7E, false);
        hide.setGravity(Gravity.CENTER);
        hide.setPadding(0, Ui.dp(c, 6), 0, 0);
        hide.setOnClickListener(v -> collapse());
        panel.addView(hide, Ui.lp(-1, -2, 0));

        // ★ 去掉 FLAG_LAYOUT_NO_LIMITS，配合 clampPanel 防止拖出屏幕
        panelLp = Ui.params(Ui.dp(c, 190), -2,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                Gravity.TOP | Gravity.START, Ui.dp(c, 12), Ui.dp(c, 220));

        panel.setDragListener(new DragLayout.DragListener() {
            long last;
            @Override public void onDrag(int dx, int dy) {
                panelLp.x += dx; panelLp.y += dy;
                clampPanel();
                long now = SystemClock.uptimeMillis();
                if (now - last < 16) return;      // 每帧最多一次 Binder
                last = now;
                Win.update(panel, panelLp);
            }
        });
        Ui.add(c, panel, panelLp);
    }

    private void clampPanel() {
        A11y a = A11y.get();
        int[] s = a != null ? a.screenSize() : new int[]{1080, 2400};
        int w = Ui.dp(this, 190);
        int h = Ui.dp(this, 170);
        panelLp.x = Math.max(0, Math.min(panelLp.x, Math.max(0, s[0] - w)));
        panelLp.y = Math.max(0, Math.min(panelLp.y, Math.max(0, s[1] - h)));
    }

    /** 收起成小圆球，点一下展开 */
    private void collapse() {
        if (panel == null) return;
        final int px = panelLp.x, py = panelLp.y;
        Win.remove(panel);
        panel = null; status = null;

        final TextView b = Ui.text(this, "AT", 14, Color.WHITE, true);
        b.setGravity(Gravity.CENTER);
        b.setBackground(Ui.round(this, Ui.ACCENT, 24, 0, 0));
        int s = Ui.dp(this, 46);
        b.setWidth(s); b.setHeight(s);

        final WindowManager.LayoutParams bp = Ui.params(s, s,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                Gravity.TOP | Gravity.START, px, py);

        b.setOnTouchListener(new View.OnTouchListener() {
            float sx, sy; int ox, oy; long down, lastUpd;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        sx = e.getRawX(); sy = e.getRawY();
                        ox = bp.x; oy = bp.y;
                        down = SystemClock.uptimeMillis();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        bp.x = ox + (int) (e.getRawX() - sx);
                        bp.y = oy + (int) (e.getRawY() - sy);
                        long now = SystemClock.uptimeMillis();
                        if (now - lastUpd >= 16) { lastUpd = now; Win.update(b, bp); }
                        return true;
                    case MotionEvent.ACTION_UP:
                        Win.update(b, bp);
                        if (SystemClock.uptimeMillis() - down < 250
                                && Math.abs(e.getRawX() - sx) < 10
                                && Math.abs(e.getRawY() - sy) < 10) {
                            Win.remove(b);
                            ball = null;
                            if (panelLp != null) { panelLp.x = bp.x; panelLp.y = bp.y; }
                            ui.post(FloatWindow.this::showPanel);
                        }
                        return true;
                }
                return false;
            }
        });
        ball = b;
        Ui.add(this, b, bp);
    }

    private void setStatus(final String s) {
        lastStatus = s;
        ui.post(() -> { if (status != null) status.setText(s); });
    }

    // ---------------- 录制 ----------------

    private void startRecord() {
        if (recording) return;
        if (!A11y.ready()) { Ui.toast(this, "请先在系统设置里开启无障碍服务"); return; }
        if (GesturePlayer.get().isRunning()) { Ui.toast(this, "正在执行脚本，先终止"); return; }

        recording = true;
        setStatus("录制中…");
        Win.remove(panel); panel = null; status = null;
        Win.remove(ball); ball = null;
        Win.remove(listWin); listWin = null;

        final Repo repo = Repo.get(this);
        mask = new RecordMask(this, repo.recordMode(), repo.defaultPress(), new RecordMask.Cb() {
            @Override public void onStop(List<Action> actions) { finishRecord(actions); }
            @Override public void onCancel() { finishRecord(null); }
            @Override public void onCount(int n) { }
        });
        mask.setSegMs(repo.streamSeg());
        mask.show();
    }

    private void finishRecord(final List<Action> actions) {
        if (mask != null) { mask.hide(); mask = null; }
        recording = false;
        if (destroying) return;

        if (actions != null && !actions.isEmpty()) {
            final Script s = new Script();
            s.name = "录制_" + new SimpleDateFormat("MMdd_HHmmss", Locale.CHINA).format(new Date());
            s.actions.addAll(actions);
            s.repeat = 1;
            s.interval = 1000;
            Repo.get(this).save(s);        // ★ 异步写盘，主线程零 I/O
            Ui.toast(this, "已保存：" + s.name + "（" + actions.size() + " 步）");
        } else {
            Ui.toast(this, actions == null ? "已取消录制" : "没有录到动作");
        }
        ui.post(() -> {
            if (!destroying && panel == null && ball == null) showPanel();
        });
        setStatus("待机");
    }

    // ---------------- 执行 ----------------

    private void showChooser() {
        if (!A11y.ready()) { Ui.toast(this, "请先开启无障碍服务"); return; }
        Repo.get(this).loadAsync(list -> {
            if (destroying) return;
            if (list.isEmpty()) { Ui.toast(this, "还没有脚本，先录一个"); return; }
            LinearLayout box = Ui.col(this);
            final View[] holder = new View[1];
            int n = 0;
            for (final Script s : list) {
                if (++n > 40) break;
                LinearLayout r = Ui.row(this);
                r.addView(Ui.text(this, s.name + " (" + s.actions.size() + "步)", 13, Ui.TXT, false),
                        Ui.lp(0, -2, 1));
                r.addView(Ui.btn(this, "执行", Ui.OK, v -> {
                    Win.remove(holder[0]);
                    run(s);
                }), Ui.lp(-2, -2, 0));
                r.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
                box.addView(r, Ui.lp(-1, -2, 0));
            }
            Win.remove(listWin);
            listWin = Ui.dialog(this, "选择要执行的脚本", Ui.scroll(this, box), 280);
        });
    }

    private void run(final Script s) {
        GesturePlayer.get().play(s, new GesturePlayer.Cb() {
            @Override public void onStart(Script sc) { setStatus("执行：" + sc.name); }
            @Override public void onProgress(int loop, int total, int step, int stepCount) {
                setStatus("第" + loop + (total == Integer.MAX_VALUE ? "/∞" : "/" + total)
                        + "轮 " + (step + 1) + "/" + stepCount);
            }
            @Override public void onFinish(boolean cancelled) {
                setStatus(cancelled ? "已终止" : "执行完成");
            }
            @Override public void onError(String msg) {
                Ui.toast(FloatWindow.this, msg);
                setStatus("待机");
            }
        });
    }

    private void stopAll() {
        GesturePlayer.get().stop();
        if (recording && mask != null) mask.cancel();
        setStatus("待机");
    }

    // ---------------- 悬浮脚本列表 ----------------

    private void showList() {
        Repo.get(this).loadAsync(list -> {
            if (destroying) return;
            Win.remove(listWin);
            LinearLayout box = Ui.col(this);
            if (list.isEmpty()) box.addView(Ui.text(this, "暂无脚本", 13, Ui.TXT, false));
            int n = 0;
            for (final Script s : list) {
                if (++n > 40) {
                    box.addView(Ui.text(this, "…更多请到主界面查看", 12, 0xFF5D6D7E, false),
                            Ui.lp(-1, -2, 0));
                    break;
                }
                LinearLayout card = Ui.col(this);
                card.setBackground(Ui.round(this, Color.WHITE, 10, Ui.BG_DEEP, 1));
                card.setPadding(Ui.dp(this, 8), Ui.dp(this, 6), Ui.dp(this, 8), Ui.dp(this, 6));
                card.addView(Ui.text(this, s.name, 13, Ui.TXT, true), Ui.lp(-1, -2, 0));
                card.addView(Ui.text(this, s.actions.size() + " 步 • 次数 "
                        + (s.repeat <= 0 ? "∞" : s.repeat) + " • 间隔 " + s.interval + "ms",
                        11, 0xFF5D6D7E, false), Ui.lp(-1, -2, 0));
                LinearLayout r = Ui.row(this);
                r.addView(Ui.btn(this, "执行", Ui.OK, v -> {
                    Win.remove(listWin); listWin = null; run(s);
                }), Ui.lp(0, -2, 1));
                card.addView(r, Ui.lp(-1, -2, 0));
                LinearLayout.LayoutParams cp = Ui.lp(-1, -2, 0);
                cp.bottomMargin = Ui.dp(this, 6);
                box.addView(card, cp);
            }
            listWin = Ui.dialog(this, "脚本列表", Ui.scroll(this, box), 300);
        });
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
                    downX = lastX = e.getRawX();
                    downY = lastY = e.getRawY();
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
