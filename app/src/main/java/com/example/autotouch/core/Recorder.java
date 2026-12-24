package com.example.autotouch.core;

import android.os.SystemClock;

import com.example.autotouch.model.Action;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 触摸采集器。全部方法 synchronized ——
 * 原版裸 HashMap/ArrayList 并发扩容可能成环，导致线程 100% CPU 死循环（表现为"卡死"）。
 */
public class Recorder {

    public static final long GESTURE_TIMEOUT = 30000;  // 手势最长 30 秒，超时强制收尾
    public static final int MAX_ACTIONS = 2000;
    public static final int MAX_STROKES = 10;          // 与 A11y.MAX_STROKES 一致
    public static final int MAX_POINTS = 4000;

    public static class Session {

        public final List<Action> actions = new ArrayList<>();
        long lastEnd = -1;
        long gestureStart = -1;
        final Map<Integer, Track> tracks = new LinkedHashMap<>();
        final List<Action.Stroke> pending = new ArrayList<>();

        long defaultPress = 60;
        public int minMoveInterval = 10;
        public float minMoveDist = 2f;

        /** 窗口左上角相对屏幕的偏移，全屏层为 0 */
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

        /** 取快照，避免外部遍历时被并发修改 */
        public synchronized List<Action> snapshot() {
            List<Action> out = new ArrayList<>(actions.size());
            for (Action a : actions) out.add(a.copy());
            return out;
        }

        public synchronized void down(int id, float x, float y, long t) {
            watchdog(t);
            if (tracks.isEmpty()) gestureStart = t;
            if (tracks.size() >= MAX_STROKES) return;
            Track tr = new Track();
            tr.id = id;
            tr.downTime = t;
            tr.lastX = x; tr.lastY = y; tr.lastSample = t;
            tr.stroke.start = t - gestureStart;
            tr.stroke.points.add(new Action.Pt(x + offX, y + offY, 0));
            tracks.put(id, tr);
        }

        public synchronized void move(int id, float x, float y, long t) {
            Track tr = tracks.get(id);
            if (tr == null) return;
            if (tr.stroke.points.size() >= MAX_POINTS) return;
            float dx = x - tr.lastX, dy = y - tr.lastY;
            if (t - tr.lastSample >= minMoveInterval
                    || Math.hypot(dx, dy) >= minMoveDist * 4) {
                tr.stroke.points.add(new Action.Pt(x + offX, y + offY, t - tr.downTime));
                tr.lastX = x; tr.lastY = y; tr.lastSample = t;
            }
        }

        public synchronized boolean up(int id, float x, float y, long t) {
            Track tr = tracks.remove(id);
            if (tr == null) return false;   // ★ 不认识的 id 绝不误判"手势结束"
            long dur = Math.max(1, t - tr.downTime);
            tr.stroke.points.add(new Action.Pt(x + offX, y + offY, dur));
            tr.stroke.duration = dur;
            pending.add(tr.stroke);
            if (tracks.isEmpty()) { flush(t); return true; }
            return false;
        }

        void flush(long t) {
            if (pending.isEmpty()) { gestureStart = -1; return; }
            if (actions.size() >= MAX_ACTIONS) {
                pending.clear(); gestureStart = -1; lastEnd = t; return;
            }
            long gap = lastEnd < 0 ? 0 : Math.max(0, gestureStart - lastEnd);
            Action a = new Action();
            a.delay = gap;
            long maxDur = 0;
            for (Action.Stroke s : pending) maxDur = Math.max(maxDur, s.start + s.duration);
            a.duration = maxDur;

            if (pending.size() == 1) {
                Action.Stroke s = pending.get(0);
                Action.Pt p0 = s.points.get(0);
                Action.Pt p1 = s.points.get(s.points.size() - 1);
                double dist = Math.hypot(p1.x - p0.x, p1.y - p0.y);
                // ★ 原版 dist<20 就压成 TAP，会把微调摇杆/短拖变成点击。改为 6px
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
            a.duration = Math.max(1, Math.min(59000, a.duration));
            actions.add(a);
            pending.clear();
            lastEnd = t;
            gestureStart = -1;
        }

        /** 已废弃：真穿透只有 DOWN，录不到时长/轨迹/多指。保留仅为兼容旧调用 */
        @Deprecated
        public synchronized void outsideTap(float x, float y, long t) {
            long gap = lastEnd < 0 ? 0 : Math.max(0, t - lastEnd);
            actions.add(Action.tap(x + offX, y + offY, defaultPress, gap));
            lastEnd = t + defaultPress;
        }

        /** 丢 UP / 超时的兜底收尾 */
        void watchdog(long t) {
            if (gestureStart >= 0 && t - gestureStart > GESTURE_TIMEOUT) {
                for (Track tr : tracks.values()) {
                    tr.stroke.duration = Math.max(1, t - tr.downTime);
                    pending.add(tr.stroke);
                }
                tracks.clear();
                flush(t);
            }
        }

        /** 外部每秒调一次，保证长时间不动也能收尾 */
        public synchronized void tick() { watchdog(SystemClock.uptimeMillis()); }

        public synchronized void cancelGesture() {
            tracks.clear();
            pending.clear();
            gestureStart = -1;
            lastEnd = SystemClock.uptimeMillis();  // ★ 原版不清，恢复后首个 delay 是天文数字
        }

        public synchronized void reset() {
            actions.clear(); tracks.clear(); pending.clear();
            gestureStart = -1; lastEnd = -1;
        }

        public long now() { return SystemClock.uptimeMillis(); }
    }
}
