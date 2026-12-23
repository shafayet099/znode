package com.shafayat.javrimulti;

import java.util.Locale;

/** v51 pure download decisions (no Android imports, fixture-tested).
 *
 *  Phone complaint: "sometimes download issues like not downloading
 *  like nothing showing". Root simulation found several SILENT
 *  paths where a tap produced no bubble, no entry, no toast:
 *  - bridge touch gate was 3s: tap "generate file", page creates
 *    the blob anchor seconds later, programmatic click arrived
 *    after the window and was ignored with only a log line;
 *  - dedupe window returned silently (second tap = nothing);
 *  - null/empty URL returned silently;
 *  - popup WebViews had no download listener at all;
 *  - external/blocked navigation swallowed the tap;
 *  - profile-mode https downloads used the shared CookieManager
 *    (startHttpProfile existed but was never called), so an
 *    authenticated Muse file could 401 / save a login page.
 *
 *  Rule from v51: EVERY download tap resolves to exactly one
 *  visible outcome within ~500ms — bubble downloading, bubble
 *  failed with plain retry text, or a toast naming what happened.
 *  This class owns the decisions; Activities/Downloads own I/O. */
public final class DownloadPolicy {
    private DownloadPolicy() { }

    // ---------- routing ----------
    public static final String ROUTE_HTTPS_PROFILE = "https-profile";
    public static final String ROUTE_HTTPS_LEGACY = "https-legacy";
    public static final String ROUTE_BLOB = "blob";
    public static final String ROUTE_DATA = "data";
    public static final String ROUTE_FAIL = "fail";

    public static String schemeOf(String url) {
        if (url == null) return "";
        String u = url.trim();
        int c = u.indexOf(':');
        if (c <= 0) return "";
        return u.substring(0, c).toLowerCase(Locale.ROOT);
    }

    /** Where a download URL must go. Profile mode MUST use the
     *  agent profile's cookies, never the shared CookieManager
     *  (main process has no slot data-directory suffix, so the
     *  shared jar is a different, usually logged-out, identity). */
    public static String route(String url, boolean profileMode) {
        String s = schemeOf(url);
        if (s.equals("https") || s.equals("http"))
            return profileMode ? ROUTE_HTTPS_PROFILE
                               : ROUTE_HTTPS_LEGACY;
        if (s.equals("blob")) return ROUTE_BLOB;
        if (s.equals("data")) return ROUTE_DATA;
        return ROUTE_FAIL;
    }

    public static String failReason(String url) {
        if (url == null || url.trim().isEmpty())
            return "empty download link — tap the file in chat again";
        String s = schemeOf(url);
        if (s.isEmpty())
            return "bad download link — tap the file in chat again";
        return "unsupported link type (" + s + ")";
    }

    // ---------- touch gate ----------
    /** Bridge downloads must be user-initiated, but Muse often
     *  generates the file async after the tap (export/render), so
     *  the old 3s window silently ate real downloads. 60s still
     *  blocks drive-by page scripts (no touch at all = never),
     *  and the bridge itself is muse.ai-origin only. */
    public static final long TOUCH_WINDOW_MS = 60_000L;

    public static boolean touchAccepted(long lastTouchAt, long now) {
        return lastTouchAt > 0 && now >= lastTouchAt
            && now - lastTouchAt <= TOUCH_WINDOW_MS;
    }

    // ---------- dedupe ----------
    public static final long DEDUPE_WINDOW_MS = 2_500L;
    public static final String DEDUPE_START = "start";
    public static final String DEDUPE_SHOW_EXISTING = "show-existing";

    /** Same tap firing via hook + click + DownloadListener must
     *  not create 3 entries — but the duplicate must still SHOW
     *  the bubble (poke), never return silently. A re-tap after
     *  the window, or a different file, starts fresh. */
    public static String dedupeDecision(String key, String lastKey,
            long lastAt, long now) {
        if (key != null && key.equals(lastKey)
                && now >= lastAt
                && now - lastAt < DEDUPE_WINDOW_MS)
            return DEDUPE_SHOW_EXISTING;
        return DEDUPE_START;
    }

    public static String dedupeKey(int slot, String url,
            String nameHint) {
        return slot + "|" + (url == null ? 0 : url.hashCode())
            + "|" + (nameHint == null ? "" : nameHint);
    }

    // ---------- stage codes (diagnostics, deduped by caller) --
    public static final String STAGE_TAP = "tap";
    public static final String STAGE_QUEUED = "queued";
    public static final String STAGE_FETCHING = "fetching";
    public static final String STAGE_WRITING = "writing";
    public static final String STAGE_DONE = "done";
    public static final String STAGE_FAILED = "failed";
    public static final String STAGE_CANCELLED = "cancelled";

    /** One canonical diagnostics line per stage transition.
     *  Never carries the URL (may hold tokens). */
    public static String stageLine(int slot, String stage,
            String scheme, String name, String code) {
        StringBuilder sb = new StringBuilder("download stage=");
        sb.append(stage == null ? "?" : stage)
          .append(" slot").append(slot)
          .append(" scheme=").append(scheme == null ? "?" : scheme)
          .append(" name=").append(name == null || name.isEmpty()
              ? "download" : name);
        if (code != null && !code.isEmpty())
            sb.append(" code=").append(code);
        return sb.toString();
    }

    /** Plain-words failure the bubble/Downloads row can show.
     *  Always ends with the next action when one exists. */
    public static String plainFailure(String code, String raw) {
        if (code != null) {
            switch (code) {
                case "expired-blob":
                    return "link expired — tap the file in chat again";
                case "no-touch":
                    return "tap the file in chat to download it";
                case "auth":
                    return "Muse asked to log in again — open the "
                        + "agent, then tap the file again";
                case "too-large":
                    return "file larger than 100 MB limit";
                case "stalled":
                    return "download stalled — tap Retry";
                case "interrupted":
                    return "download interrupted — tap Retry";
                case "storage":
                    return "could not save to Downloads — check "
                        + "storage space, then tap Retry";
                case "network":
                    return "network problem — check internet, "
                        + "then tap Retry";
                default: break;
            }
        }
        if (raw != null && !raw.trim().isEmpty()) return raw.trim();
        return "download failed — tap Retry";
    }

    /** Classify an http failure into a plain code. 401/403 from
     *  an authenticated file URL almost always means the wrong
     *  cookie jar / expired session, not a missing file. */
    public static String httpFailCode(int status) {
        if (status == 401 || status == 403) return "auth";
        if (status == 404 || status == 410) return "expired-blob";
        if (status >= 500) return "network";
        if (status > 0) return "http-" + status;
        return "network";
    }

    /** A 200 text/html response for a non-html file is almost
     *  always a login/error page saved under the file's name —
     *  the old code marked it "done". Fail it honestly instead.
     *  Real .html downloads and html mime hints pass. */
    public static boolean looksLikeLoginPage(String contentType,
            String name, String mimeHint) {
        if (contentType == null) return false;
        String ct = contentType.toLowerCase(Locale.ROOT);
        if (!ct.startsWith("text/html")) return false;
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".html") || n.endsWith(".htm")) return false;
        String mh = mimeHint == null ? ""
            : mimeHint.toLowerCase(Locale.ROOT);
        return !mh.startsWith("text/html");
    }

    // ---------- feedback deadline ----------
    /** Every tap must show bubble/toast/status within this. */
    public static final long FEEDBACK_DEADLINE_MS = 500L;

    public static boolean feedbackOnTime(long tapAt, long shownAt) {
        return shownAt >= tapAt
            && shownAt - tapAt <= FEEDBACK_DEADLINE_MS;
    }

    /** File-like https URL (known extension, query allowed).
     *  Such links must download in-app with the agent's cookies,
     *  not be handed to the system browser (logged-out there,
     *  tap looks like nothing happened). */
    public static boolean looksLikeFileUrl(String url) {
        if (url == null) return false;
        String u = url.trim().toLowerCase(Locale.ROOT);
        if (!u.startsWith("https://") && !u.startsWith("http://"))
            return false;
        // v52: extensionless signed URLs — filename= query or
        // download/file/attachment path segment also count.
        if (u.contains("filename=") || u.contains("/download")
                || u.contains("/attachment")
                || u.contains("download=1"))
            return true;
        int q = u.indexOf('?'); if (q >= 0) u = u.substring(0, q);
        int h = u.indexOf('#'); if (h >= 0) u = u.substring(0, h);
        String[] ext = {".apk", ".zip", ".rar", ".7z", ".pdf",
            ".png", ".jpg", ".jpeg", ".gif", ".webp", ".mp4",
            ".mp3", ".wav", ".doc", ".docx", ".xls", ".xlsx",
            ".ppt", ".pptx", ".txt", ".md", ".csv", ".json",
            ".epub", ".bin", ".dmg", ".exe", ".tar", ".gz"};
        for (String e : ext) if (u.endsWith(e)) return true;
        return false;
    }

    // ---------- retry ----------
    /** Retry is only honest when the source can be re-fetched:
     *  https/data entries keep no URL (privacy), blob entries
     *  need the live page. Everything else = tap in chat again.
     *  (MainActivity keeps the slot-routing rule in V47.) */
    public static boolean retryNeedsChat(String scheme,
            boolean pageAlive) {
        if ("blob".equals(scheme)) return !pageAlive;
        return true;
    }
}
