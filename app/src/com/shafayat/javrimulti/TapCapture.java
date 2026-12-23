package com.shafayat.javrimulti;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** v52 pure download-tap classification (no Android imports,
 *  fixture-tested).
 *
 *  Phone evidence v51: tapping an APK attachment in Muse showed
 *  NOTHING — no bubble, no toast, no entry. The v51 hook only
 *  captured <a href> clicks. A Muse file card is very likely a
 *  <button>/<div> with no href (async fetch -> blob afterwards),
 *  so no native code ever fired. Worse, the phone log showed
 *  "bridge listener failed slot1 / bridge mode=token-fallback /
 *  warm adopt instant": re-registering a web-message listener on
 *  an adopted warm WebView fails, and the ORIGINAL listener still
 *  dispatches into the previous (dead) activity.
 *
 *  v52 rule: capture-phase click on ANY element, classify here,
 *  immediate native feedback, watchdog if Muse never hands over
 *  a file, fallback ladder dialog. Never silent, never log a
 *  full URL/token (scheme/ext/tag + hashed label only). */
public final class TapCapture {
    private TapCapture() { }

    public static final String FILE_LINK = "file-link";
    public static final String DOWNLOAD_BUTTON = "download-button";
    public static final String IGNORE = "ignore";

    public static final long WATCHDOG_MS = 9_000L;
    public static final String FALLBACK_WAIT = "wait";
    public static final String FALLBACK_BROWSER_COPY = "browser-copy";
    public static final String FALLBACK_RETRY = "retry-dialog";

    private static final String EXTS =
        "apk|zip|rar|7z|pdf|png|jpe?g|gif|webp|mp4|mp3|wav|docx?"
        + "|xlsx?|pptx?|txt|md|csv|json|epub|bin|dmg|exe|tar|gz";
    private static final Pattern FILE_NAME = Pattern.compile(
        "([\\w][\\w .()\\-]{0,80}?\\.(" + EXTS + "))\\b",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern FILE_EXT_END = Pattern.compile(
        "\\.(" + EXTS + ")(\\?|#|$)", Pattern.CASE_INSENSITIVE);

    public static String extOf(String s) {
        if (s == null) return "";
        Matcher m = FILE_NAME.matcher(s);
        if (m.find()) return m.group(2).toLowerCase(Locale.ROOT);
        Matcher e = FILE_EXT_END.matcher(s.trim());
        return e.find() ? e.group(1).toLowerCase(Locale.ROOT) : "";
    }

    /** Filename visible in aria/title/card text, else "". */
    public static String fileNameOf(String s) {
        if (s == null) return "";
        Matcher m = FILE_NAME.matcher(s);
        if (!m.find()) return "";
        String n = m.group(1).trim();
        // Strip leading card verbs ("Download znode-v51.apk").
        n = n.replaceFirst("(?i)^(download|save|open|file)\\s+", "");
        return n.length() > 80 ? n.substring(n.length() - 80) : n;
    }

    private static boolean downloadWord(String s) {
        if (s == null) return false;
        String t = s.toLowerCase(Locale.ROOT);
        return t.contains("download") || t.contains("save file")
            || t.contains("save as") || t.contains("\u09a1\u09be\u0989\u09a8\u09b2\u09cb\u09a1");
    }

    /** Classify one captured tap. href/downloadAttr come from the
     *  nearest anchor ancestor (may be empty for button/div cards);
     *  interactive = button/a/role=button/tabindex/cursor-pointer
     *  ancestor found by the JS walker. Plain message text that
     *  merely mentions a filename must NOT toast: filename alone
     *  needs an interactive ancestor; an explicit download
     *  aria/title is enough on its own. */
    public static String classify(String tag, String role,
            String aria, String title, String text, String href,
            boolean downloadAttr, boolean interactive) {
        String scheme = DownloadPolicy.schemeOf(href);
        if (downloadAttr || scheme.equals("blob")
                || scheme.equals("data"))
            return FILE_LINK;
        if ((scheme.equals("https") || scheme.equals("http"))
                && DownloadPolicy.looksLikeFileUrl(href))
            return FILE_LINK;
        if (downloadWord(aria) || downloadWord(title))
            return DOWNLOAD_BUTTON;
        boolean btn = "button".equalsIgnoreCase(tag)
            || "button".equalsIgnoreCase(role)
            || "link".equalsIgnoreCase(role);
        String label = (aria == null ? "" : aria) + " "
            + (title == null ? "" : title) + " "
            + (text == null ? "" : text);
        if ((btn || interactive) && !fileNameOf(label).isEmpty())
            return DOWNLOAD_BUTTON;
        if (btn && downloadWord(text)) return DOWNLOAD_BUTTON;
        return IGNORE;
    }

    /** window.open interception: only file-ish URLs are taken
     *  over; auth/chat popups pass through untouched. */
    public static boolean interceptWindowOpen(String url) {
        String scheme = DownloadPolicy.schemeOf(url);
        if (scheme.equals("blob") || scheme.equals("data"))
            return true;
        return (scheme.equals("https") || scheme.equals("http"))
            && DownloadPolicy.looksLikeFileUrl(url);
    }

    /** Watchdog decision after a detected tap: if a download
     *  started since the tap, wait quietly; else offer the
     *  fallback ladder (browser/copy when we captured an https
     *  href, plain retry dialog otherwise). */
    public static String fallbackAction(long tapAt,
            long lastDownloadStartedAt, boolean hasHttpsHref,
            long now) {
        if (lastDownloadStartedAt >= tapAt) return FALLBACK_WAIT;
        if (now - tapAt < WATCHDOG_MS) return FALLBACK_WAIT;
        return hasHttpsHref ? FALLBACK_BROWSER_COPY
                            : FALLBACK_RETRY;
    }

    /** FNV-1a hash of a label for diagnostics: identifies repeat
     *  taps of the same card without logging its text/URL. */
    public static String hashLabel(String s) {
        if (s == null || s.isEmpty()) return "none";
        long h = 0xcbf29ce484222325L;
        for (int i = 0; i < s.length(); i++) {
            h ^= s.charAt(i);
            h *= 0x100000001b3L;
        }
        return String.format(Locale.ROOT, "%08x", h & 0xffffffffL);
    }

    /** Canonical diagnostics line. Scheme/ext/tag/verdict +
     *  hashed label only — never a URL, token, or raw aria. */
    public static String stageLine(int slot, String via,
            String tag, String scheme, String ext, String label,
            String verdict) {
        return "download tap slot" + slot
            + " via=" + (via == null ? "?" : via)
            + " tag=" + (tag == null || tag.isEmpty()
                ? "?" : tag.toLowerCase(Locale.ROOT))
            + " scheme=" + (scheme == null || scheme.isEmpty()
                ? "none" : scheme)
            + " ext=" + (ext == null || ext.isEmpty()
                ? "none" : ext)
            + " labelHash=" + hashLabel(label)
            + " verdict=" + (verdict == null ? "?" : verdict);
    }
}
