package com.example.autotouch.floatwin;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.example.autotouch.core.A11y;
import com.example.autotouch.core.GesturePlayer;
import com.example.autotouch.core.Recorder;
import com.example.autotouch.model.Action;
import com.example.autotouch.model.Repo;

import java.util.ArrayList;
import java.util.List;

/** 录制蒙版：实时（旁路偷听）/ 兼容（拦截+抬手补发），带诊断 */
public class RecordMask {

    public interface Cb {
        void onStop(List<Action> actions);
        void onCancel();
        void onCount(int n);
    }

    private final Context ctx;
    private final Cb cb;
    private boolean realtime;

    private final Recorder.Session session = new Recorder.Session();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private View maskView, bar, markView;
    private WindowManager.LayoutParams barLp;
    private TextView info, diag;
    private TouchView touchView;
    private volatile boolean shown;
    private long lastInfo, startAt;
    private boolean forwarding;

    private final Runnable watchdog = new Runnable() {
        @Override public void run() {
            if (!shown) return;
            try { session.tick(); } catch (Throwable ignored) {}
            refreshInfo();
            ui.postDelayed(this, 400);
        }
    };

    public RecordMask(Context ctx, int mode, long defaultPress, Cb cb) {
        this.ctx = ctx;
        this.cb = cb;
        session.setDefaultPress(defaultPress);
        realtime = Build.VERSION.SDK_INT >= 34;
    }

    public void setSegMs(int v) { }

    public void show() {
        if (shown) return;
        shown = true;
        startAt = SystemClock.uptimeMillis();
        session.reset();
        session.setOffset(0, 0);
        A11y a = A11y.get();
        if (a != null) a.enableMotion();
        buildLayer();
        if (!shown) return;
        buildBar();
        lastInfo = 0;
        refreshInfo();
        ui.postDelayed(watchdog, 400);
    }

    private void buildLayer() {
        if (realtime) {
            A11y.setMotionCb(motionCb);
            buildMarkLayer();
        } else {
            A11y.setMotionCb(null);
            buildIntercept();
        }
    }

    public void hide() {
        if (!shown) return;
        shown = false;
        A11y.setMotionCb(null);
        ui.removeCallbacks(watchdog);
        try { session.cancelGesture(); } catch (Throwable ignored) {}
        Win.setPassthrough(false);
        Ui.remove(ctx, maskView); maskView = null;
        Ui.remove(ctx, markView); markView = null;
        Ui.remove(ctx, bar); bar = null; info = null; diag = null;
        touchView = null;
    }

    public void stop() {
        List<Action> out;
        try { out = session.snapshot(); } catch (Throwable t) { out = new ArrayList<>(); }
        hide();
        if (cb != null) cb.onStop(out);
    }

    public void cancel() {
        hide();
        if (cb != null) cb.onCancel();
    }

    /** 手动切换实时/兼容 */
    private void toggleMode() {
        List<Action> keep;
        try { keep = session.snapshot(); } catch (Throwable t) { keep = new ArrayList<>(); }
        A11y.setMotionCb(null);
        Ui.remove(ctx, maskView); maskView = null;
        Ui.remove(ctx, markView); markView = null;
        touchView = null;
        realtime = !realtime;
        buildLayer();
        try {
            session.reset();
            for (Action x : keep) session.actions.add(x);
        } catch (Throwable ignored) {}
        lastInfo = 0;
        refreshInfo();
        Ui.toast(ctx, realtime ? "已切到实时模式" : "已切到兼容模式");
    }

    private void refreshInfo() {
        long now = SystemClock.uptimeMillis();
        if (now - lastInfo < 200) return;
        lastInfo = now;
        int n = session.size();
        if (info != null) info.setText((realtime ? "实时录制 " : "兼容录制 ") + n + " 步");
        if (diag != null) {
            diag.setText("ev=" + A11y.motionCount + "  " + A11y.motionState
                    + "  sdk=" + Build.VERSION.SDK_INT);
        }
        if (cb != null) cb.onCount(n);
    }

    // ===== 实时：系统旁路回调（子线程，事件已拷贝） =====
    private final A11y.MotionCb motionCb = new A11y.MotionCb() {
        @Override public void onMotion(MotionEvent e) {
            if (!shown || !realtime) return;
            if (GesturePlayer.get().isRunning()) return;
            if (Build.VERSION.SDK_INT >= 34) {
                try { if ((e.getFlags() & 0x800) != 0) return; } catch (Throwable ignored) {}
            }
            if (onBar(e.getRawX(), e.getRawY())) return;
            handle(e, SystemClock.uptimeMillis());   // 直接处理，session 内部同步
        }
    };

    private boolean onBar(float x, float y) {
        if (bar == null) return false;
        try {
            int[] p = new int[2];
            bar.getLocationOnScreen(p);
            return x >= p[0] && x <= p[0] + bar.getWidth()
                    && y >= p[1] && y <= p[1] + bar.getHeight();
        } catch (Throwable t) { return false; }
    }

    private void handle(MotionEvent e, long t) {
        if (!shown) return;
        int action = e.getActionMasked();
        int idx = e.getActionIndex();
        try {
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_POINTER_DOWN: {
                    float x = e.getX(idx), y = e.getY(idx);
                    session.down(e.getPointerId(idx), x, y, t);
                    mark(x, y);
                    break;
                }
                case MotionEvent.ACTION_MOVE: {
                    int n = e.getPointerCount();
                    for (int i = 0; i < n; i++)
                        session.move(e.getPointerId(i), e.getX(i), e.getY(i), t);
                    if (n > 0) mark(e.getX(0), e.getY(0));
                    break;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_POINTER_UP: {
                    boolean end = session.up(e.getPointerId(idx), e.getX(idx), e.getY(idx), t);
                    if (end) {
                        ui.post(() -> { lastInfo = 0; refreshInfo(); });
                        if (!realtime) ui.post(this::forwardLast);
                    }
                    break;
                }
                case MotionEvent.ACTION_CANCEL:
                    session.cancelGesture();
                    break;
            }
        } catch (Throwable ignored) {}
    }

    private void forwardLast() {
        if (forwarding) return;
        final A11y a = A11y.get();
        if (a == null) return;
        Action last;
        try {
            List<Action> all = session.snapshot();
            if (all.isEmpty()) return;
            last = all.get(all.size() - 1);
        } catch (Throwable t) { return; }
        if (last.type == Action.WAIT) return;
        forwarding = true;
        Win.setPassthrough(true);
        final long dur = Math.max(30, last.duration);
        ui.postDelayed(() -> {
            a.performAsync(A11y.build(last));
            ui.postDelayed(() -> {
                Win.setPassthrough(false);
                forwarding = false;
            }, dur + 150);
        }, 60);
    }

    // ===== 控制条 =====
    private void buildBar() {
        FloatWindow.DragLayout box = new FloatWindow.DragLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.round(ctx, Ui.BG, 14, Ui.DANGER, 1));
        box.setPadding(Ui.dp(ctx, 10), Ui.dp(ctx, 6), Ui.dp(ctx, 10), Ui.dp(ctx, 8));

        info = Ui.text(ctx, "录制中", 12, Ui.TXT, true);
        info.setGravity(Gravity.CENTER);
        box.addView(info, Ui.lp(-1, -2, 0));

        diag = Ui.text(ctx, "ev=0", 9, 0xFF5D6D7E, false);
        diag.setGravity(Gravity.CENTER);
        box.addView(diag, Ui.lp(-1, -2, 0));

        LinearLayout r = Ui.row(ctx);
        r.addView(Ui.btn(ctx, "停止保存", Ui.OK, v -> stop()), Ui.lp(0, -2, 1));
        r.addView(new View(ctx), Ui.lp(Ui.dp(ctx, 4), 1, 0));
        r.addView(Ui.btn(ctx, "取消", 0xFF7F8C8D, v -> cancel()), Ui.lp(0, -2, 1));
        LinearLayout.LayoutParams rp = Ui.lp(-1, -2, 0);
        rp.topMargin = Ui.dp(ctx, 4);
        box.addView(r, rp);

        box.addView(Ui.btn(ctx, "切换 实时/兼容", Ui.ACCENT, v -> toggleMode()),
                top(Ui.lp(-1, -2, 0), 4));

        barLp = Ui.params(Ui.dp(ctx, 210), -2,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, Ui.dp(ctx, 30));

        box.setDragListener(new FloatWindow.DragLayout.DragListener() {
            long last;
            @Override public void onDrag(int dx, int dy) {
                barLp.x += dx; barLp.y += dy;
                long now = SystemClock.uptimeMillis();
                if (now - last < 32) return;
                last = now;
                Ui.update(ctx, bar, barLp);
            }
        });
        bar = box;
        Ui.add(ctx, bar, barLp);
    }

    private LinearLayout.LayoutParams top(LinearLayout.LayoutParams p, int dp) {
        p.topMargin = Ui.dp(ctx, dp);
        return p;
    }

    // ===== 视图层 =====
    private void buildMarkLayer() {
        touchView = new TouchView(ctx);
        WindowManager.LayoutParams p = Ui.params(-1, -1,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                Gravity.TOP | Gravity.START, 0, 0);
        markView = touchView;
        if (!Ui.add(ctx, touchView, p)) { touchView = null; markView = null; }
    }

    private void buildIntercept() {
        FrameLayout root = new FrameLayout(ctx);
        touchView = new TouchView(ctx);
        root.addView(touchView, new FrameLayout.LayoutParams(-1, -1));
        WindowManager.LayoutParams p = Ui.params(-1, -1,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                Gravity.TOP | Gravity.START, 0, 0);
        maskView = root;
        if (!Ui.add(ctx, root, p)) {
            shown = false;
            maskView = null; touchView = null;
            Ui.toast(ctx, "录制层创建失败，请检查悬浮窗权限");
        }
    }

    private class TouchView extends View {
        final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        final boolean showMark;
        final int r16, r4;
        float mx, my;
        long markTime, lastDraw;

        TouchView(Context c) {
            super(c);
            boolean sm = true;
            try { sm = Repo.get(c).showTouchMark(); } catch (Throwable ignored) {}
            showMark = sm;
            r16 = Ui.dp(c, 16);
            r4 = Ui.dp(c, 4);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(Ui.dp(c, 2));
            dot.setStyle(Paint.Style.FILL);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (!shown || realtime) return false;
            handle(e, SystemClock.uptimeMillis());
            return true;
        }

        final Runnable fade = new Runnable() {
            @Override public void run() {
                if (!shown || !showMark) return;
                invalidate();
                if (SystemClock.uptimeMillis() - markTime > 400) return;
                ui.postDelayed(this, 100);
            }
        };

        @Override protected void onDraw(Canvas canvas) {
            if (!showMark) return;
            long age = SystemClock.uptimeMillis() - markTime;
            if (age > 400) return;
            int alpha = (int) (200 * (1 - age / 400f));
            ring.setColor(Color.argb(alpha, 231, 76, 60));
            canvas.drawCircle(mx, my, r16, ring);
            dot.setColor(Color.argb(alpha, 46, 134, 193));
            canvas.drawCircle(mx, my, r4, dot);
        }
    }

    private void mark(final float x, final float y) {
        ui.post(() -> {
            TouchView tv = touchView;
            if (tv == null || !tv.showMark) return;
            tv.mx = x; tv.my = y;
            tv.markTime = SystemClock.uptimeMillis();
            if (tv.markTime - tv.lastDraw < 33) return;
            tv.lastDraw = tv.markTime;
            tv.invalidate();
            ui.removeCallbacks(tv.fade);
            ui.postDelayed(tv.fade, 100);
        });
    }
}
