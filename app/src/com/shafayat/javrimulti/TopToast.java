package com.shafayat.javrimulti;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * v26 top-center toast pill (v24; moved clear of the slot top bar) (user request): event text shows
 * near the top, a bit down (below the slot top bar), instead of
 * Android's bottom-center Toast. Clean pill: dark card, subtle
 * border + shadow, white 13sp medium text, max 2 lines, fade/slide
 * in and out. A new toast replaces the current one. Download events
 * do not use this — the floating bubble covers them.
 */
public final class TopToast {
    private TopToast() { }

    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    private static TextView current;
    private static Runnable hideTask;

    public static void show(Activity act, CharSequence msg) {
        show(act, msg, false);
    }

    public static void show(final Activity act, CharSequence msg,
                            boolean longDuration) {
        if (act == null || msg == null || msg.length() == 0) return;
        if (act.isFinishing() || act.isDestroyed()) return;
        HANDLER.post(() -> showNow(act, msg, longDuration));
    }

    private static void showNow(Activity act, CharSequence msg,
                                boolean longDuration) {
        try {
            View decor = act.getWindow() == null ? null
                : act.getWindow().getDecorView();
            if (!(decor instanceof ViewGroup)) return;
            ViewGroup root = (ViewGroup) decor;
            float density = act.getResources().getDisplayMetrics().density;
            // v27 audit fix: was int dp=round(density) -> ~14% oversize
            // on 2.625-density phones. Use exact float conversion.
            java.util.function.IntUnaryOperator dpF =
                v -> Math.round(v * density);

            if (hideTask != null) HANDLER.removeCallbacks(hideTask);
            if (current != null && current.getParent() != null) {
                ((ViewGroup) current.getParent()).removeView(current);
            }

            TextView pill = new TextView(act);
            pill.setText(msg);
            pill.setTextSize(13);
            pill.setTypeface(Typeface.create("sans-serif-medium",
                Typeface.NORMAL));
            pill.setTextColor(Color.WHITE);
            pill.setGravity(Gravity.CENTER);
            // v30: long guidance toasts (login/download help) were
            // ellipsized at 2 lines, especially at large font scale.
            pill.setMaxLines(longDuration ? 4 : 2);
            pill.setMaxWidth(Math.max(dpF.applyAsInt(160),
                act.getResources().getDisplayMetrics().widthPixels
                    - dpF.applyAsInt(72)));
            pill.setEllipsize(android.text.TextUtils.TruncateAt.END);
            pill.setLineSpacing(0, 1.15f);
            pill.setPadding(dpF.applyAsInt(18), dpF.applyAsInt(10), dpF.applyAsInt(18), dpF.applyAsInt(10));
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(999f);
            bg.setColor(Color.argb(242, 29, 29, 40)); // CARD_TOP, near-opaque
            bg.setStroke(Math.max(1, dpF.applyAsInt(1)), Theme.BORDER);
            pill.setBackground(bg);
            pill.setElevation(dpF.applyAsInt(12));
            pill.setTranslationZ(dpF.applyAsInt(12));

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            // Well below status + slot top bar so it never covers
            // the avatar/name (v25 pill overlapped the bar).
            lp.setMargins(dpF.applyAsInt(36), dpF.applyAsInt(118), dpF.applyAsInt(36), 0);
            pill.setLayoutParams(lp);
            pill.setAccessibilityLiveRegion(
                View.ACCESSIBILITY_LIVE_REGION_POLITE);
            root.addView(pill);
            pill.bringToFront();
            pill.announceForAccessibility(msg);
            current = pill;

            final boolean reduced = Theme.reducedMotion(act);
            if (reduced) {
                pill.setAlpha(1f);
            } else {
                pill.setAlpha(0f);
                pill.setTranslationY(-dpF.applyAsInt(14));
                pill.animate().alpha(1f).translationY(0)
                    .setDuration(220).start();
            }

            hideTask = () -> {
                if (current != pill) return;
                pill.animate().alpha(0f)
                    .translationY(reduced ? 0 : -dpF.applyAsInt(10))
                    .setDuration(reduced ? 0 : 220)
                    .withEndAction(() -> {
                        if (pill.getParent() != null) {
                            ((ViewGroup) pill.getParent()).removeView(pill);
                        }
                        if (current == pill) current = null;
                    }).start();
            };
            HANDLER.postDelayed(hideTask, longDuration ? 3600 : 2200);
        } catch (Throwable ignored) { }
    }
}
