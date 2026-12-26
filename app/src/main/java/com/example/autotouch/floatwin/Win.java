package com.example.autotouch.floatwin;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/** 窗口登记制 + 播放穿透 */
public class Win {
    private static final String TAG = "AT_WIN";
    private static final Map<View, Rec> REG = new LinkedHashMap<>();
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static volatile boolean pass = false;

    private static class Rec {
        WindowManager wm;
        WindowManager.LayoutParams lp;
        View v;
        int baseFlags;
    }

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

    /** true = 所有悬浮窗不接收触摸，注入点击直达游戏 */
    public static void setPassthrough(final boolean on) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            UI.post(new Runnable() { @Override public void run() { setPassthrough(on); } });
            return;
        }
        pass = on;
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
        if (r == null) return;
        doRemove(r, 0);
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
        pass = false;
        for (View v : new ArrayList<>(REG.keySet())) remove(v);
    }

    public static int count() { return REG.size(); }
}
