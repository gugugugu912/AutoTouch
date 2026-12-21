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
    private long suppressUntil;  // 转发注入期间忽略回灌事件
    private TouchView touchView;

    public RecordMask(Context ctx, int mode, long defaultPress, Cb cb) {
        this.ctx = ctx; this.mode = mode; this.defaultPress = defaultPress; this.cb = cb;
        session.setDefaultPress(defaultPress);
    }

    public void show() {
        if (shown) return;
        shown = true;
        if (mode == 1) buildPassThrough();
        else buildIntercept();
        buildBar();          // ★ 控制条必须最后添加，否则被全屏蒙版盖住点不到
        refreshInfo();
    }

    public void hide() {
        if (!shown) return;
        shown = false;
        Ui.remove(ctx, maskView); maskView = null;
        Ui.remove(ctx, bar); bar = null;
    }

    public void stop() {
        List<Action> out = new ArrayList<>(session.actions);
        hide();
        cb.onStop(out);
    }

    public void cancel() {
        hide();
        cb.onCancel();
    }

    private void refreshInfo() {
        if (info != null) {
            String m = mode == 0 ? "拦截转发" : (mode == 1 ? "真穿透" : "静默");
            info.setText("录制中[" + m + "] " + session.actions.size() + " 步");
        }
        cb.onCount(session.actions.size());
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

    /** 判断是否是无障碍注入回灌的事件 */
    private boolean isInjected(MotionEvent e) {
        try { if ((e.getFlags() & 0x800) != 0) return true; } catch (Throwable ignored) {}
        return SystemClock.uptimeMillis() < suppressUntil;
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

    /** 把刚录到的动作原样注入回游戏 */
    private void forward(Action a) {
        A11y sv = A11y.get();
        if (sv == null) return;
        suppressUntil = SystemClock.uptimeMillis() + a.duration + 180;
        sv.performAsync(A11y.build(a));
    }
}
