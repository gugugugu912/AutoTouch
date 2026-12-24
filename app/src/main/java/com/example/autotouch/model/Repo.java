package com.example.autotouch.model;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 脚本存储 + 全局设置
 *
 * 相比原版的关键修复（治「保存/开列表时 ANR」）：
 *  1 一脚本一文件：保存只写这一个，不再把整库解析+重新序列化
 *  2 内存缓存：all() 主线程调用零 I/O
 *  3 写盘全部后台单线程串行，锁只护内存 Map，I/O 全在锁外
 *  4 设置项启动读一次 volatile 缓存，onDraw 里调用零开销
 *  5 单个文件损坏只跳过它，不再整库静默变空
 *  6 自动迁移旧 SharedPreferences 全库格式，并保留备份便于回滚
 *  7 临时文件 + rename 原子替换，避免写一半掉电丢脚本
 */
public class Repo {

    private static final String TAG = "AT_REPO";
    private static final String FILE = "auto_touch_data";
    private static final String K_SCRIPTS = "scripts";
    private static final String K_BACKUP = "scripts_backup_v1";
    private static final Charset UTF8 = Charset.forName("UTF-8");
    public static final String ACTION_CHANGED = "com.example.autotouch.SCRIPTS_CHANGED";

    private static volatile Repo inst;

    private final Context app;
    private final File dir;
    private final SharedPreferences sp;

    /** id -> Script，保持插入顺序。锁只保护这个 Map 的读写，不做 I/O */
    private final Map<String, Script> cache = new LinkedHashMap<>();
    private volatile boolean loaded;

    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "at-repo-io");
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });
    private final Handler main = new Handler(Looper.getMainLooper());

    // 设置缓存
    private volatile int vRecordMode;
    private volatile long vDefaultPress;
    private volatile boolean vTouchMark;
    private volatile float vFloatScale;
    private volatile int vStreamSeg;

    public static Repo get(Context c) {
        if (inst == null) {
            synchronized (Repo.class) {
                if (inst == null) inst = new Repo(c.getApplicationContext());
            }
        }
        return inst;
    }

    private Repo(Context c) {
        app = c;
        dir = new File(c.getFilesDir(), "scripts");
        if (!dir.exists()) dir.mkdirs();
        sp = c.getSharedPreferences(FILE, Context.MODE_PRIVATE);

        int m = sp.getInt("record_mode", 0);
        if (m == 1) { m = 2; sp.edit().putInt("record_mode", 2).apply(); }  // 真穿透已废弃
        vRecordMode = m;
        vDefaultPress = sp.getLong("default_press", 60);
        vTouchMark = sp.getBoolean("touch_mark", true);
        vFloatScale = sp.getFloat("float_scale", 1f);
        vStreamSeg = sp.getInt("stream_seg", 50);

        io.execute(this::loadAll);   // 后台冷加载 + 迁移
    }

    public interface LoadCb { void onLoaded(List<Script> list); }

    /** 异步确保加载完成后回调（主线程） */
    public void loadAsync(final LoadCb cb) {
        io.execute(() -> {
            loadAll();
            final List<Script> snap = all();
            main.post(() -> cb.onLoaded(snap));
        });
    }

    /** 主线程安全：返回内存快照，绝不读盘 */
    public List<Script> all() {
        synchronized (cache) { return new ArrayList<>(cache.values()); }
    }

    /** 后台全量加载 + 旧数据迁移，只会真正执行一次 */
    private void loadAll() {
        if (loaded) return;
        List<Script> tmp = new ArrayList<>();

        File[] fs = dir.listFiles((d, n) -> n.endsWith(".json"));
        if (fs != null) {
            for (File f : fs) {
                Script s = readFile(f);
                if (s != null) tmp.add(s);
            }
        }
        Collections.sort(tmp, (a, b) -> Long.compare(a.createdAt, b.createdAt));
        synchronized (cache) {
            for (Script s : tmp) cache.put(s.id, s);
        }

        // 迁移旧格式（只迁一次）
        String old = sp.getString(K_SCRIPTS, null);
        if (old != null) {
            int migrated = 0;
            try {
                JSONArray arr = new JSONArray(old);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    try {
                        Script s = Script.fromJson(o);
                        boolean exist;
                        synchronized (cache) { exist = cache.containsKey(s.id); }
                        if (!exist) {
                            synchronized (cache) { cache.put(s.id, s); }
                            writeFile(s);
                            migrated++;
                        }
                    } catch (Throwable ignored) { }
                }
                Log.i(TAG, "旧数据迁移 " + migrated + " 条");
            } catch (Throwable t) {
                Log.w(TAG, "旧数据解析失败，原样保留");
            }
            // 保留备份，便于回滚旧版 APK
            sp.edit().putString(K_BACKUP, old).remove(K_SCRIPTS).apply();
        }

        loaded = true;
        Log.i(TAG, "加载完成 " + cache.size() + " 个脚本");
        notifyChanged();   // 让已打开的界面刷新（MainActivity 有接收器）
    }

    private Script readFile(File f) {
        FileInputStream in = null;
        try {
            int len = (int) f.length();
            if (len <= 0) return null;
            byte[] b = new byte[len];
            in = new FileInputStream(f);
            int n = in.read(b);
            if (n <= 0) return null;
            return Script.fromJson(new JSONObject(new String(b, 0, n, UTF8)));
        } catch (Throwable t) {
            Log.w(TAG, "脚本损坏跳过: " + f.getName());
            return null;
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) { }
        }
    }

    /** 按 id 取。未加载完时只读这一个文件，避免冷启动编辑丢数据 */
    public Script byId(String id) {
        if (id == null) return null;
        synchronized (cache) {
            Script s = cache.get(id);
            if (s != null) return s;
        }
        if (!loaded) {
            Script s = readFile(new File(dir, id + ".json"));
            if (s != null) {
                synchronized (cache) { cache.put(s.id, s); }
                return s;
            }
        }
        return null;
    }

    /** 保存：立即更新内存，后台写盘。可在主线程调用 */
    public void save(final Script s) {
        if (s == null) return;
        s.invalidateCache();
        synchronized (cache) { cache.put(s.id, s); }
        io.execute(() -> { writeFile(s); notifyChanged(); });
    }

    /** 同步保存，只允许在后台线程调用 */
    public void saveSync(Script s) {
        if (s == null) return;
        s.invalidateCache();
        synchronized (cache) { cache.put(s.id, s); }
        writeFile(s);
    }

    private void writeFile(Script s) {
        File f = new File(dir, s.id + ".json");
        File tmp = new File(dir, s.id + ".tmp");
        FileOutputStream out = null;
        try {
            String json = s.toJson().toString();
            out = new FileOutputStream(tmp);
            out.write(json.getBytes(UTF8));
            out.flush();
            out.getFD().sync();
            out.close();
            out = null;
            if (f.exists() && !f.delete()) Log.w(TAG, "旧文件删除失败 " + f.getName());
            if (!tmp.renameTo(f)) {                 // 原子替换失败则直写
                FileOutputStream o2 = new FileOutputStream(f);
                o2.write(json.getBytes(UTF8));
                o2.close();
                tmp.delete();
            }
        } catch (Throwable t) {
            Log.e(TAG, "写脚本失败 " + s.name, t);
        } finally {
            try { if (out != null) out.close(); } catch (Throwable ignored) { }
        }
    }

    public void delete(final String id) {
        if (id == null) return;
        synchronized (cache) { cache.remove(id); }
        io.execute(() -> {
            try { new File(dir, id + ".json").delete(); } catch (Throwable ignored) { }
            notifyChanged();
        });
    }

    /**
     * 把 src 的动作追加到 dst 末尾。
     * 保留原签名（同步返回 boolean），兼容现有 EditorActivity。
     * 因为都在内存里做，主线程调用也很快；写盘异步。
     */
    public boolean append(String dstId, String srcId) {
        Script dst = byId(dstId), src = byId(srcId);
        if (dst == null || src == null) return false;
        for (Action a : src.actions) dst.actions.add(a.copy());
        save(dst);
        return true;
    }

    private void notifyChanged() {
        main.post(() -> {
            try {
                Intent i = new Intent(ACTION_CHANGED);
                i.setPackage(app.getPackageName());
                app.sendBroadcast(i);
            } catch (Throwable ignored) { }
        });
    }

    // ---------- 设置：全部 volatile 缓存，onDraw 里调用零开销 ----------

    public int recordMode() { return vRecordMode; }
    public void setRecordMode(int v) {
        if (v == 1) v = 2;                    // 真穿透已废弃
        if (v < 0 || v > 2) v = 0;
        final int f = v;
        vRecordMode = f;
        io.execute(() -> sp.edit().putInt("record_mode", f).apply());
    }

    public long defaultPress() { return vDefaultPress; }
    public void setDefaultPress(long v) {
        final long f = Math.max(1, Math.min(10000, v));
        vDefaultPress = f;
        io.execute(() -> sp.edit().putLong("default_press", f).apply());
    }

    public boolean showTouchMark() { return vTouchMark; }
    public void setShowTouchMark(boolean v) {
        vTouchMark = v;
        io.execute(() -> sp.edit().putBoolean("touch_mark", v).apply());
    }

    public float floatScale() { return vFloatScale; }
    public void setFloatScale(float v) {
        final float f = v;
        vFloatScale = f;
        io.execute(() -> sp.edit().putFloat("float_scale", f).apply());
    }

    /** 流式转发分段时长 ms，30~120，越小越跟手 */
    public int streamSeg() { return vStreamSeg; }
    public void setStreamSeg(int v) {
        final int f = Math.max(30, Math.min(120, v));
        vStreamSeg = f;
        io.execute(() -> sp.edit().putInt("stream_seg", f).apply());
    }
}
