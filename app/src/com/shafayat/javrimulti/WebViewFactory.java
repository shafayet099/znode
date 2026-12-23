package com.shafayat.javrimulti;

import android.app.Activity;
import android.view.View;
import android.webkit.WebSettings;
import android.webkit.WebView;

/** v53 architecture seam: one place that creates configured
 *  WebViews. Headless usage/team pages must be manually laid
 *  out at real viewport size or geometry checks degenerate
 *  (v49 root). Visible agent pages keep their own lifecycle in
 *  BaseSlotActivity; this factory serves headless coordinators. */
public final class WebViewFactory {
    private WebViewFactory() { }

    /** Headless profile WebView: JS+DOM storage on, file/content
     *  access off, mixed content never, real viewport layout.
     *  Returns null + sets err[0] when profile apply fails. */
    public static WebView headlessProfile(Activity act, int slot,
            String[] err) {
        V53.countWebViewFactory();
        WebView web = new WebView(act);
        String e = EngineProfiles.applyProfile(web, act, slot);
        if (e != null) {
            if (err != null && err.length > 0) err[0] = e;
            try { web.destroy(); } catch (Throwable ignored) { }
            return null;
        }
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        int vw = act.getResources().getDisplayMetrics().widthPixels;
        int vh = act.getResources().getDisplayMetrics().heightPixels;
        if (vw <= 0) vw = 1080;
        if (vh <= 0) vh = 1920;
        web.measure(View.MeasureSpec.makeMeasureSpec(vw,
                View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(vh,
                View.MeasureSpec.EXACTLY));
        web.layout(0, 0, vw, vh);
        try { web.onResume(); } catch (Throwable ignored) { }
        return web;
    }

    public static void destroyQuietly(WebView web) {
        if (web == null) return;
        try { web.stopLoading(); } catch (Throwable ignored) { }
        try { web.destroy(); } catch (Throwable ignored) { }
    }
}
