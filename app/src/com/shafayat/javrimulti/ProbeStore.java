package com.shafayat.javrimulti;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;

/**
 * v18 session-probe IPC + persisted checklist, same file pattern as
 * team jobs: main writes probe/reqN.json, the slot process runs the
 * probe inside its own Muse page and writes probe/stateN.json after
 * every step, so About can show the last checklist after returning.
 * The saved session link lives only in this app-private file (full
 * URL); diagnostics only ever get the redacted path shape.
 */
public final class ProbeStore {
    private ProbeStore() { }

    public static final String[] STEP_KEYS = {
        "discover", "create", "rename", "verify", "charter", "collision"
    };
    public static final String[] STEP_LABELS = {
        "Discover new-session control",
        "Create session",
        "Rename to test name",
        "Save link, leave, reopen + verify",
        "Charter round-trip (verified only)",
        "Same-name collision check"
    };

    public static File dir(Context ctx) {
        File d = new File(ctx.getFilesDir(), "probe");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static File requestFile(Context ctx, int slot) {
        return new File(dir(ctx), "req" + slot + ".json");
    }

    public static File stateFile(Context ctx, int slot) {
        return new File(dir(ctx), "state" + slot + ".json");
    }

    public static File linkFile(Context ctx, int slot) {
        return new File(dir(ctx), "link" + slot + ".json");
    }

    public static JSONObject readJson(File f) {
        try {
            String text = TeamStore.readFile(f);
            return text == null ? null : new JSONObject(text);
        } catch (Throwable t) {
            return null;
        }
    }

    public static void writeJson(File f, JSONObject o) {
        try { TeamStore.writeFile(f, o.toString()); }
        catch (Throwable ignored) { }
    }

    /** Fresh checklist state for a new probe run. */
    public static JSONObject newState(int slot, String name, long runId) {
        JSONObject state = new JSONObject();
        try {
            state.put("slot", slot);
            state.put("name", name);
            state.put("runId", runId);
            state.put("started", System.currentTimeMillis());
            state.put("finished", 0L);
            state.put("summary", "running");
            JSONArray steps = new JSONArray();
            for (int i = 0; i < STEP_KEYS.length; i++) {
                JSONObject s = new JSONObject();
                s.put("key", STEP_KEYS[i]);
                s.put("label", STEP_LABELS[i]);
                s.put("status", "pending"); // pending|running|ok|partial|failed|skipped
                s.put("detail", "");
                steps.put(s);
            }
            state.put("steps", steps);
        } catch (Throwable ignored) { }
        return state;
    }

    public static void setStep(JSONObject state, String key, String status,
                               String detail) {
        if (state == null || key == null) return;
        try {
            JSONArray steps = state.optJSONArray("steps");
            if (steps == null) return;
            for (int i = 0; i < steps.length(); i++) {
                JSONObject s = steps.optJSONObject(i);
                if (s != null && key.equals(s.optString("key"))) {
                    s.put("status", status);
                    if (detail != null) s.put("detail", detail);
                    return;
                }
            }
        } catch (Throwable ignored) { }
    }

    public static String stepStatus(JSONObject state, String key) {
        if (state == null || key == null) return "pending";
        try {
            JSONArray steps = state.optJSONArray("steps");
            if (steps != null) {
                for (int i = 0; i < steps.length(); i++) {
                    JSONObject s = steps.optJSONObject(i);
                    if (s != null && key.equals(s.optString("key"))) {
                        return s.optString("status", "pending");
                    }
                }
            }
        } catch (Throwable ignored) { }
        return "pending";
    }

    /** One-line-per-step plain text for About. No URLs, no chat text. */
    public static String checklistText(JSONObject state) {
        if (state == null) return "";
        StringBuilder sb = new StringBuilder();
        try {
            sb.append("Probe slot ").append(state.optInt("slot"))
                .append("  •  \"").append(state.optString("name", ""))
                .append("\"  •  ").append(state.optString("summary", ""));
            JSONArray steps = state.optJSONArray("steps");
            if (steps != null) {
                for (int i = 0; i < steps.length(); i++) {
                    JSONObject s = steps.optJSONObject(i);
                    if (s == null) continue;
                    sb.append("\n").append(icon(s.optString("status")))
                        .append(" ").append(s.optString("label"));
                    String detail = s.optString("detail", "");
                    if (!detail.isEmpty()) sb.append(" — ").append(detail);
                }
            }
        } catch (Throwable ignored) { }
        return sb.toString();
    }

    public static String icon(String status) {
        if ("ok".equals(status)) return "\u2713";
        if ("partial".equals(status)) return "\u25d0";
        if ("running".equals(status)) return "…";
        if ("failed".equals(status)) return "✕";
        if ("skipped".equals(status)) return "–";
        return "○";
    }
}
