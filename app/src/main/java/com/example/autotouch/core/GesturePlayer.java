package com.example.autotouch.core;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import com.example.autotouch.model.Action;
import com.example.autotouch.model.Script;

import java.util.ArrayList;
import java.util.List;

/**
 * 脚本执行器：循环次数 + 轮间隔 + 速度倍率 + 随时终止
 *
 * 相比原版的关键修复：
 *  1 去掉 perform() 之后的补睡 —— 原版时长翻倍，回放比录制慢一倍
 *  2 去掉 scale() 里 delay=max(20,delay) 的强制下限 —— 密集脚本被整体拉长
 *  3 running=false 与 onFinish 顺序修正，避免外部抢跑导致两个 worker 并发注入
 *  4 单例双检锁，线程安全
 *  5 时间基统一 uptimeMillis，与 Recorder 一致
 *  6 文件末尾的 GesturePlayerCompat 兼容类删除（无人使用）
 */
public class GesturePlayer {

    public interface Cb {
        void onStart(Script s);
        void onProgress(int loop, int total, int step, int stepCount);
        void onFinish(boolean cancelled);
        void onError(String msg);
    }

    private static volatile GesturePlayer sInst;

    public static GesturePlayer get() {
        if (sInst == null) {
            synchronized (GesturePlayer.class) {
                if (sInst == null) sInst = new GesturePlayer();
            }
        }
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
        if (running) { err(cb, "已有脚本在执行中"); return; }
        final A11y a = A11y.get();
        if (a == null) { err(cb, "请先开启无障碍服务"); return; }
        if (s == null || s.actions.isEmpty()) { err(cb, "脚本是空的"); return; }

        stop = false;
        running = true;
        ui.post(() -> { if (cb != null) cb.onStart(s); });

        worker = new Thread(() -> {
            boolean cancelled = false;
            try {
                int total = s.repeat <= 0 ? Integer.MAX_VALUE : s.repeat;
                float sp = s.speed <= 0 ? 1f : s.speed / 100f;

                // 只缩放一次，循环里复用
                final List<Action> acts = new ArrayList<>(s.actions.size());
                for (Action raw : s.actions) acts.add(scale(raw, sp));
                final int n = acts.size();

                long lastPost = 0;
                for (int loop = 1; loop <= total && !stop; loop++) {
                    for (int i = 0; i < n && !stop; i++) {
                        final int fl = loop, fi = i;
                        long now = SystemClock.uptimeMillis();
                        if (now - lastPost > 200) {
                            lastPost = now;
                            ui.post(() -> { if (cb != null) cb.onProgress(fl, total, fi, n); });
                        }

                        Action act = acts.get(i);
                        if (!sleep(act.delay)) { cancelled = true; break; }
                        if (stop) { cancelled = true; break; }

                        if (act.type != Action.WAIT) {
                            // ★ perform 已同步等到手势结束，不再补睡
                            a.perform(A11y.build(act), act.duration + 3000);
                        }
                    }
                    if (stop) { cancelled = true; break; }
                    if (loop < total && !sleep(Math.max(0, s.interval))) { cancelled = true; break; }
                }
            } catch (Throwable t) {
                final String m = String.valueOf(t.getMessage());
                ui.post(() -> { if (cb != null) cb.onError(m); });
            }

            final boolean c = cancelled || stop;
            // ★ 先置 running=false 再回调，且都在主线程，避免竞态
            ui.post(() -> {
                running = false;
                if (cb != null) cb.onFinish(c);
            });
        }, "gesture-player");
        worker.start();
    }

    private void err(final Cb cb, final String m) {
        ui.post(() -> { if (cb != null) cb.onError(m); });
    }

    /** 可中断睡眠；返回 false 表示被终止 */
    private boolean sleep(long ms) {
        if (ms <= 0) return !stop;
        long end = SystemClock.uptimeMillis() + ms;
        while (!stop) {
            long left = end - SystemClock.uptimeMillis();
            if (left <= 0) return true;
            try { Thread.sleep(Math.min(left, 50)); }
            catch (InterruptedException e) { return false; }
        }
        return false;
    }

    /** 速度缩放；不再强制 delay>=20，保持原始节奏 */
    private static Action scale(Action src, float sp) {
        Action a = src.copy();
        a.delay = Math.max(0, (long) (a.delay / sp));
        a.duration = Math.max(1, (long) (a.duration / sp));
        for (Action.Stroke s : a.strokes) {
            s.start = Math.max(0, (long) (s.start / sp));
            s.duration = Math.max(1, (long) (s.duration / sp));
            for (Action.Pt p : s.points) p.t = Math.max(0, (long) (p.t / sp));
        }
        // 上限收敛，防止注入抛异常
        a.duration = clamp(a.duration, 1, 59000);
        while (a.strokes.size() > 10) a.strokes.remove(a.strokes.size() - 1);
        for (Action.Stroke s : a.strokes) {
            s.start = clamp(s.start, 0, 58999);
            s.duration = clamp(s.duration, 1, 59000 - s.start);
        }
        return a;
    }

    private static long clamp(long v, long lo, long hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    /** 单独执行一个动作（编辑器"试跑"用），在子线程执行，不阻塞 UI */
    public void playOnce(final Action a) {
        if (a == null || a.type == Action.WAIT) return;
        final A11y sv = A11y.get();
        if (sv == null) return;
        final Action c = a.copy();
        new Thread(() -> sv.perform(A11y.build(c), c.duration + 3000), "gesture-once").start();
    }
}
