package com.example.autotouch.floatwin;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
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
 * 找坐标：冻结截图取点（主）+ 1x1 穿透取点（备用，仅安卓11以下或截图失败时）
 */
public class PickMask {

    private static final long AUTO_CLOSE_MS = 5 * 60 * 1000;

    private final Context ctx;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private View root, tiny, panel, liveCancel;
    private MarkView mark;
    private TextView coordText;
    private Bitmap shot;

    private float px = -1, py = -1;   // 屏幕真实坐标
    private float vx = -1, vy = -1;   // 视图坐标（绘制用）
    private volatile boolean active;
    private int generation;

    private final Runnable autoClose = new Runnable() {
        @Override public void run() {
            if (active) { Ui.toast(ctx, "取点超时自动关闭"); close(); }
        }
    };

    public PickMask(Context ctx) { this.ctx = ctx; }

    public void start(boolean freeze) {
        if (!A11y.ready()) { Ui.toast(ctx, "请先开启无障碍服务"); return; }
        close();
        final int gen = ++generation;
        if (!freeze) Ui.toast(ctx, "穿透取点在安卓12+不准，优先用冻结截图");
        Ui.toast(ctx, "正在截图…");
        A11y.get().screenshot(bmp -> {
            if (gen != generation) { recycle(bmp); return; }
            ui.post(() -> {
                if (gen != generation) { recycle(bmp); return; }
                if (bmp != null) showFreeze(bmp);
                else {
                    Ui.toast(ctx, "截图不可用，已改用穿透取点");
                    showLive();
                }
            });
        });
    }

    private static void recycle(Bitmap b) {
        try { if (b != null && !b.isRecycled()) b.recycle(); } catch (Throwable ignored) {}
    }

    // ================= 冻结截图 =================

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

        WindowManager.LayoutParams lp = Ui.params(-1, -1,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                Gravity.TOP | Gravity.START, 0, 0);
        root = box;
        active = true;
        if (!Ui.add(ctx, box, lp)) {
            active = false;
            shot = null;
            recycle(bmp);
            return;
        }
        ui.postDelayed(autoClose, AUTO_CLOSE_MS);
    }

    private FrameLayout.LayoutParams bottomParams() {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(-1, -2);
        p.gravity = Gravity.BOTTOM;
        p.bottomMargin = Ui.dp(ctx, 24);
        p.leftMargin = Ui.dp(ctx, 12);
        p.rightMargin = Ui.dp(ctx, 12);
        return p;
    }

    // ================= 穿透取点（备用） =================

    private void showLive() {
        View v = new View(ctx) {
            @Override public boolean onTouchEvent(MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_OUTSIDE) {
                    px = e.getRawX();
                    py = e.getRawY();
                    Ui.remove(ctx, liveCancel); liveCancel = null;
                    Ui.remove(ctx, tiny); tiny = null;
                    showResultPanel();
                    return true;
                }
                return super.onTouchEvent(e);
            }
        };
        v.setBackgroundColor(Color.TRANSPARENT);
        WindowManager.LayoutParams lp = Ui.params(1, 1,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                Gravity.TOP | Gravity.START, 0, 0);
        tiny = v;
        active = true;
        Ui.add(ctx, v, lp);
        showLiveCancel();
        ui.postDelayed(autoClose, AUTO_CLOSE_MS);
        Ui.toast(ctx, "请点击屏幕上你要的位置");
    }

    private void showLiveCancel() {
        LinearLayout box = Ui.row(ctx);
        box.setBackground(Ui.round(ctx, Ui.BG, 12, Ui.DANGER, 1));
        box.setPadding(Ui.dp(ctx, 8), Ui.dp(ctx, 4), Ui.dp(ctx, 8), Ui.dp(ctx, 4));
        box.addView(Ui.text(ctx, "点击目标位置", 12, Ui.TXT, true), Ui.lp(0, -2, 1));
        box.addView(Ui.btn(ctx, "取消", Ui.DANGER, v -> close()), Ui.lp(-2, -2, 0));
        WindowManager.LayoutParams p = Ui.params(Ui.dp(ctx, 200), -2,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, Ui.dp(ctx, 30));
        liveCancel = box;
        Ui.add(ctx, box, p);
    }

    private void showResultPanel() {
        LinearLayout box = basePanel(coordStr());
        addButtons(box);
        WindowManager.LayoutParams p = Ui.params(Ui.dp(ctx, 280), -2,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                Gravity.CENTER, 0, 0);
        panel = box;
        Ui.add(ctx, box, p);
    }

    // ================= 面板 =================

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
        r1.addView(new View(ctx), Ui.lp(Ui.dp(ctx, 6), 1, 0));
        r1.addView(Ui.btn(ctx, "存为点击", Ui.OK, v -> saveAsAction()), Ui.lp(0, -2, 1));
        LinearLayout.LayoutParams p1 = Ui.lp(-1, -2, 0);
        p1.topMargin = Ui.dp(ctx, 8);
        box.addView(r1, p1);

        LinearLayout r2 = Ui.row(ctx);
        r2.addView(Ui.btn(ctx, "重新取点", 0xFF7F8C8D, v -> again()), Ui.lp(0, -2, 1));
        r2.addView(new View(ctx), Ui.lp(Ui.dp(ctx, 6), 1, 0));
        r2.addView(Ui.btn(ctx, "退出", Ui.DANGER, v -> close()), Ui.lp(0, -2, 1));
        LinearLayout.LayoutParams p2 = Ui.lp(-1, -2, 0);
        p2.topMargin = Ui.dp(ctx, 6);
        box.addView(r2, p2);
    }

    private String coordStr() {
        return String.format(Locale.CHINA, "X = %d    Y = %d", (int) px, (int) py);
    }

    private void again() {
        px = py = -1;
        vx = vy = -1;
        if (panel != null) { Ui.remove(ctx, panel); panel = null; }
        if (mark != null) {
            if (coordText != null) coordText.setText("点击画面选择坐标");
            mark.invalidate();
        } else if (!active) {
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
        final Repo repo = Repo.get(ctx);
        repo.loadAsync(list -> {
            LinearLayout box = Ui.col(ctx);
            final View[] h = new View[1];

            box.addView(Ui.btn(ctx, "＋ 新建脚本保存", Ui.OK, v -> {
                Script s = new Script();
                s.name = "取点_" + (int) x + "_" + (int) y;
                s.actions.add(Action.tap(x, y, repo.defaultPress(), 300));
                repo.save(s);
                Ui.remove(ctx, h[0]);
                Ui.toast(ctx, "已新建脚本：" + s.name);
            }), Ui.lp(-1, -2, 0));

            int n = 0;
            for (final Script s : list) {
                if (++n > 30) break;
                Button b = Ui.btn(ctx, "追加到：" + s.name, Ui.ACCENT, v -> {
                    s.actions.add(Action.tap(x, y, repo.defaultPress(), 300));
                    repo.save(s);
                    Ui.remove(ctx, h[0]);
                    Ui.toast(ctx, "已追加到 " + s.name);
                });
                LinearLayout.LayoutParams p = Ui.lp(-1, -2, 0);
                p.topMargin = Ui.dp(ctx, 6);
                box.addView(b, p);
            }
            h[0] = Ui.dialog(ctx, "保存坐标 (" + (int) x + "," + (int) y + ")",
                    Ui.scroll(ctx, box), 290);
        });
    }

    public boolean isActive() { return active; }

    public void close() {
        generation++;
        active = false;
        ui.removeCallbacks(autoClose);
        Ui.remove(ctx, root); root = null;
        Ui.remove(ctx, tiny); tiny = null;
        Ui.remove(ctx, panel); panel = null;
        Ui.remove(ctx, liveCancel); liveCancel = null;
        mark = null;
        coordText = null;
        final Bitmap b = shot;
        shot = null;
        if (b != null) ui.postDelayed(() -> recycle(b), 400);
        px = py = -1;
        vx = vy = -1;
    }

    // ================= 十字准星 + 坐标 + 放大镜 =================

    private class MarkView extends View {
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Rect src = new Rect();
        private final Rect dst = new Rect();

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
                vx = e.getX();
                vy = e.getY();
                mapToScreen();
                if (coordText != null) coordText.setText(coordStr());
                invalidate();
                return true;
            }
            return true;
        }

        private void mapToScreen() {
            int w = getWidth(), h = getHeight();
            Bitmap b = shot;
            if (w <= 0 || h <= 0 || b == null || b.isRecycled()) { px = vx; py = vy; return; }
            px = vx * b.getWidth() / (float) w;
            py = vy * b.getHeight() / (float) h;
        }

        @Override protected void onDraw(Canvas canvas) {
            if (vx < 0) return;
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;

            canvas.drawLine(0, vy, w, vy, line);
            canvas.drawLine(vx, 0, vx, h, line);
            canvas.drawCircle(vx, vy, Ui.dp(ctx, 14), line);

            String s = (int) px + " , " + (int) py;
            float tw = txt.measureText(s);
            float bw = tw + Ui.dp(ctx, 16);
            float bx = Math.min(Math.max(vx - bw / 2f, Ui.dp(ctx, 4)), w - bw - Ui.dp(ctx, 4));
            float by = vy > Ui.dp(ctx, 90) ? vy - Ui.dp(ctx, 60) : vy + Ui.dp(ctx, 30);
            canvas.drawRoundRect(bx, by, bx + bw, by + Ui.dp(ctx, 28),
                    Ui.dp(ctx, 8), Ui.dp(ctx, 8), bg);
            canvas.drawText(s, bx + Ui.dp(ctx, 8), by + Ui.dp(ctx, 19), txt);

            drawZoom(canvas, w, h);
        }

        private void drawZoom(Canvas canvas, int w, int h) {
            Bitmap b = shot;
            if (b == null || b.isRecycled()) return;
            int sw = b.getWidth(), sh = b.getHeight();
            if (sw <= 0 || sh <= 0) return;

            float scaleX = sw / (float) w;
            float scaleY = sh / (float) h;
            int rView = Ui.dp(ctx, 40);
            int rx = Math.max(2, Math.round(rView * scaleX));
            int ry = Math.max(2, Math.round(rView * scaleY));
            int cx = Math.round(vx * scaleX);
            int cy = Math.round(vy * scaleY);
            int sx = Math.max(0, Math.min(cx - rx, sw - 2 * rx));
            int sy = Math.max(0, Math.min(cy - ry, sh - 2 * ry));
            int cw = Math.min(2 * rx, sw - sx);
            int ch = Math.min(2 * ry, sh - sy);
            if (cw <= 0 || ch <= 0) return;

            src.set(sx, sy, sx + cw, sy + ch);
            int size = Ui.dp(ctx, 120);
            int zx = vx < w / 2f ? w - size - Ui.dp(ctx, 10) : Ui.dp(ctx, 10);
            int zy = Ui.dp(ctx, 60);
            dst.set(zx, zy, zx + size, zy + size);

            canvas.drawBitmap(b, src, dst, bmpPaint);
            canvas.drawRect(dst, line);
            canvas.drawLine(dst.centerX(), dst.top, dst.centerX(), dst.bottom, line);
            canvas.drawLine(dst.left, dst.centerY(), dst.right, dst.centerY(), line);
        }
    }
}
