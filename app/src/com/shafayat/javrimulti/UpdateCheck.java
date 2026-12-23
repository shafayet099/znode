package com.shafayat.javrimulti;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * In-app update check (manual only, no background polling).
 *
 * Primary route reads the public github.com release pages — the
 * /releases/latest redirect names the newest tag and the
 * expanded_assets fragment lists its files. That route has no
 * unauthenticated API rate limit (api.github.com answered 403 on
 * the phone). The GitHub Releases API stays as a fallback, used
 * only when the web route fails. No auth, no token, nothing
 * written either way. Compares the latest public release tag
 * with the installed versionName — equal, ahead (dev build) and
 * behind are three different states and are worded as such; only
 * when the release is newer does it hand the APK asset to
 * the existing Downloads engine (bubble + Downloads screen).
 * Install is never silent: the user confirms, and Android
 * confirms again. Diagnostics carry result codes only.
 */
public final class UpdateCheck {
    private UpdateCheck() { }

    static final String LATEST_URL =
        "https://api.github.com/repos/shafayet099/znode/releases/latest";
    static final String WEB_LATEST_URL =
        "https://github.com/shafayet099/znode/releases/latest";
    static final String WEB_ASSETS_PREFIX =
        "https://github.com/shafayet099/znode/releases/expanded_assets/";
    static final String WEB_TAG_PREFIX =
        "https://github.com/shafayet099/znode/releases/tag/";
    private static final int MAX_BODY = 512 * 1024;

    public enum Kind { UP_TO_DATE, AHEAD, UPDATE_AVAILABLE, ERROR }

    public static final class Release {
        public String tag = "";
        public String version = "";   // tag without leading v
        public String title = "";
        public String notes = "";
        public String releaseUrl = "";
        public String apkName = "";
        public String apkUrl = "";
        public long apkSize = -1;
        /**
         * True only when apkSize is an exact byte count (API route).
         * Sizes scraped from release-page HTML are rounded ("253 KB"),
         * so apkSize is approximate then and must never be used for
         * strict size verification of the downloaded file.
         */
        public boolean apkSizeExact = true;
    }

    public static final class Result {
        public final Kind kind;
        public final Release release; // null on ERROR without a release
        public final String message;  // honest, user-facing
        Result(Kind k, Release r, String m) {
            kind = k; release = r; message = m;
        }
    }

    public interface Callback { void onResult(Result r); }

    /** One HTTP GET; a seam so stub tests can fake both routes. */
    interface Transport {
        Response get(String url, boolean followRedirects, String accept)
            throws IOException;
    }

    static final class Response {
        final int code;
        final String location; // Location header, or null
        final String body;     // "" unless 2xx
        Response(int code, String location, String body) {
            this.code = code;
            this.location = location;
            this.body = body == null ? "" : body;
        }
    }

    /** Installed versionName, e.g. "31.0". */
    public static String currentVersion(Context ctx) {
        try {
            String v = ctx.getPackageManager()
                .getPackageInfo(ctx.getPackageName(), 0).versionName;
            if (v != null && !v.isEmpty()) return v;
        } catch (Throwable ignored) { }
        return "0";
    }

    /**
     * Semver-ish compare: "v29.0" == "29.0" > "28.9" > "28.0".
     * Missing parts count as 0; non-numeric suffixes ("-beta")
     * are ignored per part. Returns <0, 0, >0 like compareTo.
     */
    public static int compareVersions(String a, String b) {
        int[] pa = parseVersion(a);
        int[] pb = parseVersion(b);
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int x = i < pa.length ? pa[i] : 0;
            int y = i < pb.length ? pb[i] : 0;
            if (x != y) return x < y ? -1 : 1;
        }
        return 0;
    }

    private static int[] parseVersion(String v) {
        if (v == null) return new int[0];
        String s = v.trim().toLowerCase(Locale.ROOT);
        if (s.startsWith("v")) s = s.substring(1);
        if (s.isEmpty()) return new int[0];
        String[] parts = s.split("\\.");
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i];
            int j = 0;
            while (j < p.length() && Character.isDigit(p.charAt(j))) j++;
            try {
                out[i] = j == 0 ? 0 : Integer.parseInt(p.substring(0, j));
            } catch (NumberFormatException e) {
                out[i] = 0;
            }
        }
        return out;
    }

    /** "v" + version, without doubling an existing v prefix. */
    static String displayVersion(String version) {
        String v = normalizeTag(version == null ? "" : version.trim());
        return "v" + (v.isEmpty() ? "?" : v);
    }

    /**
     * Which of the three no-error states installed vs latest
     * public release is in. Ahead is NOT up-to-date: the public
     * release is older than this build (e.g. installed v31.0,
     * latest public release v27.0), and saying "latest version
     * (31.0)" would invent a release that does not exist.
     */
    static Kind classify(String current, String releaseVersion) {
        int cmp = compareVersions(releaseVersion, current);
        if (cmp > 0) return Kind.UPDATE_AVAILABLE;
        if (cmp < 0) return Kind.AHEAD;
        return Kind.UP_TO_DATE;
    }

    /** Precise user-facing wording for each classified state. */
    static String statusMessage(String current, String releaseVersion) {
        switch (classify(current, releaseVersion)) {
            case AHEAD:
                return "You're ahead \u2014 installed "
                    + displayVersion(current)
                    + " is newer than latest public release "
                    + displayVersion(releaseVersion)
                    + " (dev build). No update needed.";
            case UPDATE_AVAILABLE:
                return "Version " + normalizeTag(releaseVersion)
                    + " is available.";
            default:
                return "You're on the latest public release ("
                    + displayVersion(releaseVersion) + ")";
        }
    }

    static String normalizeTag(String tag) {
        if (tag == null) return "";
        String s = tag.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        return s;
    }

    private static Release baseRelease(String tag) {
        Release r = new Release();
        r.tag = tag;
        r.version = normalizeTag(tag);
        r.title = tag;
        r.releaseUrl = WEB_TAG_PREFIX + encodePathSegment(tag);
        r.notes = "See the release page for notes:\n" + r.releaseUrl;
        return r;
    }

    // ---------- web route parsing (no API rate limit) ----------

    private static final Pattern TAG_IN_PATH =
        Pattern.compile("/releases/tag/([^/]+)");

    /**
     * Tag named by a /releases/latest redirect Location, e.g.
     * "https://github.com/shafayet099/znode/releases/tag/v27.0"
     * (relative Locations work too). "" when there is no usable
     * tag — including an absolute Location on another host.
     */
    static String parseTagFromLocation(String location) {
        if (location == null) return "";
        String s = location.trim();
        if (s.isEmpty()) return "";
        try {
            URL u = new URL(s);
            String proto = u.getProtocol();
            if (("https".equalsIgnoreCase(proto)
                    || "http".equalsIgnoreCase(proto))
                    && !"github.com".equalsIgnoreCase(u.getHost())) {
                return "";
            }
            s = u.getPath();
        } catch (Throwable notAbsolute) {
            int cut = s.length();
            int q = s.indexOf('?');
            int h = s.indexOf('#');
            if (q >= 0) cut = Math.min(cut, q);
            if (h >= 0) cut = Math.min(cut, h);
            s = s.substring(0, cut);
        }
        Matcher m = TAG_IN_PATH.matcher(s);
        if (!m.find()) return "";
        return percentDecode(m.group(1)).trim();
    }

    private static final Pattern HREF =
        Pattern.compile("(?<![-\\w])href\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SIZE_TEXT_NODE = Pattern.compile(
        ">\\s*([0-9][0-9,]*(?:\\.[0-9]+)?\\s*"
            + "(?:Bytes?|KB|MB|GB|TB|KiB|MiB|GiB|TiB))\\s*<",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern SIZE_TEXT = Pattern.compile(
        "^([0-9][0-9,]*(?:\\.[0-9]+)?)\\s*"
            + "(B|Bytes?|KB|MB|GB|TB|KiB|MiB|GiB|TiB)$",
        Pattern.CASE_INSENSITIVE);

    /**
     * Approximate bytes for a human size as shown on release pages
     * ("253 KB", "1.2 MB"). GitHub rounds to 1024-based units, so
     * the result is close to, not equal to, the real byte count.
     * -1 when the text is not a size.
     */
    static long parseSizeText(String text) {
        if (text == null) return -1;
        Matcher m = SIZE_TEXT.matcher(text.trim());
        if (!m.matches()) return -1;
        double value;
        try {
            value = Double.parseDouble(m.group(1).replace(",", ""));
        } catch (NumberFormatException e) {
            return -1;
        }
        String unit = m.group(2).toUpperCase(Locale.ROOT);
        long mult;
        if (unit.equals("B") || unit.startsWith("BYTE")) mult = 1L;
        else if (unit.startsWith("K")) mult = 1024L;
        else if (unit.startsWith("M")) mult = 1024L * 1024L;
        else if (unit.startsWith("G")) mult = 1024L * 1024L * 1024L;
        else mult = 1024L * 1024L * 1024L * 1024L;
        return Math.round(value * mult);
    }

    /**
     * Scrape an expanded_assets fragment for the release APK.
     * Picks the first .apk link (preferring one whose name mentions
     * znode) and the rounded size shown in the same asset row.
     * apkUrl stays "" when no safe APK link is present.
     */
    static Release parseExpandedAssets(String html, String tag) {
        Release r = baseRelease(tag);
        r.apkSizeExact = false; // HTML sizes are rounded
        if (html == null || html.isEmpty()) return r;
        String chosenHref = null;
        String chosenName = null;
        int chosenEnd = -1;
        Matcher m = HREF.matcher(html);
        while (m.find()) {
            String href = m.group(1) != null ? m.group(1) : m.group(2);
            if (href == null) continue;
            href = href.replace("&amp;", "&").trim();
            String path = href;
            int q = path.indexOf('?');
            if (q >= 0) path = path.substring(0, q);
            if (!path.toLowerCase(Locale.ROOT).endsWith(".apk")) continue;
            String name = percentDecode(
                path.substring(path.lastIndexOf('/') + 1));
            if (chosenHref == null) {
                chosenHref = href;
                chosenName = name;
                chosenEnd = m.end();
            }
            if (name.toLowerCase(Locale.ROOT).contains("znode")) {
                chosenHref = href;
                chosenName = name;
                chosenEnd = m.end();
                break;
            }
        }
        if (chosenHref == null) return r;
        String url;
        if (chosenHref.startsWith("https://")
                || chosenHref.startsWith("http://")) {
            url = chosenHref;
        } else if (chosenHref.startsWith("/")) {
            url = "https://github.com" + chosenHref;
        } else {
            url = "https://github.com/" + chosenHref;
        }
        if (!isSafeApkUrl(url)) return r;
        r.apkName = chosenName;
        r.apkUrl = url;
        // Size text lives in the same asset row, after the link and
        // before the next row/link; never borrow another asset's.
        int end = html.length();
        int nextRow = html.indexOf("<li", chosenEnd);
        if (nextRow >= 0) end = Math.min(end, nextRow);
        int nextHref = html.indexOf("href=", chosenEnd);
        if (nextHref >= 0) end = Math.min(end, nextHref);
        end = Math.min(end, chosenEnd + 4000);
        if (end > chosenEnd) {
            Matcher sm = SIZE_TEXT_NODE.matcher(
                html.substring(chosenEnd, end));
            if (sm.find()) r.apkSize = parseSizeText(sm.group(1));
        }
        return r;
    }

    /** Percent-decode a path segment; "+" stays "+" (not a space). */
    static String percentDecode(String s) {
        if (s == null || s.indexOf('%') < 0) return s == null ? "" : s;
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length()) {
                int hi = Character.digit(s.charAt(i + 1), 16);
                int lo = Character.digit(s.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    buf.write(hi * 16 + lo);
                    i += 2;
                    continue;
                }
            }
            byte[] b = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
            buf.write(b, 0, b.length);
        }
        return new String(buf.toByteArray(), StandardCharsets.UTF_8);
    }

    static String encodePathSegment(String s) {
        StringBuilder out = new StringBuilder();
        for (byte b : s.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xff;
            boolean safe = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                || (c >= '0' && c <= '9')
                || c == '.' || c == '-' || c == '_' || c == '~';
            if (safe) out.append((char) c);
            else out.append(String.format(Locale.ROOT, "%%%02X", c));
        }
        return out.toString();
    }

    // ---------- API route parsing (fallback) ----------

    /**
     * Parse a GitHub "latest release" JSON body. Picks the first
     * .apk asset (preferring one whose name mentions znode).
     * Throws with a short reason on malformed input.
     */
    public static Release parseLatest(String json) throws Exception {
        JSONObject o = new JSONObject(json);
        Release r = new Release();
        r.tag = o.optString("tag_name", "").trim();
        if (r.tag.isEmpty()) throw new Exception("release has no tag");
        r.version = normalizeTag(r.tag);
        r.title = o.optString("name", "").trim();
        r.notes = o.optString("body", "").trim();
        r.releaseUrl = o.optString("html_url", "").trim();
        r.apkSizeExact = true; // API sizes are exact byte counts
        JSONArray assets = o.optJSONArray("assets");
        if (assets != null) {
            JSONObject fallback = null;
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.optJSONObject(i);
                if (a == null) continue;
                String name = a.optString("name", "");
                if (!name.toLowerCase(Locale.ROOT).endsWith(".apk")) {
                    continue;
                }
                if (fallback == null) fallback = a;
                if (name.toLowerCase(Locale.ROOT).contains("znode")) {
                    fallback = a;
                    break;
                }
            }
            if (fallback != null) {
                r.apkName = fallback.optString("name", "");
                r.apkUrl = fallback.optString("browser_download_url", "");
                r.apkSize = fallback.optLong("size", -1);
            }
        }
        if (!r.apkUrl.isEmpty() && !isSafeApkUrl(r.apkUrl)) {
            // Never download an update from an unexpected host.
            r.apkUrl = "";
            r.apkName = "";
            r.apkSize = -1;
        }
        return r;
    }

    /** Update APKs only ever come from GitHub over https. */
    static boolean isSafeApkUrl(String url) {
        try {
            URL u = new URL(url);
            if (!"https".equalsIgnoreCase(u.getProtocol())) return false;
            String host = u.getHost().toLowerCase(Locale.ROOT);
            return host.equals("github.com")
                || host.endsWith(".github.com")
                || host.endsWith(".githubusercontent.com");
        } catch (Throwable t) {
            return false;
        }
    }

    /** Short plain-text excerpt of release notes for the dialog. */
    public static String notesExcerpt(String notes, int maxChars) {
        if (notes == null) return "";
        String s = notes
            .replaceAll("(?m)^#{1,6}\\s*", "")
            .replaceAll("\\*\\*([^*]+)\\*\\*", "$1")
            .replaceAll("`([^`]+)`", "$1")
            .replaceAll("\\[([^\\]]+)\\]\\([^)]+\\)", "$1")
            .replaceAll("\\n{3,}", "\n\n")
            .trim();
        if (s.length() > maxChars) {
            s = s.substring(0, maxChars).trim() + "…";
        }
        return s;
    }

    /**
     * Manual check on a background thread; callback on main thread.
     * Web route first, API only if that fails. Honest errors:
     * offline, no release, no APK asset, rate-limited (API route).
     */
    public static void check(Context ctx, Callback cb) {
        final String current = currentVersion(ctx);
        final Handler main = new Handler(Looper.getMainLooper());
        Diagnostics.log("update-check start current=" + current);
        new Thread(() -> {
            Result r = fetch(current,
                (url, follow, accept) -> httpGet(url, follow, accept,
                    current));
            main.post(() -> cb.onResult(r));
        }, "znode-update-check").start();
    }

    private static Response httpGet(String url, boolean followRedirects,
                                    String accept, String current)
            throws IOException {
        HttpURLConnection conn =
            (HttpURLConnection) new URL(url).openConnection();
        try {
            conn.setInstanceFollowRedirects(followRedirects);
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("User-Agent", "znode/" + current);
            conn.setRequestProperty("Accept", accept);
            int code = conn.getResponseCode();
            String location = conn.getHeaderField("Location");
            String body = "";
            if (code >= 200 && code < 300) {
                try (InputStream in = conn.getInputStream()) {
                    ByteArrayOutputStream buf = new ByteArrayOutputStream();
                    byte[] chunk = new byte[8192];
                    int n;
                    while ((n = in.read(chunk)) > 0) {
                        buf.write(chunk, 0, n);
                        if (buf.size() > MAX_BODY) {
                            throw new IOException("release data too large");
                        }
                    }
                    body = new String(buf.toByteArray(),
                        StandardCharsets.UTF_8);
                }
            }
            return new Response(code, location, body);
        } finally {
            conn.disconnect();
        }
    }

    /** Web route failed; preferred (if set) is its honest error. */
    private static final class RouteFail extends Exception {
        final Result preferred;
        RouteFail(Result preferred) { this.preferred = preferred; }
    }

    static Result fetch(String current, Transport transport) {
        Result preferred = null;
        try {
            return fetchViaWeb(current, transport);
        } catch (java.net.UnknownHostException
                 | java.net.ConnectException
                 | java.net.SocketTimeoutException e) {
            // No connection: the API route would fail the same way.
            Diagnostics.log("update-check result=error code=offline"
                + " route=web");
            return offlineResult();
        } catch (RouteFail f) {
            preferred = f.preferred;
        } catch (Throwable t) {
            Diagnostics.log("update-check route=web failed code=transport");
        }
        Result api = fetchViaApi(current, transport);
        if (api.kind != Kind.ERROR) return api;
        if (preferred != null) {
            // The web route already gave a specific answer (no
            // release / newer but no APK); an API failure such as
            // rate-limiting must not replace it with a vaguer one.
            Diagnostics.log("update-check route=api failed"
                + " keeping-web-error");
            return preferred;
        }
        return api;
    }

    private static Result offlineResult() {
        // v45: plain offline wording lives in Phase7 (fixtures).
        return new Result(Kind.ERROR, null, Phase7.offlineMessage());
    }

    private static Result noApkResult(Release rel, String route) {
        Diagnostics.log("update-check result=error code=no-apk-asset"
            + " route=" + route + " latest=" + rel.tag);
        return new Result(Kind.ERROR, rel,
            "Version " + rel.version + " is out, but its"
            + " release has no APK attached yet.");
    }

    private static Result fetchViaWeb(String current, Transport transport)
            throws IOException, RouteFail {
        Response latest = transport.get(WEB_LATEST_URL, false, "text/html");
        if (latest.code == 404) {
            Diagnostics.log("update-check route=web code=404");
            throw new RouteFail(new Result(Kind.ERROR, null,
                "No release published yet."));
        }
        if (latest.code < 300 || latest.code >= 400) {
            Diagnostics.log("update-check route=web code=" + latest.code);
            throw new RouteFail(null);
        }
        String tag = parseTagFromLocation(latest.location);
        if (tag.isEmpty()) {
            Diagnostics.log("update-check route=web code=no-location-tag");
            throw new RouteFail(null);
        }
        Release rel = baseRelease(tag);
        rel.apkSizeExact = false;
        Kind kind = classify(current, rel.version);
        if (kind != Kind.UPDATE_AVAILABLE) {
            Diagnostics.log("update-check result="
                + (kind == Kind.AHEAD ? "ahead" : "up-to-date")
                + " route=web latest=" + rel.tag
                + " current=" + current);
            return new Result(kind, rel,
                statusMessage(current, rel.version));
        }
        Response assets = transport.get(
            WEB_ASSETS_PREFIX + encodePathSegment(tag), true, "text/html");
        if (assets.code == 404) {
            throw new RouteFail(noApkResult(rel, "web"));
        }
        if (assets.code < 200 || assets.code >= 300) {
            Diagnostics.log("update-check route=web assets-code="
                + assets.code);
            throw new RouteFail(null);
        }
        Release scraped = parseExpandedAssets(assets.body, tag);
        if (scraped.apkUrl.isEmpty()) {
            throw new RouteFail(noApkResult(rel, "web"));
        }
        Diagnostics.log("update-check result=update-available route=web"
            + " latest=" + scraped.tag + " current=" + current);
        return new Result(Kind.UPDATE_AVAILABLE, scraped,
            statusMessage(current, scraped.version));
    }

    private static Result fetchViaApi(String current, Transport transport) {
        try {
            Response r = transport.get(LATEST_URL, true,
                "application/vnd.github+json");
            if (r.code == 404) {
                Diagnostics.log("update-check result=error code=404"
                    + " route=api");
                return new Result(Kind.ERROR, null,
                    "No release published yet.");
            }
            if (r.code == 403 || r.code == 429) {
                Diagnostics.log("update-check result=error code=" + r.code
                    + " rate-limited route=api");
                return new Result(Kind.ERROR, null,
                    "GitHub rate limit reached. Try again later.");
            }
            if (r.code < 200 || r.code >= 300) {
                Diagnostics.log("update-check result=error code=" + r.code
                    + " route=api");
                return new Result(Kind.ERROR, null,
                    "GitHub returned " + r.code + ". Try again later.");
            }
            Release rel = parseLatest(r.body);
            Kind kind = classify(current, rel.version);
            if (kind == Kind.UPDATE_AVAILABLE) {
                if (rel.apkUrl.isEmpty()) return noApkResult(rel, "api");
                Diagnostics.log("update-check result=update-available"
                    + " route=api latest=" + rel.tag
                    + " current=" + current);
                return new Result(Kind.UPDATE_AVAILABLE, rel,
                    statusMessage(current, rel.version));
            }
            Diagnostics.log("update-check result="
                + (kind == Kind.AHEAD ? "ahead" : "up-to-date")
                + " route=api latest=" + rel.tag
                + " current=" + current);
            return new Result(kind, rel,
                statusMessage(current, rel.version));
        } catch (java.net.UnknownHostException
                 | java.net.ConnectException
                 | java.net.SocketTimeoutException e) {
            Diagnostics.log("update-check result=error code=offline"
                + " route=api");
            return offlineResult();
        } catch (Throwable t) {
            Diagnostics.log("update-check result=error code=parse"
                + " route=api");
            return new Result(Kind.ERROR, null,
                "Could not read the latest release info.");
        }
    }

    // ---------- v37: downloaded-APK verification ----------
    // Size alone never proves an update is ours. Before any install
    // prompt for an APK claiming to be znode, verify: package name,
    // versionCode strictly newer than installed, signer certificate
    // SHA-256 set identical to the installed app's, and — when the
    // release notes carry a SHA-256 — the file hash itself. Any
    // mismatch refuses with a plain reason; Android's own installer
    // check stays as the second line, not the only one.

    static final String EXPECTED_PACKAGE = "com.shafayat.javrimulti";
    private static final long MAX_APK_BYTES = 100L * 1024 * 1024;

    public static final class Verification {
        public boolean ok = false;
        /** True when the file is (or claims to be) znode itself, so
         *  a refusal must block install; false = some other app's
         *  APK, which the user may still install as before. */
        public boolean isZnode = false;
        public String reason = "";      // plain, user-facing refusal
        public String code = "";        // diagnostics code only
        public String packageName = "";
        public long versionCode = -1;
        public String sha256 = "";      // of the downloaded file
    }

    public interface VerifyCallback { void onVerified(Verification v); }

    /** Async wrapper: copy+hash off the UI thread, callback on main. */
    public static void verifyAsync(Context ctx, Uri uri, String path,
                                   Release rel, String expectedSha256,
                                   VerifyCallback cb) {
        Context app = ctx.getApplicationContext();
        Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            Verification v = verifyDownloadedApk(app, uri, path, rel,
                expectedSha256);
            main.post(() -> cb.onVerified(v));
        }, "znode-update-verify").start();
    }

    /**
     * Synchronous verification (call off the UI thread). uri is a
     * MediaStore content:// URI and/or path a plain file path.
     * rel/expectedSha256 may be null (Downloads-screen tap with no
     * release context: package/version/signer still verified).
     */
    public static Verification verifyDownloadedApk(Context ctx, Uri uri,
            String path, Release rel, String expectedSha256) {
        Verification v = new Verification();
        File tmp = null;
        try {
            File apk;
            if (path != null && !path.isEmpty()
                    && new File(path).isFile()) {
                apk = new File(path);
                if (apk.length() > MAX_APK_BYTES) {
                    return refuse(v, true, "too-large",
                        "This file is larger than znode's 100 MB "
                        + "download limit, so it will not be installed.");
                }
                v.sha256 = sha256Hex(new FileInputStream(apk));
            } else if (uri != null) {
                // getPackageArchiveInfo needs a real file path, so
                // stage the MediaStore copy in cache (bounded,
                // hashed while copying, deleted afterwards).
                tmp = new File(ctx.getCacheDir(), "update-verify-"
                    + System.nanoTime() + ".apk"); // v51 unique: double-tap race
                try (InputStream in = ctx.getContentResolver()
                        .openInputStream(uri)) {
                    if (in == null) throw new IOException("no stream");
                    v.sha256 = copyAndHash(in, tmp);
                }
                apk = tmp;
            } else {
                return refuse(v, true, "missing",
                    "The downloaded file could not be found, so "
                    + "nothing will be installed.");
            }

            PackageManager pm = ctx.getPackageManager();
            PackageInfo archive = pm.getPackageArchiveInfo(
                apk.getAbsolutePath(),
                PackageManager.GET_SIGNING_CERTIFICATES);
            if (archive == null || archive.packageName == null) {
                // Not a readable APK at all. If the caller expected
                // a znode update, refuse; otherwise let Android
                // show its own error for other files as before.
                // v51: SHA expectation alone also means update.
                v.isZnode = rel != null || (expectedSha256 != null
                    && !expectedSha256.isEmpty());
                return refuse(v, v.isZnode, "unreadable",
                    "This file is not a readable APK, so it will "
                    + "not be installed.");
            }
            v.packageName = archive.packageName;
            v.versionCode = archive.getLongVersionCode();
            boolean expectUpdate = rel != null
                || (expectedSha256 != null && !expectedSha256.isEmpty());
            v.isZnode = EXPECTED_PACKAGE.equals(archive.packageName)
                || expectUpdate;
            if (!EXPECTED_PACKAGE.equals(archive.packageName)
                    || !ctx.getPackageName().equals(archive.packageName)) {
                if (!expectUpdate) {
                    // Some other app's APK from Downloads: not an
                    // update, not ours to block.
                    v.ok = true;
                    v.code = "other-package";
                    return v;
                }
                return refuse(v, true, "package-mismatch",
                    "This APK is for a different app ("
                    + archive.packageName + "), not znode, so it "
                    + "will not be installed as an update.");
            }

            PackageInfo installed = pm.getPackageInfo(
                ctx.getPackageName(),
                PackageManager.GET_SIGNING_CERTIFICATES);
            long installedCode = installed.getLongVersionCode();
            Set<String> archiveSigners = signerFingerprints(archive);
            Set<String> installedSigners = signerFingerprints(installed);
            boolean sameSigner = !archiveSigners.isEmpty()
                && !installedSigners.isEmpty()
                && archiveSigners.equals(installedSigners);
            String want = expectedSha256;
            if ((want == null || want.isEmpty()) && rel != null) {
                want = expectedSha256(rel.notes);
            }
            int shaState = (want == null || want.isEmpty()) ? 0
                : (want.equalsIgnoreCase(v.sha256) ? 1 : -1);
            // v45: refusal order/codes extracted to Phase7
            // (fixture-tested): not-newer, signer, then SHA-256.
            // Messages below are unchanged from v44.
            String decision = Phase7.updateInstallDecision(
                installedCode, v.versionCode, sameSigner, shaState);
            if ("not-newer".equals(decision)) {
                return refuse(v, true, "not-newer",
                    "This znode APK is not newer than the installed "
                    + "app (version code " + v.versionCode
                    + " vs installed " + installedCode
                    + "), so it will not be installed.");
            }
            if ("signer-mismatch".equals(decision)) {
                return refuse(v, true, "signer-mismatch",
                    "This APK was not signed with znode's signing "
                    + "key, so it will not be installed. Only "
                    + "install updates from the official release.");
            }
            if ("sha256-mismatch".equals(decision)) {
                return refuse(v, true, "sha256-mismatch",
                    "The downloaded file's SHA-256 does not match "
                    + "the release notes, so it will not be "
                    + "installed. Try downloading it again.");
            }

            v.ok = true;
            v.code = "verified";
            Diagnostics.log("update-verify ok versionCode="
                + v.versionCode);
            return v;
        } catch (Throwable t) {
            Diagnostics.log("update-verify failed code=exception");
            return refuse(v, rel != null || (expectedSha256 != null
                && !expectedSha256.isEmpty()), "exception",
                "The downloaded APK could not be verified, so it "
                + "will not be installed.");
        } finally {
            if (tmp != null) {
                try { tmp.delete(); } catch (Throwable ignored) { }
            }
        }
    }

    private static Verification refuse(Verification v, boolean isZnode,
                                       String code, String reason) {
        v.ok = false;
        v.isZnode = isZnode;
        v.code = code;
        v.reason = reason;
        Diagnostics.log("update-verify refuse code=" + code);
        return v;
    }

    /** SHA-256 hex of each APK-contents signer certificate. */
    static Set<String> signerFingerprints(PackageInfo info) {
        Set<String> out = new LinkedHashSet<>();
        try {
            if (info == null || info.signingInfo == null) return out;
            Signature[] sigs =
                info.signingInfo.getApkContentsSigners();
            if (sigs == null) return out;
            for (Signature sig : sigs) {
                if (sig != null) out.add(sha256Hex(sig.toByteArray()));
            }
        } catch (Throwable ignored) { }
        return out;
    }

    /** Installed app's signer fingerprint(s), colon-grouped, for
     *  the Developer section. "" when unreadable. No keystore
     *  access: read from PackageManager signing info at runtime. */
    public static String ownSignerFingerprint(Context ctx) {
        try {
            PackageInfo info = ctx.getPackageManager().getPackageInfo(
                ctx.getPackageName(),
                PackageManager.GET_SIGNING_CERTIFICATES);
            Set<String> fps = signerFingerprints(info);
            StringBuilder sb = new StringBuilder();
            for (String fp : fps) {
                if (sb.length() > 0) sb.append("\n");
                sb.append(formatFingerprint(fp));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /** "ab12…" -> "AB:12:…" byte pairs, uppercase. */
    static String formatFingerprint(String hex) {
        if (hex == null) return "";
        String h = hex.trim().toUpperCase(Locale.ROOT)
            .replaceAll("[^0-9A-F]", "");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < h.length(); i += 2) {
            if (sb.length() > 0) sb.append(':');
            sb.append(h, i, Math.min(i + 2, h.length()));
        }
        return sb.toString();
    }

    private static final Pattern LABELED_SHA256 = Pattern.compile(
        "(?i)(?:sha-?256|checksum|apk\\s+hash)\\b[^0-9a-f]{0,40}"
            + "([0-9a-f]{64})\\b");
    private static final Pattern ANY_SHA256 =
        Pattern.compile("(?i)\\b([0-9a-f]{64})\\b");

    /**
     * SHA-256 the release notes promise for the APK, or "".
     * A labelled hash ("SHA-256: …") wins. Unlabelled: only a
     * single distinct 64-hex value is trusted — notes that also
     * carry e.g. a signer fingerprint contain two, and guessing
     * which is the file hash would false-refuse good updates.
     */
    public static String expectedSha256(String notes) {
        if (notes == null || notes.isEmpty()) return "";
        Matcher labeled = LABELED_SHA256.matcher(notes);
        if (labeled.find()) {
            return labeled.group(1).toLowerCase(Locale.ROOT);
        }
        Set<String> found = new LinkedHashSet<>();
        Matcher any = ANY_SHA256.matcher(notes);
        while (any.find()) {
            found.add(any.group(1).toLowerCase(Locale.ROOT));
        }
        return found.size() == 1 ? found.iterator().next() : "";
    }

    static String sha256Hex(byte[] data) throws Exception {
        return toHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    private static String sha256Hex(InputStream in) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[65536];
        long total = 0;
        int n;
        try (InputStream closeMe = in) {
            while ((n = closeMe.read(buf)) > 0) {
                total += n;
                if (total > MAX_APK_BYTES) {
                    throw new IOException("file larger than 100 MB");
                }
                md.update(buf, 0, n);
            }
        }
        return toHex(md.digest());
    }

    private static String copyAndHash(InputStream in, File out)
            throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[65536];
        long total = 0;
        int n;
        try (FileOutputStream fos = new FileOutputStream(out)) {
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > MAX_APK_BYTES) {
                    throw new IOException("file larger than 100 MB");
                }
                md.update(buf, 0, n);
                fos.write(buf, 0, n);
            }
        }
        return toHex(md.digest());
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        }
        return sb.toString();
    }
}
