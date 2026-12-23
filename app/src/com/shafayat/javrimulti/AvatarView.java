package com.shafayat.javrimulti;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.BitmapFactory;
import android.graphics.Outline;
import android.graphics.Rect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.media.MediaPlayer;
import android.view.TextureView;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import android.view.Gravity;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;

import java.io.File;
import java.util.Locale;

/**
 * Agent avatar (v9): static pic (circle-cropped) or initial letter under a
 * subtle rotating gradient ring + status dot — no bobbing (removed in v9,
 * it looked bad in chat rows). When an animated avatar file fetched from
 * the Muse page exists (slotN_anim.mp4/.webm/.gif/.webp) and no gallery
 * pic overrides it, the real Muse avatar movement plays looped + muted
 * inside the circle. Playback only while visible; static pic is the
 * poster/fallback and always works on its own.
 */
public class AvatarView extends FrameLayout {
    private final DrawingView drawing;
    private TextureView textureView;
    private ImageView animImage;
    private MediaPlayer player;
    private boolean playerPrepared = false;
    private android.view.Surface playerSurface = null;
    private AnimatedImageDrawable animDrawable;
    private File animFile;
    private boolean surfaceReady = false;
    private boolean wantPlay = false;
    // v47: repeated rows are static; only rail/primary avatars
    // animate. Global MediaPlayer cap + render counters for the
    // self-test (players <= 4, attached views counted).
    private boolean animatedEnabled = false;
    private boolean playerSlotHeld = false;
    private static final java.util.concurrent.atomic.AtomicInteger
        ATTACHED = new java.util.concurrent.atomic.AtomicInteger();
    private static final java.util.concurrent.atomic.AtomicInteger
        PLAYERS = new java.util.concurrent.atomic.AtomicInteger();
    private static final java.util.concurrent.atomic.AtomicInteger
        PEAK_PLAYERS = new java.util.concurrent.atomic.AtomicInteger();
    public static int attachedCount() { return ATTACHED.get(); }
    public static int playerCount() { return PLAYERS.get(); }
    public static int peakPlayers() { return PEAK_PLAYERS.get(); }
    public void setAnimatedEnabled(boolean on) {
        animatedEnabled = on;
        drawing.setAnimatedEnabled(on);
        if (!on) stopPlayback();
        else updatePlayback();
    }
    public boolean animatedEnabled() { return animatedEnabled; }

    public AvatarView(Context ctx) {
        super(ctx);
        drawing = new DrawingView(ctx);
        addView(drawing, new LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        setClipChildren(false);
    }

    public void setAgent(Bitmap pic, String name, int slot, int accentColor,
                         boolean recentlyActive) {
        drawing.setAgent(pic, name, slot, accentColor, recentlyActive);
        setContentDescription(name);
        // Animated file is discovered by convention so every call site
        // (rail, rows, chips, top bar, editor) gets movement for free.
        if (!animatedEnabled) {
            // Static row: poster pic/initial only, no file checks,
            // no decode, no player, no animators.
            setAnimatedFile(null);
            drawing.setFrames(null);
            return;
        }
        try {
            SlotStore store = new SlotStore(getContext());
            File anim = store.animatedAvatarFile(slot);
            setAnimatedFile(anim);
            drawing.setFrames(anim == null
                ? loadFrameStrip(store.animatedFramesFile(slot)) : null);
        } catch (Throwable ignored) {
            setAnimatedFile(null);
            drawing.setFrames(null);
        }
    }

    /** v18 rail usage ring (Dark/Nord): blue arc = used %,
     *  gray = remaining. Sakuga has no ring. v58: the % badge
     *  is NO LONGER a child of this 48dp view (its width was
     *  capped at 48dp, so Sakuga "49%" wrapped to two lines
     *  over the face and the Dark pill clipped at the cell
     *  edge). Callers place usageBadge() BELOW the avatar as a
     *  sibling in a taller cell; see V58 for the layout math. */
    public void setUsage(int percent, boolean show) {
        drawing.setUsage(percent, show && !SakugaUi.on());
    }

    /** v58 usage badge: single line, content-sized with a min
     *  width, placed below the avatar by the caller. Unknown
     *  shows "--%" honestly; stale (>60m) is muted/white so a
     *  fresh number never looks the same as an old one. */
    public static TextView usageBadge(Context ctx, int percent,
                                      boolean stale) {
        float d = ctx.getResources().getDisplayMetrics().density;
        float fs = ctx.getResources().getConfiguration().fontScale;
        TextView badge;
        if (SakugaUi.on()) {
            badge = SakugaUi.badge(ctx, V58.badgeLabel(percent),
                !stale);
            if (stale && badge instanceof SakugaUi.SkewChip)
                ((SakugaUi.SkewChip) badge).setFill(Theme.SAKUGA_CARD);
        } else {
            badge = new TextView(ctx);
            badge.setText(V58.badgeLabel(percent));
            badge.setTypeface(Typeface.DEFAULT_BOLD);
            badge.setTextColor(stale ? Theme.MUTED : Theme.TEXT);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(8 * d);
            bg.setColor(Theme.SURFACE);
            bg.setStroke(Math.max(1, (int) d),
                stale ? Theme.TRACK : Theme.ACCENT);
            badge.setBackground(bg);
        }
        badge.setTextSize(V58.BADGE_TEXT_SP);
        badge.setGravity(Gravity.CENTER);
        badge.setSingleLine(true);
        badge.setMaxLines(1);
        badge.setEllipsize(null);
        badge.setPadding((int) (V58.BADGE_PAD_X_DP * d), (int) d,
            (int) (V58.BADGE_PAD_X_DP * d), (int) d);
        badge.setMinWidth((int) (V58.BADGE_MIN_W_DP * d));
        badge.setMinHeight((int) (V58.badgeHeightDp(fs) * d));
        badge.setContentDescription(percent >= 0 && percent <= 100
            ? "Weekly usage " + percent + " percent used"
                + (stale ? ", may be out of date" : "")
            : "Weekly usage not checked yet");
        return badge;
    }

    public void setAnimatedFile(File f) {
        if (f == null && animFile == null) return;
        if (f != null && animFile != null
                && f.getAbsolutePath().equals(animFile.getAbsolutePath())
                && f.lastModified() == animFile.lastModified()) {
            if (textureView != null
                    && textureView.getVisibility() != VISIBLE) {
                textureView.setVisibility(VISIBLE);
            }
            updatePlayback();
            return;
        }
        stopPlayback();
        surfaceReady = false;
        animFile = f;
        if (textureView != null) { removeView(textureView); textureView = null; }
        if (animImage != null) { removeView(animImage); animImage = null; }
        animDrawable = null;
        if (animFile == null) return;
        String path = animFile.getAbsolutePath().toLowerCase(Locale.ROOT);
        try {
            if (path.endsWith(".gif") || path.endsWith(".webp")) {
                ImageDecoder.Source src = ImageDecoder.createSource(animFile);
                Drawable d = ImageDecoder.decodeDrawable(src);
                if (d instanceof AnimatedImageDrawable) {
                    animDrawable = (AnimatedImageDrawable) d;
                    animDrawable.setRepeatCount(AnimatedImageDrawable.REPEAT_INFINITE);
                    animImage = new ImageView(getContext());
                    animImage.setImageDrawable(animDrawable);
                    animImage.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    addView(animImage, insetParams());
                    clipCircle(animImage);
                }
            } else {
                textureView = new TextureView(getContext());
                textureView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
                    @Override public void onSurfaceTextureAvailable(
                            SurfaceTexture surface, int w, int h) {
                        surfaceReady = true;
                        updatePlayback();
                    }
                    @Override public void onSurfaceTextureSizeChanged(
                            SurfaceTexture surface, int w, int h) { }
                    @Override public boolean onSurfaceTextureDestroyed(
                            SurfaceTexture surface) {
                        surfaceReady = false;
                        stopPlayer();
                        return true;
                    }
                    @Override public void onSurfaceTextureUpdated(
                            SurfaceTexture surface) { }
                });
                addView(textureView, insetParams());
                clipCircle(textureView);
            }
        } catch (Throwable e) {
            Diagnostics.log("animated avatar setup failed: " + e);
            animFile = null;
        }
        updatePlayback();
    }

    private static final java.util.Map<String, Bitmap> STRIP_CACHE =
        new java.util.HashMap<>();

    private static Bitmap loadFrameStrip(File f) {
        if (f == null) return null;
        String key = f.getAbsolutePath() + "|" + f.lastModified() + "|" + f.length();
        synchronized (STRIP_CACHE) {
            Bitmap cached = STRIP_CACHE.get(key);
            if (cached != null && !cached.isRecycled()) return cached;
            try {
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(f.getAbsolutePath(), bounds);
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0
                        || bounds.outWidth > 512
                        || bounds.outHeight > 8192) return null;
                Bitmap bmp = BitmapFactory.decodeFile(f.getAbsolutePath());
                if (bmp == null || bmp.getWidth() < 40
                        || bmp.getHeight() < bmp.getWidth() * 2) return null;
                if (STRIP_CACHE.size() > 12) STRIP_CACHE.clear();
                STRIP_CACHE.put(key, bmp);
                return bmp;
            } catch (Throwable e) {
                return null;
            }
        }
    }

    /** Inset so the ring + status dot (drawn underneath) stay visible. */
    private LayoutParams insetParams() {
        LayoutParams lp = new LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
        int inset = Math.max(3, (int) (getResources().getDisplayMetrics().density * 4));
        lp.setMargins(inset, inset, inset, inset);
        return lp;
    }

    private void clipCircle(View v) {
        v.setClipToOutline(true);
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                int w = view.getWidth(), h = view.getHeight();
                int d = Math.min(w, h);
                if (SakugaUi.on()) {
                    float r = 10f * view.getResources()
                        .getDisplayMetrics().density;
                    outline.setRoundRect((w - d) / 2, (h - d) / 2,
                        (w + d) / 2, (h + d) / 2, r);
                    return;
                }
                outline.setOval((w - d) / 2, (h - d) / 2, (w + d) / 2, (h + d) / 2);
            }
        });
    }

    // ---------- Playback lifecycle (visible only, battery-light) ----------

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        wantPlay = true;
        updatePlayback();
    }

    @Override protected void onDetachedFromWindow() {
        wantPlay = false;
        stopPlayback();
        super.onDetachedFromWindow();
    }

    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        wantPlay = visibility == VISIBLE;
        updatePlayback();
    }

    @Override public void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        wantPlay = visibility == VISIBLE;
        updatePlayback();
    }

    private void updatePlayback() {
        if (!animatedEnabled || animFile == null) return;
        if (animDrawable != null) {
            try {
                if (wantPlay && isShown()) animDrawable.start();
                else animDrawable.stop();
            } catch (Throwable ignored) { }
            return;
        }
        if (textureView == null) return;
        if (!wantPlay || !isShown()) {
            try { if (player != null && playerPrepared && player.isPlaying()) player.pause(); }
            catch (Throwable ignored) { }
            return;
        }
        if (!surfaceReady) return;
        try {
            if (player == null) {
                if (!playerSlotHeld) {
                    int now = PLAYERS.incrementAndGet();
                    if (now > 4) { PLAYERS.decrementAndGet(); return; }
                    playerSlotHeld = true;
                    PEAK_PLAYERS.accumulateAndGet(now, Math::max);
                }
                final MediaPlayer mp = new MediaPlayer();
                player = mp;
                playerPrepared = false;
                mp.setDataSource(animFile.getAbsolutePath());
                playerSurface = new android.view.Surface(
                    textureView.getSurfaceTexture());
                mp.setSurface(playerSurface);
                mp.setLooping(true);
                mp.setVolume(0f, 0f);
                mp.setOnPreparedListener(p2 -> {
                    if (player != mp) return;
                    playerPrepared = true;
                    try { if (wantPlay && isShown()) mp.start(); }
                    catch (Throwable ignored) { }
                });
                mp.setOnErrorListener((p2, what, extra) -> {
                    if (player != mp) return true;
                    Diagnostics.log("animated avatar playback error "
                        + what + "/" + extra);
                    stopPlayer();
                    if (textureView != null) {
                        textureView.setVisibility(GONE);
                    }
                    return true;
                });
                mp.prepareAsync();
            } else if (playerPrepared && !player.isPlaying()) {
                // v27 audit: never start() during Preparing (threw,
                // killed player, hid texture permanently).
                player.start();
            }
        } catch (Throwable e) {
            Diagnostics.log("animated avatar play failed: " + e);
            stopPlayer();
            if (textureView != null) textureView.setVisibility(GONE);
        }
    }

    private void stopPlayer() {
        if (playerSlotHeld) {
            playerSlotHeld = false;
            PLAYERS.decrementAndGet();
        }
        MediaPlayer mp = player;
        player = null;
        playerPrepared = false;
        if (mp != null) {
            try { mp.stop(); } catch (Throwable ignored) { }
            try { mp.release(); } catch (Throwable ignored) { }
        }
        if (playerSurface != null) {
            try { playerSurface.release(); } catch (Throwable ignored) { }
            playerSurface = null;
        }
    }

    private void stopPlayback() {
        stopPlayer();
        try { if (animDrawable != null) animDrawable.stop(); }
        catch (Throwable ignored) { }
    }

    // ---------- Static drawing: ring, pic/initial, status dot ----------

    private static class DrawingView extends View {
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint picPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotStroke = new Paint(Paint.ANTI_ALIAS_FLAG);

        private Bitmap bitmap;
        private Bitmap frameStrip;
        private int frameCount = 0;
        private String initial = "?";
        private int accent = Theme.ACCENT;
        private boolean active = false;
        private boolean usageShow = false;
        private int usagePercent = -1;
        private float ringAngle = 0f;
        private float dotPulse = 1f;
        private ValueAnimator ringAnim;
        private ValueAnimator dotAnim;
        private boolean animating = false;
        private boolean animatedEnabled = false;
        void setAnimatedEnabled(boolean on) {
            animatedEnabled = on;
            if (!on) stopAnimations();
            else startAnimations();
            invalidate();
        }

        DrawingView(Context ctx) {
            super(ctx);
            ringPaint.setStyle(Paint.Style.STROKE);
            dotStroke.setStyle(Paint.Style.STROKE);
            dotStroke.setColor(Theme.SURFACE);
            textPaint.setFakeBoldText(true);
            textPaint.setTextAlign(Paint.Align.CENTER);
        }

        void setAgent(Bitmap pic, String name, int slot, int accentColor,
                      boolean recentlyActive) {
            bitmap = pic;
            accent = accentColor;
            active = recentlyActive;
            String n = name == null ? "" : name.trim();
            initial = (n.isEmpty() || n.equalsIgnoreCase("Slot " + slot))
                ? String.valueOf(slot)
                : n.substring(0, 1).toUpperCase(Locale.ROOT);
            invalidate();
        }

        void setUsage(int percent, boolean show) {
            usageShow = show;
            usagePercent = (percent >= 0 && percent <= 100) ? percent : -1;
            invalidate();
        }

        void setFrames(Bitmap strip) {
            frameStrip = strip;
            frameCount = strip == null ? 0
                : Math.max(0, strip.getHeight() / Math.max(1, strip.getWidth()));
            if (frameCount < 2) { frameStrip = null; frameCount = 0; }
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            try { drawAvatar(canvas); } catch (Throwable e) {
                Diagnostics.log("avatar draw failed: " + e);
            }
        }

        private void drawAvatar(Canvas canvas) {
            if (SakugaUi.on()) { drawAvatarSakuga(canvas); return; }
            float w = getWidth(), h = getHeight();
            float cx = w / 2f, cy = h / 2f;
            float r = Math.min(w, h) / 2f;
            float ringW = Math.max(3f, r * 0.09f);
            float picR = r - ringW - r * 0.06f;

            glowPaint.setColor(accent);
            glowPaint.setAlpha(active ? 70 : 35);
            canvas.drawCircle(cx, cy, r - ringW * 0.4f, glowPaint);

            if (usageShow) {
                // v18 usage ring: gray remaining + blue used arc from top.
                float uw = ringW * 1.25f;
                float ur = r - uw / 2f;
                ringPaint.setShader(null);
                ringPaint.setStrokeWidth(uw);
                ringPaint.setStrokeCap(Paint.Cap.ROUND);
                ringPaint.setColor(Theme.TRACK);
                canvas.drawCircle(cx, cy, ur, ringPaint);
                if (usagePercent > 0) {
                    ringPaint.setColor(Theme.ACCENT_LIGHT);
                    canvas.drawArc(new RectF(cx - ur, cy - ur, cx + ur, cy + ur),
                        -90f, usagePercent * 3.6f, false, ringPaint);
                }
                ringPaint.setStrokeCap(Paint.Cap.BUTT);
            } else {
                int[] ringColors = {accent, lighten(accent), Theme.TEXT, accent};
                SweepGradient sweep = new SweepGradient(cx, cy, ringColors, null);
                Matrix m = new Matrix();
                m.setRotate(ringAngle, cx, cy);
                sweep.setLocalMatrix(m);
                ringPaint.setShader(sweep);
                ringPaint.setStrokeWidth(ringW);
                canvas.drawCircle(cx, cy, r - ringW / 2f, ringPaint);
                ringPaint.setShader(null);
            }

            if (frameStrip != null && !frameStrip.isRecycled() && frameCount >= 2) {
                // Shared clock: every avatar cycles in sync at ~10fps;
                // the ring animator already invalidates while visible.
                int fw = frameStrip.getWidth();
                int idx = animatedEnabled
                    ? (int) ((android.os.SystemClock.uptimeMillis() / 100L)
                        % frameCount) : 0;
                Rect src = new Rect(0, idx * fw, fw, (idx + 1) * fw);
                float d = picR * 2f * 1.22f;
                RectF dst = new RectF(cx - d / 2f, cy - d / 2f,
                    cx + d / 2f, cy + d / 2f);
                canvas.save();
                android.graphics.Path clip = new android.graphics.Path();
                clip.addCircle(cx, cy, picR, android.graphics.Path.Direction.CW);
                canvas.clipPath(clip);
                canvas.drawBitmap(frameStrip, src, dst, picPaint);
                canvas.restore();
            } else if (bitmap != null && !bitmap.isRecycled()) {
                BitmapShader shader = new BitmapShader(bitmap,
                    Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                float scale = Math.max((picR * 2f) / bitmap.getWidth(),
                    (picR * 2f) / bitmap.getHeight()) * 1.22f;
                Matrix sm = new Matrix();
                sm.setScale(scale, scale);
                sm.postTranslate(cx - bitmap.getWidth() * scale / 2f,
                    cy - bitmap.getHeight() * scale / 2f);
                shader.setLocalMatrix(sm);
                picPaint.setShader(shader);
                canvas.drawCircle(cx, cy, picR, picPaint);
                picPaint.setShader(null);
            } else {
                LinearGradient grad = new LinearGradient(cx - picR, cy - picR,
                    cx + picR, cy + picR,
                    new int[]{accent, Theme.darken(accent)}, null,
                    Shader.TileMode.CLAMP);
                bgPaint.setShader(grad);
                canvas.drawCircle(cx, cy, picR, bgPaint);
                bgPaint.setShader(null);
                double lum = 0.299 * Color.red(accent) + 0.587 * Color.green(accent)
                    + 0.114 * Color.blue(accent);
                textPaint.setColor(lum > 150 ? Color.rgb(11, 11, 16) : Color.WHITE);
                textPaint.setTextSize(picR * 0.95f);
                Paint.FontMetrics fm = textPaint.getFontMetrics();
                canvas.drawText(initial, cx,
                    cy - (fm.ascent + fm.descent) / 2f, textPaint);
            }

            if (active) {
                float dotR = r * 0.20f * dotPulse;
                float dx = cx + picR * (usageShow ? 0.80f : 0.72f);
                float dy = cy + picR * (usageShow ? 0.52f : 0.72f);
                dotPaint.setColor(Theme.ACCENT);
                canvas.drawCircle(dx, dy, dotR, dotPaint);
                dotStroke.setStrokeWidth(Math.max(2f, r * 0.05f));
                canvas.drawCircle(dx, dy, dotR, dotStroke);
            }
        }

        /** v54 Sakuga avatar: square-ish radius 10, 2.5dp ink
         *  border, halftone backdrop, ocean online dot with ink
         *  ring. No usage ring (badge lives under the avatar). */
        private void drawAvatarSakuga(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            float d = getResources().getDisplayMetrics().density;
            float inset = 2.5f * d;
            RectF box = new RectF(inset, inset, w - inset, h - inset);
            float r = 10f * d;
            // Halftone backdrop behind pic/initial.
            bgPaint.setShader(null);
            bgPaint.setColor(Theme.SAKUGA_RAIL);
            canvas.drawRoundRect(box, r, r, bgPaint);
            canvas.save();
            android.graphics.Path clip = new android.graphics.Path();
            clip.addRoundRect(box, r, r,
                android.graphics.Path.Direction.CW);
            canvas.clipPath(clip);
            dotPaint.setColor(Theme.SAKUGA_OCEAN);
            dotPaint.setAlpha(77);
            float step = 9f * d;
            for (float y = box.top + step / 2; y < box.bottom;
                    y += step)
                for (float x = box.left + step / 2; x < box.right;
                        x += step)
                    canvas.drawCircle(x, y, 1.6f * d, dotPaint);
            dotPaint.setAlpha(255);
            if (frameStrip != null && !frameStrip.isRecycled()
                    && frameCount >= 2) {
                int fw = frameStrip.getWidth();
                int idx = animatedEnabled
                    ? (int) ((android.os.SystemClock.uptimeMillis()
                        / 100L) % frameCount) : 0;
                Rect src = new Rect(0, idx * fw, fw, (idx + 1) * fw);
                canvas.drawBitmap(frameStrip, src, box, picPaint);
            } else if (bitmap != null && !bitmap.isRecycled()) {
                BitmapShader shader = new BitmapShader(bitmap,
                    Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                float scale = Math.max(box.width() / bitmap.getWidth(),
                    box.height() / bitmap.getHeight());
                Matrix sm = new Matrix();
                sm.setScale(scale, scale);
                sm.postTranslate(
                    box.centerX() - bitmap.getWidth() * scale / 2f,
                    box.centerY() - bitmap.getHeight() * scale / 2f);
                shader.setLocalMatrix(sm);
                picPaint.setShader(shader);
                canvas.drawRect(box, picPaint);
                picPaint.setShader(null);
            } else {
                bgPaint.setColor(accent);
                canvas.drawRect(box, bgPaint);
                double lum = 0.299 * Color.red(accent)
                    + 0.587 * Color.green(accent)
                    + 0.114 * Color.blue(accent);
                textPaint.setColor(lum > 150
                    ? Theme.SAKUGA_INK : Color.WHITE);
                textPaint.setTextSize(box.height() * 0.48f);
                Paint.FontMetrics fm = textPaint.getFontMetrics();
                canvas.drawText(initial, box.centerX(),
                    box.centerY() - (fm.ascent + fm.descent) / 2f,
                    textPaint);
            }
            canvas.restore();
            ringPaint.setShader(null);
            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setStrokeWidth(2.5f * d);
            ringPaint.setColor(Theme.SAKUGA_INK);
            canvas.drawRoundRect(box, r, r, ringPaint);
            if (active) {
                float dotR = Math.max(5f * d, w * 0.11f);
                float dx = box.right - dotR * 0.4f;
                float dy = box.bottom - dotR * 0.4f;
                dotPaint.setColor(Theme.SAKUGA_OCEAN);
                canvas.drawCircle(dx, dy, dotR, dotPaint);
                dotStroke.setColor(Theme.SAKUGA_INK);
                dotStroke.setStrokeWidth(2f * d);
                canvas.drawCircle(dx, dy, dotR, dotStroke);
            }
        }

        private static int lighten(int c) {
            return Color.rgb(
                Math.min(255, (int) (Color.red(c) * 1.5f) + 40),
                Math.min(255, (int) (Color.green(c) * 1.5f) + 40),
                Math.min(255, (int) (Color.blue(c) * 1.5f) + 40));
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            startAnimations();
        }

        @Override protected void onDetachedFromWindow() {
            stopAnimations();
            super.onDetachedFromWindow();
        }

        @Override protected void onVisibilityChanged(View changedView, int visibility) {
            super.onVisibilityChanged(changedView, visibility);
            if (visibility == VISIBLE) startAnimations();
            else stopAnimations();
        }

        @Override public void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            if (visibility == VISIBLE) startAnimations();
            else stopAnimations();
        }

        private void startAnimations() {
            if (!animatedEnabled || animating
                    || getVisibility() != VISIBLE) return;
            if (Theme.reducedMotion(getContext())) return;
            animating = true;
            // v9: NO bobbing translation — avatars stay still in rows/rail.
            // Only the subtle rotating ring + pulsing status dot remain.
            ringAnim = ValueAnimator.ofFloat(0f, 360f);
            ringAnim.setDuration(9000);
            ringAnim.setRepeatCount(ValueAnimator.INFINITE);
            ringAnim.addUpdateListener(a -> {
                ringAngle = (Float) a.getAnimatedValue();
                invalidate();
            });
            ringAnim.start();

            dotAnim = ValueAnimator.ofFloat(0.82f, 1.15f);
            dotAnim.setDuration(1100);
            dotAnim.setRepeatMode(ValueAnimator.REVERSE);
            dotAnim.setRepeatCount(ValueAnimator.INFINITE);
            dotAnim.addUpdateListener(a -> dotPulse = (Float) a.getAnimatedValue());
            dotAnim.start();
        }

        private void stopAnimations() {
            animating = false;
            if (ringAnim != null) { ringAnim.cancel(); ringAnim = null; }
            if (dotAnim != null) { dotAnim.cancel(); dotAnim = null; }
        }
    }
}
