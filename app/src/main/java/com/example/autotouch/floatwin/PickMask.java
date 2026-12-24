package com.example.autotouch.floatwin;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.example.autotouch.core.A11y;
import com.example.autotouch.model.Action;
import com.example.autotouch.model.Repo;
import com.example.autotouch.model.Script;

import java.util.List;
import java.util.Locale;

/**
 * 找坐标：
 *  freeze = true  → 无障碍截图冻结画面，随便点，画面不会变（最准，安卓11+）
 *  freeze = false → 1x1 穿透窗口，点游戏真实界面，只取按下坐标（全版本可用）
 *
 *  放大镜直接从截图位图裁剪，不重绘父容器，无递归风险。
 */
public class PickMask {

    private final Context ctx;
    private View root, tiny, panel;
    private WindowManager.LayoutParams rootLp, tinyLp;
    private MarkView mark;
    private TextView coordText;
    private Bitmap shot;              // 冻结的截图
    private float px = -1, py = -1;
    private boolean active;
    private View liveCancel;          // 穿透取点时的退出条

    public PickMask(Context ctx) { this.ctx = ctx; }

        public void start(boolean freeze) {
        if (!A11y.ready()) { Ui.toast(ctx, "请先开启无障碍服务"); return; }
        close();
        final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        Ui.toast(ctx, "正在截图…");
        A11y.get().screenshot(bmp -> main.post(() -> {
            if (bmp != null) showFreeze(bmp);
            else {
                Ui.toast(ctx, "截图不可用（需安卓11+），已改用穿透取点");
                showLive();
            }
        }));
    }


    // ================= 模式一：冻结截图 =================
    private void showFreeze(Bitmap bmp) {
        shot = bmp;
        FrameLayout box = new FrameLayout(ctx);

        ImageView iv = new ImageView(ctx);
        iv.setScaleType(ImageView.ScaleType.FIT_XY);
        iv.setImageBitmap(bmp);
        box.addView(iv, new FrameLayout.LayoutParams(-1, -1));

        mark = new MarkView(ctx);
        box.addView(mark, new FrameLayout.LayoutParams(-1, -1));

        box.addView(buildPanel("点击画面选择坐标"), bottomParams());

        rootLp = Ui.params(-1, -1,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                Gravity.TOP | Gravity.START, 0, 0);
        root = box;
        active = true;
        Ui.add(ctx, box, rootLp);
    }

    private FrameLayout.LayoutParams bottomParams() {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(-1, -2);
        p.gravity = Gravity.BOTTOM;
        p.bottomMargin = Ui.dp(ctx, 24);
        p.leftMargin = Ui.dp(ctx, 12);
        p.rightMargin = Ui.dp(ctx, 12);
        return p;
    }

    // ================= 模式二：真穿透取点 =================
    private void showLive() {
        View v = new View(ctx) {
            @Override public boolean onTouchEvent(MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_OUTSIDE) {
                    px = e.getRawX();
                    py = e.getRawY();
                    Ui.remove(ctx, liveCancel); liveCancel = null;
                    Ui.remove(ctx, tiny);
                    tiny = null;
                    showResultPanel();
                    return true;
                }
                return super.onTouchEvent(e);
            }
        };
        v.setBackgroundColor(Color.TRANSPARENT);
        tinyLp = Ui.params(1, 1,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                Gravity.TOP | Gravity.START, 0, 0);
        tiny = v;
        active = true;
        Ui.add(ctx, v, tinyLp);
        showLiveCancel();
        Ui.toast(ctx, "请点击屏幕上你要的位置");
    }

    private void showResultPanel() {
        LinearLayout box = basePanel(coordStr());
        addButtons(box);
        WindowManager.LayoutParams p = Ui.params(Ui.dp(ctx, 280), -2,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, Gravity.CENTER, 0, 0);
        panel = box;
        Ui.add(ctx, box, p);
    }

    private LinearLayout buildPanel(String tip) {
        LinearLayout box = basePanel(tip);
        addButtons(box);
        return box;
    }

    private LinearLayout basePanel(String tip) {
        LinearLayout box = Ui.col(ctx);
        box.setBackground(Ui.round(ctx, Ui.BG, 16, Ui.ACCENT, 1));
        box.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 10), Ui.dp(ctx, 12), Ui.dp(ctx, 12));
        coordText = Ui.text(ctx, tip, 16, Ui.TXT, true);
        coordText.setGravity(Gravity.CENTER);
        box.addView(coordText, Ui.lp(-1, -2, 0));
        return box;
    }

    private void addButtons(LinearLayout box) {
        LinearLayout r1 = Ui.row(ctx);
        r1.addView(Ui.btn(ctx, "复制坐标", Ui.ACCENT, v -> copy()), Ui.lp(0, -2, 1));
        r1.addView(sp(), Ui.lp(Ui.dp(ctx, 6), 1, 0));
        r1.addView(Ui.btn(ctx, "存为点击动作", Ui.OK, v -> saveAsAction()), Ui.lp(0, -2, 1));
        LinearLayout.LayoutParams p1 = Ui.lp(-1, -2, 0);
        p1.topMargin = Ui.dp(ctx, 8);
        box.addView(r1, p1);

        LinearLayout r2 = Ui.row(ctx);
        r2.addView(Ui.btn(ctx, "重新取点", 0xFF7F8C8D, v -> again()), Ui.lp(0, -2, 1));
        r2.addView(sp(), Ui.lp(Ui.dp(ctx, 6), 1, 0));
        r2.addView(Ui.btn(ctx, "退出", Ui.DANGER, v -> close()), Ui.lp(0, -2, 1));
        LinearLayout.LayoutParams p2 = Ui.lp(-1, -2, 0);
        p2.topMargin = Ui.dp(ctx, 6);
        box.addView(r2, p2);
    }

    private View sp() { return new View(ctx); }

    private String coordStr() {
        return String.format(Locale.CHINA, "X = %d    Y = %d", (int) px, (int) py);
    }

    private void again() {
        px = py = -1;
        if (panel != null) { Ui.remove(ctx, panel); panel = null; }
        if (mark != null) {
            if (coordText != null) coordText.setText("点击画面选择坐标");
            mark.invalidate();
        } else {
            showLive();
        }
    }

    private void copy() {
        if (px < 0) { Ui.toast(ctx, "还没选点"); return; }
        try {
            ClipboardManager cm = (ClipboardManager) ctx.getApplicationContext()
                    .getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("coord", (int) px + "," + (int) py));
            }
            Ui.toast(ctx, "已复制 " + (int) px + "," + (int) py);
        } catch (Throwable t) {
            Ui.toast(ctx, "复制失败：" + t.getMessage());
        }
    }

    private void saveAsAction() {
        if (px < 0) { Ui.toast(ctx, "还没选点"); return; }
        final float x = px, y = py;
        LinearLayout box = Ui.col(ctx);
        final View[] h = new View[1];

        box.addView(Ui.btn(ctx, "＋ 新建脚本保存", Ui.OK, v -> {
            Script s = new Script();
            s.name = "取点_" + (int) x + "_" + (int) y;
            s.actions.add(Action.tap(x, y, Repo.get(ctx).defaultPress(), 300));
            Repo.get(ctx).save(s);
            Ui.remove(ctx, h[0]);
            Ui.toast(ctx, "已新建脚本：" + s.name);
            broadcast();
        }), Ui.lp(-1, -2, 0));

        List<Script> list = Repo.get(ctx).all();
        for (final Script s : list) {
            Button b = Ui.btn(ctx, "追加到：" + s.name, Ui.ACCENT, v -> {
                s.actions.add(Action.tap(x, y, Repo.get(ctx).defaultPress(), 300));
                Repo.get(ctx).save(s);
                Ui.remove(ctx, h[0]);
                Ui.toast(ctx, "已追加到 " + s.name);
                broadcast();
            });
            LinearLayout.LayoutParams p = Ui.lp(-1, -2, 0);
            p.topMargin = Ui.dp(ctx, 6);
            box.addView(b, p);
        }
        h[0] = Ui.dialog(ctx, "保存坐标 (" + (int) x + "," + (int) y + ")",
                Ui.scroll(ctx, box), 290);
    }

    private void broadcast() {
        try {
            android.content.Intent i = new android.content.Intent(FloatWindow.ACTION_CHANGED);
            i.setPackage(ctx.getPackageName());
            ctx.getApplicationContext().sendBroadcast(i);
        } catch (Throwable ignored) {}
    }

    public boolean isActive() { return active; }

    /** 穿透取点时给个退出按钮，否则必须先点一个点才能退 */
    private void showLiveCancel() {
        LinearLayout box = Ui.row(ctx);
        box.setBackground(Ui.round(ctx, Ui.BG, 12, Ui.DANGER, 1));
        box.setPadding(Ui.dp(ctx, 8), Ui.dp(ctx, 4), Ui.dp(ctx, 8), Ui.dp(ctx, 4));
        box.addView(Ui.text(ctx, "点击目标位置", 12, Ui.TXT, true), Ui.lp(0, -2, 1));
        box.addView(Ui.btn(ctx, "取消", Ui.DANGER, v -> close()), Ui.lp(-2, -2, 0));
        WindowManager.LayoutParams p = Ui.params(Ui.dp(ctx, 200), -2,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, Ui.dp(ctx, 30));
        liveCancel = box;
        Ui.add(ctx, box, p);
    }

    public void close() {
        active = false;
        Ui.remove(ctx, root); root = null;
        Ui.remove(ctx, tiny); tiny = null;
        Ui.remove(ctx, panel); panel = null;
        Ui.remove(ctx, liveCancel); liveCancel = null;
        mark = null;
        coordText = null;
        if (shot != null) {
            try { if (!shot.isRecycled()) shot.recycle(); } catch (Throwable ignored) {}
            shot = null;
        }
        px = py = -1;
    }

    // ================= 十字准星 + 坐标 + 放大镜 =================
    private class MarkView extends View {
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);

        MarkView(Context c) {
            super(c);
            line.setColor(Color.parseColor("#E74C3C"));
            line.setStrokeWidth(Ui.dp(c, 1.5f));
            line.setStyle(Paint.Style.STROKE);
            txt.setColor(Color.WHITE);
            txt.setTextSize(Ui.dp(c, 13));
            txt.setFakeBoldText(true);
            bg.setColor(Color.parseColor("#CC154360"));
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_MOVE
                    || a == MotionEvent.ACTION_UP) {
                px = e.getX();
                py = e.getY();
                if (coordText != null) coordText.setText(coordStr());
                invalidate();
                return true;
            }
            return true;
        }

        @Override protected void onDraw(Canvas canvas) {
            if (px < 0) return;
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;

            // 十字线 + 圆圈
            canvas.drawLine(0, py, w, py, line);
            canvas.drawLine(px, 0, px, h, line);
            canvas.drawCircle(px, py, Ui.dp(ctx, 14), line);

            // 坐标气泡
            String s = (int) px + " , " + (int) py;
            float tw = txt.measureText(s);
            float bw = tw + Ui.dp(ctx, 16);
            float bx = Math.min(Math.max(px - bw / 2f, Ui.dp(ctx, 4)), w - bw - Ui.dp(ctx, 4));
            float by = py > Ui.dp(ctx, 90) ? py - Ui.dp(ctx, 60) : py + Ui.dp(ctx, 30);
            canvas.drawRoundRect(bx, by, bx + bw, by + Ui.dp(ctx, 28),
                    Ui.dp(ctx, 8), Ui.dp(ctx, 8), bg);
            canvas.drawText(s, bx + Ui.dp(ctx, 8), by + Ui.dp(ctx, 19), txt);

            // 放大镜：直接裁剪截图，绝不重绘父容器
            drawZoom(canvas, w, h);
        }

        private void drawZoom(Canvas canvas, int w, int h) {
            if (shot == null || shot.isRecycled()) return;
            try {
                int sw = shot.getWidth(), sh = shot.getHeight();
                if (sw <= 0 || sh <= 0) return;

                float scaleX = sw / (float) w;
                float scaleY = sh / (float) h;

                int rView = Ui.dp(ctx, 40);                       // 源采样半径(视图像素)
                int rx = Math.max(2, Math.round(rView * scaleX));
                int ry = Math.max(2, Math.round(rView * scaleY));

                int cx = Math.round(px * scaleX);
                int cy = Math.round(py * scaleY);

                int sx = Math.max(0, Math.min(cx - rx, sw - 2 * rx));
                int sy = Math.max(0, Math.min(cy - ry, sh - 2 * ry));
                int cw = Math.min(2 * rx, sw - sx);
                int ch = Math.min(2 * ry, sh - sy);
                if (cw <= 0 || ch <= 0) return;

                Bitmap zoom = Bitmap.createBitmap(shot, sx, sy, cw, ch);

                int size = Ui.dp(ctx, 120);
                int zx = px < w / 2f ? w - size - Ui.dp(ctx, 10) : Ui.dp(ctx, 10);
                int zy = Ui.dp(ctx, 60);
                Rect dst = new Rect(zx, zy, zx + size, zy + size);

                Paint bp = new Paint(Paint.FILTER_BITMAP_FLAG);
                canvas.drawBitmap(zoom, null, dst, bp);
                canvas.drawRect(dst, line);
                canvas.drawLine(dst.centerX(), dst.top, dst.centerX(), dst.bottom, line);
                canvas.drawLine(dst.left, dst.centerY(), dst.right, dst.centerY(), line);

                zoom.recycle();
            } catch (Throwable ignored) {}
        }
    }
}
