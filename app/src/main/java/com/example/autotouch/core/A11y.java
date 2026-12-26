package com.example.autotouch.core;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.GestureDescription;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;

import com.example.autotouch.model.Action;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** 无障碍服务：手势注入 + 截图 + 全局单例 */
public class A11y extends AccessibilityService {

    private static final String TAG = "AT_A11Y";

    /** GestureDescription 系统硬限制 */
    public static final int MAX_STROKES = 10;
    public static final long MAX_STROKE_MS = 59000;

    /** 一条 path 最多保留的点数（录制会产生成千上万个点，必须抽稀，否则注入极慢/卡死） */
    public static final int MAX_PATH_POINTS = 200;

    /** 系统对 takeScreenshot 的频率限制：约 1 秒 1 次 */
    private static final long SHOT_MIN_INTERVAL_MS = 1100;
    private static final long SHOT_TIMEOUT_MS = 3000;

    private static volatile A11y sInst;
    public static A11y get() { return sInst; }
    public static boolean ready() { return sInst != null; }

    public final Handler handler = new Handler(Looper.getMainLooper());

    private HandlerThread gestureThread;   // 供调用方排队执行脚本
    private Handler gestureHandler;
    private HandlerThread cbThread;        // 专门跑手势回调，避免和等待线程互锁
    private Handler cbHandler;
    private HandlerThread shotThread;
    private Handler shotHandler;

    private volatile int screenW, screenH;

    private final AtomicBoolean shotBusy = new AtomicBoolean(false);
    private volatile long lastShotAt = 0;

    @Override
    protected void onServiceConnected() {
        sInst = this;

        gestureThread = new HandlerThread("at-gesture");
        gestureThread.start();
        gestureHandler = new Handler(gestureThread.getLooper());

        cbThread = new HandlerThread("at-gesture-cb");
        cbThread.start();
        cbHandler = new Handler(cbThread.getLooper());

        shotThread = new HandlerThread("at-shot");
        shotThread.start();
        shotHandler = new Handler(shotThread.getLooper());

        try {
            AccessibilityServiceInfo info = getServiceInfo();
            if (info != null) {
                // 只订阅必要事件，事件太多会拖慢主线程
                info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED;
                info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
                info.notificationTimeout = 100;
                // 千万不要开 TOUCH_EXPLORATION / FILTER_KEY_EVENTS，会改变触摸行为导致“点了没反应”
                info.flags &= ~AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE;
                info.flags &= ~AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
                setServiceInfo(info);
            }
        } catch (Throwable t) {
            Log.w(TAG, "setServiceInfo: " + t);
        }
        refreshScreenSize();
    }

    public Handler gestureHandler() { return gestureHandler; }

    private void quitThreads() {
        try { if (gestureThread != null) gestureThread.quitSafely(); } catch (Throwable ignored) {}
        try { if (cbThread != null) cbThread.quitSafely(); } catch (Throwable ignored) {}
        try { if (shotThread != null) shotThread.quitSafely(); } catch (Throwable ignored) {}
        gestureThread = null; gestureHandler = null;
        cbThread = null; cbHandler = null;
        shotThread = null; shotHandler = null;
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }
    @Override public void onInterrupt() { }

    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        refreshScreenSize();   // 横竖屏切换后坐标才对
    }

    @Override public boolean onUnbind(android.content.Intent intent) {
        cleanup();
        return super.onUnbind(intent);
    }

    @Override public void onDestroy() {
        cleanup();
        super.onDestroy();
    }

    private void cleanup() {
        sInst = null;
        // 悬浮窗必须在主线程移除，否则可能抛异常/卡住 binder 线程
        try {
            handler.post(new Runnable() {
                @Override public void run() {
                    try { com.example.autotouch.floatwin.Win.removeAll(); } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable ignored) {}
        quitThreads();
    }

    // ---------------------------------------------------------------- 手势

    /**
     * 同步等待式注入。
     * 禁止在主线程 / 手势回调线程调用（会自动降级为异步，绝不阻塞）。
     */
    public boolean perform(GestureDescription g, long timeoutMs) {
        if (g == null) return false;

        Looper me = Looper.myLooper();
        boolean onMain = (me == Looper.getMainLooper());
        boolean onCb = (cbThread != null && me == cbThread.getLooper());
        if (onMain || onCb) {           // 关键：避免自己等自己造成死锁
            performAsync(g);
            return true;
        }

        final CountDownLatch latch = new CountDownLatch(1);
        final boolean[] ok = {false};

        boolean dispatched;
        try {
            dispatched = dispatchGesture(g, new GestureResultCallback() {
                @Override public void onCompleted(GestureDescription d) {
                    ok[0] = true; latch.countDown();
                }
                @Override public void onCancelled(GestureDescription d) {
                    ok[0] = false; latch.countDown();
                }
            }, cbHandler);              // 回调走独立线程
        } catch (Throwable e) {
            Log.w(TAG, "dispatchGesture 异常: " + e);
            return false;
        }
        if (!dispatched) return false;

        long need = Math.max(300, timeoutMs);
        try { need = Math.max(need, g.getDuration() + 800); } catch (Throwable ignored) {}
        need = Math.min(need, MAX_STROKE_MS + 3000);

        try {
            if (!latch.await(need, TimeUnit.MILLISECONDS)) {
                Log.w(TAG, "手势等待超时 " + need + "ms");
                return false;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        return ok[0];
    }

    /** 异步注入 */
    public void performAsync(GestureDescription g) {
        if (g == null) return;
        try { dispatchGesture(g, null, cbHandler); } catch (Throwable ignored) {}
    }

    /** 便捷：点击（异步） */
    public void tap(float x, float y) {
        Action a = new Action();
        a.type = Action.TAP;
        a.x = x; a.y = y; a.duration = 50;
        performAsync(build(a));
    }

    /** 把一个 Action 转成手势（带上限保护 + 坐标/点数保护） */
    public static GestureDescription build(Action a) {
        GestureDescription.Builder b = new GestureDescription.Builder();
        if (a == null) return b.build();

        int added = 0;

        if (a.type == Action.MULTI && a.strokes != null && !a.strokes.isEmpty()) {
            for (Action.Stroke s : a.strokes) {
                if (added >= MAX_STROKES) {
                    Log.w(TAG, "stroke 超过 " + MAX_STROKES + " 条，已截断");
                    break;
                }
                if (s == null) continue;
                Path p = pathOf(s.points);
                if (p == null) continue;
                long st = clamp(s.start, 0, MAX_STROKE_MS - 1);
                long du = clamp(s.duration, 1, MAX_STROKE_MS - st);
                try {
                    b.addStroke(new GestureDescription.StrokeDescription(p, st, du));
                    added++;
                } catch (Throwable t) {
                    Log.w(TAG, "addStroke 失败: " + t.getMessage());
                }
            }
        } else if (a.type == Action.SWIPE) {
            Path p = new Path();
            float[] s = fix(a.x, a.y), e = fix(a.x2, a.y2);
            p.moveTo(s[0], s[1]);
            p.lineTo(e[0], e[1]);
            try {
                b.addStroke(new GestureDescription.StrokeDescription(
                        p, 0, clamp(a.duration, 1, MAX_STROKE_MS)));
                added++;
            } catch (Throwable ignored) {}
        }

        if (added == 0) {   // TAP / LONG_TAP / 兜底
            Path p = new Path();
            float[] s = fix(a.x, a.y);
            p.moveTo(s[0], s[1]);
            p.lineTo(s[0] + 0.5f, s[1]);   // 必须有位移，纯 moveTo 的 path 会被系统 cancel
            try {
                b.addStroke(new GestureDescription.StrokeDescription(
                        p, 0, clamp(a.duration <= 0 ? 50 : a.duration, 1, MAX_STROKE_MS)));
            } catch (Throwable ignored) {}
        }
        return b.build();
    }

    private static long clamp(long v, long lo, long hi) {
        if (hi < lo) hi = lo;
        return v < lo ? lo : (v > hi ? hi : v);
    }

    /** 坐标合法化：NaN / 越界都会让整条手势被 cancel */
    private static float[] fix(float x, float y) {
        if (Float.isNaN(x) || Float.isInfinite(x)) x = 0;
        if (Float.isNaN(y) || Float.isInfinite(y)) y = 0;
        A11y s = sInst;
        if (s != null) {
            int[] wh = s.screenSize();
            if (wh[0] > 0 && wh[1] > 0) {
                x = clamp((long) x, 0, wh[0] - 1);
                y = clamp((long) y, 0, wh[1] - 1);
            }
        }
        return new float[]{x, y};
    }

    /** 录制点抽稀：去掉抖动重复点 + 均匀降采样，最多 MAX_PATH_POINTS 个 */
    private static Path pathOf(List<Action.Pt> pts) {
        if (pts == null || pts.isEmpty()) return null;

        List<Action.Pt> src = new ArrayList<>(pts.size());
        float lx = Float.NaN, ly = Float.NaN;
        for (Action.Pt q : pts) {
            if (q == null) continue;
            float[] f = fix(q.x, q.y);
            if (!Float.isNaN(lx) && Math.abs(f[0] - lx) < 1f && Math.abs(f[1] - ly) < 1f) continue;
            src.add(new Action.Pt(f[0], f[1]));
            lx = f[0]; ly = f[1];
        }
        if (src.isEmpty()) return null;

        int n = src.size();
        int step = n > MAX_PATH_POINTS ? (int) Math.ceil(n / (double) MAX_PATH_POINTS) : 1;

        Path p = new Path();
        Action.Pt first = src.get(0);
        p.moveTo(first.x, first.y);
        boolean moved = false;
        for (int i = step; i < n; i += step) {
            Action.Pt q = src.get(i);
            p.lineTo(q.x, q.y);
            moved = true;
        }
        Action.Pt last = src.get(n - 1);
        if (last.x != first.x || last.y != first.y) {
            p.lineTo(last.x, last.y);
            moved = true;
        }
        if (!moved) p.lineTo(first.x + 0.5f, first.y);
        return p;
    }

    // ---------------------------------------------------------------- 屏幕尺寸

    /** 屏幕真实尺寸（含状态栏/导航栏/挖孔） */
    public int[] screenSize() {
        if (screenW <= 0 || screenH <= 0) refreshScreenSize();
        return new int[]{screenW, screenH};
    }

    public void refreshScreenSize() {
        try {
            WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.graphics.Rect r = wm.getCurrentWindowMetrics().getBounds();
                screenW = r.width(); screenH = r.height();
            } else {
                android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
                wm.getDefaultDisplay().getRealMetrics(dm);
                screenW = dm.widthPixels; screenH = dm.heightPixels;
            }
        } catch (Throwable t) {
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            screenW = dm.widthPixels; screenH = dm.heightPixels;
        }
    }

    // ---------------------------------------------------------------- 截图

    public interface ShotCb { void onShot(Bitmap bmp); }

    /**
     * 截图（异步、非阻塞）。回调在后台线程，更新 UI 请自己切主线程。
     * 已做：并发去重 + 1 秒频率限制 + 超时兜底，绝不会因为连续调用把线程堆死。
     */
    public void screenshot(final ShotCb cb) {
        if (cb == null) return;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) { cb.onShot(null); return; }
        final Handler sh = shotHandler;
        if (sh == null) { cb.onShot(null); return; }

        if (!shotBusy.compareAndSet(false, true)) {   // 上一张还没回来，直接丢弃这次请求
            cb.onShot(null);
            return;
        }

        long wait = SHOT_MIN_INTERVAL_MS - (SystemClock.uptimeMillis() - lastShotAt);
        Runnable task = new Runnable() {
            @Override public void run() { doShot(cb); }
        };
        try {
            if (wait > 0) sh.postDelayed(task, wait);
            else sh.post(task);
        } catch (Throwable t) {
            shotBusy.set(false);
            cb.onShot(null);
        }
    }

    private void doShot(final ShotCb cb) {
        final Handler sh = shotHandler;
        final AtomicBoolean delivered = new AtomicBoolean(false);

        final Runnable finishFail = new Runnable() {
            @Override public void run() {
                if (delivered.compareAndSet(false, true)) {
                    shotBusy.set(false);
                    try { cb.onShot(null); } catch (Throwable ignored) {}
                }
            }
        };

        // 超时兜底：系统不回调时也不会永久占住 shotBusy
        if (sh != null) sh.postDelayed(finishFail, SHOT_TIMEOUT_MS);

        try {
            Executor ex = new Executor() {
                @Override public void execute(Runnable r) {
                    Handler h = shotHandler;
                    if (h != null) h.post(r); else r.run();
                }
            };
            takeScreenshot(Display.DEFAULT_DISPLAY, ex, new TakeScreenshotCallback() {
                @Override public void onSuccess(ScreenshotResult result) {
                    Bitmap bmp = null;
                    Bitmap hw = null;
                    try {
                        hw = Bitmap.wrapHardwareBuffer(
                                result.getHardwareBuffer(), result.getColorSpace());
                        if (hw != null) bmp = hw.copy(Bitmap.Config.ARGB_8888, false);
                    } catch (Throwable t) {
                        Log.w(TAG, "wrap/copy 失败: " + t);
                    }
                    try { if (hw != null) hw.recycle(); } catch (Throwable ignored) {}
                    try { result.getHardwareBuffer().close(); } catch (Throwable ignored) {}
                    try { result.close(); } catch (Throwable ignored) {}

                    lastShotAt = SystemClock.uptimeMillis();
                    if (delivered.compareAndSet(false, true)) {
                        shotBusy.set(false);
                        try { cb.onShot(bmp); } catch (Throwable ignored) {}
                    } else if (bmp != null) {
                        bmp.recycle();
                    }
                }
                @Override public void onFailure(int errorCode) {
                    Log.w(TAG, "截图失败 code=" + errorCode);
                    lastShotAt = SystemClock.uptimeMillis();
                    finishFail.run();
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "takeScreenshot 异常: " + t);
            finishFail.run();
        }
    }

    /** 同步截图，只能在子线程调用；主线程调用直接返回 null，绝不阻塞 UI */
    public Bitmap screenshotSync(long timeoutMs) {
        if (Looper.myLooper() == Looper.getMainLooper()) return null;
        final CountDownLatch latch = new CountDownLatch(1);
        final Bitmap[] out = {null};
        screenshot(new ShotCb() {
            @Override public void onShot(Bitmap bmp) { out[0] = bmp; latch.countDown(); }
        });
        try {
            latch.await(Math.max(500, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return out[0];
    }
}
