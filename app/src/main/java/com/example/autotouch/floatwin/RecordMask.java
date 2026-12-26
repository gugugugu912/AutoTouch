package com.example.autotouch.floatwin;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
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

import com.example.autotouch.core.Recorder;
import com.example.autotouch.model.Action;
import com.example.autotouch.model.Repo;

import java.util.ArrayList;
import java.util.List;

/**
 * 录制蒙版（安全版）：只静默录制，不做实时转发注入。
 * 彻底断掉「注入→被自己录到→再注入」的自激回环，不会一录制就卡死。
 */
public class RecordMask {

    public interface Cb {
        void onStop(List<Action> actions);
        void onCancel();
        void onCount(int n);
    }

    private final Context ctx;
    private final Cb cb;

    private final Recorder.Session session = new Recorder.Session();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private View maskView, bar;
    private WindowManager.LayoutParams maskLp, barLp;
    private TextView info;
    private TouchView touchView;
    private volatile boolean shown;
    private long lastInfo;

    private final Runnable watchdog = new Runnable() {
        @Override public void run() {
            if (!shown) return;
            try { session.tick(); } catch (Throwable ignored) {}
            refreshInfo();
            ui.postDelayed(this, 500);
        }
    };

    public RecordMask(Context ctx, int mode, long defaultPress, Cb cb) {
        this.ctx = ctx;
        this.cb = cb;
        session.setDefaultPress(defaultPress);
    }

    /** 兼容旧调用：安全版不做流式转发 */
    public void setSegMs(int v) { }

    public void show() {
        if (shown) return;
        shown = true;
        session.reset();
        buildIntercept();
        if (!shown) return;
        buildBar();
        lastInfo = 0;
        refreshInfo();
        ui.postDelayed(watchdog, 500);
        Ui.toast(ctx, "静默录制中：操作会被记录，点停止后保存");
    }

    public void hide() {
        if (!shown) return;
        shown = false;
        ui.removeCallbacks(watchdog);
        try { session.cancelGesture(); } catch (Throwable ignored) {}
        Ui.remove(ctx, maskView); maskView = null; touchView = null;
        Ui.remove(ctx, bar); bar = null; info = null;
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

    private void refreshInfo() {
        long now = SystemClock.uptimeMillis();
        if (now - lastInfo < 250) return;
        lastInfo = now;
        int n = session.size();
        if (info != null) info.setText("录制中 " + n + " 步");
        if (cb != null) cb.onCount(n);
    }

    private void buildBar() {
        FloatWindow.DragLayout box = new FloatWindow.DragLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.round(ctx, Ui.BG, 14, Ui.DANGER, 1));
        box.setPadding(Ui.dp(ctx, 10), Ui.dp(ctx, 6), Ui.dp(ctx, 10), Ui.dp(ctx, 8));

        info = Ui.text(ctx, "录制中", 12, Ui.TXT, true);
        info.setGravity(Gravity.CENTER);
        box.addView(info, Ui.lp(-1, -2, 0));

        LinearLayout r = Ui.row(ctx);
        Button stop = Ui.btn(ctx, "停止并保存", Ui.OK, v -> stop());
        Button cancel = Ui.btn(ctx, "取消", 0xFF7F8C8D, v -> cancel());
        r.addView(stop, Ui.lp(0, -2, 1));
        r.addView(new View(ctx), Ui.lp(Ui.dp(ctx, 6), 1, 0));
        r.addView(cancel, Ui.lp(0, -2, 1));
        LinearLayout.LayoutParams rp = Ui.lp(-1, -2, 0);
        rp.topMargin = Ui.dp(ctx, 4);
        box.addView(r, rp);

        barLp = Ui.params(Ui.dp(ctx, 200), -2,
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

    private void buildIntercept() {
        FrameLayout root = new FrameLayout(ctx);
        touchView = new TouchView(ctx);
        root.addView(touchView, new FrameLayout.LayoutParams(-1, -1));
        maskLp = Ui.params(-1, -1,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                Gravity.TOP | Gravity.START, 0, 0);
        maskView = root;
        if (!Ui.add(ctx, root, maskLp)) {
            shown = false;
            maskView = null; touchView = null;
            Ui.toast(ctx, "录制层创建失败，请检查悬浮窗权限");
        }
    }

    private class TouchView extends View {
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final boolean showMark;
        private final int r16, r4;
        private float mx, my;
        private long markTime, lastDraw;

        TouchView(Context c) {
            super(c);
            setBackgroundColor(0x01000000);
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
            if (!shown) return false;
            long t = SystemClock.uptimeMillis();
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
                        for (int i = 0; i < n; i++) {
                            session.move(e.getPointerId(i), e.getX(i), e.getY(i), t);
                        }
                        if (n > 0) mark(e.getX(0), e.getY(0));
                        break;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_POINTER_UP: {
                        boolean end = session.up(e.getPointerId(idx), e.getX(idx), e.getY(idx), t);
                        if (end) { lastInfo = 0; refreshInfo(); }
                        break;
                    }
                    case MotionEvent.ACTION_CANCEL:
                        session.cancelGesture();
                        break;
                }
            } catch (Throwable ignored) {}
            return true;
        }

        /** 限频重绘，最多约 30fps */
        private void mark(float x, float y) {
            if (!showMark) return;
            mx = x; my = y;
            markTime = SystemClock.uptimeMillis();
            if (markTime - lastDraw < 33) return;
            lastDraw = markTime;
            invalidate();
            ui.removeCallbacks(fade);
            ui.postDelayed(fade, 100);
        }

        private final Runnable fade = new Runnable() {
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
}
