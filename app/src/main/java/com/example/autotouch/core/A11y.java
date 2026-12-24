package com.example.autotouch.core;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.GestureDescription;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.view.WindowManager;
import android.util.Log;

import com.example.autotouch.model.Action;

import java.util.List;
import java.util.concurrent.Executor;

/** 无障碍服务：手势注入 + 截图 + 全局单例 */
public class A11y extends AccessibilityService {
    /** GestureDescription 系统硬限制 */
    public static final int MAX_STROKES = 10;
    public static final long MAX_STROKE_MS = 59000;

    private static A11y sInst;
    public static A11y get() { return sInst; }
    public static boolean ready() { return sInst != null; }

    public final Handler handler = new Handler(Looper.getMainLooper());
    /** 专用手势线程：回调绝不跑主线程 */
    private HandlerThread gestureThread;
    private Handler gestureHandler;
    private HandlerThread shotThread;
    private Handler shotHandler;
    private volatile int screenW, screenH;

        @Override
    protected void onServiceConnected() {
        sInst = this;

        gestureThread = new HandlerThread("at-gesture");
        gestureThread.start();
        gestureHandler = new Handler(gestureThread.getLooper());

        shotThread = new HandlerThread("at-shot");
        shotThread.start();
        shotHandler = new Handler(shotThread.getLooper());

        AccessibilityServiceInfo info = getServiceInfo();
        if (info != null) {
            info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED;
            info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
            info.notificationTimeout = 100;
            setServiceInfo(info);
        }
        refreshScreenSize();
    }

    public Handler gestureHandler() { return gestureHandler; }

    private void quitThreads() {
        try { if (gestureThread != null) gestureThread.quitSafely(); } catch (Throwable ignored) {}
        try { if (shotThread != null) shotThread.quitSafely(); } catch (Throwable ignored) {}
        gestureThread = null; gestureHandler = null;
        shotThread = null; shotHandler = null;
    }


    @Override public void onAccessibilityEvent(AccessibilityEvent event) { /* 不用事件 */ }
    @Override public void onInterrupt() {}

       @Override public boolean onUnbind(android.content.Intent intent) {
        sInst = null;
        com.example.autotouch.floatwin.Win.removeAll();   // ★ 服务断开，立刻清窗
        quitThreads();    
        return super.onUnbind(intent);
    }

    @Override public void onDestroy() {
        sInst = null;
        com.example.autotouch.floatwin.Win.removeAll();   // ★
        quitThreads(); 
        super.onDestroy();
    }


        /** 同步等待式注入（必须在子线程调用） */
    public boolean perform(GestureDescription g, long timeoutMs) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            performAsync(g);            // 主线程调用直接异步，绝不阻塞
            return true;
        }
        Handler h = gestureHandler;
        if (h == null) return false;

        final boolean[] ok = {false};
        final boolean[] done = {false};
        final Object lock = new Object();

        boolean dispatched;
        try {
            dispatched = dispatchGesture(g, new GestureResultCallback() {
                @Override public void onCompleted(GestureDescription d) {
                    synchronized (lock) { ok[0] = true; done[0] = true; lock.notifyAll(); }
                }
                @Override public void onCancelled(GestureDescription d) {
                    synchronized (lock) { ok[0] = false; done[0] = true; lock.notifyAll(); }
                }
            }, h);                       // ★ 关键：回调在专用线程
        } catch (Exception e) { return false; }
        if (!dispatched) return false;

        long end = SystemClock.uptimeMillis() + Math.max(300, timeoutMs);
        synchronized (lock) {
            while (!done[0]) {
                long left = end - SystemClock.uptimeMillis();
                if (left <= 0) break;
                try { lock.wait(left); }
                catch (InterruptedException e) { return false; }
            }
        }
        return ok[0];
    }

    public void performAsync(GestureDescription g) {
        Handler h = gestureHandler;
        try { dispatchGesture(g, null, h); } catch (Throwable ignored) {}
    }


    /** 异步注入（录制转发用，不阻塞 UI） */
    public void performAsync(GestureDescription g) {
        try { dispatchGesture(g, null, null); } catch (Exception ignored) {}
    }

        /** 把一个 Action 转成手势（带上限保护） */
    public static GestureDescription build(Action a) {
        GestureDescription.Builder b = new GestureDescription.Builder();
        int added = 0;

        if (a.type == Action.MULTI && !a.strokes.isEmpty()) {
            for (Action.Stroke s : a.strokes) {
                if (added >= MAX_STROKES) {
                    Log.w("AT_A11Y", "stroke 超过 10 条，已截断");
                    break;
                }
                Path p = pathOf(s.points);
                if (p == null) continue;
                long st = clamp(s.start, 0, MAX_STROKE_MS - 1);
                long du = clamp(s.duration, 1, MAX_STROKE_MS - st);
                try {
                    b.addStroke(new GestureDescription.StrokeDescription(p, st, du));
                    added++;
                } catch (Throwable t) {
                    Log.w("AT_A11Y", "addStroke 失败: " + t.getMessage());
                }
            }
        } else if (a.type == Action.SWIPE) {
            Path p = new Path();
            p.moveTo(a.x, a.y);
            p.lineTo(a.x2, a.y2);
            try {
                b.addStroke(new GestureDescription.StrokeDescription(
                        p, 0, clamp(a.duration, 1, MAX_STROKE_MS)));
                added++;
            } catch (Throwable ignored) {}
        }

        if (added == 0) {                  // 兜底：至少有一个点击
            Path p = new Path();
            p.moveTo(a.x, a.y);
            p.lineTo(a.x + 0.5f, a.y);
            try {
                b.addStroke(new GestureDescription.StrokeDescription(
                        p, 0, clamp(a.duration, 1, MAX_STROKE_MS)));
            } catch (Throwable ignored) {}
        }
        return b.build();
    }

    private static long clamp(long v, long lo, long hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }


    private static Path pathOf(List<Action.Pt> pts) {
        if (pts == null || pts.isEmpty()) return null;
        Path p = new Path();
        p.moveTo(pts.get(0).x, pts.get(0).y);
        if (pts.size() == 1) {
            p.lineTo(pts.get(0).x + 0.5f, pts.get(0).y);
        } else {
            for (int i = 1; i < pts.size(); i++) p.lineTo(pts.get(i).x, pts.get(i).y);
        }
        return p;
    }

        /** 屏幕真实尺寸（含状态栏/导航栏/挖孔） */
    public int[] screenSize() {
        if (screenW <= 0) refreshScreenSize();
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

       /** 截图。★ 回调在后台线程，调用方要更新 UI 需自己切主线程 */
    public void screenshot(ShotCb cb) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) { cb.onShot(null); return; }
        Handler sh = shotHandler;
        if (sh == null) { cb.onShot(null); return; }
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, sh, new TakeScreenshotCallback() {
                @Override public void onSuccess(ScreenshotResult result) {
                    Bitmap bmp = null;
                    try {
                        Bitmap hw = Bitmap.wrapHardwareBuffer(
                                result.getHardwareBuffer(), result.getColorSpace());
                        if (hw != null) bmp = hw.copy(Bitmap.Config.ARGB_8888, false);
                    } catch (Throwable ignored) {}
                    try { result.getHardwareBuffer().close(); } catch (Throwable ignored) {}
                    cb.onShot(bmp);
                }
                @Override public void onFailure(int errorCode) {
                    Log.w("AT_A11Y", "截图失败 code=" + errorCode);
                    cb.onShot(null);
                }
            });
        } catch (Throwable t) { cb.onShot(null); }
    }

}
