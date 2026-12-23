package com.shafayat.javrimulti;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** v54 Sakuga · Ocean Soda native shapes + motion. No libraries,
 *  no downloads: grid paper, manga panel cards (2.5dp ink border,
 *  hard 5/5/0 shadow, halftone corner), skewed chips/badges,
 *  coral starburst, and the primary-button Sakuga motion
 *  (squash -> spring overshoot -> star/dot burst + speed lines
 *  on a decor overlay -> manga SFX pop -> haptic tick).
 *  Everything here is gated by Theme.SAKUGA_ON at call sites;
 *  Dark/Nord never touch it. */
public final class SakugaUi {
    private SakugaUi() { }

    public static boolean on() { return Theme.SAKUGA_ON; }

    static float dp(Context ctx, float v) {
        return v * ctx.getResources().getDisplayMetrics().density;
    }
    static int dpi(Context ctx, float v) {
        return Math.round(dp(ctx, v));
    }

    // ---------- type (system fonts only) ----------
    /** Heavy condensed approximation: sans-serif-condensed bold
     *  where the device has it, else bold sans. Letter-spacing
     *  is set by callers (0.02em titles). */
    public static Typeface heavyCondensed() {
        try {
            Typeface t = Typeface.create("sans-serif-condensed",
                Typeface.BOLD);
            if (t != null) return t;
        } catch (Throwable ignored) { }
        return Typeface.DEFAULT_BOLD;
    }
    public static Typeface mono() { return Typeface.MONOSPACE; }
    public static Typeface monoBold() {
        return Typeface.create(Typeface.MONOSPACE, Typeface.BOLD);
    }

    /** Muted text never below 12sp in Sakuga. */
    public static float mutedSize(float sp) {
        return on() ? Math.max(12f, sp) : sp;
    }

    // ---------- grid paper ----------
    /** Soda paper with faint ink grid lines every 28dp at 5%. */
    public static final class GridDrawable extends Drawable {
        private final Context ctx;
        private final Paint bg = new Paint();
        private final Paint line = new Paint();
        public GridDrawable(Context ctx) {
            this.ctx = ctx;
            bg.setColor(Theme.SAKUGA_PAPER);
            line.setColor(Theme.SAKUGA_INK);
            line.setAlpha(13); // ~5%
            line.setStrokeWidth(Math.max(1f, dp(ctx, 1f)));
        }
        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            c.drawRect(b, bg);
            float step = dp(ctx, 28f);
            for (float x = b.left + step; x < b.right; x += step)
                c.drawLine(x, b.top, x, b.bottom, line);
            for (float y = b.top + step; y < b.bottom; y += step)
                c.drawLine(b.left, y, b.right, y, line);
        }
        @Override public void setAlpha(int a) { bg.setAlpha(a); }
        @Override public void setColorFilter(
                android.graphics.ColorFilter f) { bg.setColorFilter(f); }
        @Override public int getOpacity() {
            return android.graphics.PixelFormat.OPAQUE;
        }
    }

    // ---------- manga panel ----------
    /** Card fill + 2.5dp ink border + hard offset shadow
     *  (5dp, pressed 2dp) + optional halftone dots top-right
     *  (ocean at 30%). Shadow is drawn inside the bounds, so
     *  callers leave 5dp right/bottom margin (or padding). */
    public static final class PanelDrawable extends Drawable {
        private final Context ctx;
        private int fill;
        private final float radiusDp;
        private float shadowDp = 5f;
        private boolean halftone;
        private int borderColor = Theme.SAKUGA_INK;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        public PanelDrawable(Context ctx, int fill, float radiusDp,
                             boolean halftone) {
            this.ctx = ctx;
            this.fill = fill;
            this.radiusDp = radiusDp;
            this.halftone = halftone;
        }
        public void setShadowDp(float s) {
            shadowDp = s; invalidateSelf();
        }
        public void setFill(int f) { fill = f; invalidateSelf(); }
        public void setBorderColor(int c) {
            borderColor = c; invalidateSelf();
        }
        public void setHalftone(boolean h) {
            halftone = h; invalidateSelf();
        }
        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            float sh = dp(ctx, shadowDp);
            float r = dp(ctx, radiusDp);
            RectF card = new RectF(b.left, b.top,
                b.right - sh, b.bottom - sh);
            if (sh > 0) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(Theme.SAKUGA_INK);
                c.drawRoundRect(new RectF(card.left + sh,
                    card.top + sh, card.right + sh, card.bottom + sh),
                    r, r, p);
            }
            p.setStyle(Paint.Style.FILL);
            p.setColor(fill);
            c.drawRoundRect(card, r, r, p);
            if (halftone) {
                c.save();
                Path clip = new Path();
                clip.addRoundRect(card, r, r, Path.Direction.CW);
                c.clipPath(clip);
                p.setColor(Theme.SAKUGA_OCEAN);
                p.setAlpha(77); // 30%
                float step = dp(ctx, 9f);
                float dot = dp(ctx, 1.8f);
                float x0 = card.right - dp(ctx, 64f);
                float y1 = card.top + dp(ctx, 40f);
                for (float y = card.top + step / 2; y < y1; y += step) {
                    for (float x = x0; x < card.right; x += step) {
                        // Fade density toward the left edge.
                        float fade = (x - x0) / Math.max(1f, dp(ctx, 64f));
                        p.setAlpha((int) (77 * Math.max(0f, fade)));
                        c.drawCircle(x, y, dot, p);
                    }
                }
                p.setAlpha(255);
                c.restore();
            }
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(ctx, 2.5f));
            p.setColor(borderColor);
            float inset = dp(ctx, 1.25f);
            c.drawRoundRect(new RectF(card.left + inset,
                card.top + inset, card.right - inset,
                card.bottom - inset), r, r, p);
            p.setStyle(Paint.Style.FILL);
        }
        @Override public void setAlpha(int a) { p.setAlpha(a); }
        @Override public void setColorFilter(
                android.graphics.ColorFilter f) { p.setColorFilter(f); }
        @Override public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
    }

    public static PanelDrawable panel(Context ctx, int fill) {
        return new PanelDrawable(ctx, fill, 8f, false);
    }
    public static PanelDrawable panelCard(Context ctx) {
        return new PanelDrawable(ctx, Theme.SAKUGA_CARD, 8f, true);
    }
    public static PanelDrawable buttonPanel(Context ctx, int fill) {
        return new PanelDrawable(ctx, fill, 10f, false);
    }
    public static PanelDrawable chipPanel(Context ctx, int fill) {
        return new PanelDrawable(ctx, fill, 6f, false);
    }
    /** White square icon button (rail add/settings/download,
     *  header search): ink border + hard shadow, radius 8. */
    public static PanelDrawable squareButton(Context ctx) {
        return new PanelDrawable(ctx, Theme.SAKUGA_CARD, 8f, false);
    }

    /** Rail: soda fill + 2.5dp ink right border. */
    public static final class RailDrawable extends Drawable {
        private final Context ctx;
        private final Paint p = new Paint();
        public RailDrawable(Context ctx) { this.ctx = ctx; }
        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            p.setColor(Theme.SAKUGA_RAIL);
            c.drawRect(b, p);
            p.setColor(Theme.SAKUGA_INK);
            float w = dp(ctx, 2.5f);
            c.drawRect(b.right - w, b.top, b.right, b.bottom, p);
        }
        @Override public void setAlpha(int a) { p.setAlpha(a); }
        @Override public void setColorFilter(
                android.graphics.ColorFilter f) { p.setColorFilter(f); }
        @Override public int getOpacity() {
            return android.graphics.PixelFormat.OPAQUE;
        }
    }

    // ---------- skewed chip / badge ----------
    /** Parallelogram chip (skewX -10deg shape, text upright =
     *  counter-skewed) with ink border + optional hard shadow. */
    public static class SkewChip extends TextView {
        private int fill;
        private boolean shadow;
        private float shadowDp = 5f;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        public SkewChip(Context ctx, int fill, boolean shadow) {
            super(ctx);
            this.fill = fill;
            this.shadow = shadow;
            setGravity(Gravity.CENTER);
            // v58: chips/badges/tabs are one line, always. A
            // wrapped badge ("49" / "%") was the v57 rail bug.
            setSingleLine(true);
            setMaxLines(1);
            setEllipsize(null);
        }
        public void setFill(int f) { fill = f; invalidate(); }
        public void setShadowDp(float s) { shadowDp = s; invalidate(); }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            float sh = shadow ? dp(getContext(), shadowDp) : 0f;
            float skew = (float) Math.tan(Math.toRadians(10.0))
                * (h - sh);
            Path path = new Path();
            // -10deg: top edge shifted right relative to bottom.
            path.moveTo(skew, 0);
            path.lineTo(w - sh, 0);
            path.lineTo(w - sh - skew, h - sh);
            path.lineTo(0, h - sh);
            path.close();
            if (sh > 0) {
                c.save();
                c.translate(sh, sh);
                p.setStyle(Paint.Style.FILL);
                p.setColor(Theme.SAKUGA_INK);
                c.drawPath(path, p);
                c.restore();
            }
            p.setStyle(Paint.Style.FILL);
            p.setColor(fill);
            c.drawPath(path, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(getContext(), 2.5f));
            p.setColor(Theme.SAKUGA_INK);
            c.drawPath(path, p);
            p.setStyle(Paint.Style.FILL);
            // Text stays upright (counter-skewed); nudge up by
            // half the shadow so it centers on the chip face.
            c.save();
            c.translate(-sh / 2f, -sh / 2f);
            super.onDraw(c);
            c.restore();
        }
    }

    /** Coral skewed usage badge (ink mono text: white on coral
     *  fails contrast) or ocean badge (white mono text on the
     *  darkened ocean fill). */
    public static SkewChip badge(Context ctx, String text,
                                 boolean coral) {
        SkewChip b = new SkewChip(ctx,
            coral ? Theme.SAKUGA_CORAL : Theme.SAKUGA_OCEAN_TEXT_BG,
            false);
        b.setText(text);
        b.setTextColor(coral ? Theme.SAKUGA_INK : 0xFFFFFFFF);
        b.setTypeface(monoBold());
        b.setTextSize(12);
        // v58: 20dp of horizontal padding + mono text overflowed
        // the 48dp rail avatar and wrapped. 7dp a side + the
        // skew run still clears the slanted border.
        b.setPadding(dpi(ctx, 7), dpi(ctx, 2), dpi(ctx, 7),
            dpi(ctx, 2));
        b.setMinWidth(dpi(ctx, 40));
        b.setMinHeight(dpi(ctx, 24));
        return b;
    }

    // ---------- coral starburst unread ----------
    public static class Starburst extends TextView {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        public Starburst(Context ctx) {
            super(ctx);
            setGravity(Gravity.CENTER);
            setTextColor(Theme.SAKUGA_INK);
            setTypeface(monoBold());
            setTextSize(12);
        }
        @Override protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float outer = Math.min(cx, cy);
            float inner = outer * 0.72f;
            Path path = new Path();
            int spikes = 12;
            for (int i = 0; i < spikes * 2; i++) {
                double a = Math.PI * i / spikes - Math.PI / 2;
                float r = (i % 2 == 0) ? outer : inner;
                float x = cx + (float) (r * Math.cos(a));
                float y = cy + (float) (r * Math.sin(a));
                if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
            }
            path.close();
            p.setStyle(Paint.Style.FILL);
            p.setColor(Theme.SAKUGA_CORAL);
            c.drawPath(path, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(getContext(), 2f));
            p.setColor(Theme.SAKUGA_INK);
            c.drawPath(path, p);
            p.setStyle(Paint.Style.FILL);
            super.onDraw(c);
        }
    }

    // ---------- Sakuga primary motion ----------
    private static final int[] BURST_COLORS = {
        Theme.SAKUGA_OCEAN, Theme.SAKUGA_CORAL, Theme.SAKUGA_INK,
        0xFF7DD3FC // sky
    };

    private static final class BurstView extends View {
        private final float ox, oy;
        private final List<float[]> parts = new ArrayList<>();
        private final List<Integer> colors = new ArrayList<>();
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float t = 0f; // 0..1
        BurstView(Context ctx, float ox, float oy) {
            super(ctx);
            this.ox = ox; this.oy = oy;
            Random rnd = new Random();
            int n = 8 + rnd.nextInt(5); // 8-12 stars/dots
            for (int i = 0; i < n; i++) {
                double a = rnd.nextDouble() * Math.PI * 2;
                float dist = dp(ctx, 40 + rnd.nextInt(41)); // 40-80dp
                parts.add(new float[]{
                    (float) (Math.cos(a) * dist),
                    (float) (Math.sin(a) * dist),
                    rnd.nextBoolean() ? 1f : 0f, // star or dot
                    dp(ctx, 4 + rnd.nextInt(5))});
                colors.add(BURST_COLORS[i % BURST_COLORS.length]);
            }
            setClickable(false);
            setFocusable(false);
        }
        void setT(float t) { this.t = t; invalidate(); }
        @Override protected void onDraw(Canvas c) {
            float ease = 1f - (1f - t) * (1f - t);
            int alpha = (int) (255 * (1f - t));
            // 6 speed lines radiating out.
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(getContext(), 2.5f));
            p.setStrokeCap(Paint.Cap.ROUND);
            for (int i = 0; i < 6; i++) {
                double a = Math.PI * i / 3 + 0.4;
                float r0 = dp(getContext(), 18) + ease * dp(getContext(), 26);
                float r1 = r0 + dp(getContext(), 16);
                p.setColor(i % 2 == 0
                    ? Theme.SAKUGA_OCEAN : Theme.SAKUGA_CORAL);
                p.setAlpha(alpha);
                c.drawLine(ox + (float) (r0 * Math.cos(a)),
                    oy + (float) (r0 * Math.sin(a)),
                    ox + (float) (r1 * Math.cos(a)),
                    oy + (float) (r1 * Math.sin(a)), p);
            }
            p.setStyle(Paint.Style.FILL);
            for (int i = 0; i < parts.size(); i++) {
                float[] pt = parts.get(i);
                float x = ox + pt[0] * ease;
                float y = oy + pt[1] * ease;
                float r = pt[3] * (1f - t * 0.4f);
                p.setColor(colors.get(i));
                p.setAlpha(alpha);
                if (pt[2] > 0.5f) {
                    Path star = new Path();
                    for (int k = 0; k < 8; k++) {
                        double a = Math.PI * k / 4 + t * 2.2;
                        float rr = (k % 2 == 0) ? r : r * 0.45f;
                        float sx = x + (float) (rr * Math.cos(a));
                        float sy = y + (float) (rr * Math.sin(a));
                        if (k == 0) star.moveTo(sx, sy);
                        else star.lineTo(sx, sy);
                    }
                    star.close();
                    c.drawPath(star, p);
                } else {
                    c.drawCircle(x, y, r * 0.6f, p);
                }
            }
            p.setAlpha(255);
        }
    }

    /** Manga SFX lettering: heavy, white outline, coral offset,
     *  ink fill (coral fill on paper fails contrast). */
    public static class SfxView extends TextView {
        private final Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
        public SfxView(Context ctx, String text) {
            super(ctx);
            setText(text);
            setTypeface(heavyCondensed());
            setTextSize(26);
            setTextColor(Theme.SAKUGA_INK);
            setPadding(dpi(ctx, 10), dpi(ctx, 4), dpi(ctx, 10),
                dpi(ctx, 4));
            outline.setTypeface(heavyCondensed());
            outline.setTextSize(dp(ctx, 26f)
                * ctx.getResources().getDisplayMetrics().scaledDensity
                / ctx.getResources().getDisplayMetrics().density);
        }
        @Override protected void onDraw(Canvas c) {
            // Coral offset copy, then white outline, then ink fill
            // (super draws the fill text at the same position).
            String text = getText() == null ? "" : getText().toString();
            Paint tp = getPaint();
            float x = getPaddingLeft();
            float y = getPaddingTop() - tp.ascent();
            outline.setTextSize(tp.getTextSize());
            outline.setStyle(Paint.Style.STROKE);
            outline.setStrokeWidth(dp(getContext(), 7f));
            outline.setStrokeJoin(Paint.Join.ROUND);
            // Coral offset drop peeking from behind the outline.
            outline.setStyle(Paint.Style.FILL);
            outline.setColor(Theme.SAKUGA_CORAL);
            c.drawText(text, x + dp(getContext(), 3f),
                y + dp(getContext(), 3f), outline);
            outline.setStyle(Paint.Style.STROKE);
            outline.setColor(0xFFFFFFFF);
            c.drawText(text, x, y, outline);
            super.onDraw(c);
        }
    }

    /** Attach Sakuga primary motion to a view (Save / FAB / Send
     *  / selected tab only). Observes touches without consuming
     *  them, so click/long-click keep working. Reduced motion
     *  (system animator scale 0 OR in-app Reduce effects) =
     *  press translate only. No-op outside Sakuga. */
    public static void attachPrimary(final View v, final String sfx) {
        if (v == null || !on()) return;
        final float baseTx = v.getTranslationX();
        final float baseTy = v.getTranslationY();
        final float baseRot = v.getRotation();
        v.setOnTouchListener((view, ev) -> {
            try {
                String motion = V54.sakugaMotion(true,
                    Theme.reducedMotion(view.getContext()),
                    Phase6.reduceEffects(view.getContext()));
                float press = dp(view.getContext(), 3f);
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        setShadow(view, 2f);
                        if (V54.MOTION_FULL.equals(motion)) {
                            view.animate().cancel();
                            view.animate().scaleX(1.08f).scaleY(0.88f)
                                .translationX(baseTx + press)
                                .translationY(baseTy + press)
                                .setDuration(90).start();
                        } else {
                            view.setTranslationX(baseTx + press);
                            view.setTranslationY(baseTy + press);
                        }
                        break;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL: {
                        boolean up = ev.getActionMasked()
                            == MotionEvent.ACTION_UP;
                        setShadow(view, 5f);
                        if (V54.MOTION_FULL.equals(motion)) {
                            // Spring overshoot 1.06 -> 0.98 -> 1.0.
                            view.animate().cancel();
                            view.animate().scaleX(1.06f).scaleY(1.06f)
                                .translationX(baseTx)
                                .translationY(baseTy)
                                .setDuration(140)
                                .withEndAction(() -> view.animate()
                                    .scaleX(0.98f).scaleY(0.98f)
                                    .setDuration(120)
                                    .withEndAction(() -> view.animate()
                                        .scaleX(1f).scaleY(1f)
                                        .rotation(baseRot)
                                        .setDuration(120).start())
                                    .start())
                                .start();
                            if (up) {
                                view.performHapticFeedback(
                                    HapticFeedbackConstants
                                        .KEYBOARD_TAP);
                                burst(view, sfx);
                            }
                        } else {
                            view.setTranslationX(baseTx);
                            view.setTranslationY(baseTy);
                            view.setScaleX(1f);
                            view.setScaleY(1f);
                        }
                        break;
                    }
                    default:
                        break;
                }
            } catch (Throwable ignored) { }
            return false; // never consume: clicks still fire
        });
    }

    private static void setShadow(View v, float shadowDp) {
        Drawable bg = v.getBackground();
        if (bg instanceof PanelDrawable)
            ((PanelDrawable) bg).setShadowDp(shadowDp);
        if (v instanceof SkewChip)
            ((SkewChip) v).setShadowDp(shadowDp);
    }

    /** Burst + SFX on the decor overlay so panels never clip it. */
    private static void burst(View anchor, String sfx) {
        try {
            Context ctx = anchor.getContext();
            if (!(ctx instanceof Activity)) return;
            Activity act = (Activity) ctx;
            View decor = act.getWindow() != null
                ? act.getWindow().getDecorView() : null;
            if (!(decor instanceof ViewGroup)) return;
            ViewGroup root = (ViewGroup) decor;
            int[] loc = new int[2];
            anchor.getLocationInWindow(loc);
            int[] rootLoc = new int[2];
            root.getLocationInWindow(rootLoc);
            float cx = loc[0] - rootLoc[0] + anchor.getWidth() / 2f;
            float cy = loc[1] - rootLoc[1] + anchor.getHeight() / 2f;

            BurstView burst = new BurstView(ctx, cx, cy);
            root.addView(burst, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
            android.animation.ValueAnimator anim =
                android.animation.ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(650);
            anim.addUpdateListener(a ->
                burst.setT((Float) a.getAnimatedValue()));
            anim.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(
                        android.animation.Animator animation) {
                    root.removeView(burst);
                }
            });
            anim.start();

            if (sfx != null && !sfx.isEmpty()) {
                SfxView sfxView = new SfxView(ctx, sfx);
                sfxView.setRotation(-6f);
                FrameLayout.LayoutParams lp =
                    new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                // Top-right of the button, clamped on screen.
                int sx = (int) Math.min(
                    Math.max(0, cx + anchor.getWidth() / 4f),
                    Math.max(0, root.getWidth() - dp(ctx, 110f)));
                int sy = (int) Math.max(0,
                    cy - anchor.getHeight() / 2f - dp(ctx, 34f));
                lp.leftMargin = sx;
                lp.topMargin = sy;
                root.addView(sfxView, lp);
                sfxView.setAlpha(0f);
                sfxView.setScaleX(0.6f);
                sfxView.setScaleY(0.6f);
                sfxView.animate().alpha(1f).scaleX(1.08f).scaleY(1.08f)
                    .setDuration(160)
                    .withEndAction(() -> sfxView.animate()
                        .alpha(0f).scaleX(1f).scaleY(1f)
                        .setDuration(490)
                        .withEndAction(() -> root.removeView(sfxView))
                        .start())
                    .start();
            }
        } catch (Throwable ignored) { }
    }

    /** Secondary controls: press translate only (no burst/SFX),
     *  Sakuga only. Keeps the app from becoming a toy. */
    public static void attachPressOnly(final View v) {
        if (v == null || !on()) return;
        final float baseTx = v.getTranslationX();
        final float baseTy = v.getTranslationY();
        v.setOnTouchListener((view, ev) -> {
            try {
                float press = dp(view.getContext(), 3f);
                if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    setShadow(view, 2f);
                    view.setTranslationX(baseTx + press);
                    view.setTranslationY(baseTy + press);
                } else if (ev.getActionMasked()
                        == MotionEvent.ACTION_UP
                        || ev.getActionMasked()
                        == MotionEvent.ACTION_CANCEL) {
                    setShadow(view, 5f);
                    view.setTranslationX(baseTx);
                    view.setTranslationY(baseTy);
                }
            } catch (Throwable ignored) { }
            return false;
        });
    }

    /** Toggle overshoot flip (Sakuga): knob track scale pop.
     *  Reduced motion = nothing. */
    public static void attachTogglePop(final View v) {
        if (v == null || !on()) return;
        v.setOnTouchListener((view, ev) -> {
            try {
                if (ev.getActionMasked() == MotionEvent.ACTION_UP
                        && V54.MOTION_FULL.equals(V54.sakugaMotion(true,
                            Theme.reducedMotion(view.getContext()),
                            Phase6.reduceEffects(view.getContext())))) {
                    view.animate().cancel();
                    view.animate().scaleX(1.12f).setDuration(110)
                        .withEndAction(() -> view.animate()
                            .scaleX(0.96f).setDuration(110)
                            .withEndAction(() -> view.animate()
                                .scaleX(1f).setDuration(120).start())
                            .start())
                        .start();
                }
            } catch (Throwable ignored) { }
            return false;
        });
    }

    /** Section header: coral slash + heavy condensed uppercase
     *  + small katakana accent decoration (English always). */
    public static TextView sectionHeader(Context ctx, String text,
                                         String katakana) {
        TextView t = new TextView(ctx);
        String label = "/ " + text.toUpperCase(java.util.Locale.US);
        if (katakana != null && !katakana.isEmpty())
            label += "  " + katakana;
        t.setText(label);
        t.setTextColor(Theme.SAKUGA_INK);
        t.setTextSize(15);
        t.setTypeface(heavyCondensed());
        t.setLetterSpacing(0.02f);
        t.setPadding(dpi(ctx, 16), dpi(ctx, 20), dpi(ctx, 16),
            dpi(ctx, 6));
        // Coral slash via a left compound-ish span is overkill;
        // the slash character + coral underline bar below in
        // callers' layout is not needed: color the slash coral
        // with a span.
        try {
            android.text.SpannableString ss =
                new android.text.SpannableString(label);
            ss.setSpan(new android.text.style.ForegroundColorSpan(
                Theme.SAKUGA_CORAL), 0, 1,
                android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (katakana != null && !katakana.isEmpty()) {
                int start = label.length() - katakana.length();
                ss.setSpan(new android.text.style.ForegroundColorSpan(
                    Theme.SAKUGA_MUTED), start, label.length(),
                    android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                ss.setSpan(new android.text.style.RelativeSizeSpan(0.7f),
                    start, label.length(),
                    android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            t.setText(ss);
        } catch (Throwable ignored) { }
        return t;
    }

    public static String katakanaFor(String section) {
        if (section == null) return "";
        String s = section.toLowerCase(java.util.Locale.US);
        if (s.contains("you") || s.contains("update")) return "キミ";
        if (s.contains("app")) return "アプリ";
        if (s.contains("polish") || s.contains("security"))
            return "設定";
        if (s.contains("data")) return "データ";
        if (s.contains("developer")) return "開発";
        if (s.contains("team")) return "チーム";
        return "";
    }
}
