package com.example.autotouch;

import android.app.Application;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.example.autotouch.floatwin.Win;

public class App extends Application {
    private static App inst;
    public static App get() { return inst; }

    @Override public void onCreate() {
        super.onCreate();
        inst = this;
        final Thread.UncaughtExceptionHandler old =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            Log.e("AT_APP", "崩溃，先清理悬浮窗", e);
            try {
                new Handler(Looper.getMainLooper()).post(Win::removeAll);
                Thread.sleep(250);          // 给主线程一点时间移除
            } catch (Throwable ignored) {}
            if (old != null) old.uncaughtException(t, e);
        });
    }
}
