package com.example.autotouch.core;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import com.example.autotouch.model.Action;
import com.example.autotouch.model.Script;

import java.util.ArrayList;
import java.util.List;

/** 脚本执行器：循环次数 + 轮间隔 + 速度倍率 + 随时终止 */
public class GesturePlayer {

    public interface Cb {
        void onStart(Script s);
        void onProgress(int loop, int total, int step, int stepCount);
        void onFinish(boolean cancelled);
        void onError(String msg);
    }

    private static GesturePlayer sInst;
    public static GesturePlayer get() {
        if (sInst == null) sInst = new GesturePlayer();
        return sInst;
    }

    private Thread worker;
    private volatile boolean stop;
    private volatile boolean running;
    private final Handler ui = new Handler(Looper.getMainLooper());

    public boolean isRunning() { return running; }

    public void stop() {
        stop = true;
        Thread t = worker;
        if (t != null) t.interrupt();
    }

    public void play(final Script s, final Cb cb) {
        if (running) { if (cb != null) cb.onError("已有脚本在执行中"); return; }
        final A11y a = A11y.get();
        if (a == null) { if (cb != null) cb.onError("请先开启无障碍服务"); return; }
        if (s == null || s.actions.isEmpty()) { if (cb != null) cb.onError("脚本是空的"); return; }

        stop = false;
        running = true;
        ui.post(() -> { if (cb != null) cb.onStart(s); });

        worker = new Thread(() -> {
            boolean cancelled = false;
            try {
                int total = s.repeat <= 0 ? Integer.MAX_VALUE : s.repeat;
                float sp = s.speed <= 0 ? 1f : s.speed / 100f;

                // 只缩放一次，循环里复用，不再每步 JSON 深拷贝
                final List<Action> acts = new ArrayList<>(s.actions.size());
                for (Action raw : s.actions) acts.add(scale(raw, sp));
                final int n = acts.size();

                long lastPost = 0;
                for (int loop = 1; loop <= total && !stop; loop++) {
                    for (int i = 0; i < n && !stop; i++) {
                        final int fl = loop, fi = i;
                        long now = SystemClock.uptimeMillis();
                        if (now - lastPost > 150) {
                            lastPost = now;
                            ui.post(() -> { if (cb != null) cb.onProgress(fl, total, fi, n); });
                        }
                        Action act = acts.get(i);
                        if (!sleep(act.delay)) { cancelled = true; break; }
                        if (stop) { cancelled = true; break; }
                        if (act.type != Action.WAIT) {
                            long t0 = SystemClock.uptimeMillis();
                            a.perform(A11y.build(act), act.duration + 4000);
                            long left = act.duration - (SystemClock.uptimeMillis() - t0);
                            if (left > 0 && !sleep(left)) { cancelled = true; break; }
                        }
                    }
                    if (stop) { cancelled = true; break; }
                    if (loop < total && !sleep(Math.max(50, s.interval))) { cancelled = true; break; }
                }
            } catch (Throwable t) {
                final String m = String.valueOf(t.getMessage());
                ui.post(() -> { if (cb != null) cb.onError(m); });
            }
            running = false;
            final boolean c = cancelled || stop;
            ui.post(() -> { if (cb != null) cb.onFinish(c); });
        }, "gesture-player");
        worker.start();
    }

    private boolean sleep(long ms) {
        if (ms <= 0) return !stop;
        long end = SystemClock.uptimeMillis() + ms;
        while (!stop) {
            long left = end - SystemClock.uptimeMillis();
            if (left <= 0) return true;
            try { Thread.sleep(Math.min(left, 60)); }
            catch (InterruptedException e) { return false; }
        }
        return false;
    }

    private static Action scale(Action src, float sp) {
        Action a = src.copy();
        a.delay = (long) (a.delay / sp);
        a.duration = Math.max(1, (long) (a.duration / sp));
        for (Action.Stroke s : a.strokes) {
            s.start = (long) (s.start / sp);
            s.duration = Math.max(1, (long) (s.duration / sp));
            for (Action.Pt p : s.points) p.t = (long) (p.t / sp);
        }
        a.delay = Math.max(20, a.delay);
        return a;
    }

    /** 单独执行一个动作（编辑器"试跑"用） */
    public void playOnce(Action a) {
        if (a == null || a.type == Action.WAIT) return;
        A11y sv = A11y.get();
        if (sv == null) return;
        sv.performAsync(A11y.build(a));
    }
}

/** 兼容层：统一构建入口，方便以后扩展 */
class GesturePlayerCompat {
    static android.accessibilityservice.GestureDescription build(Action a) {
        return A11y.build(a);
    }
}
