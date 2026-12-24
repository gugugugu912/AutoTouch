package com.example.autotouch.floatwin;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 窗口登记制：add 时记住"当初那个 WindowManager"，
 * remove 时用同一个实例移除 —— 彻底杜绝无障碍回收后移不掉全屏层。
 */
public class Win {
    private static final String TAG = "AT_WIN";
    private static final Map<View, Rec> REG = new LinkedHashMap<>();
    private static final Handler UI = new Handler(Looper.getMainLooper());

    private static class Rec {
        WindowManager wm;
        WindowManager.LayoutParams lp;
        View v;
    }

    private static void assertMain() {
        if (Looper.myLooper() != Looper.getMainLooper())
            throw new IllegalStateException("窗口操作必须在主线程");
    }

    public static boolean add(Context c, View v, WindowManager.LayoutParams p) {
        assertMain();
        if (v == null) return false;
        if (REG.containsKey(v)) return true;          // 防重复 addView
        WindowManager wm = Ui.wm(c);
        try {
            wm.addView(v, p);
        } catch (Throwable t) {
            Log.e(TAG, "addView 失败", t);
            Ui.toast(c, "悬浮窗添加失败：" + t.getMessage());
            return false;
        }
        Rec r = new Rec();
        r.wm = wm; r.lp = p; r.v = v;
        REG.put(v, r);
        return true;
    }

    /** 异步移除；失败自动重试 3 次，绝不静默 */
    public static void remove(View v) {
        if (v == null) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            UI.post(() -> remove(v));
            return;
        }
        Rec r = REG.remove(v);
        if (r == null) {                 // 没登记过，兜底尝试
            try { v.getWindowToken(); } catch (Throwable ignored) {}
            return;
        }
        doRemove(r, 0);
    }

    private static void doRemove(final Rec r, final int attempt) {
        try {
            r.wm.removeView(r.v);        // 异步，避免事件分发中同步销毁
            return;
        } catch (Throwable t) {
            Log.w(TAG, "removeView 第" + (attempt + 1) + "次失败: " + t);
            if (attempt < 3) {
                UI.postDelayed(() -> doRemove(r, attempt + 1), 120);
            } else {
                try { r.wm.removeViewImmediate(r.v); }
                catch (Throwable t2) { Log.e(TAG, "彻底移除失败，窗口可能残留", t2); }
            }
        }
    }

    public static void update(View v, WindowManager.LayoutParams p) {
        if (v == null) return;
        assertMain();
        Rec r = REG.get(v);
        if (r == null) return;
        r.lp = p;
        try { r.wm.updateViewLayout(v, p); } catch (Throwable ignored) {}
    }

    /** 紧急清理：服务销毁 / 无障碍断开 / 通知栏"强制关闭"时调用 */
    public static void removeAll() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            UI.post(Win::removeAll);
            return;
        }
        for (View v : new java.util.ArrayList<>(REG.keySet())) remove(v);
    }

    public static int count() { return REG.size(); }
}
