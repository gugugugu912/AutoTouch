package com.example.autotouch.model;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 一个动作步骤：点击 / 长按 / 滑动 / 多指 / 等待
 *
 * 相比原版的关键修复：
 *  1 copy() 改手写深拷贝 —— 原版 fromJson(toJson()) 走 JSON 往返，
 *    500 个轨迹点要造 500 个 JSONObject，慢 50~200 倍且疯狂制造 GC 垃圾
 *  2 新增 sanitize()：10 指 / 59 秒 / 4000 点上限收敛，防止注入抛异常
 *  3 轨迹点改紧凑数组 [x,y,t,...] 存储，体积约为原格式 40%
 *  4 fromJson 兼容旧的 "points":[{x,y,t}] 格式，老脚本不会丢
 *  5 坐标保留 1 位小数，避免 float→double 产生 0.30000001 这类噪声
 */
public class Action {

    public static final int TAP = 0;    // 点击（duration 可调=长按）
    public static final int SWIPE = 1;  // 滑动（两点）
    public static final int WAIT = 2;   // 纯等待
    public static final int MULTI = 3;  // 多指/原始轨迹

    /** 与 A11y.MAX_STROKES / Recorder.MAX_STROKES 保持一致 */
    public static final int MAX_STROKES = 10;
    public static final long MAX_DURATION = 59000;
    public static final int MAX_POINTS = 4000;

    public int type = TAP;
    public long delay = 300;   // 执行本步之前的等待(ms)
    public long duration = 60; // 按下持续时长(ms)
    public float x, y, x2, y2;
    public List<Stroke> strokes = new ArrayList<>();

    public static class Stroke {
        public long start;          // 相对手势起点的开始偏移
        public long duration = 60;  // 该手指按下时长
        public List<Pt> points = new ArrayList<>();

        public Stroke copy() {
            Stroke s = new Stroke();
            s.start = start;
            s.duration = duration;
            s.points = new ArrayList<>(points.size());
            for (Pt p : points) s.points.add(new Pt(p.x, p.y, p.t));
            return s;
        }
    }

    public static class Pt {
        public float x, y;
        public long t;
        public Pt() {}
        public Pt(float x, float y, long t) { this.x = x; this.y = y; this.t = t; }
    }

    public Action() {}

    public static Action tap(float x, float y, long dur, long delay) {
        Action a = new Action();
        a.type = TAP; a.x = x; a.y = y;
        a.duration = Math.max(1, dur); a.delay = Math.max(0, delay);
        return a;
    }

    public static Action swipe(float x1, float y1, float x2, float y2, long dur, long delay) {
        Action a = new Action();
        a.type = SWIPE; a.x = x1; a.y = y1; a.x2 = x2; a.y2 = y2;
        a.duration = Math.max(1, dur); a.delay = Math.max(0, delay);
        return a;
    }

    /** 原文名 wait() 与 Object.wait(long) 冲突，改名 waitMs */
    public static Action waitMs(long ms) {
        Action a = new Action();
        a.type = WAIT; a.delay = Math.max(0, ms); a.duration = 0;
        return a;
    }

    /** ★ 手写深拷贝，不再走 JSON 往返 */
    public Action copy() {
        Action a = new Action();
        a.type = type;
        a.delay = delay;
        a.duration = duration;
        a.x = x; a.y = y; a.x2 = x2; a.y2 = y2;
        a.strokes = new ArrayList<>(strokes.size());
        for (Stroke s : strokes) a.strokes.add(s.copy());
        return a;
    }

    /** 上限收敛，防止 dispatchGesture 抛异常或静默失败 */
    public void sanitize() {
        delay = Math.max(0, delay);
        if (type == WAIT) { duration = 0; strokes.clear(); return; }
        duration = clamp(duration, 1, MAX_DURATION);
        while (strokes.size() > MAX_STROKES) strokes.remove(strokes.size() - 1);
        for (Stroke s : strokes) {
            s.start = clamp(s.start, 0, MAX_DURATION - 1);
            s.duration = clamp(s.duration, 1, MAX_DURATION - s.start);
            while (s.points.size() > MAX_POINTS) s.points.remove(s.points.size() - 1);
        }
        if (type == MULTI && strokes.isEmpty()) type = TAP;
    }

    private static long clamp(long v, long lo, long hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    public int pointCount() {
        int n = 0;
        for (Stroke s : strokes) n += s.points.size();
        return n;
    }

    /**
     * 序列化。轨迹点用紧凑数组 [x,y,t, x,y,t, ...]，
     * 读取时兼容旧的 "points":[{x,y,t}] 格式。
     */
    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("type", type);
        o.put("delay", delay);
        o.put("duration", duration);
        o.put("x", round1(x)); o.put("y", round1(y));
        o.put("x2", round1(x2)); o.put("y2", round1(y2));
        JSONArray arr = new JSONArray();
        for (Stroke s : strokes) {
            JSONObject so = new JSONObject();
            so.put("start", s.start);
            so.put("duration", s.duration);
            JSONArray flat = new JSONArray();
            for (Pt p : s.points) {
                flat.put(round1(p.x));
                flat.put(round1(p.y));
                flat.put(p.t);
            }
            so.put("pts", flat);
            arr.put(so);
        }
        o.put("strokes", arr);
        return o;
    }

    private static double round1(float v) {
        return Math.round(v * 10f) / 10.0;
    }

    public static Action fromJson(JSONObject o) {
        Action a = new Action();
        a.type = o.optInt("type", TAP);
        a.delay = o.optLong("delay", 300);
        a.duration = o.optLong("duration", 60);
        a.x = (float) o.optDouble("x", 0);
        a.y = (float) o.optDouble("y", 0);
        a.x2 = (float) o.optDouble("x2", 0);
        a.y2 = (float) o.optDouble("y2", 0);
        JSONArray arr = o.optJSONArray("strokes");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject so = arr.optJSONObject(i);
                if (so == null) continue;
                Stroke s = new Stroke();
                s.start = so.optLong("start", 0);
                s.duration = so.optLong("duration", 60);

                JSONArray flat = so.optJSONArray("pts");
                if (flat != null) {                       // 新格式
                    for (int j = 0; j + 2 < flat.length(); j += 3) {
                        s.points.add(new Pt(
                                (float) flat.optDouble(j, 0),
                                (float) flat.optDouble(j + 1, 0),
                                flat.optLong(j + 2, 0)));
                    }
                } else {
                    JSONArray pa = so.optJSONArray("points");   // 旧格式兼容
                    if (pa != null) {
                        for (int j = 0; j < pa.length(); j++) {
                            JSONObject po = pa.optJSONObject(j);
                            if (po == null) continue;
                            s.points.add(new Pt(
                                    (float) po.optDouble("x", 0),
                                    (float) po.optDouble("y", 0),
                                    po.optLong("t", 0)));
                        }
                    }
                }
                if (!s.points.isEmpty()) a.strokes.add(s);
            }
        }
        a.sanitize();
        return a;
    }

    public String typeName() {
        switch (type) {
            case SWIPE: return "滑动";
            case WAIT:  return "等待";
            case MULTI: return strokes.size() > 1 ? (strokes.size() + "指") : "轨迹";
            default:    return duration >= 400 ? "长按" : "点击";
        }
    }

    /** 列表里显示的一行摘要 */
    public String desc() {
        switch (type) {
            case SWIPE:
                return String.format(Locale.getDefault(),
                        "(%d,%d) → (%d,%d)  时长%dms", (int) x, (int) y, (int) x2, (int) y2, duration);
            case WAIT:
                return "等待 " + delay + "ms";
            case MULTI:
                return strokes.size() + " 指  时长" + duration + "ms  " + pointCount() + " 点";
            default:
                return String.format(Locale.getDefault(),
                        "(%d,%d)  按下%dms", (int) x, (int) y, duration);
        }
    }
}
