package com.example.autotouch.model;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 一个脚本：属性 + 动作列表
 *
 * 相比原版的关键修复：
 *  1 copyAsNew() 不再走 fromJson(toJson()) 全量 JSON 往返，改手写深拷贝
 *  2 fromJsonSafe() 删除 —— 原版解析失败返回空 Script，会静默丢掉整个脚本
 *  3 单条动作解析失败只跳过那一条，不再让整个脚本/整库变空
 *  4 totalDelay() 加缓存 —— 原版列表每行都遍历全部动作，O(N×M)
 *  5 新增 schema 版本号，以后改格式可迁移
 *  6 speed 读入即 clamp 到 10~1000，防除零
 */
public class Script {

    /** 存储格式版本：1=旧对象格式点，2=紧凑数组点 */
    public static final int SCHEMA = 2;

    public String id = UUID.randomUUID().toString();
    public String name = "新脚本";
    public long createdAt = System.currentTimeMillis();
    public int repeat = 1;          // 运行次数，0 = 无限
    public long interval = 1000;    // 每轮之间的间隔 ms
    public long speed = 100;        // 速度百分比，100=原速
    public List<Action> actions = new ArrayList<>();

    /** 单轮时长缓存，-1 表示需重算。改动 actions 后请调 invalidateCache() */
    private transient long cachedTotal = -1;

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("schema", SCHEMA);
        o.put("id", id);
        o.put("name", name);
        o.put("createdAt", createdAt);
        o.put("repeat", repeat);
        o.put("interval", interval);
        o.put("speed", speed);
        JSONArray arr = new JSONArray();
        for (Action a : actions) {
            try { arr.put(a.toJson()); }
            catch (Throwable ignored) { }   // 坏一条跳一条，不整体失败
        }
        o.put("actions", arr);
        return o;
    }

    public static Script fromJson(JSONObject o) {
        Script s = new Script();
        s.id = o.optString("id", UUID.randomUUID().toString());
        if (s.id == null || s.id.isEmpty()) s.id = UUID.randomUUID().toString();
        s.name = o.optString("name", "脚本");
        s.createdAt = o.optLong("createdAt", System.currentTimeMillis());
        s.repeat = Math.max(0, o.optInt("repeat", 1));
        s.interval = Math.max(0, o.optLong("interval", 1000));
        s.speed = clamp(o.optLong("speed", 100), 10, 1000);
        JSONArray arr = o.optJSONArray("actions");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject ao = arr.optJSONObject(i);
                if (ao == null) continue;
                try { s.actions.add(Action.fromJson(ao)); }
                catch (Throwable ignored) { }   // ★ 坏一条跳一条
            }
        }
        return s;
    }

    /** ★ 手写深拷贝（同 id，用于内部快照） */
    public Script copy() {
        Script s = new Script();
        s.id = id;
        s.name = name;
        s.createdAt = createdAt;
        s.repeat = repeat;
        s.interval = interval;
        s.speed = speed;
        s.actions = new ArrayList<>(actions.size());
        for (Action a : actions) s.actions.add(a.copy());
        return s;
    }

    /** 另存为新脚本（新 id / 新时间） */
    public Script copyAsNew(String newName) {
        Script s = copy();
        s.id = UUID.randomUUID().toString();
        s.name = newName;
        s.createdAt = System.currentTimeMillis();
        s.cachedTotal = -1;
        return s;
    }

    public void invalidateCache() { cachedTotal = -1; }

    /** 单轮总时长（含每步前等待），带缓存 */
    public long totalDelay() {
        if (cachedTotal >= 0) return cachedTotal;
        long t = 0;
        for (Action a : actions) t += a.delay + a.duration;
        cachedTotal = t;
        return t;
    }

    /** 按速度倍率折算后的单轮时长，列表显示用 */
    public long scaledDelay() {
        return (long) (totalDelay() * 100f / Math.max(1, speed));
    }

    public int pointCount() {
        int n = 0;
        for (Action a : actions) n += a.pointCount();
        return n;
    }

    private static long clamp(long v, long lo, long hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
