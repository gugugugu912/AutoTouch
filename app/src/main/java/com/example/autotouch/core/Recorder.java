package com.example.autotouch.core;

import android.os.SystemClock;

import com.example.autotouch.model.Action;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 触摸采集器：把原始 MotionEvent 序列整理成 Action 列表
 *  - 记录按下坐标、按下时长、滑动轨迹、多指、动作间隔
 */
public class Recorder {

    public static class Session {
        public final List<Action> actions = new ArrayList<>();
        long lastEnd = -1;      // 上一个手势结束时间
        long gestureStart = -1;
        final Map<Integer, Track> tracks = new LinkedHashMap<>();
        long defaultPress = 60;
        public int minMoveInterval = 12;   // 轨迹采样间隔 ms
        public float minMoveDist = 3f;     // 轨迹采样距离 px

        class Track {
            int id;
            long downTime;
            Action.Stroke stroke = new Action.Stroke();
            float lastX, lastY;
            long lastSample;
        }

        public void setDefaultPress(long p) { defaultPress = Math.max(1, p); }

        /** 按下 */
        public void down(int id, float x, float y, long t) {
            if (tracks.isEmpty()) {
                gestureStart = t;
            }
            Track tr = new Track();
            tr.id = id;
            tr.downTime = t;
            tr.lastX = x; tr.lastY = y; tr.lastSample = t;
            tr.stroke.start = t - gestureStart;
            tr.stroke.points.add(new Action.Pt(x, y, 0));
            tracks.put(id, tr);
        }

        /** 移动 */
        public void move(int id, float x, float y, long t) {
            Track tr = tracks.get(id);
            if (tr == null) return;
            float dx = x - tr.lastX, dy = y - tr.lastY;
            if (t - tr.lastSample >= minMoveInterval
                    || Math.hypot(dx, dy) >= minMoveDist * 4) {
                tr.stroke.points.add(new Action.Pt(x, y, t - tr.downTime));
                tr.lastX = x; tr.lastY = y; tr.lastSample = t;
            }
        }

        /** 抬起；返回是否是一个完整手势的结束 */
        public boolean up(int id, float x, float y, long t) {
            Track tr = tracks.remove(id);
            if (tr == null) return tracks.isEmpty();
            tr.stroke.points.add(new Action.Pt(x, y, Math.max(1, t - tr.downTime)));
            tr.stroke.duration = Math.max(1, t - tr.downTime);
            pending.add(tr.stroke);
            if (tracks.isEmpty()) { flush(t); return true; }
            return false;
        }

        final List<Action.Stroke> pending = new ArrayList<>();

        /** 一个手势（所有手指抬起）结束，生成 Action */
        void flush(long t) {
            if (pending.isEmpty()) { gestureStart = -1; return; }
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
                float dist = (float) Math.hypot(p1.x - p0.x, p1.y - p0.y);
                if (s.points.size() <= 2 || dist < 20) {
                    a.type = Action.TAP;
                    a.x = p0.x; a.y = p0.y;
                    a.duration = s.duration;
                } else {
                    a.type = Action.MULTI;   // 单指复杂轨迹也走 MULTI，保真
                    a.strokes.add(s);
                    a.x = p0.x; a.y = p0.y;
                }
            } else {
                a.type = Action.MULTI;
                a.strokes.addAll(pending);
                a.x = pending.get(0).points.get(0).x;
                a.y = pending.get(0).points.get(0).y;
            }
            actions.add(a);
            pending.clear();
            lastEnd = t;
            gestureStart = -1;
        }

        /** 真穿透模式：只拿到 ACTION_OUTSIDE 的按下点 */
        public void outsideTap(float x, float y, long t) {
            long gap = lastEnd < 0 ? 0 : Math.max(0, t - lastEnd);
            actions.add(Action.tap(x, y, defaultPress, gap));
            lastEnd = t + defaultPress;
        }

        public void cancelGesture() {
            tracks.clear();
            pending.clear();
            gestureStart = -1;
        }

        public long now() { return SystemClock.uptimeMillis(); }
    }
}
