package com.example.autotouch.floatwin;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.example.autotouch.core.A11y;

/** 悬浮窗 UI 工具：全部代码构建，不依赖 xml */
public class Ui {

    public static final int BG      = 0xFFD6EAF8;
    public static final int BG_DEEP = 0xFFAED6F1;
    public static final int TXT     = 0xFF154360;
    public static final int ACCENT  = 0xFF2E86C1;
    public static final int DANGER  = 0xFFE74C3C;
    public static final int OK      = 0xFF27AE60;

    public static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    public static GradientDrawable round(Context c, int color, float radiusDp, int strokeColor, float strokeDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        if (strokeDp > 0) g.setStroke(dp(c, strokeDp), strokeColor);
        return g;
    }

    public static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        if (bold) t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        return t;
    }

    public static Button btn(Context c, String s, int color, View.OnClickListener l) {
        Button b = new Button(c);
        b.setText(s);
        b.setTextSize(13);
        b.setTextColor(Color.WHITE);
        b.setAllCaps(false);
        b.setBackground(round(c, color, 10, 0, 0));
        b.setPadding(dp(c, 10), dp(c, 6), dp(c, 10), dp(c, 6));
        b.setMinWidth(0);
        b.setMinHeight(0);
        b.setMinimumWidth(0);
        b.setMinimumHeight(0);
        b.setStateListAnimator(null);
        b.setOnClickListener(l);
        return b;
    }

    public static EditText input(Context c, String hint, String value, boolean number) {
        EditText e = new EditText(c);
        e.setHint(hint);
        e.setText(value);
        e.setTextSize(14);
        e.setTextColor(TXT);
        e.setHintTextColor(0xFF7FB3D5);
        e.setBackground(round(c, Color.WHITE, 8, BG_DEEP, 1));
        e.setPadding(dp(c, 8), dp(c, 6), dp(c, 8), dp(c, 6));
        e.setSingleLine(true);
        if (number) e.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        return e;
    }

    public static LinearLayout col(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    public static LinearLayout.LayoutParams lp(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    public static void margin(View v, Context c, int l, int t, int r, int b) {
        if (v.getLayoutParams() instanceof LinearLayout.LayoutParams) {
            ((LinearLayout.LayoutParams) v.getLayoutParams())
                    .setMargins(dp(c, l), dp(c, t), dp(c, r), dp(c, b));
        }
    }

    public static Context winCtx(Context fallback) {
        A11y a = A11y.get();
        return a != null ? a : fallback.getApplicationContext();
    }

    public static WindowManager wm(Context c) {
        return (WindowManager) winCtx(c).getSystemService(Context.WINDOW_SERVICE);
    }

    public static int winType() {
        if (A11y.ready()) return WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            return WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        return WindowManager.LayoutParams.TYPE_PHONE;
    }

    /**
     * ★ 关键修复：强制 FLAG_NOT_TOUCH_MODAL。
     * 少了它，悬浮窗会独占全部触摸（含无障碍注入的点击），
     * 表现就是「脚本在跑、步数在走，但游戏没反应」。
     */
    public static WindowManager.LayoutParams params(int w, int h, int flags, int gravity, int x, int y) {
        WindowManager.LayoutParams p = new WindowManager.LayoutParams();
        p.type = winType();
        p.width = w;
        p.height = h;
        p.flags = flags
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
        p.flags &= ~WindowManager.LayoutParams.FLAG_DIM_BEHIND;
        p.format = PixelFormat.TRANSLUCENT;
        p.gravity = gravity;
        p.x = x;
        p.y = y;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            p.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        return p;
    }

    /** 不抢焦点的普通悬浮窗参数（推荐都用这个） */
    public static WindowManager.LayoutParams paramsNoFocus(int w, int h, int gravity, int x, int y) {
        return params(w, h,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                gravity, x, y);
    }

    public static boolean add(Context c, View v, WindowManager.LayoutParams p) {
        if (p != null) {
            p.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
        }
        return Win.add(c, v, p);
    }

    public static void remove(Context c, View v) {
        Win.remove(v);
    }

    public static void update(Context c, View v, WindowManager.LayoutParams p) {
        if (p != null) p.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
        Win.update(v, p);
    }

    public static void toast(Context c, String s) {
        try { Toast.makeText(c.getApplicationContext(), s, Toast.LENGTH_SHORT).show(); }
        catch (Throwable ignored) {}
    }

    public static ScrollView scroll(Context c, View content) {
        ScrollView s = new ScrollView(c);
        s.addView(content, new ScrollView.LayoutParams(-1, -2));
        s.setFillViewport(true);
        return s;
    }

    public static View dialog(Context c, String title, View content, int widthDp) {
        LinearLayout box = col(c);
        box.setBackground(round(c, BG, 16, ACCENT, 1));
        box.setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 12));

        LinearLayout head = row(c);
        TextView tv = text(c, title, 15, TXT, true);
        head.addView(tv, lp(-1, -2, 1));
        box.addView(head, lp(-1, -2, 0));

        box.addView(content, lp(-1, -2, 0));

        final View[] holder = new View[1];
        Button close = btn(c, "关闭", 0xFF7F8C8D, v -> remove(c, holder[0]));
        LinearLayout.LayoutParams cp = lp(-1, -2, 0);
        cp.topMargin = dp(c, 8);
        box.addView(close, cp);

        int w = widthDp > 0 ? dp(c, widthDp) : -2;
        WindowManager.LayoutParams p = params(w, -2,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM,
                Gravity.CENTER, 0, 0);
        p.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE;
        holder[0] = box;
        add(c, box, p);
        return box;
    }
}
