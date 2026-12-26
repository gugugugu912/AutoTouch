package com.example.autotouch.floatwin;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/** 窗口登记制 + 播放穿透（带自动超时恢复，绝不会把屏幕锁死） */
public class Win {
    private static final String TAG = "AT_WIN";
    private static final Map<View, Rec> REG = new LinkedHashMap<>();
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static volatile boolean pass = false;
    private static long passUntil = 0;
    private static final long PASS_MAX_MS = 6000;   // 最长 6 秒自动恢复

    private static class Rec {
        WindowManager wm;
        WindowManager.LayoutParams lp;
        View v;
        int baseFlags;
    }

    private static final Runnable autoOff = new Runnable() {
        @Override public void run() {
            if (pass && SystemClock.uptimeMillis() >= passUntil) {
                Log.w(TAG, "穿透超时，自动恢复触摸");
                setPassthrough(false);
            } else if (pass) {
                UI.postDelayed(this, 500);
            }
        }
    };

    private static void assertMain() {
        if (Looper.myLooper() != Looper.getMainLooper())
            throw new IllegalStateException("窗口操作必须在主线程");
    }

    public static boolean add(Context c, View v, WindowManager.LayoutParams p) {
        assertMain();
        if (v == null || p == null) return false;
        if (REG.containsKey(v)) return true;
        WindowManager wm = Ui.wm(c);
        int base = p.flags;
        if (pass) p.flags = base | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        try {
            wm.addView(v, p);
        } catch (Throwable t) {
            Log.e(TAG, "addView 失败", t);
            Ui.toast(c, "悬浮窗添加失败：" + t.getMessage());
            return false;
        }
        Rec r = new Rec();
        r.wm = wm; r.lp = p; r.v = v; r.baseFlags = base;
        REG.put(v, r);
        return true;
    }

    /** true = 悬浮窗不接收触摸；重复调用只续期，不重复刷新布局 */
    public static void setPassthrough(final boolean on) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            UI.post(new Runnable() { @Override public void run() { setPassthrough(on); } });
            return;
        }
        if (on) {
            passUntil = SystemClock.uptimeMillis() + PASS_MAX_MS;
            if (pass) return;                 // 已开启，只续期
            pass = true;
            UI.removeCallbacks(autoOff);
            UI.postDelayed(autoOff, 500);
        } else {
            passUntil = 0;
            UI.removeCallbacks(autoOff);
            if (!pass) {
                // 兜底：即使状态错乱也强制刷一遍
                for (Rec r : new ArrayList<>(REG.values())) {
                    if (r == null || r.lp == null) continue;
                    r.lp.flags = r.baseFlags;
                    try { r.wm.updateViewLayout(r.v, r.lp); } catch (Throwable ignored) {}
                }
                return;
            }
            pass = false;
        }
        for (Rec r : new ArrayList<>(REG.values())) {
            if (r == null || r.lp == null) continue;
            r.lp.flags = on
                    ? (r.baseFlags | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
                    : r.baseFlags;
            try { r.wm.updateViewLayout(r.v, r.lp); } catch (Throwable ignored) {}
        }
    }

    public static boolean isPassthrough() { return pass; }

    public static void remove(View v) {
        if (v == null) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            final View fv = v;
            UI.post(new Runnable() { @Override public void run() { remove(fv); } });
            return;
        }
        Rec r = REG.remove(v);
        if (r != null) doRemove(r, 0);
        if (REG.isEmpty() && pass) setPassthrough(false);
    }

    private static void doRemove(final Rec r, final int attempt) {
        try {
            r.wm.removeView(r.v);
            return;
        } catch (Throwable t) {
            Log.w(TAG, "removeView 第" + (attempt + 1) + "次失败: " + t);
            if (attempt < 3) {
                UI.postDelayed(new Runnable() {
                    @Override public void run() { doRemove(r, attempt + 1); }
                }, 120);
            } else {
                try { r.wm.removeViewImmediate(r.v); }
                catch (Throwable t2) { Log.e(TAG, "彻底移除失败", t2); }
            }
        }
    }

    public static void update(View v, WindowManager.LayoutParams p) {
        if (v == null || p == null) return;
        assertMain();
        Rec r = REG.get(v);
        if (r == null) return;
        r.baseFlags = p.flags;
        if (pass) p.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        r.lp = p;
        try { r.wm.updateViewLayout(v, p); } catch (Throwable ignored) {}
    }

    public static void removeAll() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            UI.post(new Runnable() { @Override public void run() { removeAll(); } });
            return;
        }
        UI.removeCallbacks(autoOff);
        pass = false; passUntil = 0;
        for (View v : new ArrayList<>(REG.keySet())) remove(v);
    }

    public static int count() { return REG.size(); }
}
