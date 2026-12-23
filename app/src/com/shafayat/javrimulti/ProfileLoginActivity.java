package com.shafayat.javrimulti;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.content.Intent;
import android.net.Uri;
import android.webkit.CookieManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;


import org.json.JSONObject;

/** v34 migration: visible sign-in inside one slot's multi-profile.
 *  Main process. Legacy slot login/data is untouched — this only
 *  creates the profile login team delivery needs. "Done" verifies a
 *  composer is present (signed in) before marking migrated. */
public class ProfileLoginActivity extends Activity {
    private WebView web;
    private int slot = 1;
    private String agentName = "";
    private TextView status;

    @Override protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(Phase6.wrap(base));
    }

    @Override protected void onPause() {
        Phase6.noteBackground(this);
        super.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        Phase6.maybeLock(this);
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Phase6.applyTheme(this);
        Theme.applyWindow(this);
        slot = getIntent().getIntExtra("slot", 1);
        if (slot < 1 || slot > SlotStore.SLOT_COUNT) slot = 1;
        agentName = getIntent().getStringExtra("name");
        if (agentName == null || agentName.isEmpty())
            agentName = "Slot " + slot;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.BG);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(16), dp(12), dp(12), dp(12));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView title = new TextView(this);
        title.setText("Migrate " + agentName);
        title.setTextColor(Theme.TEXT);
        title.setTextSize(17);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        texts.addView(title);
        status = new TextView(this);
        status.setText("Sign in once (email + code). Teams and settings "
            + "are kept; the old slot login stays untouched.");
        status.setTextColor(Theme.MUTED);
        status.setTextSize(13);
        status.setLineSpacing(0, 1.3f);
        texts.addView(status);
        bar.addView(texts);
        Button done = new Button(this);
        done.setText("Done");
        done.setAllCaps(false);
        done.setTextColor(Theme.ON_ACCENT);
        done.setTypeface(Typeface.DEFAULT_BOLD);
        android.graphics.drawable.GradientDrawable bg =
            new android.graphics.drawable.GradientDrawable();
        bg.setCornerRadius(dp(14));
        bg.setColor(Theme.ACCENT);
        done.setBackground(bg);
        done.setPadding(dp(18), dp(8), dp(18), dp(8));
        done.setOnClickListener(v -> verifyAndFinish());
        bar.addView(done);
        root.addView(bar);

        try { WebView.setWebContentsDebuggingEnabled(false); }
        catch (Throwable ignored) { }
        web = new WebView(this);
        // v37 fail-closed: unsupported/mismatched profile must never
        // fall back to the shared default profile (that would sign
        // this agent into storage every other profile can see).
        String profileError =
            EngineProfiles.applyProfile(web, this, slot);
        if (profileError != null) {
            status.setText(profileError);
            done.setEnabled(false);
            try { web.destroy(); } catch (Throwable ignored) { }
            web = null;
            root.addView(new TextView(this),
                new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            setContentView(root);
            Diagnostics.log("engine migrate blocked slot" + slot);
            return;
        }
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        try {
            CookieManager.getInstance().setAcceptCookie(true);
            CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        } catch (Throwable ignored) { }
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override public void onReceivedSslError(WebView v,
                    SslErrorHandler h, android.net.http.SslError e) {
                h.cancel();
                status.setText("Secure connection error — the page "
                    + "was not opened, to protect your sign-in.");
            }
            @Override public boolean onRenderProcessGone(WebView v,
                    RenderProcessGoneDetail d) {
                // v37: return true + destroy safely; plain status,
                // no crash, migration NOT marked done.
                Diagnostics.log("engine migrate renderer-gone slot"
                    + slot + " code=render-process-gone");
                if (web == v) web = null;
                try { v.stopLoading(); v.destroy(); }
                catch (Throwable ignored) { }
                status.setText("The sign-in page crashed and was "
                    + "closed. Nothing was saved — go back and tap "
                    + "migrate again. Your old slot login is safe.");
                return true;
            }
            @Override public boolean shouldOverrideUrlLoading(WebView v,
                    android.webkit.WebResourceRequest req) {
                String url = req.getUrl() == null ? ""
                    : req.getUrl().toString();
                if (url.contains("accounts.google.com")) {
                    status.setText("Google sign-in is blocked inside apps. "
                        + "Go back and use email + code instead.");
                }
                // v37 allowlist: muse.ai + Google sign-in stay;
                // other links open in the system browser; dangerous
                // schemes (intent/file/data/...) are blocked plainly.
                switch (EngineProfiles.navDecision(url,
                        req.isForMainFrame())) {
                    case ALLOW: return false;
                    case EXTERNAL:
                        try {
                            startActivity(new Intent(
                                Intent.ACTION_VIEW, Uri.parse(url)));
                        } catch (Throwable ignored) { }
                        return true;
                    default:
                        Diagnostics.log("engine migrate nav-blocked "
                            + "slot" + slot + " code=nav-blocked");
                        return true;
                }
            }
        });
        root.addView(web, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        web.loadUrl("https://muse.ai/");
        Diagnostics.log("engine migrate open slot" + slot);
    }

    private void verifyAndFinish() {
        if (web == null) { finish(); return; }
        // v37: re-verify the profile readback before marking this
        // slot migrated — a drifted/shared profile must not pass.
        if (!EngineProfiles.profileReadbackOk(web, this, slot)) {
            status.setText("znode could not confirm this agent's "
                + "separate profile, so migration was not saved. "
                + "Go back and try migrate again.");
            Diagnostics.log("engine migrate verify slot" + slot
                + " code=profile-readback-mismatch");
            return;
        }
        web.evaluateJavascript(HeadlessTeamEngine.POLL_JS, value -> {
            JSONObject o = HeadlessTeamEngine.parseJson(value);
            boolean composer = o != null && o.optBoolean("composer", false);
            boolean login = o != null && o.optBoolean("login", false);
            if (!composer || login) {
                status.setText("Not signed in yet — finish email + code "
                    + "sign-in above, wait for the chat box, then tap Done.");
                return;
            }
            // v35 identity guard: who actually signed in here?
            web.evaluateJavascript(EngineProfiles.NAME_SCRAPE_JS, nv -> {
                JSONObject n = HeadlessTeamEngine.parseJson(nv);
                String detected = n == null ? ""
                    : n.optString("name", "").trim();
                if (!SlotStore.isPlausibleAgentName(detected, slot))
                    detected = "";
                EngineProfiles.Identity state =
                    EngineProfiles.identityState(agentName, detected);
                if (state == EngineProfiles.Identity.MISMATCH) {
                    showMismatchDialog(detected);
                } else {
                    EngineProfiles.setDetectedName(this, slot, detected);
                    EngineProfiles.setMismatchOverridden(this, slot, false);
                    EngineProfiles.setMigrated(this, slot, true);
                    TopToast.show(this, state
                        == EngineProfiles.Identity.MATCH
                        ? agentName + " migrated ✓ identity verified — "
                            + "team replies stay inside the team room"
                        : agentName + " migrated — could not verify the "
                            + "name on this page, so check it is really "
                            + agentName, false);
                    finish();
                }
            });
        });
    }

    /** Wrong account signed into this section (phone evidence v34:
     *  javri/furi swapped). Offer go back, use anyway, or one-tap
     *  swap when the opposite section holds this agent. */
    private void showMismatchDialog(String detected) {
        SlotStore store = new SlotStore(this);
        int opposite = 0;
        for (int s2 = 1; s2 <= SlotStore.SLOT_COUNT; s2++) {
            if (s2 == slot || !EngineProfiles.migrated(this, s2)) continue;
            if (EngineProfiles.namesMatch(store.name(s2), detected)
                    && EngineProfiles.namesMatch(
                        EngineProfiles.detectedName(this, s2), agentName)) {
                opposite = s2; break;
            }
        }
        final int opp = opposite;
        android.app.AlertDialog.Builder b = Ui.builder(this)
            .setTitle("Wrong account?")
            .setMessage("This looks like " + detected + ", but this is "
                + agentName + "'s section. Team replies would be "
                + "labelled " + agentName + " while " + detected
                + " answers.")
            .setNegativeButton("Go back", (d, w) -> {
                // Record who is really here so Settings warns and
                // the opposite check can offer one-tap Swap.
                EngineProfiles.setDetectedName(this, slot, detected);
                EngineProfiles.setMismatchOverridden(this, slot, false);
                status.setText("Sign in with " + agentName
                    + "'s account above, then tap Done. (This section "
                    + "currently shows " + detected + ".)");
            })
            .setNeutralButton("Use anyway", (d, w) -> {
                EngineProfiles.setDetectedName(this, slot, detected);
                EngineProfiles.setMismatchOverridden(this, slot, true);
                EngineProfiles.setMigrated(this, slot, true);
                TopToast.show(this, "Using " + detected + " in "
                    + agentName + "'s section — you can swap or reset "
                    + "in Settings → Team engine", false);
                finish();
            });
        if (opp > 0) {
            b.setPositiveButton("Swap profiles", (d, w) -> {
                EngineProfiles.setDetectedName(this, slot, detected);
                EngineProfiles.setMigrated(this, slot, true);
                EngineProfiles.swapProfiles(this, slot, opp);
                WarmAgentCache.evict(slot);
                WarmAgentCache.evict(opp);
                TopToast.show(this, "Profiles swapped — " + agentName
                    + " and " + detected
                    + " are in their own sections now ✓", false);
                finish();
            });
        }
        b.show();
    }

    @Override public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override protected void onDestroy() {
        if (web != null) {
            try { web.stopLoading(); web.destroy(); }
            catch (Throwable ignored) { }
            web = null;
        }
        super.onDestroy();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
