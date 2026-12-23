package com.shafayat.javrimulti;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/**
 * v18 big weekly-usage ring for the long-press profile sheet:
 * blue arc = used %, gray arc = remaining, center = used label.
 * Unknown percent draws a plain gray ring and "--%" — never a
 * made-up number.
 */
public class UsageRingView extends View {
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint subPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int percent = -1;
    private final RectF oval = new RectF();

    public UsageRingView(Context ctx) {
        super(ctx);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeCap(Paint.Cap.ROUND);
        textPaint.setFakeBoldText(true);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setColor(Theme.TEXT);
        subPaint.setTextAlign(Paint.Align.CENTER);
        subPaint.setColor(Theme.MUTED);
    }

    public void setPercent(int p) {
        percent = (p >= 0 && p <= 100) ? p : -1;
        setContentDescription(percent >= 0
            ? "Weekly usage " + percent + " percent used"
            : "Weekly usage unknown");
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        textPaint.setColor(Theme.TEXT);
        subPaint.setColor(Theme.MUTED);
        super.onDraw(canvas);
        float w = getWidth(), h = getHeight();
        float cx = w / 2f, cy = h / 2f;
        float r = Math.min(w, h) / 2f;
        float stroke = Math.max(6f, r * 0.16f);
        float rr = r - stroke / 2f - 2f;
        oval.set(cx - rr, cy - rr, cx + rr, cy + rr);

        // Remaining = gray full ring underneath.
        ringPaint.setStrokeWidth(stroke);
        ringPaint.setColor(SakugaUi.on()
            ? Theme.SAKUGA_RAIL : Theme.TRACK);
        canvas.drawCircle(cx, cy, rr, ringPaint);

        // Used = blue arc from the top, clockwise.
        if (percent > 0) {
            ringPaint.setColor(SakugaUi.on()
                ? Theme.SAKUGA_OCEAN : Theme.ACCENT);
            canvas.drawArc(oval, -90f, percent * 3.6f, false, ringPaint);
        }

        // v58: auto-fit centre % inside the ring inner width
        // (measured, so "100%"/"--%" can never touch the arc).
        String label = percent >= 0 ? percent + "%" : "--%";
        float ts = r * 0.52f;
        textPaint.setTextSize(ts);
        float tw = textPaint.measureText(label);
        float inner = (rr - stroke / 2f) * 1.7f;
        if (tw > inner && tw > 0) {
            ts *= inner / tw;
            textPaint.setTextSize(ts);
        }
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        canvas.drawText(label,
            cx, cy - (fm.ascent + fm.descent) / 2f - r * 0.10f, textPaint);
        // Sakuga muted never below 12sp.
        subPaint.setTextSize(SakugaUi.on()
            ? Math.max(12f * getResources().getDisplayMetrics()
                .scaledDensity, r * 0.22f)
            : r * 0.22f);
        canvas.drawText("used", cx, cy + r * 0.34f, subPaint);
    }
}
