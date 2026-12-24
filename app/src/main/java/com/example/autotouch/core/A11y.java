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

import com.example.autotouch.model.Action;

import java.util.List;
import java.util.concurrent.Executor;

/** 无障碍服务：手势注入 + 截图 + 全局单例 */
public class A11y extends AccessibilityService {

    private static A11y sInst;
    public static A11y get() { return sInst; }
    public static boolean ready() { return sInst != null; }

    public final Handler handler = new Handler(Looper.getMainLooper());

    @Override
    protected void onServiceConnected() {
        sInst = this;
        AccessibilityServiceInfo info = getServiceInfo();
        if (info != null) {
            info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED;
            info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
            info.notificationTimeout = 100;
            setServiceInfo(info);
        }
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) { /* 不用事件 */ }
    @Override public void onInterrupt() {}

       @Override public boolean onUnbind(android.content.Intent intent) {
        sInst = null;
        com.example.autotouch.floatwin.Win.removeAll();   // ★ 服务断开，立刻清窗
        return super.onUnbind(intent);
    }

    @Override public void onDestroy() {
        sInst = null;
        com.example.autotouch.floatwin.Win.removeAll();   // ★
        super.onDestroy();
    }


    /** 同步等待式注入手势（在子线程调用） */
    public boolean perform(GestureDescription g, long timeoutMs) {
        final boolean[] ok = {false};
        final boolean[] done = {false};
        final Object lock = new Object();
        boolean dispatched;
        try {
            dispatched = dispatchGesture(g, new GestureResultCallback() {
                @Override public void onCompleted(GestureDescription gestureDescription) {
                    synchronized (lock) { ok[0] = true; done[0] = true; lock.notifyAll(); }
                }
                @Override public void onCancelled(GestureDescription gestureDescription) {
                    synchronized (lock) { ok[0] = false; done[0] = true; lock.notifyAll(); }
                }
            }, null);
        } catch (Exception e) { return false; }
        if (!dispatched) return false;
        long end = System.currentTimeMillis() + timeoutMs;
        synchronized (lock) {
            while (!done[0] && System.currentTimeMillis() < end) {
                try { lock.wait(Math.max(1, end - System.currentTimeMillis())); }
                catch (InterruptedException e) { return false; }
            }
        }
        return ok[0];
    }

    /** 异步注入（录制转发用，不阻塞 UI） */
    public void performAsync(GestureDescription g) {
        try { dispatchGesture(g, null, null); } catch (Exception ignored) {}
    }

    /** 把一个 Action 转成手势 */
    public static GestureDescription build(Action a) {
        GestureDescription.Builder b = new GestureDescription.Builder();
        boolean added = false;
        if (a.type == Action.MULTI && !a.strokes.isEmpty()) {
            for (Action.Stroke s : a.strokes) {
                Path p = pathOf(s.points);
                if (p == null) continue;
                long st = Math.max(0, s.start);
                long du = Math.max(1, s.duration);
                b.addStroke(new GestureDescription.StrokeDescription(p, st, du));
                added = true;
            }
        } else if (a.type == Action.SWIPE) {
            Path p = new Path();
            p.moveTo(a.x, a.y);
            p.lineTo(a.x2, a.y2);
            b.addStroke(new GestureDescription.StrokeDescription(p, 0, Math.max(1, a.duration)));
            added = true;
        }
        if (!added) {
            Path p = new Path();
            p.moveTo(a.x, a.y);
            p.lineTo(a.x + 0.5f, a.y);
            b.addStroke(new GestureDescription.StrokeDescription(p, 0, Math.max(1, a.duration)));
        }
        return b.build();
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

    /** 屏幕真实尺寸（含状态栏区域） */
    public int[] screenSize() {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        return new int[]{dm.widthPixels, dm.heightPixels};
    }

    public interface ShotCb { void onShot(Bitmap bmp); }

    /** API30+ 截图；失败或低版本回调 null */
    public void screenshot(ShotCb cb) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) { cb.onShot(null); return; }
        try {
            Executor ex = getMainExecutor();
            takeScreenshot(Display.DEFAULT_DISPLAY, ex, new TakeScreenshotCallback() {
                @Override public void onSuccess(ScreenshotResult result) {
                    Bitmap bmp = null;
                    try {
                        Bitmap hw = Bitmap.wrapHardwareBuffer(result.getHardwareBuffer(), result.getColorSpace());
                        if (hw != null) bmp = hw.copy(Bitmap.Config.ARGB_8888, false);
                    } catch (Throwable ignored) {}
                    try { result.getHardwareBuffer().close(); } catch (Throwable ignored) {}
                    cb.onShot(bmp);
                }
                @Override public void onFailure(int errorCode) { cb.onShot(null); }
            });
        } catch (Throwable t) { cb.onShot(null); }
    }
}
