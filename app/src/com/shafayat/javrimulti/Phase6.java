package com.shafayat.javrimulti;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Icon;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.CancellationSignal;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * v44 Phase 6 polish/security/reach. Bundled safe defaults:
 * everything opt-in/off by default except dynamic shortcuts and
 * team notifications (quiet-hours aware). Legacy slot processes
 * stay as fallback; normal UI is profile-first. No new server,
 * no auto-approve, no limit-dodging.
 */
public final class Phase6 {
    private Phase6() { }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("znode_phase6", Context.MODE_PRIVATE);
    }

    // ---------- pure helpers (fixture-tested) ----------

    public static String sha256Hex(String text) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256")
                .digest((text == null ? "" : text)
                    .getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format(Locale.US, "%02x", b));
            return sb.toString();
        } catch (Throwable e) { return ""; }
    }

    public static String pinHash(String salt, String pin) {
        return sha256Hex((salt == null ? "" : salt) + ":"
            + (pin == null ? "" : pin));
    }

    public static boolean pinMatches(String salt, String storedHash,
                                     String pin) {
        if (storedHash == null || storedHash.isEmpty() || pin == null)
            return false;
        String got = pinHash(salt, pin);
        // Constant-ish compare; PIN is a local app lock, not a vault.
        int diff = got.length() ^ storedHash.length();
        for (int i = 0; i < Math.min(got.length(), storedHash.length()); i++)
            diff |= got.charAt(i) ^ storedHash.charAt(i);
        return diff == 0;
    }

    /** PIN brute-force brake (v46): after 5 wrong tries, wait
     *  30s; each further wrong try adds 30s, capped at 5 min.
     *  Returns ms still to wait (0 = may try now). */
    public static long pinLockoutMs(int failedTries, long lastFailAt,
                                    long now) {
        if (failedTries < 5 || lastFailAt <= 0) return 0;
        long wait = Math.min(300_000L,
            30_000L * (failedTries - 4));
        return Math.max(0, lastFailAt + wait - now);
    }

    /** Shortcut labels must never be empty (Android throws). */
    public static String shortcutLabel(String name, String fallback) {
        String n = name == null ? "" : name.trim();
        if (!n.isEmpty()) return n;
        String f = fallback == null ? "" : fallback.trim();
        return f.isEmpty() ? "znode" : f;
    }

    public static boolean validPin(String pin) {
        return pin != null && pin.matches("\\d{4,8}");
    }

    /** Lock if enabled and backgrounded at least timeoutMs
     *  (timeout 0 = lock every return). Never lock before first
     *  unlock in this process when timeout allows a grace window
     *  only if backgroundAt is known. */
    public static boolean shouldLock(boolean enabled, long backgroundAt,
                                     long now, long timeoutMs) {
        if (!enabled) return false;
        if (backgroundAt <= 0) return true; // cold start
        return now - backgroundAt >= Math.max(0, timeoutMs);
    }

    /** Quiet window may wrap midnight (e.g. 22 -> 7). */
    public static boolean inQuietHours(int hour, int start, int end) {
        hour = ((hour % 24) + 24) % 24;
        start = ((start % 24) + 24) % 24;
        end = ((end % 24) + 24) % 24;
        if (start == end) return false;
        if (start < end) return hour >= start && hour < end;
        return hour >= start || hour < end;
    }

    public static String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024)
            return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024)
            return String.format(Locale.US, "%.1f MB",
                bytes / (1024.0 * 1024));
        return String.format(Locale.US, "%.2f GB",
            bytes / (1024.0 * 1024 * 1024));
    }

    public static String healthLabel(boolean named, boolean migrated,
                                     boolean mismatch) {
        // v45: decision extracted to Phase7 (fixture-tested).
        return Phase7.migrationLabel(named, migrated, mismatch);
    }

    // ---------- appearance / font (English only, v46) ----------

    /** Stored theme, normalised: legacy "light" (v44/v45)
     *  becomes Nord; unknown values become Dark. */
    public static String themeMode(Context ctx) {
        return Theme.normalizeMode(prefs(ctx).getString("theme", "dark"));
    }
    public static float fontScale(Context ctx) {
        return prefs(ctx).getFloat("fontScale", 1f);
    }

    public static boolean systemNight(Context ctx) {
        int night = ctx.getResources().getConfiguration().uiMode
            & Configuration.UI_MODE_NIGHT_MASK;
        return night == Configuration.UI_MODE_NIGHT_YES;
    }

    /** Palette actually painted right now: "dark" or "nord". */
    public static String resolvedTheme(Context ctx) {
        return Theme.resolveMode(themeMode(ctx), systemNight(ctx));
    }

    public static boolean isNord(Context ctx) {
        return Theme.NORD.equals(resolvedTheme(ctx));
    }

    public static boolean isSakuga(Context ctx) {
        return Theme.SAKUGA.equals(resolvedTheme(ctx));
    }

    /** v54 in-app "Reduce effects" (Appearance, persisted):
     *  Sakuga press translate only, no burst/SFX/spring. The
     *  system animator-duration-scale=0 setting is respected
     *  separately via Theme.reducedMotion. */
    public static boolean reduceEffects(Context ctx) {
        try {
            return prefs(ctx).getBoolean("reduceEffects", false);
        } catch (Throwable e) { return false; }
    }
    public static void setReduceEffects(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean("reduceEffects", on).apply();
    }

    /** Apply palette before activities load their static colours.
     *  Called from ZnodeApp.onCreate in every process. */
    public static void applyTheme(Context ctx) {
        try { Theme.apply(resolvedTheme(ctx)); } catch (Throwable ignored) { }
    }

    /** Font-size setting layered on the system font scale. */
    public static Context wrap(Context base) {
        try {
            float f = fontScale(base);
            if (f == 1f) return base;
            Configuration cfg = new Configuration(
                base.getResources().getConfiguration());
            cfg.fontScale = cfg.fontScale * f;
            return base.createConfigurationContext(cfg);
        } catch (Throwable e) { return base; }
    }

    // ---------- app lock ----------

    private static boolean lockShowing = false;
    // v55 sweep: if the lock dialog's activity dies (recreate /
    // process pressure) the static flag must not stick and
    // silently disable locking on the next activity.
    private static java.lang.ref.WeakReference<Activity>
        lockOwner = null;
    private static android.app.Dialog lockDialog = null;
    // v47 shared lock session across processes: persisted stamps
    // (commit, so a slot process sees Main's unlock immediately).
    private static long internalNavAt = 0;
    public static void noteInternalNav() {
        internalNavAt = System.currentTimeMillis();
    }
    // Foreground state for notification suppression (existing
    // team notifications only; no new types).
    private static boolean appForeground = false;
    private static String foregroundTeamId = "";
    private static int foregroundSlot = 0;
    public static void setForeground(boolean fg, String teamId) {
        appForeground = fg;
        foregroundTeamId = fg && teamId != null ? teamId : "";
        if (!fg) foregroundSlot = 0;
    }
    public static boolean appForeground() { return appForeground; }
    /** v57: agent page currently on screen (0 = home/team/none),
     *  for MuseWebEngine same-surface notification suppression. */
    public static void setForegroundSlot(int slot) {
        foregroundSlot = slot;
        if (slot > 0) appForeground = true;
    }
    public static int foregroundSlot() { return foregroundSlot; }

    public static boolean lockEnabled(Context ctx) {
        return prefs(ctx).getBoolean("lockEnabled", false)
            && !prefs(ctx).getString("pinHash", "").isEmpty();
    }
    public static boolean biometricEnabled(Context ctx) {
        return prefs(ctx).getBoolean("lockBiometric", true);
    }
    public static long lockTimeoutMs(Context ctx) {
        return prefs(ctx).getInt("lockTimeoutMin", 1) * 60_000L;
    }

    /** True when the lock dialog is (or is about to be) up, so
     *  delayed onboarding/deep-link UI must not cover it. */
    public static boolean lockDue(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return lockShowing || V47.lockDue(lockEnabled(ctx),
            p.getLong("lockBackgroundAt", 0),
            p.getLong("lockLastUnlockAt", 0),
            System.currentTimeMillis(), lockTimeoutMs(ctx),
            internalNavAt);
    }

    public static void noteBackground(Context ctx) {
        if (ctx == null) return;
        // Internal Main<->Agent navigation pauses one activity
        // while the next resumes: that is not backgrounding.
        if (System.currentTimeMillis() - internalNavAt < 2500L) return;
        prefs(ctx).edit().putLong("lockBackgroundAt",
            System.currentTimeMillis()).commit();
    }

    public static boolean biometricAvailable(Context ctx) {
        try {
            KeyguardManager km = (KeyguardManager)
                ctx.getSystemService(Context.KEYGUARD_SERVICE);
            if (km == null || !km.isDeviceSecure()) return false;
            if (Build.VERSION.SDK_INT >= 30) {
                BiometricManager bm = (BiometricManager)
                    ctx.getSystemService(Context.BIOMETRIC_SERVICE);
                return bm != null && bm.canAuthenticate(
                    BiometricManager.Authenticators.BIOMETRIC_WEAK)
                    == BiometricManager.BIOMETRIC_SUCCESS;
            }
            return true;
        } catch (Throwable e) { return false; }
    }

    /** Show lock if due. Safe to call from every activity resume;
     *  one dialog at a time, PIN always works, biometric optional. */
    public static void maybeLock(Activity act) {
        if (act == null || act.isFinishing() || act.isDestroyed())
            return;
        if (lockShowing) {
            Activity owner = lockOwner == null ? null
                : lockOwner.get();
            if (owner != null && !owner.isFinishing()
                    && !owner.isDestroyed()
                    && lockDialog != null && lockDialog.isShowing())
                return;
            // Stale lock from a dead activity: clear and re-lock.
            try {
                if (lockDialog != null) lockDialog.dismiss();
            } catch (Throwable ignored) { }
            lockShowing = false;
            lockOwner = null;
            lockDialog = null;
            V55.countSweepFix();
        }
        if (!lockDue(act)) return;
        lockShowing = true;
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(act, 20), dp(act, 16), dp(act, 20), dp(act, 8));
        TextView hint = new TextView(act);
        hint.setText("Enter your PIN");
        hint.setTextColor(Theme.MUTED);
        hint.setTextSize(14);
        col.addView(hint);
        EditText pin = new EditText(act);
        pin.setInputType(InputType.TYPE_CLASS_NUMBER
            | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        pin.setHint("••••");
        pin.setContentDescription("Enter your PIN");
        Ui.styleInput(pin);
        col.addView(pin);

        AlertDialog[] holder = new AlertDialog[1];
        Runnable unlock = () -> {
            prefs(act).edit().putLong("lockLastUnlockAt",
                System.currentTimeMillis()).commit();
            lockShowing = false;
            if (holder[0] != null) holder[0].dismiss();
        };
        AlertDialog.Builder b = Ui.builder(act)
            .setTitle("Unlock znode")
            .setView(col)
            .setCancelable(false)
            .setPositiveButton("Unlock", null);
        if (biometricEnabled(act) && biometricAvailable(act)) {
            b.setNeutralButton("Use fingerprint / face", null);
        }
        AlertDialog dialog = b.create();
        holder[0] = dialog;
        lockOwner = new java.lang.ref.WeakReference<>(act);
        lockDialog = dialog;
        dialog.setOnShowListener(d -> {
            Ui.styleDialog(dialog);
            Button ok = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            if (ok != null) {
                ok.setMinHeight(dp(act, 52));
                ok.setOnClickListener(v -> {
                    SharedPreferences p = prefs(act);
                    long wait = pinLockoutMs(
                        p.getInt("pinFails", 0),
                        p.getLong("pinLastFailAt", 0),
                        System.currentTimeMillis());
                    if (wait > 0) {
                        // Inline: TopToast hides behind dialogs.
                        pin.setError("Too many wrong PINs — wait "
                            + ((wait + 999) / 1000) + "s");
                        return;
                    }
                    String entered = pin.getText().toString().trim();
                    if (pinMatches(p.getString("pinSalt", ""),
                            p.getString("pinHash", ""), entered)) {
                        p.edit().putInt("pinFails", 0).apply();
                        unlock.run();
                    } else {
                        p.edit().putInt("pinFails",
                                p.getInt("pinFails", 0) + 1)
                            .putLong("pinLastFailAt",
                                System.currentTimeMillis()).apply();
                        pin.setText("");
                        pin.setError("Wrong PIN — try again");
                    }
                });
            }
            Button bio = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
            if (bio != null) {
                bio.setMinHeight(dp(act, 52));
                bio.setOnClickListener(v -> promptBiometric(act, unlock));
            }
            // Offer biometric immediately when enabled; PIN stays.
            if (biometricEnabled(act) && biometricAvailable(act))
                promptBiometric(act, unlock);
        });
        dialog.setOnDismissListener(d -> {
            lockShowing = false;
            lockOwner = null;
            lockDialog = null;
        });
        dialog.show();
    }

    private static void promptBiometric(Activity act, Runnable unlock) {
        try {
            BiometricPrompt prompt = new BiometricPrompt.Builder(act)
                .setTitle("Unlock znode")
                .setSubtitle("Use fingerprint or face, or enter your PIN")
                .setNegativeButton("Use PIN", act.getMainExecutor(),
                    (dialog, which) -> { })
                .build();
            prompt.authenticate(new CancellationSignal(),
                act.getMainExecutor(),
                new BiometricPrompt.AuthenticationCallback() {
                    @Override public void onAuthenticationSucceeded(
                            BiometricPrompt.AuthenticationResult result) {
                        act.runOnUiThread(unlock);
                    }
                });
        } catch (Throwable e) {
            Diagnostics.log("phase6 biometric failed: " + e);
        }
    }

    private static void setPin(Activity act, String pin, Runnable done) {
        byte[] saltBytes = new byte[16];
        new SecureRandom().nextBytes(saltBytes);
        StringBuilder salt = new StringBuilder();
        for (byte x : saltBytes)
            salt.append(String.format(Locale.US, "%02x", x));
        prefs(act).edit()
            .putString("pinSalt", salt.toString())
            .putString("pinHash", pinHash(salt.toString(), pin))
            .putBoolean("lockEnabled", true)
            .putLong("lockLastUnlockAt", System.currentTimeMillis())
            .commit();
        if (done != null) done.run();
    }

    // ---------- notifications / badges / quiet hours ----------

    public static boolean notificationsEnabled(Context ctx) {
        return prefs(ctx).getBoolean("notifEnabled", true);
    }
    public static boolean quietEnabled(Context ctx) {
        return prefs(ctx).getBoolean("quietEnabled", false);
    }
    public static boolean inQuietNow(Context ctx) {
        if (!quietEnabled(ctx)) return false;
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        return inQuietHours(hour,
            prefs(ctx).getInt("quietStart", 22),
            prefs(ctx).getInt("quietEnd", 7));
    }
    public static int badgeCount(Context ctx) {
        return prefs(ctx).getInt("badgeCount", 0);
    }
    public static void clearBadge(Context ctx) {
        prefs(ctx).edit().putInt("badgeCount", 0).apply();
    }

    /** Grouped team notification. Quiet hours = silent low channel;
     *  badge count rides on the summary (launcher permitting). */
    public static void notifyTeam(Context ctx, String teamId,
                                  String teamName, String text,
                                  boolean blocked) {
        if (ctx == null || !notificationsEnabled(ctx)) return;
        boolean sameTeam = appForeground && teamId != null
            && teamId.equals(foregroundTeamId);
        if (V47.notifySuppress(appForeground, sameTeam, blocked)) {
            Diagnostics.log("notify suppressed foreground blocked="
                + blocked + " sameTeam=" + sameTeam);
            return;
        }
        try {
            NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null || !nm.areNotificationsEnabled()) return;
            if (Build.VERSION.SDK_INT >= 33
                    && ctx.checkSelfPermission(
                        "android.permission.POST_NOTIFICATIONS")
                        != android.content.pm.PackageManager
                            .PERMISSION_GRANTED) {
                Diagnostics.log("notify blocked code=permission");
                return;
            }
            boolean quiet = inQuietNow(ctx);
            String channel = quiet ? "znode_team_quiet" : "znode_team";
            nm.createNotificationChannel(new NotificationChannel(
                "znode_team", "Team updates",
                NotificationManager.IMPORTANCE_DEFAULT));
            nm.createNotificationChannel(new NotificationChannel(
                "znode_team_quiet", "Team updates (quiet)",
                NotificationManager.IMPORTANCE_LOW));
            int badge = badgeCount(ctx) + 1;
            prefs(ctx).edit().putInt("badgeCount", badge).apply();

            Intent open = new Intent(ctx, MainActivity.class);
            open.putExtra("openTab", "team");
            if (teamId != null) open.putExtra("openTeamId", teamId);
            open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(ctx,
                ("team" + teamId).hashCode(), open,
                PendingIntent.FLAG_UPDATE_CURRENT
                    | PendingIntent.FLAG_IMMUTABLE);
            String title = (blocked ? "Needs you: " : "Team update: ")
                + (teamName == null || teamName.isEmpty()
                    ? "znode team" : teamName);
            Notification n = new Notification.Builder(ctx, channel)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setGroup("znode_teams")
                .setNumber(badge)
                .build();
            nm.notify(("team" + teamId + text).hashCode(), n);
            Notification summary = new Notification.Builder(ctx, channel)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("znode teams")
                .setContentText(badge + " update(s)")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setGroup("znode_teams")
                .setGroupSummary(true)
                .setNumber(badge)
                .build();
            nm.notify(0x7a6e6f64, summary);
        } catch (Throwable e) {
            Diagnostics.log("phase6 notify failed: " + e);
        }
    }

    // ---------- dynamic shortcuts ----------

    public static int refreshShortcuts(Context ctx, SlotStore store,
                                       TeamStore teams) {
        try {
            ShortcutManager sm = (ShortcutManager)
                ctx.getSystemService(Context.SHORTCUT_SERVICE);
            if (sm == null || store == null) return 0;
            int max = Math.max(1, sm.getMaxShortcutCountPerActivity());
            List<ShortcutInfo> list = new ArrayList<>();
            for (int s = 1; s <= SlotStore.SLOT_COUNT
                    && list.size() < max; s++) {
                if (!store.isNamedAgent(s)) continue;
                Intent i = new Intent(ctx, MainActivity.class);
                i.setAction(Intent.ACTION_VIEW);
                i.putExtra("openSlot", s);
                list.add(new ShortcutInfo.Builder(ctx, "agent_" + s)
                    .setShortLabel(shortcutLabel(store.name(s), "Agent " + s))
                    .setLongLabel("Open " + shortcutLabel(store.name(s), "Agent " + s))
                    .setIcon(Icon.createWithResource(ctx,
                        R.mipmap.ic_launcher))
                    .setIntent(i)
                    .build());
            }
            if (teams != null) {
                JSONArray arr = teams.teams();
                for (int k = 0; k < arr.length()
                        && list.size() < max; k++) {
                    JSONObject team = arr.optJSONObject(k);
                    if (team == null) continue;
                    String id = team.optString("id", "");
                    String name = team.optString("name", "Team");
                    if (id.isEmpty()) continue;
                    Intent i = new Intent(ctx, MainActivity.class);
                    i.setAction(Intent.ACTION_VIEW);
                    i.putExtra("openTab", "team");
                    i.putExtra("openTeamId", id);
                    list.add(new ShortcutInfo.Builder(ctx, "team_" + id)
                        .setShortLabel(shortcutLabel(name, "Team"))
                        .setLongLabel("Open team " + shortcutLabel(name, "Team"))
                        .setIcon(Icon.createWithResource(ctx,
                            R.mipmap.ic_launcher))
                        .setIntent(i)
                        .build());
                }
            }
            sm.setDynamicShortcuts(list);
            return list.size();
        } catch (Throwable e) {
            Diagnostics.log("phase6 shortcuts failed: " + e);
            return 0;
        }
    }

    public static boolean requestPinShortcut(Context ctx, String id) {
        try {
            ShortcutManager sm = (ShortcutManager)
                ctx.getSystemService(Context.SHORTCUT_SERVICE);
            if (sm == null || !sm.isRequestPinShortcutSupported())
                return false;
            for (ShortcutInfo info : sm.getDynamicShortcuts()) {
                if (info.getId().equals(id))
                    return sm.requestPinShortcut(info, null);
            }
        } catch (Throwable ignored) { }
        return false;
    }

    // ---------- login health & storage ----------

    public static long dirSize(File f) {
        if (f == null || !f.exists()) return 0;
        if (f.isFile()) return f.length();
        long total = 0;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) total += dirSize(k);
        return total;
    }

    /** WebView storage dirs for one legacy slot (suffix slotN).
     *  Profile storage is shared app_webview; reported separately,
     *  never guessed per-agent. */
    public static List<File> slotWebDirs(Context ctx, int slot) {
        List<File> out = new ArrayList<>();
        File data = ctx.getDataDir();
        String[] names = {
            "app_webview_slot" + slot,
            "app_webview_slot" + slot + "_cache",
        };
        for (String n : names) {
            File f = new File(data, n);
            if (f.exists()) out.add(f);
        }
        return out;
    }

    public static long slotStorageBytes(Context ctx, int slot) {
        long total = 0;
        for (File f : slotWebDirs(ctx, slot)) total += dirSize(f);
        return total;
    }

    public static long sharedProfileBytes(Context ctx) {
        return dirSize(new File(ctx.getDataDir(), "app_webview"));
    }

    private static long deleteCacheDirs(File root) {
        if (root == null || !root.exists()) return 0;
        long freed = 0;
        File[] kids = root.listFiles();
        if (kids == null) return 0;
        for (File k : kids) {
            String n = k.getName();
            if (k.isDirectory() && (n.equals("Cache")
                    || n.equals("Code Cache") || n.equals("GPUCache")
                    || n.equals("cache"))) {
                freed += dirSize(k);
                deleteTree(k);
            } else if (k.isDirectory()) {
                freed += deleteCacheDirs(k);
            }
        }
        return freed;
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        try { f.delete(); } catch (Throwable ignored) { }
    }

    private static void deleteContents(File dir) {
        if (dir == null) return;
        File[] kids = dir.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
    }

    /** Clear caches only — cookies/logins/local storage untouched. */
    public static long clearCaches(Context ctx, int slot) {
        long freed = 0;
        try {
            // Contents only: deleting the cache dir itself can
            // break later getCacheDir() callers (v46 audit).
            File cache = ctx.getCacheDir();
            freed += dirSize(cache);
            deleteContents(cache);
            File ext = ctx.getExternalCacheDir();
            if (ext != null) {
                freed += dirSize(ext);
                deleteContents(ext);
            }
            if (slot >= 1) {
                for (File f : slotWebDirs(ctx, slot))
                    freed += deleteCacheDirs(f);
            } else {
                freed += deleteCacheDirs(
                    new File(ctx.getDataDir(), "app_webview"));
                for (int s = 1; s <= SlotStore.SLOT_COUNT; s++)
                    for (File f : slotWebDirs(ctx, s))
                        freed += deleteCacheDirs(f);
            }
        } catch (Throwable e) {
            Diagnostics.log("phase6 clear cache failed: " + e);
        }
        return freed;
    }

    public static String healthLine(Context ctx, SlotStore store, int slot) {
        boolean named = store.isNamedAgent(slot);
        boolean migrated = EngineProfiles.migrated(ctx, slot);
        boolean mismatch = named && EngineProfiles.identityMismatch(
            ctx, slot, store.name(slot));
         int pct = UsageStore.get(ctx, slot).percent;
        String usage = pct >= 0 ? pct + "% used" : "usage --%";
        return store.name(slot) + " — "
            + healthLabel(named, migrated, mismatch)
            + " · " + usage
            + " · legacy storage "
            + formatBytes(slotStorageBytes(ctx, slot));
    }

    static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }

    // ---------- settings sheets ----------

    private static TextView body(Activity act, String text) {
        TextView t = new TextView(act);
        t.setText(text);
        t.setTextColor(Theme.MUTED);
        t.setTextSize(14);
        t.setLineSpacing(0, 1.35f);
        t.setPadding(0, dp(act, 6), 0, dp(act, 6));
        return t;
    }

    private static Button action(Activity act, String label,
                                 View.OnClickListener click) {
        Button b = new Button(act);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Theme.TEXT);
        b.setTextSize(15);
        b.setMinHeight(dp(act, 52));
        b.setContentDescription(label);
        if (SakugaUi.on()) {
            b.setBackground(SakugaUi.panel(act, Theme.SAKUGA_CARD));
            b.setPadding(dp(act, 16), dp(act, 12), dp(act, 21),
                dp(act, 17));
            SakugaUi.attachPressOnly(b);
        } else {
            b.setBackground(Ui.ripple(act,
                Ui.rounded(act, Theme.CARD, 16, Theme.BORDER)));
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(act, 6), 0, 0);
        b.setLayoutParams(lp);
        b.setOnClickListener(click);
        return b;
    }

    private static android.app.Dialog sheet(Activity act, String title,
                                            String subtitle,
                                            LinearLayout content) {
        LinearLayout col = Ui.sheetColumn(act, title, subtitle);
        ScrollView scroll = new ScrollView(act);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(content);
        col.addView(scroll);
        return Ui.showSheet(act, col);
    }

    private static LinearLayout column(Activity act) {
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, dp(act, 8), 0, 0);
        return col;
    }

    private static void pick(Activity act, String title, String[] labels,
                             int current,
                             java.util.function.IntConsumer chosen) {
        Ui.builder(act).setTitle(title)
            .setSingleChoiceItems(labels, current, (d, which) -> {
                d.dismiss();
                chosen.accept(which);
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    public static void showLockSheet(Activity act, Runnable refresh) {
        LinearLayout col = column(act);
        boolean on = lockEnabled(act);
        col.addView(body(act, on
            ? "App lock is ON. PIN is stored only as a salted hash "
                + "on this phone."
            : "App lock is OFF (default). Set a 4–8 digit PIN to "
                + "turn it on; fingerprint/face can unlock too when "
                + "this phone supports it."));
        col.addView(body(act, "Biometric: "
            + (biometricAvailable(act) ? "available" : "not available")
            + " · lock after " + prefs(act).getInt("lockTimeoutMin", 1)
            + " minute(s) away"));
        android.app.Dialog[] holder = new android.app.Dialog[1];
        col.addView(action(act, on ? "Change PIN" : "Set PIN & turn on",
            v -> {
                if (holder[0] != null) holder[0].dismiss();
                promptNewPin(act, () -> {
                    TopToast.show(act, "App lock on", false);
                    if (refresh != null) refresh.run();
                });
            }));
        if (on) {
            col.addView(action(act,
                "Fingerprint/face unlock: "
                    + (biometricEnabled(act) ? "on" : "off"),
                v -> {
                    prefs(act).edit().putBoolean("lockBiometric",
                        !biometricEnabled(act)).apply();
                    if (holder[0] != null) holder[0].dismiss();
                    showLockSheet(act, refresh);
                }));
            col.addView(action(act, "Lock timing", v -> {
                String[] labels = {"Every return", "After 1 minute",
                    "After 5 minutes", "After 15 minutes"};
                int[] mins = {0, 1, 5, 15};
                int cur = 1;
                for (int i = 0; i < mins.length; i++)
                    if (mins[i] == prefs(act).getInt("lockTimeoutMin", 1))
                        cur = i;
                pick(act, "Lock timing", labels, cur, which -> {
                    prefs(act).edit()
                        .putInt("lockTimeoutMin", mins[which]).apply();
                    if (holder[0] != null) holder[0].dismiss();
                    showLockSheet(act, refresh);
                });
            }));
            col.addView(action(act, "Turn app lock off", v ->
                Ui.builder(act).setTitle("Turn app lock off?")
                    .setMessage("Anyone with this phone could open "
                        + "znode and your agents.")
                    .setPositiveButton("Turn off", (d, w) -> {
                        prefs(act).edit()
                            .putBoolean("lockEnabled", false)
                            .remove("pinHash").remove("pinSalt").apply();
                        if (holder[0] != null) holder[0].dismiss();
                        if (refresh != null) refresh.run();
                    })
                    .setNegativeButton("Cancel", null).show()));
        }
        holder[0] = sheet(act, "App lock",
            "PIN + optional fingerprint/face", col);
    }

    private static void promptNewPin(Activity act, Runnable done) {
        LinearLayout col = column(act);
        EditText pin = new EditText(act);
        pin.setHint("New PIN (4–8 digits)");
        pin.setInputType(InputType.TYPE_CLASS_NUMBER
            | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        Ui.styleInput(pin);
        col.addView(pin);
        EditText again = new EditText(act);
        again.setHint("Repeat PIN");
        again.setInputType(InputType.TYPE_CLASS_NUMBER
            | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        Ui.styleInput(again);
        col.addView(again);
        AlertDialog dialog = Ui.builder(act).setTitle("Set PIN")
            .setView(col)
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
            .create();
        dialog.setOnShowListener(d -> {
            Ui.styleDialog(dialog);
            Button ok = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            if (ok != null) ok.setOnClickListener(v -> {
                String a = pin.getText().toString().trim();
                String b = again.getText().toString().trim();
                if (!validPin(a)) {
                    pin.setError("PIN must be 4–8 digits");
                    return;
                }
                if (!a.equals(b)) {
                    again.setError("PINs do not match");
                    return;
                }
                setPin(act, a, done);
                dialog.dismiss();
            });
        });
        dialog.show();
    }

    public static void showAppearanceSheet(Activity act) {
        LinearLayout col = column(act);
        col.addView(body(act, "Theme: " + Theme.modeLabel(themeMode(act))
            + (Theme.SYSTEM.equals(themeMode(act))
                ? " (now " + Theme.modeLabel(resolvedTheme(act)) + ")"
                : "")
            + " · Font: " + Math.round(fontScale(act) * 100) + "%"));
        col.addView(body(act, "Dark is the znode logo palette. "
            + "Nord is a soft light theme. Sakuga \u00b7 Ocean Soda "
            + "is a manga-panel theme with soda paper, ink borders "
            + "and coral/ocean accents. System follows your "
            + "phone: dark mode \u2192 Dark, light mode \u2192 Nord. "
            + "Picking a theme applies it right away."));
        android.app.Dialog[] holder = new android.app.Dialog[1];
        col.addView(action(act,
            "Theme: Dark / Nord / Sakuga \u00b7 Ocean Soda / System",
            v -> {
            String[] labels = {"Dark", "Nord (soft light)",
                "Sakuga \u00b7 Ocean Soda",
                "System (Dark / Nord)"};
            String[] vals = {Theme.DARK, Theme.NORD, Theme.SAKUGA,
                Theme.SYSTEM};
            int cur = 0;
            for (int i = 0; i < vals.length; i++)
                if (vals[i].equals(themeMode(act))) cur = i;
            pick(act, "Theme", labels, cur, which -> {
                prefs(act).edit().putString("theme", vals[which]).apply();
                applyTheme(act);
                if (holder[0] != null) holder[0].dismiss();
                act.recreate();
            });
        }));
        col.addView(action(act, "Font size", v -> {
            String[] labels = {"Small 90%", "Normal 100%",
                "Large 115%", "Extra large 130%"};
            float[] vals = {0.9f, 1f, 1.15f, 1.3f};
            int cur = 1;
            for (int i = 0; i < vals.length; i++)
                if (Math.abs(vals[i] - fontScale(act)) < 0.01f) cur = i;
            pick(act, "Font size", labels, cur, which -> {
                prefs(act).edit().putFloat("fontScale", vals[which]).apply();
                if (holder[0] != null) holder[0].dismiss();
                act.recreate();
            });
        }));
        // v54 Reduce effects toggle (persisted; Sakuga motion).
        LinearLayout fxRow = new LinearLayout(act);
        fxRow.setOrientation(LinearLayout.HORIZONTAL);
        fxRow.setGravity(Gravity.CENTER_VERTICAL);
        fxRow.setMinimumHeight(dp(act, 56));
        fxRow.setPadding(dp(act, 16), dp(act, 10), dp(act, 16),
            dp(act, 10));
        if (SakugaUi.on())
            fxRow.setBackground(SakugaUi.panel(act,
                Theme.SAKUGA_CARD));
        LinearLayout fxTexts = new LinearLayout(act);
        fxTexts.setOrientation(LinearLayout.VERTICAL);
        fxTexts.setLayoutParams(new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView fxTitle = new TextView(act);
        fxTitle.setText("Reduce effects");
        fxTitle.setTextColor(Theme.TEXT);
        fxTitle.setTextSize(16);
        fxTexts.addView(fxTitle);
        TextView fxSub = new TextView(act);
        fxSub.setText("Sakuga buttons press only \u2014 no burst, "
            + "sound-effect pop or spring. Your phone's animator "
            + "setting is always respected too.");
        fxSub.setTextColor(Theme.MUTED);
        fxSub.setTextSize(13);
        fxSub.setLineSpacing(0, 1.3f);
        fxTexts.addView(fxSub);
        fxRow.addView(fxTexts);
        android.widget.Switch fxSwitch = new android.widget.Switch(act);
        fxSwitch.setChecked(reduceEffects(act));
        Ui.styleSwitch(fxSwitch);
        fxSwitch.setContentDescription("Reduce effects");
        fxSwitch.setOnCheckedChangeListener((btn, checked) -> {
            setReduceEffects(act, checked);
            TopToast.show(act, checked
                ? "Reduce effects on \u2014 press only"
                : "Reduce effects off \u2014 full Sakuga motion",
                false);
        });
        fxRow.addView(fxSwitch);
        fxRow.setOnClickListener(v ->
            fxSwitch.setChecked(!fxSwitch.isChecked()));
        LinearLayout.LayoutParams fxLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        fxLp.setMargins(0, dp(act, 6), 0, 0);
        fxRow.setLayoutParams(fxLp);
        col.addView(fxRow);
        holder[0] = sheet(act, "Appearance",
            "Dark / Nord / Sakuga \u00b7 Ocean Soda / System theme, "
            + "font size, reduce effects", col);
    }

    public static void showNotificationsSheet(Activity act) {
        LinearLayout col = column(act);
        boolean androidPerm = Build.VERSION.SDK_INT < 33
            || act.checkSelfPermission(
                "android.permission.POST_NOTIFICATIONS")
                == android.content.pm.PackageManager
                    .PERMISSION_GRANTED;
        col.addView(body(act, "Team finished/blocked + agent question/approval/finished notifications (generic text only, tap opens exact chat; znode never approves or answers), "
            + "grouped together. Badge count: " + badgeCount(act)
            + " (launcher permitting)."
            + (notificationsEnabled(act) && !androidPerm
                ? "\nAndroid notification permission is OFF, so "
                    + "nothing can show yet — tap the row below "
                    + "to allow it."
                : "")));
        android.app.Dialog[] holder = new android.app.Dialog[1];
        col.addView(action(act, "Team notifications: "
            + (notificationsEnabled(act)
                ? (androidPerm ? "on"
                    : "on (Android permission off — tap to allow)")
                : "off"), v -> {
                if (notificationsEnabled(act) && !androidPerm
                        && Build.VERSION.SDK_INT >= 33) {
                    act.requestPermissions(new String[]{
                        "android.permission.POST_NOTIFICATIONS"},
                        4711);
                    if (holder[0] != null) holder[0].dismiss();
                    showNotificationsSheet(act);
                    return;
                }
                boolean turningOn = !notificationsEnabled(act);
                prefs(act).edit().putBoolean("notifEnabled",
                    turningOn).apply();
                if (turningOn && Build.VERSION.SDK_INT >= 33
                        && act.checkSelfPermission(
                            "android.permission.POST_NOTIFICATIONS")
                            != android.content.pm.PackageManager
                                .PERMISSION_GRANTED) {
                    act.requestPermissions(new String[]{
                        "android.permission.POST_NOTIFICATIONS"}, 4711);
                }
                if (holder[0] != null) holder[0].dismiss();
                showNotificationsSheet(act);
            }));
        col.addView(action(act, "Quiet hours: "
            + (quietEnabled(act)
                ? prefs(act).getInt("quietStart", 22) + ":00–"
                    + prefs(act).getInt("quietEnd", 7) + ":00"
                : "off"), v -> {
                prefs(act).edit().putBoolean("quietEnabled",
                    !quietEnabled(act)).apply();
                if (holder[0] != null) holder[0].dismiss();
                showNotificationsSheet(act);
            }));
        col.addView(action(act, "Quiet start hour", v ->
            pickHour(act, "Quiet start",
                prefs(act).getInt("quietStart", 22), h -> {
                    prefs(act).edit().putInt("quietStart", h)
                        .putBoolean("quietEnabled", true).apply();
                    if (holder[0] != null) holder[0].dismiss();
                    showNotificationsSheet(act);
                })));
        col.addView(action(act, "Quiet end hour", v ->
            pickHour(act, "Quiet end",
                prefs(act).getInt("quietEnd", 7), h -> {
                    prefs(act).edit().putInt("quietEnd", h)
                        .putBoolean("quietEnabled", true).apply();
                    if (holder[0] != null) holder[0].dismiss();
                    showNotificationsSheet(act);
                })));
        col.addView(action(act, "Clear badge count", v -> {
            clearBadge(act);
            TopToast.show(act, "Badge cleared", false);
            if (holder[0] != null) holder[0].dismiss();
            showNotificationsSheet(act);
        }));
        holder[0] = sheet(act, "Notifications",
            "Grouped, quiet-hours aware", col);
    }

    private static void pickHour(Activity act, String title, int cur,
                                 java.util.function.IntConsumer chosen) {
        String[] labels = new String[24];
        for (int i = 0; i < 24; i++)
            labels[i] = String.format(Locale.US, "%02d:00", i);
        pick(act, title, labels, cur, chosen);
    }

    public static void showShortcutsSheet(Activity act, SlotStore store,
                                          TeamStore teams) {
        int count = refreshShortcuts(act, store, teams);
        LinearLayout col = column(act);
        col.addView(body(act, count + " dynamic shortcut(s) set — "
            + "long-press the znode icon on your home screen. "
            + "Tap one below to pin it (launcher permitting)."));
        android.app.Dialog[] holder = new android.app.Dialog[1];
        for (int s = 1; s <= SlotStore.SLOT_COUNT; s++) {
            if (!store.isNamedAgent(s)) continue;
            final int slot = s;
            col.addView(action(act, "Pin " + store.name(slot), v -> {
                boolean ok = requestPinShortcut(act, "agent_" + slot);
                TopToast.show(act, ok ? "Pin requested"
                    : "Launcher does not allow pinning here", false);
            }));
        }
        if (teams != null) {
            JSONArray arr = teams.teams();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject team = arr.optJSONObject(i);
                if (team == null) continue;
                String id = team.optString("id", "");
                String name = team.optString("name", "Team");
                if (id.isEmpty()) continue;
                col.addView(action(act, "Pin team " + name, v -> {
                    boolean ok = requestPinShortcut(act, "team_" + id);
                    TopToast.show(act, ok ? "Pin requested"
                        : "Launcher does not allow pinning here", false);
                }));
            }
        }
        holder[0] = sheet(act, "Shortcuts",
            "Agents and teams from the home screen", col);
    }

    public static void showHealthSheet(Activity act, SlotStore store) {
        LinearLayout col = column(act);
        col.addView(body(act, "Profile-first: team chat uses "
            + "migrated profiles. Legacy slot screens stay as "
            + "fallback (Developer toggle) until every agent is "
            + "migrated — slot processes are not removed yet."));
        for (int s = 1; s <= SlotStore.SLOT_COUNT; s++)
            col.addView(body(act, "• " + healthLine(act, store, s)));
        col.addView(body(act, "Shared profile storage: "
            + formatBytes(sharedProfileBytes(act))
            + " · app cache: "
            + formatBytes(dirSize(act.getCacheDir()))));
        android.app.Dialog[] holder = new android.app.Dialog[1];
        col.addView(action(act, "Clear caches (logins kept)", v ->
            Ui.builder(act).setTitle("Clear caches?")
                .setMessage("Removes WebView/app caches only. "
                    + "Cookies, logins and local storage are kept, "
                    + "so agents stay signed in.")
                .setPositiveButton("Clear caches", (d, w) -> {
                    new Thread(() -> {
                        long freed = clearCaches(act, 0);
                        act.runOnUiThread(() -> {
                            TopToast.show(act, "Freed "
                                + formatBytes(freed), false);
                            if (holder[0] != null) holder[0].dismiss();
                            showHealthSheet(act, store);
                        });
                    }).start();
                })
                .setNegativeButton("Cancel", null).show()));
        holder[0] = sheet(act, "Login health & storage",
            "Per-agent login state and storage", col);
    }

    // ---------- onboarding ----------

    public static boolean onboardingSeen(Context ctx) {
        return prefs(ctx).getBoolean("onboardingSeen", false);
    }

    public static void maybeOnboard(Activity act, SlotStore store,
                                    Runnable addAgent) {
        boolean anyAgent = false;
        for (int s = 1; s <= SlotStore.SLOT_COUNT; s++)
            if (store.isNamedAgent(s)) anyAgent = true;
        // v45: fresh-install vs existing-user decision in Phase7.
        String action = Phase7.onboardingAction(
            onboardingSeen(act), anyAgent);
        if ("hidden".equals(action)) return;
        if ("mark-seen-existing".equals(action)) {
            prefs(act).edit().putBoolean("onboardingSeen", true).apply();
            return;
        }
        showOnboarding(act, addAgent);
    }

    public static void showOnboarding(Activity act, Runnable addAgent) {
        LinearLayout col = column(act);
        col.addView(body(act, "Welcome to znode — up to 6 Muse "
            + "accounts in one app, each kept apart, with team "
            + "chats between them."));
        col.addView(body(act, "1. Tap + → Add agent, sign in with "
            + "email + code (Google sign-in is blocked in in-app "
            + "browsers).\n"
            + "2. Add a second agent, then + → Make team.\n"
            + "3. Settings → Team engine: sign in once per agent "
            + "so team replies arrive without screen jumping.\n"
            + "4. Everything is free, on this phone only. "
            + "Guides in Settings explain the rest."));
        android.app.Dialog[] holder = new android.app.Dialog[1];
        col.addView(action(act, "Add agent", v -> {
            prefs(act).edit().putBoolean("onboardingSeen", true).apply();
            if (holder[0] != null) holder[0].dismiss();
            if (addAgent != null) addAgent.run();
        }));
        col.addView(action(act, "Later", v -> {
            prefs(act).edit().putBoolean("onboardingSeen", true).apply();
            if (holder[0] != null) holder[0].dismiss();
        }));
        holder[0] = sheet(act, "Welcome guide",
            "Free · no server · install-over updates keep logins", col);
        // Any dismissal (Back/outside tap) counts as seen, so a
        // fresh user is not re-nagged every cold start.
        holder[0].setOnDismissListener(d ->
            prefs(act).edit().putBoolean("onboardingSeen", true).apply());
    }

}
