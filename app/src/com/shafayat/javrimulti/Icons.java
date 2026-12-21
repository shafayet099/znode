package com.shafayat.javrimulti;

import android.content.Context;
import android.content.res.ColorStateList;
import android.widget.ImageView;

/**
 * Lucide icons (ISC License, lucide.dev) as vector drawables in
 * res/drawable/ic_*.xml — 24x24, stroke 2, round caps/joins.
 * v23 replaces all hand-drawn/emoji/text glyph icons with these.
 */
public final class Icons {
    private Icons() { }

    public static ImageView view(Context ctx, int res, int tint, int sizeDp) {
        ImageView iv = new ImageView(ctx);
        iv.setImageResource(res);
        iv.setImageTintList(ColorStateList.valueOf(tint));
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int px = dp(ctx, sizeDp);
        iv.setLayoutParams(new android.view.ViewGroup.LayoutParams(px, px));
        return iv;
    }

    public static void tint(ImageView iv, int tint) {
        iv.setImageTintList(ColorStateList.valueOf(tint));
    }

    static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
