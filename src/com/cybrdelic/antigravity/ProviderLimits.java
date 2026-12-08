package com.cybrdelic.antigravity;

import org.json.JSONArray;
import org.json.JSONObject;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;

final class ProviderLimits {
    static final String[] IDS = {"codex", "claude-code", "gemini"};
    static final String[] LABELS = {"Codex", "Claude Code", "Gemini CLI"};

    static final class Window {
        final String label, scope;
        final Double used, remaining;
        final Instant reset;
        final Integer minutes;
        Window(String label, String scope, Double used, Double remaining, Instant reset, Integer minutes) {
            this.label = label; this.scope = scope; this.used = used; this.remaining = remaining;
            this.reset = reset; this.minutes = minutes;
        }
        boolean isPastReset(Instant now) { return reset != null && !reset.isAfter(now); }
        Double usedForMeter() { return UsagePercent.from(used, remaining); }
    }

    static final class Account {
        final String id, status, source, plan, note;
        final Instant observed;
        final List<Window> windows;
        Account(String id, String status, String source, Instant observed, List<Window> windows) {
            this(id, status, source, "", "", observed, windows);
        }
        Account(String id, String status, String source, String plan, String note, Instant observed, List<Window> windows) {
            this.id = id; this.status = status; this.source = source;
            this.plan = plan != null ? plan : "";
            this.note = note != null ? note : "";
            this.observed = observed;
            this.windows = Collections.unmodifiableList(windows);
        }
        boolean recentEnough(Instant now) {
            return observed != null && !observed.isAfter(now.plusSeconds(30))
                && !observed.isBefore(now.minusSeconds(120))
                && ("ok".equals(status) || "partial".equals(status));
        }
    }

    static List<Account> parse(JSONObject response) {
        if (response == null || response.optInt("version", -1) != 1)
            throw new IllegalArgumentException("Unsupported limits response.");
        JSONArray p = response.optJSONArray("providers");
        if (p == null) throw new IllegalArgumentException("Incomplete limits response.");
        Map<String, Account> byId = new LinkedHashMap<>();
        Set<String> duplicates = new HashSet<>();
        for (int i = 0; i < Math.min(32, p.length()); i++) {
            JSONObject o = p.optJSONObject(i);
            if (o == null) continue;
            String id = o.optString("id", "");
            if (!knownId(id)) continue;
            if (byId.containsKey(id)) { duplicates.add(id); continue; }
            String status = o.optString("status", "unavailable");
            switch (status) {
                case "ok": case "partial": case "stale": case "auth_required":
                case "offline": case "unavailable": case "unsupported": break;
                default: status = "unavailable";
            }
            List<Window> windows = new ArrayList<>();
            JSONArray raw = o.optJSONArray("windows");
            Set<String> windowIds = new HashSet<>();
            if (raw != null) for (int k = 0; k < Math.min(12, raw.length()); k++) {
                JSONObject w = raw.optJSONObject(k);
                if (w == null || !"percent".equals(w.optString("unit", ""))) continue;
                String wid = clean(w, "id", 96);
                if (wid.isEmpty() || !windowIds.add(wid)) continue;
                Double used = percent(w.opt("usedPercent")), remaining = percent(w.opt("remainingPercent"));
                if (used == null && remaining == null) continue;
                if (used != null && remaining != null && Math.abs(used + remaining - 100) > 0.51) continue;
                Object minuteField = w.opt("windowMinutes");
                Integer minutes = null;
                if (minuteField instanceof Number) {
                    double value = ((Number) minuteField).doubleValue();
                    if (value == Math.rint(value) && value > 0 && value <= 527040) minutes = (int) value;
                }
                String label = clean(w, "label", 80);
                windows.add(new Window(label.isEmpty() ? "Reported window" : label,
                    clean(w, "scope", 80), used, remaining, timestamp(w, "resetAt"), minutes));
            }
            if ("ok".equals(status) && windows.isEmpty()) status = "unavailable";
            Instant observed = timestamp(o, "observedAt");
            if (("ok".equals(status) || "partial".equals(status)) && observed == null) status = "unavailable";
            byId.put(id, new Account(id, status, clean(o, "source", 64), clean(o, "plan", 48), clean(o, "note", 180), observed, windows));
        }
        List<Account> result = new ArrayList<>();
        for (String id : IDS)
            result.add(!duplicates.contains(id) && byId.containsKey(id) ? byId.get(id)
                : new Account(id, "unavailable", "", "", "", null, Collections.emptyList()));
        return Collections.unmodifiableList(result);
    }

    static final class BankedReset {
        final String resetId, displayLabel, ineligibleReason, expireTime;
        final boolean claimable;
        final int remainingCount;
        BankedReset(String resetId, String displayLabel, boolean claimable, int remainingCount, String ineligibleReason, String expireTime) {
            this.resetId = resetId;
            this.displayLabel = displayLabel;
            this.claimable = claimable;
            this.remainingCount = remainingCount;
            this.ineligibleReason = ineligibleReason;
            this.expireTime = expireTime;
        }
    }

    static List<BankedReset> parseGeminiBankedResets(JSONObject response) {
        List<BankedReset> out = new ArrayList<>();
        JSONArray providers = response != null ? response.optJSONArray("providers") : null;
        if (providers == null) return out;
        for (int i = 0; i < providers.length(); i++) {
            JSONObject p = providers.optJSONObject(i);
            if (p == null || !"gemini".equals(clean(p, "id", 24))) continue;
            JSONArray brs = p.optJSONArray("bankedResets");
            if (brs == null) continue;
            for (int j = 0; j < brs.length(); j++) {
                JSONObject b = brs.optJSONObject(j);
                if (b == null) continue;
                String rid = clean(b, "resetId", 128);
                if (rid.isEmpty()) continue;
                out.add(new BankedReset(
                    rid,
                    clean(b, "displayLabel", 96),
                    b.optBoolean("claimable", false),
                    b.optInt("remainingCount", 0),
                    clean(b, "ineligibleReason", 96),
                    clean(b, "expireTime", 48)
                ));
            }
        }
        return out;
    }

    private static boolean knownId(String id) {
        for (String known : IDS) if (known.equals(id)) return true;
        return false;
    }
    private static Double percent(Object o) {
        if (!(o instanceof Number)) return null;
        double n = ((Number) o).doubleValue();
        return Double.isFinite(n) && n >= 0 && n <= 100 ? n : null;
    }
    private static Instant timestamp(JSONObject value, String key) {
        String s = clean(value, key, 48);
        if (s.isEmpty()) return null;
        try {
            Instant t = Instant.parse(s);
            return t.isBefore(Instant.parse("2000-01-01T00:00:00Z")) ||
                !t.isBefore(Instant.parse("2100-01-01T00:00:00Z")) ? null : t;
        } catch (DateTimeParseException e) { return null; }
    }
    private static String clean(JSONObject o, String k, int len) {
        Object raw = o.opt(k);
        if (!(raw instanceof String)) return "";
        String s = ((String) raw).replaceAll("[\\p{Cc}\\p{Cf}]", "").trim();
        return s.length() <= len ? s : s.substring(0, len);
    }
}
