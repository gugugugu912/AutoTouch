package com.example.autotouch.floatwin;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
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
import com.example.autotouch.core.Recorder;
import com.example.autotouch.core.Streamer;
import com.example.autotouch.model.Action;
import com.example.autotouch.model.Repo;

import java.util.List;

/**
 * 录制蒙版（重构版）
 *
 * mode 0 = 流式转发：拦截 + continueStroke 分段实时注入，游戏近实时响应（延迟约 50~120ms）
 * mode 2 = 静默录制：只录不转发，100% 保真、零回环、零卡死（最稳）
 * mode 1 = 已废弃：真穿透 ACTION_OUTSIDE 只有 DOWN，系统能力上限，自动降级为 2
 *
 * 相比原版的关键修复：
 *  1 删除 suppressUntil 时间盲区（它会吞掉真实输入造成"假死"）
 *    改用 MotionEvent.getFlags() 的 FLAG_IS_ACCESSIBILITY_EVENT 判据
 *  2 无法识别回灌的机型自动降级为静默录制，物理断环，绝不自激
 *  3 转发从"抬手后整段补发"改为 Streamer 流式分段，按住期间游戏就有输入
 *  4 触摸标记改脏矩形 invalidate，不再全屏重绘
 *  5 showTouchMark 构造时读一次，onDraw 零 I/O
 *  6 手势看门狗 + 快照取数据 + 控制条拖动限频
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
    private final Streamer streamer = new Streamer();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private View maskView;      // 全屏拦截层
    private View bar;           // 停止/取消 控制条
    private WindowManager.LayoutParams maskLp, barLp;
    private TextView info;
    private TouchView touchView;
    private volatile boolean shown;

    private long lastInfo;
    /** 流式分段时长 ms，越小越跟手但越耗性能，30~120 */
    private int segMs = 50;

    private final Runnable watchdog = new Runnable() {
        @Override public void run() {
            if (!shown) return;
            session.tick();                 // 超时手势强制收尾，防丢 UP 残留
            ui.postDelayed(this, 1000);
        }
    };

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
            Ui.toast(ctx, "本机无法识别注入回灌，已改为静默录制以防卡死");
        }
        this.mode = m;
        session.setDefaultPress(defaultPress);
    }

    /** 本机是否能可靠区分「真实手指」和「无障碍注入」 */
    private static boolean canFilter() {
        if (Build.VERSION.SDK_INT < 34) return false;
        try {
            MotionEvent.class.getMethod("getFlags");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public void setSegMs(int v) { segMs = Math.max(30, Math.min(120, v)); }

    // ================= 生命周期 =================

    public void show() {
        if (shown) return;
        shown = true;
        session.reset();
        buildIntercept();
        buildBar();          // 控制条必须最后添加，否则被全屏蒙版盖住点不到
        lastInfo = 0;
        refreshInfo();
        if (mode == 0) {
            streamer.setSegMs(segMs);
            streamer.start();
        }
        ui.postDelayed(watchdog, 1000);
    }

    public void hide() {
        if (!shown) return;
        shown = false;
        ui.removeCallbacks(watchdog);
        streamer.stop();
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
        if (now - lastInfo < 250) return;   // 限频，避免频繁 measure/layout
        lastInfo = now;
        int n = session.size();
        if (info != null) {
            String m = mode == 0 ? "流式转发" : "静默录制";
            info.setText("录制中[" + m + "] " + n + " 步");
        }
        cb.onCount(n);
    }

    // ================= 控制条 =================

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
                if (now - last < 16) return;   // 每帧最多一次 Binder 调用
                last = now;
                Ui.update(ctx, bar, barLp);
            }
        });
        bar = box;
        Ui.add(ctx, bar, barLp);
    }

    // ================= 全屏拦截层 =================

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
            Ui.toast(ctx, "录制层创建失败，请检查悬浮窗/无障碍权限");
        }
    }

    /** 只靠系统标记判断回灌，绝不用时间盲区 */
    private boolean isInjected(MotionEvent e) {
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                int f = e.getFlags();
                if ((f & 0x800) != 0) return true;   // FLAG_IS_ACCESSIBILITY_EVENT
                if ((f & 0x8) != 0) return true;     // FLAG_IS_GENERATED_GESTURE
            } catch (Throwable ignored) {}
        }
        return false;
    }

    // ================= 触摸采集视图 =================

    private class TouchView extends View {
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final boolean showMark;      // 只读一次，不在 onDraw 里读
        private final int markR;
        private final Rect dirty = new Rect();
        private float mx, my;
        private long markTime;

        TouchView(Context c) {
            super(c);
            setBackgroundColor(0x01000000);
            showMark = Repo.get(c).showTouchMark();
            markR = Ui.dp(c, 20);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(Ui.dp(c, 2));
            dot.setStyle(Paint.Style.FILL);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (!shown) return false;
            // 诊断期可打开：com.example.autotouch.core.Diag.logReal(e);
            if (isInjected(e)) return true;

            long t = SystemClock.uptimeMillis();
            int action = e.getActionMasked();
            int idx = e.getActionIndex();

            switch (action) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_POINTER_DOWN: {
                    int id = e.getPointerId(idx);
                    float x = e.getX(idx), y = e.getY(idx);
                    session.down(id, x, y, t);
                    if (mode == 0) streamer.down(id, x, y);
                    mark(x, y);
                    break;
                }
                case MotionEvent.ACTION_MOVE: {
                    int n = e.getPointerCount();
                    for (int i = 0; i < n; i++) {
                        int id = e.getPointerId(i);
                        float x = e.getX(i), y = e.getY(i);
                        session.move(id, x, y, t);
                        if (mode == 0) streamer.move(id, x, y);
                    }
                    if (n > 0) mark(e.getX(0), e.getY(0));
                    break;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_POINTER_UP: {
                    int id = e.getPointerId(idx);
                    float x = e.getX(idx), y = e.getY(idx);
                    boolean end = session.up(id, x, y, t);
                    if (mode == 0) streamer.up(id, x, y);
                    if (end) { lastInfo = 0; refreshInfo(); }
                    break;
                }
                case MotionEvent.ACTION_CANCEL:
                    session.cancelGesture();
                    if (mode == 0) streamer.cancelAll();
                    break;
            }
            return true;
        }

        /** 脏矩形：只重绘触点周围，不再全屏 invalidate */
        private void mark(float x, float y) {
            if (!showMark) return;
            int ox = (int) mx, oy = (int) my;
            mx = x; my = y;
            markTime = SystemClock.uptimeMillis();
            int r = markR + 4;
            dirty.set((int) x - r, (int) y - r, (int) x + r, (int) y + r);
            dirty.union(ox - r, oy - r, ox + r, oy + r);
            invalidate(dirty);
            ui.removeCallbacks(fade);
            ui.postDelayed(fade, 60);
        }

        private final Runnable fade = new Runnable() {
            @Override public void run() {
                if (!shown || !showMark) return;
                if (SystemClock.uptimeMillis() - markTime > 400) return;
                int r = markR + 4;
                invalidate((int) mx - r, (int) my - r, (int) mx + r, (int) my + r);
                ui.postDelayed(this, 60);
            }
        };

        @Override protected void onDraw(Canvas canvas) {
            if (!showMark) return;
            long age = SystemClock.uptimeMillis() - markTime;
            if (age > 400) return;
            int alpha = (int) (200 * (1 - age / 400f));
            ring.setColor(Color.argb(alpha, 231, 76, 60));
            canvas.drawCircle(mx, my, Ui.dp(ctx, 16), ring);
            dot.setColor(Color.argb(alpha, 46, 134, 193));
            canvas.drawCircle(mx, my, Ui.dp(ctx, 4), dot);
        }
    }
}
