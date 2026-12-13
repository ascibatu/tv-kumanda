package com.batu.tvkumanda;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import com.batu.tvkumanda.core.TvRemote;

/** Yuvarlak yön tuşu: dört yön + ortada OK. Yönler basılı tutulunca tekrar eder. */
final class DPadView extends View {
    interface OnKey {
        void onKey(int keyCode);
    }

    private static final int NONE = -1;

    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pressed = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint center = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint centerPressed = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arrow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint divider = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint okText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();
    private final Path tri = new Path();
    private final OnKey listener;
    private final float maxSize;
    private int pressedKey = NONE;

    private final Runnable repeat = new Runnable() {
        @Override public void run() {
            if (pressedKey != NONE && pressedKey != TvRemote.KEY_OK) {
                listener.onKey(pressedKey);
                postDelayed(this, 120);
            }
        }
    };

    DPadView(Context ctx, int ringColor, int pressedColor, int centerColor, int textColor, OnKey listener) {
        super(ctx);
        this.listener = listener;
        float d = ctx.getResources().getDisplayMetrics().density;
        maxSize = 270 * d;
        ring.setColor(ringColor);
        pressed.setColor(pressedColor);
        center.setColor(centerColor);
        centerPressed.setColor(lighten(centerColor));
        arrow.setColor(textColor);
        divider.setColor(0x22FFFFFF);
        divider.setStrokeWidth(1.5f * d);
        okText.setColor(0xFFFFFFFF);
        okText.setTextAlign(Paint.Align.CENTER);
        okText.setFakeBoldText(true);
        setClickable(true);
        setContentDescription("Yön tuşları ve OK");
    }

    @Override
    protected void onMeasure(int w, int h) {
        int size = (int) Math.min(MeasureSpec.getSize(w), maxSize);
        setMeasuredDimension(MeasureSpec.getSize(w), size);
    }

    private float cx() { return getWidth() / 2f; }
    private float cy() { return getHeight() / 2f; }
    private float radius() { return Math.min(getWidth(), getHeight()) / 2f - 2; }
    private float innerRadius() { return radius() * 0.36f; }

    @Override
    protected void onDraw(Canvas c) {
        float cx = cx(), cy = cy(), r = radius(), ri = innerRadius();
        c.drawCircle(cx, cy, r, ring);
        oval.set(cx - r, cy - r, cx + r, cy + r);
        if (pressedKey != NONE && pressedKey != TvRemote.KEY_OK) {
            float start;
            if (pressedKey == TvRemote.KEY_RIGHT) start = -45;
            else if (pressedKey == TvRemote.KEY_DOWN) start = 45;
            else if (pressedKey == TvRemote.KEY_LEFT) start = 135;
            else start = 225;
            c.drawArc(oval, start, 90, true, pressed);
        }
        // çapraz ayırıcılar
        float k = (float) Math.cos(Math.PI / 4);
        c.drawLine(cx + ri * k, cy + ri * k, cx + r * k, cy + r * k, divider);
        c.drawLine(cx - ri * k, cy + ri * k, cx - r * k, cy + r * k, divider);
        c.drawLine(cx + ri * k, cy - ri * k, cx + r * k, cy - r * k, divider);
        c.drawLine(cx - ri * k, cy - ri * k, cx - r * k, cy - r * k, divider);
        // oklar
        float a = r * 0.09f, mid = (r + ri) / 2f;
        drawArrow(c, cx, cy - mid, 0, -1, a);
        drawArrow(c, cx, cy + mid, 0, 1, a);
        drawArrow(c, cx - mid, cy, -1, 0, a);
        drawArrow(c, cx + mid, cy, 1, 0, a);
        // OK
        c.drawCircle(cx, cy, ri, pressedKey == TvRemote.KEY_OK ? centerPressed : center);
        okText.setTextSize(ri * 0.5f);
        c.drawText("OK", cx, cy - (okText.descent() + okText.ascent()) / 2f, okText);
    }

    private void drawArrow(Canvas c, float x, float y, int dx, int dy, float a) {
        tri.reset();
        tri.moveTo(x + dx * a, y + dy * a);
        tri.lineTo(x - dx * a + dy * a * 1.1f, y - dy * a + dx * a * 1.1f);
        tri.lineTo(x - dx * a - dy * a * 1.1f, y - dy * a - dx * a * 1.1f);
        tri.close();
        c.drawPath(tri, arrow);
    }

    private int keyAt(float x, float y) {
        float dx = x - cx(), dy = y - cy();
        double dist = Math.hypot(dx, dy);
        if (dist <= innerRadius()) return TvRemote.KEY_OK;
        if (dist > radius()) return NONE;
        if (Math.abs(dx) > Math.abs(dy)) return dx > 0 ? TvRemote.KEY_RIGHT : TvRemote.KEY_LEFT;
        return dy > 0 ? TvRemote.KEY_DOWN : TvRemote.KEY_UP;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                int k = keyAt(e.getX(), e.getY());
                if (k == NONE) return false;
                getParent().requestDisallowInterceptTouchEvent(true); // kaydırma tuşu çalmasın
                pressedKey = k;
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                listener.onKey(k);
                if (k != TvRemote.KEY_OK) postDelayed(repeat, 420);
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP:
                performClick();
                release();
                return true;
            case MotionEvent.ACTION_CANCEL:
                release();
                return true;
            default:
                return true;
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    private void release() {
        removeCallbacks(repeat);
        pressedKey = NONE;
        invalidate();
    }

    private static int lighten(int c) {
        int r = Math.min(255, ((c >> 16) & 0xFF) + 35);
        int g = Math.min(255, ((c >> 8) & 0xFF) + 35);
        int b = Math.min(255, (c & 0xFF) + 35);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }
}
