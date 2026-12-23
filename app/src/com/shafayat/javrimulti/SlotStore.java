package com.shafayat.javrimulti;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;

import java.io.File;

/** Slot names/roles/colors. Only the main process writes prefs; values are
 *  passed to slot processes via Intent extras (SharedPreferences is not
 *  multi-process safe). Avatar image files live in filesDir/avatars/ and are
 *  shared by file path (same UID across processes): slot processes may write
 *  the auto-grabbed pic, main process writes the gallery-picked pic. */
public class SlotStore {
    public static final int SLOT_COUNT = 6;
    // Blue / gray shades only, no rainbow. Theme-aware (v46):
    // the old white/silver shades vanished on the Nord light
    // background, and static capture went stale after a theme
    // change in the same process.
    public static int[] palette() {
        if (Theme.SAKUGA_ON) {
            // Ocean/coral/ink family; no white/silver (would
            // vanish on soda paper). Initial-letter contrast is
            // picked per luminance in AvatarView.
            return new int[]{
                Theme.SAKUGA_OCEAN,
                Theme.SAKUGA_OCEAN_TEXT_BG,
                Theme.SAKUGA_CORAL,
                Theme.SAKUGA_MUTED,
                0xFF38BDF8, // sky
                Theme.SAKUGA_INK,
            };
        }
        if (Theme.NORD_ON) {
            return new int[]{
                0xFF4C6A92, // nord blue
                0xFF5E81AC, // nord9
                0xFF3B5B7E, // deep nord blue
                0xFF4C566A, // nord3 slate
                0xFF6B7A90, // silver slate
                0xFF2E3440, // nord0
            };
        }
        return new int[]{
            Theme.ACCENT,       // znode blue (logo node dot)
            Theme.ACCENT_LIGHT, // light blue
            0xFF1B26B8,         // deep blue
            0xFFF5F5F7,         // white
            0xFFA7A7B3,         // silver gray
            0xFF5A5A6E,         // slate gray
        };
    }
    public static final String[] PALETTE_NAMES =
        {"Znode Blue", "Light Blue", "Deep Blue", "Slate", "Silver", "Dark Slate"};

    private final Context ctx;
    private final SharedPreferences prefs;

    public SlotStore(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        prefs = ctx.getSharedPreferences("slots", Context.MODE_PRIVATE);
    }

    /** Display name: manual edit wins, else name fetched from the Muse
     *  page (identity file written by the slot process), else "Slot N". */
    public String name(int slot) {
        // Single source of truth, same order everywhere (home, top bar, Team):
        // manual edit > fetched identity name > "Slot N".
        if (nameIsManual(slot)) {
            String manual = prefs.getString("name" + slot, "");
            if (manual != null && !manual.trim().isEmpty()) return manual.trim();
        }
        String fetched = fetchedName(slot);
        if (fetched != null && !fetched.isEmpty()) return fetched;
        return "Slot " + slot;
    }

    /** True when this slot holds a real, identified agent: a manual name
     *  or a name fetched from the Muse page after login. A slot that was
     *  merely opened (e.g. sitting on the login page, still "Slot N") is
     *  NOT a named agent — v8 uses this for "online" status, team member
     *  count/chips and "Add agent" rows. */
    public boolean isNamedAgent(int slot) {
        return !name(slot).equalsIgnoreCase("Slot " + slot);
    }

    public boolean nameIsManual(int slot) {
        if (prefs.getBoolean("nameManual" + slot, false)) return true;
        // Legacy v3/v4 manual names were stored without the manual flag;
        // fetched names live in the identity file, never in prefs, so a
        // non-default stored name is always the user's own choice.
        String stored = prefs.getString("name" + slot, "");
        return stored != null && !stored.trim().isEmpty()
            && !stored.trim().equalsIgnoreCase("Slot " + slot);
    }

    /** Identity file written by the slot process after a successful grab. */
    public File identityFile(int slot) {
        File d = new File(ctx.getFilesDir(), "identity");
        if (!d.exists()) d.mkdirs();
        return new File(d, "slot" + slot + ".json");
    }

    // v47 identity cache keyed by file mtime+length: name() is
    // called per row/rail/chip on every rebuild.
    private static final java.util.Map<Integer, String[]> NAME_CACHE =
        new java.util.HashMap<>();
    public String fetchedName(int slot) {
        try {
            File f = identityFile(slot);
            String key = f.lastModified() + "|" + f.length();
            synchronized (NAME_CACHE) {
                String[] hit = NAME_CACHE.get(slot);
                if (hit != null && key.equals(hit[0]))
                    return hit[1].isEmpty() ? null : hit[1];
            }
            String text = TeamStore.readFile(f);
            if (text == null) return null;
            String n = text == null ? ""
                : new org.json.JSONObject(text).optString("name", "").trim();
            String out = isPlausibleAgentName(n, slot) ? n : null;
            synchronized (NAME_CACHE) {
                NAME_CACHE.put(slot, new String[]{
                    f.lastModified() + "|" + f.length(),
                    out == null ? "" : out});
            }
            return out;
        } catch (Throwable e) {
            return null;
        }
    }

    // Status/UI words that appear near the Muse avatar and must never be
    // taken as the agent's name (v5 grabbed "Idle" into the slot top bar).
    private static final java.util.Set<String> NAME_BLACKLIST =
        new java.util.HashSet<>(java.util.Arrays.asList(
            "idle", "working", "thinking", "warming up", "online", "offline",
            "muse", "message", "send", "stop", "home", "goals", "feed",
            "settings", "log in", "sign in", "login", "sign up", "signup",
            "loading", "typing", "active", "away", "busy", "available",
            "ready", "connected", "disconnected", "new chat", "chats",
            "spaces", "library", "tasks", "ideas", "search", "profile",
            "account", "menu", "close", "back", "cancel", "save", "edit",
            "share", "copy", "retry", "error", "unknown", "agent",
            "assistant", "you", "me", "user", "owner", "is warming up",
            "is working", "is thinking", "is idle", "please wait",
            "active recently", "tap to open muse", "customize my feed"));

    /** Why a name candidate was rejected, or null if it is a plausible
     *  agent name. Used for diagnostics; isPlausibleAgentName wraps it. */
    public static String nameRejectReason(String n, int slot) {
        if (n == null) return "null";
        String t = n.trim();
        if (t.length() < 1) return "empty";
        if (t.length() > 30) return "too-long";
        if (t.contains("\n") || t.contains("\r")) return "newline";
        // Sentence punctuation = page text, not a name label.
        if (t.matches(".*[.!?;:,].*")) return "punctuation";
        String low = t.toLowerCase(java.util.Locale.ROOT);
        if (low.equals("slot " + slot)) return "default-slot";
        if (NAME_BLACKLIST.contains(low)) return "blacklist:" + low;
        if (low.contains("warming up") || low.contains("is working")
                || low.contains("is thinking") || low.contains("is typing")
                || low.contains("please wait") || low.startsWith("tip "))
            return "status-phrase";
        if (t.matches("[0-9]+")) return "digits-only";
        int words = t.split("\\s+").length;
        if (words > 4) return "too-many-words";
        // Mostly letters/numbers/spaces/hyphen/underscore.
        // v30: \p{M} (combining marks) required — Bangla vowel
        // signs are marks, so a Bangla agent name was always
        // rejected and the slot never became a named agent.
        if (!t.matches("[\\p{L}\\p{M}\\p{N} _\\-']+")) return "bad-chars";
        return null;
    }

    public static boolean isPlausibleAgentName(String n, int slot) {
        return nameRejectReason(n, slot) == null;
    }

    /** Subtitle under the name: role if real, else "Slot N" only when the
     *  name itself is not already "Slot N". Never duplicates ("Slot 1 • Slot 1"). */
    public String subtitle(int slot) {
        String role = role(slot).trim();
        String name = name(slot);
        if (!role.isEmpty() && !role.equalsIgnoreCase(name)
                && !role.equalsIgnoreCase("Slot " + slot)) return role;
        return name.equalsIgnoreCase("Slot " + slot) ? "" : "Slot " + slot;
    }

    public String role(int slot) {
        String r = prefs.getString("role" + slot, "");
        return r == null ? "" : r;
    }

    public int colorIndex(int slot) {
        // Every slot defaults to znode blue. Old rainbow indexes now map
        // onto blue/white/gray shades via the new palette.
        return prefs.getInt("color" + slot, 0);
    }

    public int color(int slot) {
        int[] palette = palette();
        return palette[Math.floorMod(colorIndex(slot), palette.length)];
    }

    /** v27: clear manual override, back to fetched name. */
    public void clearManualName(int slot) {
        prefs.edit().remove("name" + slot)
            .putBoolean("nameManual" + slot, false).apply();
    }

    public void setName(int slot, String name) {
        String clean = name == null ? "" : name.trim();
        if (clean.isEmpty() || clean.equalsIgnoreCase("Slot " + slot)) {
            clearManualName(slot);
            return;
        }
        // v30: cap pasted mega-names; they break chips/headers and
        // bloat every team charter.
        if (clean.length() > 40) clean = clean.substring(0, 40).trim();
        // Manual edit: fetched name must never override this afterwards.
        prefs.edit().putString("name" + slot, clean)
            .putBoolean("nameManual" + slot, true).apply();
    }

    /** v30: slot reset — delete every identity/avatar/session file
     *  for this slot. Without this the home list kept showing the
     *  wiped agent as connected and teams kept sending to the slot.
     *  Manual name/role live in main-process prefs (not multi-
     *  process safe to write from a slot); see report. */
    public void clearSlotFiles(int slot) {
        try { identityFile(slot).delete(); } catch (Throwable ignored) { }
        try { customAvatarFile(slot).delete(); } catch (Throwable ignored) { }
        try { autoAvatarFile(slot).delete(); } catch (Throwable ignored) { }
        deleteAnimatedAvatar(slot);
        deleteAnimatedFrames(slot);
        clearLastSessionUrl(slot);
    }

    public void setRole(int slot, String role) {
        prefs.edit().putString("role" + slot, role).apply();
    }

    public void setColorIndex(int slot, int idx) {
        prefs.edit().putInt("color" + slot, idx).apply();
    }

    public long lastOpened(int slot) {
        return prefs.getLong("opened" + slot, 0L);
    }

    public void markOpened(int slot) {
        prefs.edit().putLong("opened" + slot, System.currentTimeMillis()).apply();
    }

    /** True once the roster intro for THIS team has been sent to this
     *  slot (v9 multi-team: each team introduces itself separately).
     *  The migrated default team also honours the v3-v8 single flag. */
    public boolean teamIntroSent(String teamId, int slot) {
        if (prefs.getBoolean("teamIntro_" + teamId + "_" + slot, false)) return true;
        return TeamStore.DEFAULT_TEAM_ID.equals(teamId)
            && prefs.getBoolean("teamIntro" + slot, false);
    }

    public void markTeamIntroSent(String teamId, int slot) {
        prefs.edit().putBoolean("teamIntro_" + teamId + "_" + slot, true).apply();
    }


    // ---------- v20 last-session restore (cross-process files) ----------
    // Slot processes write their own last manual muse.ai URL; main
    // process only reads the restore toggle. Files, not prefs, because
    // SharedPreferences is not multi-process safe.

    private File sessionDir() {
        File d = new File(ctx.getFilesDir(), "sessions");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    /** Only real Muse pages are restorable: https muse.ai, never a
     *  login/auth/oauth page (restoring those would trap the slot). */
    public static boolean isRestorableUrl(String url) {
        if (url == null || url.length() > 2048) return false;
        try {
            java.net.URI u = new java.net.URI(url);
            if (!"https".equalsIgnoreCase(u.getScheme())) return false;
            String host = u.getHost();
            if (host == null || !(host.equals("muse.ai")
                    || host.endsWith(".muse.ai"))) return false;
            String path = u.getPath() == null ? ""
                : u.getPath().toLowerCase(java.util.Locale.ROOT);
            if (path.contains("login") || path.contains("signin")
                    || path.contains("sign-in") || path.contains("auth")
                    || path.contains("oauth") || path.contains("callback"))
                return false;
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    public String lastSessionUrl(int slot) {
        try {
            String t = TeamStore.readFile(
                new File(sessionDir(), "slot" + slot + ".url"));
            if (t == null) return null;
            t = t.trim();
            return isRestorableUrl(t) ? t : null;
        } catch (Throwable e) {
            return null;
        }
    }

    public void saveLastSessionUrl(int slot, String url) {
        if (!isRestorableUrl(url)) return;
        // v30: shared writeFile = per-process tmp + no delete-on-
        // rename-failure (the old code could delete the good copy).
        TeamStore.writeFile(
            new File(sessionDir(), "slot" + slot + ".url"), url);
    }

    public void clearLastSessionUrl(int slot) {
        try { new File(sessionDir(), "slot" + slot + ".url").delete(); }
        catch (Throwable ignored) { }
    }

    /** Restore toggle, default ON (user-requested). */
    public boolean restoreLastSession() {
        return !new File(sessionDir(), "restore-off").exists();
    }

    // ---------- Owner name (v28) ----------
    // The human's own name, shown to their agents in team charters,
    // envelopes and task dedications. Stored in a plain file (not
    // SharedPreferences) so slot processes can read it too. The
    // default is "Owner": About prefills it, clearing the field and
    // saving resets to it, and ownerName() never returns empty, so
    // agent-facing text always reads e.g. "Owner says: ..." or
    // "Cancelled by Owner." until the human sets their own name.

    public static final String DEFAULT_OWNER_NAME = "Owner";

    private File ownerNameFile() {
        return new File(ctx.getFilesDir(), "owner-name.txt");
    }

    /** Owner name as typed in About; "Owner" when unset/cleared. */
    public String ownerName() {
        try {
            String t = TeamStore.readFile(ownerNameFile());
            String clean = t == null ? "" : sanitizeOwnerName(t);
            return clean.isEmpty() ? DEFAULT_OWNER_NAME : clean;
        } catch (Throwable e) {
            return DEFAULT_OWNER_NAME;
        }
    }

    /** Owner name for agent-facing text; same as ownerName(). */
    public String ownerLabel() {
        return ownerName();
    }

    /** True only when the name was actually written (v31: the
     *  About toast must not claim "Saved" on a swallowed IO error). */
    public boolean setOwnerName(String name) {
        String clean = sanitizeOwnerName(name);
        if (clean.isEmpty()) clean = DEFAULT_OWNER_NAME;
        try {
            File f = ownerNameFile();
            File tmp = new File(ctx.getFilesDir(),
                "owner-name.txt.tmp." + android.os.Process.myPid());
            java.io.FileOutputStream out = new java.io.FileOutputStream(tmp);
            out.write(clean.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.getFD().sync();
            out.close();
            boolean moved = tmp.renameTo(f);
            if (!moved) { f.delete(); moved = tmp.renameTo(f); }
            return moved && clean.equals(ownerName());
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** One line, no control chars, capped — it goes into prompts. */
    public static String sanitizeOwnerName(String name) {
        if (name == null) return "";
        String t = name.replaceAll("[\\p{Cntrl}]", " ")
            .replaceAll("\\s+", " ").trim();
        if (t.length() > 40) t = t.substring(0, 40).trim();
        return t;
    }

    public void setRestoreLastSession(boolean on) {
        try {
            File f = new File(sessionDir(), "restore-off");
            if (on) f.delete();
            else if (!f.exists()) f.createNewFile();
        } catch (Throwable ignored) { }
    }

    // ---------- Avatar files ----------

    public File avatarDir() {
        File d = new File(ctx.getFilesDir(), "avatars");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    /** Gallery-picked pic. Overrides auto-grab. */
    public File customAvatarFile(int slot) {
        return new File(avatarDir(), "slot" + slot + "_custom.img");
    }

    /** Pic auto-grabbed from the Muse page DOM by the slot process. */
    public File autoAvatarFile(int slot) {
        return new File(avatarDir(), "slot" + slot + "_auto.img");
    }

    /** Animated avatar file fetched from the Muse page video source
     *  (v9): slotN_anim.mp4/.webm/.gif/.webp, or null. Gallery pic
     *  overrides animation, so this returns null when a custom pic is set. */
    public File animatedAvatarFile(int slot) {
        File custom = customAvatarFile(slot);
        if (custom.exists() && custom.length() > 0) return null;
        for (String ext : new String[]{"mp4", "webm", "gif", "webp"}) {
            File f = new File(avatarDir(), "slot" + slot + "_anim." + ext);
            if (f.exists() && f.length() > 0) return f;
        }
        return null;
    }

    /** Frame-strip animation (v11 fallback): slotN_frames.png is a vertical
     *  strip of square frames (count = height/width), cycled by AvatarView
     *  when no playable video/gif file could be captured. Gallery pic
     *  overrides, same as animatedAvatarFile. */
    public File animatedFramesFile(int slot) {
        File custom = customAvatarFile(slot);
        if (custom.exists() && custom.length() > 0) return null;
        File f = new File(avatarDir(), "slot" + slot + "_frames.png");
        return (f.exists() && f.length() > 0) ? f : null;
    }

    public void deleteAnimatedFrames(int slot) {
        try { new File(avatarDir(), "slot" + slot + "_frames.png").delete(); }
        catch (Throwable ignored) { }
    }

    public void deleteAnimatedAvatar(int slot) {
        for (String ext : new String[]{"mp4", "webm", "gif", "webp"}) {
            try { new File(avatarDir(), "slot" + slot + "_anim." + ext).delete(); }
            catch (Throwable ignored) { }
        }
    }

    /** Best avatar file for display, or null (initial-letter fallback). */
    public File avatarFile(int slot) {
        File custom = customAvatarFile(slot);
        if (custom.exists() && custom.length() > 0) return custom;
        File auto = autoAvatarFile(slot);
        if (auto.exists() && auto.length() > 0) return auto;
        return null;
    }

    // Decoded-avatar cache: home/team rebuilds happen on every resume, and
    // re-decoding image files on the UI thread is an ANR risk. Cache keyed by
    // file path + mtime + length so a new pic replaces the old one.
    private static final java.util.Map<String, Bitmap> BITMAP_CACHE =
        new java.util.HashMap<>();

    public Bitmap avatarBitmap(int slot) {
        File f = avatarFile(slot);
        if (f == null) return null;
        boolean isAuto = f.equals(autoAvatarFile(slot));
        String key = f.getAbsolutePath() + "|" + f.lastModified() + "|" + f.length();
        synchronized (BITMAP_CACHE) {
            Bitmap cached = BITMAP_CACHE.get(key);
            if (cached != null && !cached.isRecycled()) return cached;
        }
        try {
            // Bounds first, then sample down to ~256px: a huge auto-grabbed
            // image must never decode at full size into memory.
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            int sample = 1;
            while (Math.max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 256) {
                sample *= 2;
            }
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            Bitmap bmp = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            String reject = (bmp != null && isAuto) ? avatarRejectReason(bmp) : null;
            if (reject != null) {
                // Wrong auto-grab (file/HTML icon, default Muse blob): hide
                // it and delete so a better candidate can replace it.
                // Gallery pics are the user's choice, never second-guessed.
                Diagnostics.log("avatar slot" + slot
                    + " stored auto pic rejected (" + reject + ", "
                    + bmp.getWidth() + "x" + bmp.getHeight() + "), removed");
                synchronized (BITMAP_CACHE) { BITMAP_CACHE.remove(key); }
                try { f.delete(); } catch (Throwable ignored) { }
                return null;
            }
            if (bmp != null) {
                synchronized (BITMAP_CACHE) {
                    if (BITMAP_CACHE.size() > 24) BITMAP_CACHE.clear();
                    BITMAP_CACHE.put(key, bmp);
                }
            }
            return bmp;
        } catch (Throwable e) {
            return null;
        }
    }

    /** Why an auto-grabbed image is not a real agent portrait, or null if
     *  it passes. Rejects document/file icons (mostly white), the default
     *  Muse blob (cream/beige, almost no dark or vivid pixels — v5 stored
     *  it for both connected agents), blank/transparent canvas captures and
     *  extreme aspect ratios. Sampled pixels only; never throws. */
    public static String avatarRejectReason(Bitmap bmp) {
        try {
            if (bmp == null || bmp.isRecycled()) return "null-bitmap";
            int w = bmp.getWidth(), h = bmp.getHeight();
            if (w < 32 || h < 32) return "too-small " + w + "x" + h;
            float aspect = (float) w / (float) h;
            if (aspect < 0.65f || aspect > 1.55f) return "bad-aspect";
            int stepX = Math.max(1, w / 48), stepY = Math.max(1, h / 48);
            int total = 0, opaque = 0, nearWhite = 0, cream = 0;
            int saturated = 0, vivid = 0, dark = 0, nearBlack = 0;
            for (int y = 0; y < h; y += stepY) {
                for (int x = 0; x < w; x += stepX) {
                    int px = bmp.getPixel(x, y);
                    total++;
                    if (Color.alpha(px) < 32) continue;
                    opaque++;
                    int r = Color.red(px), g = Color.green(px), b = Color.blue(px);
                    int max = Math.max(r, Math.max(g, b));
                    int min = Math.min(r, Math.min(g, b));
                    if (r > 235 && g > 235 && b > 235) nearWhite++;
                    // Cream/beige of the default Muse blob.
                    if (r > 205 && g > 178 && b > 132 && r >= g && g >= b
                            && max - min >= 10 && max - min <= 80) cream++;
                    if (max - min > 42) saturated++;
                    if (max - min > 72) vivid++;
                    if (max < 80) dark++;
                    if (max < 48) nearBlack++;
                }
            }
            if (total == 0 || opaque < total * 0.15f) return "blank";
            float whiteRatio = (float) nearWhite / opaque;
            float creamRatio = (float) cream / opaque;
            float satRatio = (float) saturated / opaque;
            float vividRatio = (float) vivid / opaque;
            float darkRatio = (float) dark / opaque;
            // Default Muse blob: white + cream dominate, virtually no dark
            // outline and no vivid color. Real portraits (anime hair/eyes,
            // robed figure on dark) always have dark and/or vivid pixels.
            if (whiteRatio + creamRatio > 0.68f && darkRatio < 0.025f
                    && vividRatio < 0.04f) return "default-blob";
            // v8: region capture of the dark Muse page around the avatar
            // can be >90% near-black — on home rows it rendered as a black
            // empty circle. Reject so a video-frame capture replaces it
            // and the initial-letter fallback shows meanwhile. Real
            // portraits always have a face/hair/clothing area well above
            // near-black, even on a dark background.
            float nearBlackRatio = (float) nearBlack / opaque;
            if (nearBlackRatio > 0.90f) return "mostly-black";
            // Document/file icon: dominant white, little color.
            if (whiteRatio > 0.55f && satRatio < 0.18f) return "document-icon";
            if (whiteRatio > 0.75f) return "mostly-white";
            return null;
        } catch (Throwable e) {
            return "validate-error";
        }
    }

    public static boolean looksLikeRealAvatar(Bitmap bmp) {
        return avatarRejectReason(bmp) == null;
    }

    public static Class<?> slotClass(int slot) {
        switch (slot) {
            case 1: return Slot1Activity.class;
            case 2: return Slot2Activity.class;
            case 3: return Slot3Activity.class;
            case 4: return Slot4Activity.class;
            case 5: return Slot5Activity.class;
            default: return Slot6Activity.class;
        }
    }
}
