package com.example.autotouch.core;

import android.os.SystemClock;

import com.example.autotouch.model.Action;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 触摸采集器：全同步 + 自动抽稀 + 硬 clamp + 看门狗 */
public class Recorder {

    public static final long GESTURE_TIMEOUT = 30000;
    public static final int MAX_ACTIONS = 2000;
    public static final int MAX_STROKES = 10;
    public static final int MAX_POINTS = 1200;
    public static final int KEEP_POINTS = 300;
    public static final long MAX_STROKE_MS = 59000;
    public static final long MAX_DELAY = 600000;

    public static class Session {

        public final List<Action> actions = new ArrayList<>();
        long lastEnd = -1;
        long gestureStart = -1;
        final Map<Integer, Track> tracks = new LinkedHashMap<>();
        final List<Action.Stroke> pending = new ArrayList<>();

        long defaultPress = 60;
        public int minMoveInterval = 16;
        public float minMoveDist = 2f;

        public float offX = 0, offY = 0;

        class Track {
            int id;
            long downTime;
            Action.Stroke stroke = new Action.Stroke();
            float lastX, lastY;
            long lastSample;
        }

        public synchronized void setDefaultPress(long p) { defaultPress = Math.max(1, p); }

        public synchronized void setOffset(float x, float y) { offX = x; offY = y; }

        public synchronized int size() { return actions.size(); }

        public synchronized boolean isFull() { return actions.size() >= MAX_ACTIONS; }

        public synchronized List<Action> snapshot() {
            List<Action> out = new ArrayList<>(actions.size());
            for (Action a : actions) out.add(a.copy());
            return out;
        }

        public synchronized void down(int id, float x, float y, long t) {
            watchdog(t);
            if (actions.size() >= MAX_ACTIONS) return;
            if (tracks.isEmpty()) gestureStart = t;
            if (tracks.size() >= MAX_STROKES) return;
            if (tracks.containsKey(id)) return;
            Track tr = new Track();
            tr.id = id;
            tr.downTime = t;
            tr.lastX = x; tr.lastY = y; tr.lastSample = t;
            tr.stroke.start = clamp(t - gestureStart, 0, MAX_STROKE_MS - 2);
            tr.stroke.points.add(new Action.Pt(x + offX, y + offY, 0));
            tracks.put(id, tr);
        }

        public synchronized void move(int id, float x, float y, long t) {
            Track tr = tracks.get(id);
            if (tr == null) return;
            if (t - tr.downTime > MAX_STROKE_MS) { watchdog(t); return; }

            float dx = x - tr.lastX, dy = y - tr.lastY;
            boolean timeOk = (t - tr.lastSample) >= minMoveInterval;
            boolean distOk = Math.hypot(dx, dy) >= minMoveDist;
            if (!timeOk && !distOk) return;

            if (tr.stroke.points.size() >= MAX_POINTS) thin(tr.stroke);

            tr.stroke.points.add(new Action.Pt(x + offX, y + offY,
                    clamp(t - tr.downTime, 0, MAX_STROKE_MS)));
            tr.lastX = x; tr.lastY = y; tr.lastSample = t;
        }

        public synchronized boolean up(int id, float x, float y, long t) {
            Track tr = tracks.remove(id);
            if (tr == null) return false;
            long dur = clamp(t - tr.downTime, 1, MAX_STROKE_MS - tr.stroke.start);
            if (tr.stroke.points.size() >= MAX_POINTS) thin(tr.stroke);
            tr.stroke.points.add(new Action.Pt(x + offX, y + offY, dur));
            tr.stroke.duration = dur;
            pending.add(tr.stroke);
            if (tracks.isEmpty()) { flush(t); return true; }
            return false;
        }

        /** 点数超限：隔点丢弃，保留首尾 */
        void thin(Action.Stroke s) {
            List<Action.Pt> p = s.points;
            int n = p.size();
            if (n <= KEEP_POINTS) return;
            int step = (int) Math.ceil(n / (double) KEEP_POINTS);
            List<Action.Pt> out = new ArrayList<>(KEEP_POINTS + 2);
            out.add(p.get(0));
            for (int i = step; i < n - 1; i += step) out.add(p.get(i));
            out.add(p.get(n - 1));
            p.clear();
            p.addAll(out);
        }

        void flush(long t) {
            if (pending.isEmpty()) { gestureStart = -1; return; }
            if (actions.size() >= MAX_ACTIONS) {
                pending.clear(); gestureStart = -1; lastEnd = t; return;
            }
            long gap = lastEnd < 0 ? 0 : clamp(gestureStart - lastEnd, 0, MAX_DELAY);
            Action a = new Action();
            a.delay = gap;

            long maxDur = 0;
            for (Action.Stroke s : pending) {
                s.start = clamp(s.start, 0, MAX_STROKE_MS - 2);
                s.duration = clamp(s.duration, 1, MAX_STROKE_MS - s.start);
                maxDur = Math.max(maxDur, s.start + s.duration);
            }
            a.duration = maxDur;

            if (pending.size() == 1) {
                Action.Stroke s = pending.get(0);
                Action.Pt p0 = s.points.get(0);
                Action.Pt p1 = s.points.get(s.points.size() - 1);
                double dist = Math.hypot(p1.x - p0.x, p1.y - p0.y);
                if (s.points.size() <= 2 && dist < 6) {
                    a.type = Action.TAP;
                    a.x = p0.x; a.y = p0.y;
                    a.duration = s.duration;
                } else {
                    a.type = Action.MULTI;
                    a.strokes.add(s);
                    a.x = p0.x; a.y = p0.y;
                }
            } else {
                a.type = Action.MULTI;
                int n = Math.min(pending.size(), MAX_STROKES);
                for (int i = 0; i < n; i++) a.strokes.add(pending.get(i));
                a.x = pending.get(0).points.get(0).x;
                a.y = pending.get(0).points.get(0).y;
            }
            a.duration = clamp(a.duration, 1, MAX_STROKE_MS);
            actions.add(a);
            pending.clear();
            lastEnd = t;
            gestureStart = -1;
        }

        @Deprecated
        public synchronized void outsideTap(float x, float y, long t) {
            if (actions.size() >= MAX_ACTIONS) return;
            long gap = lastEnd < 0 ? 0 : clamp(t - lastEnd, 0, MAX_DELAY);
            actions.add(Action.tap(x + offX, y + offY, defaultPress, gap));
            lastEnd = t + defaultPress;
        }

        void watchdog(long t) {
            if (gestureStart >= 0 && t - gestureStart > GESTURE_TIMEOUT) {
                for (Track tr : tracks.values()) {
                    tr.stroke.duration = clamp(t - tr.downTime, 1,
                            MAX_STROKE_MS - tr.stroke.start);
                    pending.add(tr.stroke);
                }
                tracks.clear();
                flush(t);
            }
        }

        public synchronized void tick() { watchdog(SystemClock.uptimeMillis()); }

        public synchronized void cancelGesture() {
            tracks.clear();
            pending.clear();
            gestureStart = -1;
            lastEnd = SystemClock.uptimeMillis();
        }

        public synchronized void reset() {
            actions.clear(); tracks.clear(); pending.clear();
            gestureStart = -1; lastEnd = -1;
        }

        public long now() { return SystemClock.uptimeMillis(); }

        private static long clamp(long v, long lo, long hi) {
            if (hi < lo) hi = lo;
            return v < lo ? lo : (v > hi ? hi : v);
        }
    }
}
