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
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;

import com.example.autotouch.model.Action;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class A11y extends AccessibilityService {

    private static final String TAG = "AT_A11Y";
    public static final int MAX_STROKES = 10;
    public static final long MAX_STROKE_MS = 59000;
    public static final int MAX_PATH_POINTS = 200;
    private static final long SHOT_MIN_INTERVAL_MS = 1100;
    private static final long SHOT_TIMEOUT_MS = 3000;

    private static volatile A11y sInst;
    public static A11y get() { return sInst; }
    public static boolean ready() { return sInst != null; }

    public final Handler handler = new Handler(Looper.getMainLooper());
    private HandlerThread gestureThread, cbThread, shotThread;
    private Handler gestureHandler, cbHandler, shotHandler;
    private volatile int screenW, screenH;
    private final AtomicBoolean shotBusy = new AtomicBoolean(false);
    private volatile long lastShotAt = 0;

    public interface MotionCb { void onMotion(MotionEvent e); }
    private static volatile MotionCb sMotionCb;
    public static volatile long motionCount = 0;
    public static volatile String motionState = "未初始化";

    public static void setMotionCb(MotionCb cb) { sMotionCb = cb; }
    public static boolean motionSupported() { return Build.VERSION.SDK_INT >= 34; }
    public static boolean motionReady() { return motionSupported() && sInst != null; }

    private static int motionFlag() {
        try {
            java.lang.reflect.Field f = AccessibilityServiceInfo.class.getField("FLAG_SEND_MOTION_EVENTS");
            return f.getInt(null);
        } catch (Throwable t) { return 0x2000; }
    }

    /** 开启触摸监听：flag + 输入源（两种 API 都试） */
    public boolean enableMotion() {
        if (Build.VERSION.SDK_INT < 34) { motionState = "系统低于14"; return false; }
        boolean flagOk = false, srcOk = false;
        int src = InputDevice.SOURCE_TOUCHSCREEN | InputDevice.SOURCE_STYLUS;
        try {
            AccessibilityServiceInfo info = getServiceInfo();
            if (info == null) info = new AccessibilityServiceInfo();
            info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED;
            info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
            info.notificationTimeout = 100;
            info.flags |= motionFlag();
            info.flags &= ~AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE;

            // ★ API 34 正确做法：设在 info 上
            try {
                Method m = AccessibilityServiceInfo.class
                        .getMethod("setMotionEventSources", int.class);
                m.invoke(info, src);
                srcOk = true;
            } catch (Throwable t) { Log.w(TAG, "info.sources: " + t); }

            setServiceInfo(info);
            flagOk = true;
        } catch (Throwable t) { Log.w(TAG, "flag: " + t); }

        // API 35 的做法，一并尝试
        try {
            Method m2 = AccessibilityService.class.getMethod("setMotionEventSources", int.class);
            m2.invoke(this, src);
            srcOk = true;
        } catch (Throwable ignored) {}

        motionState = "flag=" + flagOk + " src=" + srcOk;
        Log.i(TAG, "enableMotion " + motionState);
        return flagOk;
    }

    /** 系统回调（API 34+）。事件会被回收，必须拷贝后再用 */
    public void onMotionEvent(MotionEvent e) {
        motionCount++;
        MotionCb cb = sMotionCb;
        if (cb == null || e == null) return;
        MotionEvent copy = null;
        try {
            copy = MotionEvent.obtain(e);
            cb.onMotion(copy);
        } catch (Throwable t) {
            Log.w(TAG, "onMotion: " + t);
        } finally {
            if (copy != null) { try { copy.recycle(); } catch (Throwable ignored) {} }
        }
    }

    @Override protected void onServiceConnected() {
        sInst = this;
        gestureThread = new HandlerThread("at-gesture"); gestureThread.start();
        gestureHandler = new Handler(gestureThread.getLooper());
        cbThread = new HandlerThread("at-gesture-cb"); cbThread.start();
        cbHandler = new Handler(cbThread.getLooper());
        shotThread = new HandlerThread("at-shot"); shotThread.start();
        shotHandler = new Handler(shotThread.getLooper());
        enableMotion();
        refreshScreenSize();
        Log.i(TAG, "connected sdk=" + Build.VERSION.SDK_INT);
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

    @Override public void onAccessibilityEvent(AccessibilityEvent e) { }
    @Override public void onInterrupt() { }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c); refreshScreenSize();
    }

    @Override public boolean onUnbind(android.content.Intent i) { cleanup(); return super.onUnbind(i); }
    @Override public void onDestroy() { cleanup(); super.onDestroy(); }

    private void cleanup() {
        sInst = null; sMotionCb = null;
        try {
            handler.post(new Runnable() { @Override public void run() {
                try { com.example.autotouch.floatwin.Win.removeAll(); } catch (Throwable ignored) {}
            }});
        } catch (Throwable ignored) {}
        quitThreads();
    }

    public boolean perform(GestureDescription g, long timeoutMs) {
        if (g == null) return false;
        Looper me = Looper.myLooper();
        if (me == Looper.getMainLooper() || (cbThread != null && me == cbThread.getLooper())) {
            performAsync(g); return true;
        }
        final CountDownLatch latch = new CountDownLatch(1);
        final boolean[] ok = {false};
        boolean d;
        try {
            d = dispatchGesture(g, new GestureResultCallback() {
                @Override public void onCompleted(GestureDescription x) { ok[0] = true; latch.countDown(); }
                @Override public void onCancelled(GestureDescription x) { ok[0] = false; latch.countDown(); }
            }, cbHandler);
        } catch (Throwable e) { return false; }
        if (!d) return false;
        long need = Math.min(Math.max(300, timeoutMs), MAX_STROKE_MS + 3000);
        try { if (!latch.await(need, TimeUnit.MILLISECONDS)) return false; }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
        return ok[0];
    }

    public void performAsync(GestureDescription g) {
        if (g == null) return;
        try { dispatchGesture(g, null, cbHandler); } catch (Throwable ignored) {}
    }

    public void tap(float x, float y) {
        Action a = new Action();
        a.type = Action.TAP; a.x = x; a.y = y; a.duration = 50;
        performAsync(build(a));
    }

    public static GestureDescription build(Action a) {
        GestureDescription.Builder b = new GestureDescription.Builder();
        if (a == null) return b.build();
        int added = 0;
        if (a.type == Action.MULTI && a.strokes != null && !a.strokes.isEmpty()) {
            for (Action.Stroke s : a.strokes) {
                if (added >= MAX_STROKES || s == null) continue;
                Path p = pathOf(s.points);
                if (p == null) continue;
                long st = clamp(s.start, 0, MAX_STROKE_MS - 1);
                long du = clamp(s.duration, 1, MAX_STROKE_MS - st);
                try { b.addStroke(new GestureDescription.StrokeDescription(p, st, du)); added++; }
                catch (Throwable ignored) {}
            }
        } else if (a.type == Action.SWIPE) {
            Path p = new Path();
            float[] s = fix(a.x, a.y), e = fix(a.x2, a.y2);
            p.moveTo(s[0], s[1]); p.lineTo(e[0], e[1]);
            try {
                b.addStroke(new GestureDescription.StrokeDescription(p, 0, clamp(a.duration, 1, MAX_STROKE_MS)));
                added++;
            } catch (Throwable ignored) {}
        }
        if (added == 0) {
            Path p = new Path();
            float[] s = fix(a.x, a.y);
            p.moveTo(s[0], s[1]); p.lineTo(s[0] + 0.5f, s[1]);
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

    private static Path pathOf(List<Action.Pt> pts) {
        if (pts == null || pts.isEmpty()) return null;
        List<Action.Pt> src = new ArrayList<>(pts.size());
        float lx = Float.NaN, ly = Float.NaN;
        for (Action.Pt q : pts) {
            if (q == null) continue;
            float[] f = fix(q.x, q.y);
            if (!Float.isNaN(lx) && Math.abs(f[0] - lx) < 1f && Math.abs(f[1] - ly) < 1f) continue;
            src.add(new Action.Pt(f[0], f[1], 0));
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
            Action.Pt q = src.get(i); p.lineTo(q.x, q.y); moved = true;
        }
        Action.Pt last = src.get(n - 1);
        if (last.x != first.x || last.y != first.y) { p.lineTo(last.x, last.y); moved = true; }
        if (!moved) p.lineTo(first.x + 0.5f, first.y);
        return p;
    }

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

    public interface ShotCb { void onShot(Bitmap bmp); }

    public void screenshot(final ShotCb cb) {
        if (cb == null) return;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) { cb.onShot(null); return; }
        final Handler sh = shotHandler;
        if (sh == null) { cb.onShot(null); return; }
        if (!shotBusy.compareAndSet(false, true)) { cb.onShot(null); return; }
        long wait = SHOT_MIN_INTERVAL_MS - (SystemClock.uptimeMillis() - lastShotAt);
        Runnable task = new Runnable() { @Override public void run() { doShot(cb); } };
        try { if (wait > 0) sh.postDelayed(task, wait); else sh.post(task); }
        catch (Throwable t) { shotBusy.set(false); cb.onShot(null); }
    }

    private void doShot(final ShotCb cb) {
        final Handler sh = shotHandler;
        final AtomicBoolean done = new AtomicBoolean(false);
        final Runnable fail = new Runnable() { @Override public void run() {
            if (done.compareAndSet(false, true)) {
                shotBusy.set(false);
                try { cb.onShot(null); } catch (Throwable ignored) {}
            }
        }};
        if (sh != null) sh.postDelayed(fail, SHOT_TIMEOUT_MS);
        try {
            Executor ex = new Executor() { @Override public void execute(Runnable r) {
                Handler h = shotHandler; if (h != null) h.post(r); else r.run();
            }};
            takeScreenshot(Display.DEFAULT_DISPLAY, ex, new TakeScreenshotCallback() {
                @Override public void onSuccess(ScreenshotResult res) {
                    Bitmap bmp = null, hw = null;
                    try {
                        hw = Bitmap.wrapHardwareBuffer(res.getHardwareBuffer(), res.getColorSpace());
                        if (hw != null) bmp = hw.copy(Bitmap.Config.ARGB_8888, false);
                    } catch (Throwable ignored) {}
                    try { if (hw != null) hw.recycle(); } catch (Throwable ignored) {}
                    try { res.getHardwareBuffer().close(); } catch (Throwable ignored) {}
                    lastShotAt = SystemClock.uptimeMillis();
                    if (done.compareAndSet(false, true)) {
                        shotBusy.set(false);
                        try { cb.onShot(bmp); } catch (Throwable ignored) {}
                    } else if (bmp != null) bmp.recycle();
                }
                @Override public void onFailure(int code) {
                    Log.w(TAG, "截图失败 code=" + code);
                    lastShotAt = SystemClock.uptimeMillis();
                    fail.run();
                }
            });
        } catch (Throwable t) { fail.run(); }
    }

    public Bitmap screenshotSync(long timeoutMs) {
        if (Looper.myLooper() == Looper.getMainLooper()) return null;
        final CountDownLatch latch = new CountDownLatch(1);
        final Bitmap[] out = {null};
        screenshot(new ShotCb() { @Override public void onShot(Bitmap b) { out[0] = b; latch.countDown(); } });
        try { latch.await(Math.max(500, timeoutMs), TimeUnit.MILLISECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        return out[0];
    }
}
