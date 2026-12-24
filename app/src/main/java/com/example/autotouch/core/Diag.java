package com.example.autotouch.core;

import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;

/** 诊断：判断注入是否可行 + 回环判据是否可用 */
public class Diag {
    private static final String TAG = "AT_DIAG";

    /** 在 RecordMask.TouchView.onTouchEvent 开头调用，打印真实手指事件 */
    public static void logReal(MotionEvent e) {
        Log.i(TAG, "REAL act=" + e.getActionMasked()
                + " dev=" + e.getDeviceId()
                + " flags=0x" + Integer.toHexString(flags(e))
                + " src=0x" + Integer.toHexString(e.getSource()));
    }

    public static int flags(MotionEvent e) {
        if (Build.VERSION.SDK_INT >= 34) {
            try { return e.getFlags(); } catch (Throwable t) { return -1; }
        }
        return -1;
    }

    /** 测试流式转发是否可用：点屏幕中心，看游戏有没有反应 */
    public static void testStream(int x, int y) {
        A11y a = A11y.get();
        if (a == null) { Log.e(TAG, "无障碍未开启"); return; }
        HandlerThread ht = new HandlerThread("diag");
        ht.start();
        Handler h = new Handler(ht.getLooper());
        long t0 = SystemClock.uptimeMillis();
        Path p = new Path();
        p.moveTo(x, y);
        p.lineTo(x + 1, y);
        GestureDescription.StrokeDescription s =
                new GestureDescription.StrokeDescription(p, 0, 50, true);
        a.dispatchGesture(new GestureDescription.Builder().addStroke(s).build(),
                new android.accessibilityservice.AccessibilityService.GestureResultCallback() {
                    @Override public void onCompleted(GestureDescription g) {
                        Log.i(TAG, "段1完成 耗时=" + (SystemClock.uptimeMillis() - t0));
                        Path p2 = new Path();
                        p2.moveTo(x + 1, y);
                        p2.lineTo(x + 2, y);
                        GestureDescription.StrokeDescription s2 =
                                s.continueStroke(p2, 0, 50, false);
                        a.dispatchGesture(new GestureDescription.Builder()
                                .addStroke(s2).build(), null, h);
                        Log.i(TAG, "段2已提交 → 流式转发可用");
                        ht.quitSafely();
                    }
                    @Override public void onCancelled(GestureDescription g) {
                        Log.e(TAG, "段1被取消 → 游戏可能屏蔽注入");
                        ht.quitSafely();
                    }
                }, h);
    }
}
