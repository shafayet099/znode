package com.shafayat.javrimulti;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/**
 * v32 shared UI polish: rounded bottom sheets with icon-tile menu
 * rows, and styled AlertDialogs (rounded window, accent buttons)
 * so no surface falls back to the plain Android dialog look.
 */
public final class Ui {
    private Ui() { }

    static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }

    public static GradientDrawable rounded(Context ctx, int color,
                                           int radiusDp, int strokeColor) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(ctx, radiusDp));
        if (strokeColor != 0) g.setStroke(dp(ctx, 1), strokeColor);
        return g;
    }

    public static RippleDrawable ripple(Context ctx, GradientDrawable bg) {
        return new RippleDrawable(ColorStateList.valueOf(
            (Theme.ACCENT_LIGHT & 0x00FFFFFF) | 0x29000000), bg, null);
    }

    // ---------- styled AlertDialog ----------

    private static final class StyledBuilder extends AlertDialog.Builder {
        StyledBuilder(Context ctx) { super(ctx); }
        @Override public AlertDialog create() {
            AlertDialog d = super.create();
            d.setOnShowListener(dd -> styleDialog(d));
            return d;
        }
        @Override public AlertDialog show() {
            AlertDialog d = create();
            d.show();
            return d;
        }
    }

    /** Drop-in replacement for new AlertDialog.Builder(ctx). */
    public static AlertDialog.Builder builder(Context ctx) {
        return new StyledBuilder(ctx);
    }

    public static void styleDialog(Dialog d) {
        if (d == null) return;
        try {
            Window w = d.getWindow();
            if (w != null && SakugaUi.on()) {
                SakugaUi.PanelDrawable bg = new SakugaUi.PanelDrawable(
                    d.getContext(), Theme.SAKUGA_CARD, 8f, true);
                bg.setShadowDp(0f);
                w.setBackgroundDrawable(bg);
            } else if (w != null) {
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(Theme.SURFACE);
                bg.setCornerRadius(dp(d.getContext(), 24));
                bg.setStroke(dp(d.getContext(), 1), Theme.BORDER);
                w.setBackgroundDrawable(bg);
            }
            // v46: the XML dialog theme is dark-only (white title/
            // message/list text). On Nord SURFACE that text was
            // invisible, so repaint every non-button TextView.
            Window win = d.getWindow();
            if (win != null) repaintText(win.getDecorView());
            if (d instanceof AlertDialog) {
                AlertDialog ad = (AlertDialog) d;
                styleButton(ad.getButton(AlertDialog.BUTTON_POSITIVE), true);
                styleButton(ad.getButton(AlertDialog.BUTTON_NEGATIVE), false);
                styleButton(ad.getButton(AlertDialog.BUTTON_NEUTRAL), false);
            }
        } catch (Throwable ignored) { }
    }

    private static void repaintText(View v) {
        if (v instanceof TextView && !(v instanceof Button)) {
            TextView t = (TextView) v;
            // Keep deliberately coloured text (accent/danger);
            // only fix colours that fail on the dialog surface.
            int c = t.getCurrentTextColor();
            if (Theme.contrastRatio(c, Theme.SURFACE) < 4.5)
                t.setTextColor(Theme.TEXT);
            if (t instanceof EditText)
                t.setHintTextColor(Theme.MUTED);
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++)
                repaintText(g.getChildAt(i));
        }
    }

    private static void styleButton(Button b, boolean primary) {
        if (b == null) return;
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        // v47: destructive actions read danger, never primary blue.
        String label = b.getText() == null ? ""
            : b.getText().toString().trim().toLowerCase(
                java.util.Locale.ROOT);
        boolean danger = label.startsWith("delete")
            || label.startsWith("reset") || label.startsWith("clear")
            || label.startsWith("remove") || label.startsWith("wipe");
        b.setTextColor(danger ? Theme.DANGER
            : primary ? Theme.ACCENT_LIGHT : Theme.MUTED);
        b.setMinHeight(dp(b.getContext(), 48));
        b.setMinWidth(dp(b.getContext(), 48));
        if (SakugaUi.on()) {
            b.setTextSize(14);
            if (primary && !danger) {
                // Ocean Sakuga button; Save gets the full motion.
                b.setBackground(SakugaUi.buttonPanel(b.getContext(),
                    Theme.SAKUGA_OCEAN_TEXT_BG));
                b.setTextColor(0xFFFFFFFF);
                b.setPadding(dp(b.getContext(), 16),
                    dp(b.getContext(), 10), dp(b.getContext(), 21),
                    dp(b.getContext(), 15));
                String lbl = b.getText() == null ? ""
                    : b.getText().toString().trim();
                if (lbl.toLowerCase(java.util.Locale.ROOT)
                        .startsWith("save"))
                    SakugaUi.attachPrimary(b, "\u30ab\u30c1\u30c3");
                else SakugaUi.attachPressOnly(b);
            } else {
                b.setBackground(SakugaUi.buttonPanel(b.getContext(),
                    Theme.SAKUGA_CARD));
                if (!danger) b.setTextColor(Theme.SAKUGA_INK);
                b.setPadding(dp(b.getContext(), 16),
                    dp(b.getContext(), 10), dp(b.getContext(), 21),
                    dp(b.getContext(), 15));
                SakugaUi.attachPressOnly(b);
            }
        }
    }

    public static void styleInput(EditText input) {
        Context ctx = input.getContext();
        input.setTextColor(Theme.TEXT);
        input.setHintTextColor(Theme.MUTED);
        input.setTextSize(15);
        if (SakugaUi.on()) {
            // Card fill, ink border, ocean focus border.
            final SakugaUi.PanelDrawable bg =
                SakugaUi.panel(ctx, Theme.SAKUGA_CARD);
            input.setBackground(bg);
            input.setPadding(dp(ctx, 14), dp(ctx, 12),
                dp(ctx, 19), dp(ctx, 17));
            input.setMinHeight(dp(ctx, 52));
            input.setOnFocusChangeListener((v, hasFocus) ->
                bg.setBorderColor(hasFocus
                    ? Theme.SAKUGA_OCEAN : Theme.SAKUGA_INK));
            return;
        }
        input.setBackground(rounded(ctx, Theme.INPUT, 14, Theme.BORDER));
        input.setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12));
        input.setMinHeight(dp(ctx, 52));
    }

    public static void styleCheckBox(CheckBox cb) {
        cb.setTextColor(Theme.TEXT);
        cb.setTextSize(15);
        cb.setMinHeight(dp(cb.getContext(), 52));
        cb.setButtonTintList(ColorStateList.valueOf(
            SakugaUi.on() ? Theme.SAKUGA_OCEAN_TEXT_BG : Theme.ACCENT));
        cb.setPadding(dp(cb.getContext(), 6), 0, 0, 0);
    }

    /** Switch thumb/track readable in both themes (the default
     *  white thumb vanished on Nord's light unchecked track). */
    public static void styleSwitch(android.widget.Switch sw) {
        if (SakugaUi.on()) {
            // Ink outline track, white knob with ink border,
            // ON = ocean track. Overshoot pop on flip.
            Context ctx = sw.getContext();
            android.graphics.drawable.StateListDrawable track =
                new android.graphics.drawable.StateListDrawable();
            GradientDrawable onTrack = new GradientDrawable();
            onTrack.setShape(GradientDrawable.RECTANGLE);
            onTrack.setCornerRadius(dp(ctx, 16));
            onTrack.setColor(Theme.SAKUGA_OCEAN);
            onTrack.setStroke(dp(ctx, 2), Theme.SAKUGA_INK);
            GradientDrawable offTrack = new GradientDrawable();
            offTrack.setShape(GradientDrawable.RECTANGLE);
            offTrack.setCornerRadius(dp(ctx, 16));
            offTrack.setColor(Theme.SAKUGA_CARD);
            offTrack.setStroke(dp(ctx, 2), Theme.SAKUGA_INK);
            track.addState(new int[]{android.R.attr.state_checked},
                onTrack);
            track.addState(new int[]{}, offTrack);
            GradientDrawable thumb = new GradientDrawable();
            thumb.setShape(GradientDrawable.OVAL);
            thumb.setColor(0xFFFFFFFF);
            thumb.setStroke(dp(ctx, 2), Theme.SAKUGA_INK);
            thumb.setSize(dp(ctx, 24), dp(ctx, 24));
            sw.setTrackDrawable(track);
            sw.setThumbDrawable(thumb);
            sw.setShowText(false);
            sw.setMinHeight(dp(ctx, 48));
            sw.setMinWidth(dp(ctx, 56));
            SakugaUi.attachTogglePop(sw);
            return;
        }
        int[][] states = {{android.R.attr.state_checked},
            {-android.R.attr.state_checked}};
        sw.setThumbTintList(new ColorStateList(states,
            new int[]{Theme.ON_ACCENT, Theme.TEXT}));
        sw.setTrackTintList(new ColorStateList(states,
            new int[]{Theme.ACCENT, Theme.TRACK}));
        sw.setMinHeight(dp(sw.getContext(), 48));
    }

    // ---------- bottom sheet ----------

    /** Rounded-top sheet container with drag handle + title. */
    public static LinearLayout sheetColumn(Context ctx, String title,
                                           String subtitle) {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(ctx, 20), dp(ctx, 12), dp(ctx, 20), dp(ctx, 20));
        if (SakugaUi.on()) {
            col.setBackground(new SakugaUi.GridDrawable(ctx));
        } else {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Theme.SURFACE);
            float r = dp(ctx, 26);
            bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
            bg.setStroke(dp(ctx, 1), Theme.BORDER);
            col.setBackground(bg);
        }

        View handle = new View(ctx);
        GradientDrawable hb = new GradientDrawable();
        hb.setCornerRadius(dp(ctx, 3));
        hb.setColor(Theme.BORDER);
        handle.setBackground(hb);
        LinearLayout.LayoutParams hlp =
            new LinearLayout.LayoutParams(dp(ctx, 44), dp(ctx, 5));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.setMargins(0, 0, 0, dp(ctx, 16));
        handle.setLayoutParams(hlp);
        col.addView(handle);

        if (title != null && !title.isEmpty()) {
            TextView t = new TextView(ctx);
            t.setText(SakugaUi.on()
                ? title.toUpperCase(java.util.Locale.US) : title);
            t.setTextColor(Theme.TEXT);
            t.setTextSize(19);
            t.setMaxLines(2);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            t.setTypeface(SakugaUi.on()
                ? SakugaUi.heavyCondensed() : Typeface.DEFAULT_BOLD);
            if (SakugaUi.on()) t.setLetterSpacing(0.02f);
            col.addView(t);
        }
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView s = new TextView(ctx);
            s.setText(subtitle);
            s.setTextColor(Theme.MUTED);
            s.setTextSize(13);
            s.setLineSpacing(0, 1.3f);
            s.setPadding(0, dp(ctx, 3), 0, 0);
            col.addView(s);
        }
        return col;
    }

    public static Dialog showSheet(Activity act, View content) {
        Dialog dialog = new Dialog(act);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        // v46 audit: sheets could exceed the screen (landscape,
        // small screen, 130% font, keyboard) leaving bottom
        // actions unreachable. Always scrollable, capped at 85%
        // of display height, IME-resize aware.
        ScrollView scroll = new ScrollView(act);
        scroll.setFillViewport(true);
        scroll.addView(content);
        dialog.setContentView(scroll);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setGravity(Gravity.BOTTOM);
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT);
            w.setSoftInputMode(WindowManager.LayoutParams
                .SOFT_INPUT_ADJUST_RESIZE);
            w.setWindowAnimations(android.R.style.Animation_InputMethod);
        }
        if (!act.isFinishing() && !act.isDestroyed()) {
            dialog.show();
            scroll.post(() -> {
                try {
                    int screenH = act.getResources()
                        .getDisplayMetrics().heightPixels;
                    int cap = (int) (screenH * 0.85f);
                    content.measure(
                        View.MeasureSpec.makeMeasureSpec(
                            scroll.getWidth(),
                            View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(
                            0, View.MeasureSpec.UNSPECIFIED));
                    int want = Math.min(content.getMeasuredHeight(), cap);
                    Window win = dialog.getWindow();
                    if (win != null && want > 0) {
                        win.setLayout(
                            WindowManager.LayoutParams.MATCH_PARENT, want);
                    }
                } catch (Throwable ignored) { }
            });
        }
        return dialog;
    }

    // ---------- menu rows ----------

    public static final class MenuItem {
        public final int iconRes;
        public final String title;
        public final String subtitle;
        public final boolean danger;
        public final View leading; // optional custom leading (stacked avatars)
        public final Runnable action;

        public MenuItem(int iconRes, String title, String subtitle,
                        Runnable action) {
            this(iconRes, title, subtitle, false, null, action);
        }

        public MenuItem(int iconRes, String title, String subtitle,
                        boolean danger, View leading, Runnable action) {
            this.iconRes = iconRes;
            this.title = title;
            this.subtitle = subtitle;
            this.danger = danger;
            this.leading = leading;
            this.action = action;
        }
    }

    /** Icon tile (rounded square, soft accent wash) for menu rows. */
    public static FrameLayout iconTile(Context ctx, int iconRes, boolean danger) {
        FrameLayout tile = new FrameLayout(ctx);
        if (SakugaUi.on()) {
            // Soda square, ink border (no shadow inside a row).
            SakugaUi.PanelDrawable bg = new SakugaUi.PanelDrawable(
                ctx, danger ? Theme.DANGER_BG : Theme.SAKUGA_RAIL,
                8f, false);
            bg.setShadowDp(0f);
            tile.setBackground(bg);
        } else {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(danger ? Theme.DANGER_BG : Theme.CARD_TOP);
            bg.setCornerRadius(dp(ctx, 15));
            bg.setStroke(dp(ctx, 1), Theme.BORDER);
            tile.setBackground(bg);
        }
        ImageView iv = Icons.view(ctx, iconRes,
            danger ? Theme.DANGER : Theme.ACCENT_LIGHT, 23);
        FrameLayout.LayoutParams lp =
            new FrameLayout.LayoutParams(dp(ctx, 23), dp(ctx, 23));
        lp.gravity = Gravity.CENTER;
        iv.setLayoutParams(lp);
        tile.addView(iv);
        tile.setLayoutParams(new LinearLayout.LayoutParams(dp(ctx, 48), dp(ctx, 48)));
        return tile;
    }

    public static View menuRow(Context ctx, MenuItem item, Runnable onTap) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 8), dp(ctx, 10));
        row.setMinimumHeight(dp(ctx, 68));
        row.setClickable(true);
        row.setContentDescription(item.title);
        if (SakugaUi.on()) {
            row.setBackground(SakugaUi.panelCard(ctx));
            SakugaUi.attachPressOnly(row);
        } else {
            row.setBackground(ripple(ctx,
                rounded(ctx, Theme.CARD, 18, Theme.BORDER)));
        }

        if (item.leading != null) {
            row.addView(item.leading);
        } else if (item.iconRes != 0) {
            row.addView(iconTile(ctx, item.iconRes, item.danger));
        }

        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(ctx, 14), 0, dp(ctx, 6), 0);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView title = new TextView(ctx);
        title.setText(item.title);
        title.setTextColor(Theme.TEXT);
        title.setTextSize(16);
        title.setMaxLines(2);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        texts.addView(title);
        if (item.subtitle != null && !item.subtitle.isEmpty()) {
            TextView sub = new TextView(ctx);
            sub.setText(item.subtitle);
            sub.setTextColor(Theme.MUTED);
            sub.setTextSize(13);
            sub.setMaxLines(3);
            sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
            sub.setLineSpacing(0, 1.25f);
            sub.setPadding(0, dp(ctx, 2), 0, 0);
            texts.addView(sub);
        }
        row.addView(texts);
        ImageView chevron = Icons.view(ctx, R.drawable.ic_chevron_right,
            Theme.MUTED, 20);
        chevron.setLayoutParams(
            new LinearLayout.LayoutParams(dp(ctx, 28), dp(ctx, 48)));
        row.addView(chevron);
        row.setOnClickListener(v -> { if (onTap != null) onTap.run(); });
        return row;
    }

    /** Bottom-sheet menu replacing plain AlertDialog item lists. */
    public static Dialog menuSheet(Activity act, String title, String subtitle,
                                   List<MenuItem> items) {
        LinearLayout col = sheetColumn(act, title, subtitle);
        ScrollView scroll = new ScrollView(act);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(act);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(act, 14), 0, 0);
        scroll.addView(list);
        col.addView(scroll);
        final Dialog[] holder = new Dialog[1];
        for (MenuItem item : items) {
            View row = menuRow(act, item, () -> {
                if (holder[0] != null) holder[0].dismiss();
                if (item.action != null) item.action.run();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, 0, dp(act, 10));
            row.setLayoutParams(lp);
            list.addView(row);
        }
        holder[0] = showSheet(act, col);
        return holder[0];
    }

    /** Small caps section header for settings grouping. */
    public static TextView sectionHeader(Context ctx, String text) {
        if (SakugaUi.on())
            return SakugaUi.sectionHeader(ctx, text,
                SakugaUi.katakanaFor(text));
        TextView t = new TextView(ctx);
        t.setText(text.toUpperCase(java.util.Locale.US));
        t.setTextColor(Theme.ACCENT_LIGHT);
        t.setTextSize(12);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLetterSpacing(0.12f);
        t.setPadding(dp(ctx, 16), dp(ctx, 20), dp(ctx, 16), dp(ctx, 4));
        return t;
    }
}
