package com.example.autotouch.floatwin;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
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
import com.example.autotouch.core.Recorder;
import com.example.autotouch.model.Action;

import java.util.ArrayList;
import java.util.List;

/**
 * 录制蒙版
 * mode 0 = 拦截 + 实时转发（推荐，能拿到按下时长/轨迹/多指，游戏也会响应）
 * mode 1 = 真穿透（1x1 窗口 + ACTION_OUTSIDE，事件直接进游戏，零延迟，只拿按下坐标）
 * mode 2 = 静默拦截（只录不转发，游戏不响应）
 */
public class RecordMask {

    public interface Cb {
        void onStop(List<Action> actions);
        void onCancel();
        void onCount(int n);
    }

    private final Context ctx;
    private final int mode;
    private final long defaultPress;
    private final Cb cb;
    private final Recorder.Session session = new Recorder.Session();

    private View maskView;      // 全屏拦截层 或 1x1 穿透监听层
    private View bar;           // 停止/取消 控制条
    private WindowManager.LayoutParams maskLp, barLp;
    private TextView info;
    private boolean shown;
    private final android.os.Handler ui =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private long lastInfo;
    private final Runnable watchdog = new Runnable() {
        @Override public void run() {
            if (!shown) return;
            session.tick();                 // 超时手势强制收尾
            ui.postDelayed(this, 1000);
        }
    };

    private TouchView touchView;

       public RecordMask(Context ctx, int mode, long defaultPress, Cb cb) {
        this.ctx = ctx;
        this.defaultPress = defaultPress;
        this.cb = cb;
        int m = mode;
        if (m == 1) {
            m = 2;
            Ui.toast(ctx, "真穿透只能录到按下点，已改为静默录制");
        }
        if (m == 0 && !canFilter()) {
            m = 2;
            Ui.toast(ctx, "本机无法识别注入回灌，已改为静默录制以防自激卡死");
        }
        this.mode = m;
        session.setDefaultPress(defaultPress);
    }

    /** 本机是否能可靠区分「真实手指」和「无障碍注入」 */
    private static boolean canFilter() {
        if (android.os.Build.VERSION.SDK_INT < 34) return false;
        try {
            android.view.MotionEvent.class.getMethod("getFlags");
            return true;
        } catch (Throwable t) { return false; }
    }


    public void show() {
        if (shown) return;
        shown = true;
        session.reset();
        if (mode == 1) buildPassThrough();
        else buildIntercept();
        buildBar();
        refreshInfo();
        ui.postDelayed(watchdog, 1000);
    }

    public void hide() {
        if (!shown) return;
        shown = false;
        ui.removeCallbacks(watchdog);
        session.cancelGesture();
        Ui.remove(ctx, maskView); maskView = null; touchView = null;
        Ui.remove(ctx, bar); bar = null; info = null;
    }

    public void stop() {
        List<Action> out = session.snapshot();
        hide();
        cb.onStop(out);
    }


    public void cancel() {
        hide();
        cb.onCancel();
    }

    private void refreshInfo() {
        long now = SystemClock.uptimeMillis();
        if (now - lastInfo < 250) return;
        lastInfo = now;
        if (info != null) {
            String m = mode == 0 ? "拦截转发" : (mode == 1 ? "真穿透" : "静默");
            info.setText("录制中[" + m + "] " + session.size() + " 步");
        }
        cb.onCount(session.size());
    }


    // ---------- 控制条（停止 / 取消），可拖动 ----------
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
        View sp = new View(ctx);
        r.addView(sp, Ui.lp(Ui.dp(ctx, 6), 1, 0));
        r.addView(cancel, Ui.lp(0, -2, 1));
        LinearLayout.LayoutParams rp = Ui.lp(-1, -2, 0);
        rp.topMargin = Ui.dp(ctx, 4);
        box.addView(r, rp);

        barLp = Ui.params(Ui.dp(ctx, 200), -2,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, Ui.dp(ctx, 30));
        box.setDragListener((dx, dy) -> { barLp.x += dx; barLp.y += dy; Ui.update(ctx, bar, barLp); });
        bar = box;
        Ui.add(ctx, bar, barLp);
    }

    // ---------- 模式 0 / 2：全屏拦截 ----------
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
        Ui.add(ctx, root, maskLp);
    }

    // ---------- 模式 1：真穿透（1x1 + WATCH_OUTSIDE_TOUCH） ----------
    private void buildPassThrough() {
        View v = new View(ctx) {
            @Override public boolean onTouchEvent(MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_OUTSIDE) {
                    float x = e.getRawX(), y = e.getRawY();
                    session.outsideTap(x, y, SystemClock.uptimeMillis());
                    refreshInfo();
                    return true;
                }
                return super.onTouchEvent(e);
            }
        };
        v.setBackgroundColor(Color.TRANSPARENT);
        maskLp = Ui.params(1, 1,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                Gravity.TOP | Gravity.START, 0, 0);
        maskView = v;
        Ui.add(ctx, v, maskLp);
    }

        /** 只靠系统标记判断，绝不用时间盲区 */
    private boolean isInjected(MotionEvent e) {
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            try {
                int f = e.getFlags();
                if ((f & 0x800) != 0) return true;   // FLAG_IS_ACCESSIBILITY_EVENT
                if ((f & 0x8) != 0) return true;     // FLAG_IS_GENERATED_GESTURE
            } catch (Throwable ignored) {}
        }
        return false;
    }


    /** 拦截层：记录 + 转发 */
    private class TouchView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float mx, my; private long markTime;

        TouchView(Context c) { super(c); setBackgroundColor(0x01000000); }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (!shown) return false;
            if (isInjected(e)) return true;   // 忽略自己注入的手势

            long t = SystemClock.uptimeMillis();
            int action = e.getActionMasked();
            int idx = e.getActionIndex();

            switch (action) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_POINTER_DOWN: {
                    int id = e.getPointerId(idx);
                    float x = e.getX(idx), y = e.getY(idx);
                    session.down(id, x, y, t);
                    mark(x, y);
                    break;
                }
                case MotionEvent.ACTION_MOVE: {
                    for (int i = 0; i < e.getPointerCount(); i++) {
                        session.move(e.getPointerId(i), e.getX(i), e.getY(i), t);
                    }
                    mark(e.getX(0), e.getY(0));
                    break;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_POINTER_UP: {
                    int id = e.getPointerId(idx);
                    boolean end = session.up(id, e.getX(idx), e.getY(idx), t);
                    if (end) {
                        refreshInfo();
                        if (mode == 0 && !session.actions.isEmpty()) {
                            Action last = session.actions.get(session.actions.size() - 1);
                            forward(last);
                        }
                    }
                    break;
                }
                case MotionEvent.ACTION_CANCEL:
                    session.cancelGesture();
                    break;
            }
            return true;
        }

        private void mark(float x, float y) {
            mx = x; my = y; markTime = SystemClock.uptimeMillis();
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            if (!Repo_showMark()) return;
            long age = SystemClock.uptimeMillis() - markTime;
            if (age > 400) return;
            int alpha = (int) (200 * (1 - age / 400f));
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Ui.dp(ctx, 2));
            paint.setColor(Color.argb(alpha, 231, 76, 60));
            canvas.drawCircle(mx, my, Ui.dp(ctx, 16), paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.argb(alpha, 46, 134, 193));
            canvas.drawCircle(mx, my, Ui.dp(ctx, 4), paint);
            postInvalidateDelayed(30);
        }

        private boolean Repo_showMark() {
            return com.example.autotouch.model.Repo.get(ctx).showTouchMark();
        }
    }

        /** 把刚录到的动作注入回游戏（不再设置任何盲区） */
    private void forward(Action a) {
        A11y sv = A11y.get();
        if (sv == null) return;
        sv.performAsync(A11y.build(a));
    }

}
