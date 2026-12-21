package com.example.autotouch.model;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class Script {
    public String id = UUID.randomUUID().toString();
    public String name = "新脚本";
    public long createdAt = System.currentTimeMillis();
    public int repeat = 1;          // 运行次数，0 = 无限
    public long interval = 1000;    // 每轮之间的间隔 ms
    public long speed = 100;        // 速度百分比，100=原速
    public List<Action> actions = new ArrayList<>();

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("name", name);
        o.put("createdAt", createdAt);
        o.put("repeat", repeat);
        o.put("interval", interval);
        o.put("speed", speed);
        JSONArray arr = new JSONArray();
        for (Action a : actions) arr.put(a.toJson());
        o.put("actions", arr);
        return o;
    }

    public static Script fromJson(JSONObject o) {
        Script s = new Script();
        s.id = o.optString("id", UUID.randomUUID().toString());
        s.name = o.optString("name", "脚本");
        s.createdAt = o.optLong("createdAt", System.currentTimeMillis());
        s.repeat = o.optInt("repeat", 1);
        s.interval = o.optLong("interval", 1000);
        s.speed = o.optLong("speed", 100);
        JSONArray arr = o.optJSONArray("actions");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject ao = arr.optJSONObject(i);
                if (ao != null) s.actions.add(Action.fromJson(ao));
            }
        }
        return s;
    }

    public Script copyAsNew(String newName) {
        Script s = fromJsonSafe(this);
        s.id = UUID.randomUUID().toString();
        s.name = newName;
        s.createdAt = System.currentTimeMillis();
        return s;
    }

    private static Script fromJsonSafe(Script src) {
        try { return fromJson(src.toJson()); } catch (Exception e) { return new Script(); }
    }

    public long totalDelay() {
        long t = 0;
        for (Action a : actions) t += a.delay + a.duration;
        return t;
    }
}
