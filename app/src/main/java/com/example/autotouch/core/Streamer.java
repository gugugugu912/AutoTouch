package com.example.autotouch.core;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * 流式手势转发：把持续触摸切成 segMs 一段，用 continueStroke 链式续接。
 * 主线程只入队（非阻塞），注入全在专用线程串行执行。
 *
 * 三条硬约束：
 *  1 dispatchGesture 会取消进行中的手势 → 必须等上段 onCompleted 再发下段
 *  2 仍按住的手指本段即使没动也必须 continue，否则会被系统抬起
 *  3 抬起的手指本段 willContinue=false 收尾，之后不再续
 */
public class Streamer {

    private static final String TAG = "AT_STREAM";

    private static class Ev {
        int kind;              // 0=down 1=move 2=up 3=cancelAll
        int id;
        float x, y;
    }

    private static class P {
        int id;
        float lastX, lastY;    // 上段结束位置
        float curX, curY;      // 最新位置
        boolean started;       // 已发过首段
        boolean lifted;        // 本段要收尾
        boolean dead;          // 收尾完成
        GestureDescription.StrokeDescription prev;
        final List<float[]> path = new ArrayList<>();
    }

    private final ConcurrentLinkedQueue<Ev> q = new ConcurrentLinkedQueue<>();
    private final Map<Integer, P> ps = new LinkedHashMap<>();

    private HandlerThread ht;
    private Handler h;
    private volatile boolean running;
    private volatile int segMs = 50;

    public void setSegMs(int v) { segMs = Math.max(20, Math.min(150, v)); }

    public boolean isRunning() { return running; }

    public synchronized void start() {
        if (running) return;
        running = true;
        ps.clear(); q.clear();
        ht = new HandlerThread("at-stream");
        ht.start();
        h = new Handler(ht.getLooper());
        h.post(this::loop);
        Log.i(TAG, "start seg=" + segMs);
    }

    public synchronized void stop() {
        running = false;
        q.clear(); ps.clear();
        if (ht != null) { try { ht.quitSafely(); } catch (Throwable ignored) {} }
        ht = null; h = null;
    }

    // ---- 主线程调用：只入队，绝不阻塞 ----

    public void down(int id, float x, float y) { push(0, id, x, y); }
    public void move(int id, float x, float y) { push(1, id, x, y); }
    public void up(int id, float x, float y)   { push(2, id, x, y); }
    public void cancelAll()                    { push(3, 0, 0, 0); }

    private void push(int k, int id, float x, float y) {
        if (!running) return;
        if (q.size() > 512) return;      // 有界，满了丢弃，绝不阻塞主线程
        Ev e = new Ev();
        e.kind = k; e.id = id; e.x = x; e.y = y;
        q.offer(e);
    }

    // ---------------- 专用线程 ----------------

    private void loop() {
        if (!running) return;
        drain();

        if (ps.isEmpty()) {
            h.postDelayed(this::loop, 8);
            return;
        }

        A11y a = A11y.get();
        if (a == null) {
            ps.clear();
            h.postDelayed(this::loop, 50);
            return;
        }

        GestureDescription.Builder b = new GestureDescription.Builder();
        List<Integer> kill = new ArrayList<>();
        int n = 0;

        Iterator<P> it = ps.values().iterator();
        while (it.hasNext()) {
            P p = it.next();
            if (p.dead) { kill.add(p.id); continue; }
            if (n >= A11y.MAX_STROKES) break;

            Path path = new Path();
            path.moveTo(p.lastX, p.lastY);
            for (float[] pt : p.path) path.lineTo(pt[0], pt[1]);
            if (p.path.isEmpty()) path.lineTo(p.curX + 0.01f, p.curY);
            else path.lineTo(p.curX, p.curY);
            p.path.clear();

            boolean willContinue = !p.lifted;
            GestureDescription.StrokeDescription sd;
            try {
                if (!p.started) {
                    sd = new GestureDescription.StrokeDescription(path, 0, segMs, willContinue);
                    p.started = true;
                } else {
                    sd = p.prev.continueStroke(path, 0, segMs, willContinue);
                }
            } catch (Throwable t) {
                Log.w(TAG, "build stroke fail: " + t.getMessage());
                kill.add(p.id);
                continue;
            }

            b.addStroke(sd);
            p.prev = sd;
            p.lastX = p.curX;
            p.lastY = p.curY;
            if (p.lifted) p.dead = true;
            n++;
        }
        for (int id : kill) ps.remove(id);

        if (n == 0) {
            h.postDelayed(this::loop, 8);
            return;
        }

        final long t0 = SystemClock.uptimeMillis();
        boolean ok;
        try {
            ok = a.dispatchGesture(b.build(),
                    new AccessibilityService.GestureResultCallback() {
                        @Override public void onCompleted(GestureDescription d) { done(t0); }
                        @Override public void onCancelled(GestureDescription d) {
                            Log.w(TAG, "段被取消");
                            ps.clear();
                            done(t0);
                        }
                    }, h);
        } catch (Throwable t) {
            ok = false;
        }
        if (!ok) {
            Log.w(TAG, "dispatch 失败，清空状态");
            ps.clear();
            h.postDelayed(this::loop, segMs);
        }
    }

    private void done(long t0) {
        if (!running) return;
        long cost = SystemClock.uptimeMillis() - t0;
        long wait = Math.max(0, segMs - cost);
        h.postDelayed(this::loop, wait);
    }

    private void drain() {
        Ev e;
        int guard = 0;
        while ((e = q.poll()) != null && guard++ < 400) {
            if (e.kind == 3) { ps.clear(); continue; }
            P p = ps.get(e.id);
            if (e.kind == 0) {
                if (ps.size() >= A11y.MAX_STROKES) continue;
                p = new P();
                p.id = e.id;
                p.lastX = e.x; p.lastY = e.y;
                p.curX = e.x; p.curY = e.y;
                ps.put(e.id, p);
            } else if (p != null && !p.dead) {
                if (e.kind == 1) {
                    p.curX = e.x; p.curY = e.y;
                    if (p.path.size() < 64) p.path.add(new float[]{e.x, e.y});
                } else if (e.kind == 2) {
                    p.curX = e.x; p.curY = e.y;
                    p.lifted = true;
                }
            }
        }
    }
}
