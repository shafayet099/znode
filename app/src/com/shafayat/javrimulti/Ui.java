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
        return new RippleDrawable(
            ColorStateList.valueOf(Color.argb(46, 140, 154, 255)), bg, null);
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
            if (w != null) {
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(Theme.SURFACE);
                bg.setCornerRadius(dp(d.getContext(), 24));
                bg.setStroke(dp(d.getContext(), 1), Theme.BORDER);
                w.setBackgroundDrawable(bg);
            }
            if (d instanceof AlertDialog) {
                AlertDialog ad = (AlertDialog) d;
                styleButton(ad.getButton(AlertDialog.BUTTON_POSITIVE), true);
                styleButton(ad.getButton(AlertDialog.BUTTON_NEGATIVE), false);
                styleButton(ad.getButton(AlertDialog.BUTTON_NEUTRAL), false);
            }
        } catch (Throwable ignored) { }
    }

    private static void styleButton(Button b, boolean primary) {
        if (b == null) return;
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(primary ? Theme.ACCENT_LIGHT : Theme.MUTED);
        b.setMinHeight(dp(b.getContext(), 48));
    }

    public static void styleInput(EditText input) {
        Context ctx = input.getContext();
        input.setTextColor(Color.WHITE);
        input.setHintTextColor(Theme.MUTED);
        input.setTextSize(15);
        input.setBackground(rounded(ctx, Theme.INPUT, 14, Theme.BORDER));
        input.setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12));
        input.setMinHeight(dp(ctx, 52));
    }

    public static void styleCheckBox(CheckBox cb) {
        cb.setTextColor(Color.WHITE);
        cb.setTextSize(15);
        cb.setMinHeight(dp(cb.getContext(), 52));
        cb.setButtonTintList(ColorStateList.valueOf(Theme.ACCENT_SOFT));
        cb.setPadding(dp(cb.getContext(), 6), 0, 0, 0);
    }

    // ---------- bottom sheet ----------

    /** Rounded-top sheet container with drag handle + title. */
    public static LinearLayout sheetColumn(Context ctx, String title,
                                           String subtitle) {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(ctx, 20), dp(ctx, 12), dp(ctx, 20), dp(ctx, 20));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Theme.SURFACE);
        float r = dp(ctx, 26);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        bg.setStroke(dp(ctx, 1), Theme.BORDER);
        col.setBackground(bg);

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
            t.setText(title);
            t.setTextColor(Color.WHITE);
            t.setTextSize(19);
            t.setTypeface(Typeface.DEFAULT_BOLD);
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
        dialog.setContentView(content);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setGravity(Gravity.BOTTOM);
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT);
            w.setWindowAnimations(android.R.style.Animation_InputMethod);
        }
        if (!act.isFinishing() && !act.isDestroyed()) dialog.show();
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
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(danger ? Theme.DANGER_BG : Color.rgb(30, 34, 66));
        bg.setCornerRadius(dp(ctx, 15));
        bg.setStroke(dp(ctx, 1), Theme.BORDER);
        tile.setBackground(bg);
        ImageView iv = Icons.view(ctx, iconRes,
            danger ? Theme.MUTED : Theme.ACCENT_LIGHT, 23);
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
        row.setBackground(ripple(ctx,
            rounded(ctx, Theme.CARD, 18, Theme.BORDER)));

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
        title.setTextColor(Color.WHITE);
        title.setTextSize(16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        texts.addView(title);
        if (item.subtitle != null && !item.subtitle.isEmpty()) {
            TextView sub = new TextView(ctx);
            sub.setText(item.subtitle);
            sub.setTextColor(Theme.MUTED);
            sub.setTextSize(13);
            sub.setLineSpacing(0, 1.25f);
            sub.setPadding(0, dp(ctx, 2), 0, 0);
            texts.addView(sub);
        }
        row.addView(texts);
        ImageView chevron = Icons.view(ctx, R.drawable.ic_chevron_right,
            Theme.MUTED, 20);
        chevron.setLayoutParams(
            new LinearLayout.LayoutParams(dp(ctx, 28), dp(ctx, 40)));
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
