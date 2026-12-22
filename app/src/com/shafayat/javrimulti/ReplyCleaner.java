package com.shafayat.javrimulti;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** v34 Phase 2/3: strip Muse page UI junk from a scraped reply suffix.
 *  Lab evidence 2026-12-22: suffix was
 *  "[znode lab] Reply... / Open chat and side chats / 8:01 PM / You: /
 *   [znode lab] Reply... / lab ok / Message" — clean must be "lab ok".
 *  Pure Java (no Android) so it is stub-testable on the JVM. */
public final class ReplyCleaner {
    private ReplyCleaner() { }

    /** v36: whole-line echo of the sent message present? */
    public static boolean hasWholeLineEcho(String text, String sentMessage) {
        if (text == null || sentMessage == null
                || sentMessage.trim().isEmpty()) return false;
        String msg = sentMessage.trim();
        for (int i = text.lastIndexOf(msg); i >= 0;
                i = i == 0 ? -1 : text.lastIndexOf(msg, i - 1)) {
            boolean leftOk = i == 0 || text.charAt(i - 1) == '\n';
            int end = i + msg.length();
            boolean rightOk = end >= text.length()
                || text.charAt(end) == '\n';
            if (leftOk && rightOk) return true;
        }
        return false;
    }

    public static String clean(String suffix, String sentMessage) {
        if (suffix == null) return "";
        String text = suffix.trim();
        if (text.isEmpty()) return "";
        // Reply normally follows the LAST echo of our sent message
        // (page shows user bubble, then assistant bubble). Taking the
        // tail after that echo drops charter/envelope echo + UI junk
        // before it in one move. Only if a non-empty tail remains.
        if (sentMessage != null && !sentMessage.trim().isEmpty()) {
            String msg = sentMessage.trim();
            // Echo must be whole lines (never a substring inside a
            // reply word — stub test caught "x" matching inside "Next").
            int at = -1;
            for (int i = text.lastIndexOf(msg); i >= 0;
                    i = i == 0 ? -1 : text.lastIndexOf(msg, i - 1)) {
                boolean leftOk = i == 0 || text.charAt(i - 1) == '\n';
                int end = i + msg.length();
                boolean rightOk = end >= text.length()
                    || text.charAt(end) == '\n';
                if (leftOk && rightOk) { at = i; break; }
            }
            if (at >= 0) {
                String tail = text.substring(at + msg.length()).trim();
                if (!tail.isEmpty() && !filterLines(tail).isEmpty()) {
                    text = tail;
                }
            }
        }
        return filterLines(text);
    }

    static String filterLines(String text) {
        List<String> out = new ArrayList<>();
        for (String raw : text.split("\n")) {
            String t = raw.trim();
            if (t.isEmpty() || isJunk(t)) continue;
            if (t.startsWith("Assistant message:")) {
                t = t.substring("Assistant message:".length()).trim();
                if (t.isEmpty() || isJunk(t)) continue;
            }
            if (!out.isEmpty() && out.get(out.size() - 1).equals(t)) continue;
            out.add(t);
        }
        return String.join("\n", out).trim();
    }

    static boolean isJunk(String t) {
        String low = t.toLowerCase(Locale.ROOT);
        switch (low) {
            case "message": case "send": case "stop": case "you:":
            case "open chat and side chats": case "chats": case "chat":
            case "feed": case "ideas": case "goals": case "library":
            case "more": case "idle": case "main chat": case "side chats":
            case "new side chat": case "attach file": case "dictate":
            case "react": case "reply": case "share": case "more options":
            case "unread chats":
                return true;
            default: break;
        }
        // Status lines while generating (never a reply).
        if (low.matches("(working|thinking|generating|typing|"
                + "loading|please wait)(\\.|…)*")) return true;
        // Clock lines: 8:01 PM / 20:01 / 8:01 am
        if (t.matches("(?i)\\d{1,2}:\\d{2}(\\s?[ap]m)?")) return true;
        // Date lines: Dec 17, 8:30 PM / 17 Dec 2026
        if (t.matches("(?i)(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)"
                + "[a-z]* \\d{1,2}(,.*)?")) return true;
        if (low.startsWith("open chat and side chats")) return true;
        return false;
    }

    /** True if cleaned text still looks like page junk, not a reply. */
    public static boolean looksDirty(String clean) {
        if (clean == null || clean.trim().isEmpty()) return true;
        String low = clean.toLowerCase(Locale.ROOT);
        return low.contains("open chat and side chats")
            || low.contains("\nyou:\n") || low.startsWith("you:\n")
            || low.endsWith("\nmessage")
            || low.contains("user message:")
            || low.contains("unread chats");
    }
}
