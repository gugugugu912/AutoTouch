package com.example.autotouch.model;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 脚本存储 + 全局设置（SharedPreferences，无需数据库） */
public class Repo {

    private static final String FILE = "auto_touch_data";
    private static final String K_SCRIPTS = "scripts";
    private static Repo inst;
    private final SharedPreferences sp;

    public static synchronized Repo get(Context c) {
        if (inst == null) inst = new Repo(c.getApplicationContext());
        return inst;
    }

    private Repo(Context c) { sp = c.getSharedPreferences(FILE, Context.MODE_PRIVATE); }

    public synchronized List<Script> all() {
        List<Script> list = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(sp.getString(K_SCRIPTS, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) list.add(Script.fromJson(o));
            }
        } catch (Exception ignored) {}
        return list;
    }

    private synchronized void saveAll(List<Script> list) {
        JSONArray arr = new JSONArray();
        try { for (Script s : list) arr.put(s.toJson()); } catch (Exception ignored) {}
        sp.edit().putString(K_SCRIPTS, arr.toString()).apply();
    }

    public synchronized Script byId(String id) {
        for (Script s : all()) if (s.id.equals(id)) return s;
        return null;
    }

    public synchronized void save(Script s) {
        List<Script> list = all();
        boolean found = false;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id.equals(s.id)) { list.set(i, s); found = true; break; }
        }
        if (!found) list.add(s);
        saveAll(list);
    }

    public synchronized void delete(String id) {
        List<Script> list = all();
        for (int i = list.size() - 1; i >= 0; i--)
            if (list.get(i).id.equals(id)) list.remove(i);
        saveAll(list);
    }

    /** 把 src 的动作追加到 dstId 末尾（前后拼接） */
    public synchronized boolean append(String dstId, String srcId) {
        Script dst = byId(dstId), src = byId(srcId);
        if (dst == null || src == null) return false;
        for (Action a : src.actions) dst.actions.add(a.copy());
        save(dst);
        return true;
    }

    // ---------- 设置 ----------
    public int recordMode() { return sp.getInt("record_mode", 0); }        // 0=拦截转发 1=真穿透 2=静默
    public void setRecordMode(int v) { sp.edit().putInt("record_mode", v).apply(); }

    public long defaultPress() { return sp.getLong("default_press", 60); }
    public void setDefaultPress(long v) { sp.edit().putLong("default_press", v).apply(); }

    public boolean showTouchMark() { return sp.getBoolean("touch_mark", true); }
    public void setShowTouchMark(boolean v) { sp.edit().putBoolean("touch_mark", v).apply(); }

    public float floatScale() { return sp.getFloat("float_scale", 1f); }
    public void setFloatScale(float v) { sp.edit().putFloat("float_scale", v).apply(); }
}
