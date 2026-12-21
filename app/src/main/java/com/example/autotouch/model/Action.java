package com.example.autotouch.model;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 一个动作步骤：点击 / 长按 / 滑动 / 多指 / 等待 */
public class Action {

    public static final int TAP = 0;    // 点击（duration 可调=长按）
    public static final int SWIPE = 1;  // 滑动（两点）
    public static final int WAIT = 2;   // 纯等待
    public static final int MULTI = 3;  // 多指/原始轨迹

    public int type = TAP;
    public long delay = 300;   // 执行本步之前的等待(ms)
    public long duration = 60; // 按下持续时长(ms)
    public float x, y, x2, y2;
    public List<Stroke> strokes = new ArrayList<>();

    public static class Stroke {
        public long start;          // 相对手势起点的开始偏移
        public long duration = 60;  // 该手指按下时长
        public List<Pt> points = new ArrayList<>();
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

    /** 原文名为 wait()，与 Object.wait(long) 冲突（final + 实例方法），改名 waitMs */
    public static Action waitMs(long ms) {
        Action a = new Action();
        a.type = WAIT; a.delay = Math.max(0, ms); a.duration = 0;
        return a;
    }

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("type", type);
        o.put("delay", delay);
        o.put("duration", duration);
        o.put("x", x); o.put("y", y);
        o.put("x2", x2); o.put("y2", y2);
        JSONArray arr = new JSONArray();
        for (Stroke s : strokes) {
            JSONObject so = new JSONObject();
            so.put("start", s.start);
            so.put("duration", s.duration);
            JSONArray pa = new JSONArray();
            for (Pt p : s.points) {
                JSONObject po = new JSONObject();
                po.put("x", p.x); po.put("y", p.y); po.put("t", p.t);
                pa.put(po);
            }
            so.put("points", pa);
            arr.put(so);
        }
        o.put("strokes", arr);
        return o;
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
                JSONArray pa = so.optJSONArray("points");
                if (pa != null) {
                    for (int j = 0; j < pa.length(); j++) {
                        JSONObject po = pa.optJSONObject(j);
                        if (po == null) continue;
                        s.points.add(new Pt((float) po.optDouble("x", 0),
                                (float) po.optDouble("y", 0), po.optLong("t", 0)));
                    }
                }
                if (!s.points.isEmpty()) a.strokes.add(s);
            }
        }
        return a;
    }

    public Action copy() {
        try { return fromJson(toJson()); } catch (Exception e) { return new Action(); }
    }

    public String typeName() {
        switch (type) {
            case SWIPE: return "滑动";
            case WAIT:  return "等待";
            case MULTI: return "多指";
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
                return strokes.size() + " 指  时长" + duration + "ms";
            default:
                return String.format(Locale.getDefault(),
                        "(%d,%d)  按下%dms", (int) x, (int) y, duration);
        }
    }
}
