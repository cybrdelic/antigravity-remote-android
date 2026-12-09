package com.cybrdelic.antigravity;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.ConnectivityManager;
import android.os.SystemClock;
import android.util.LruCache;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.NoRouteToHostException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.GZIPInputStream;

/**
 * Pure HttpURLConnection client for the Antigravity PC Bridge with policy-driven LAN -> Tailscale
 * recovery, connectivity-aware backoff resets, streaming binary uploads/downloads, and REST helpers.
 */
final class ApiClient {
    private static final String PREF_LAN_URL = "bridgeLanUrl";
    private static final String PREF_TS_URL = "bridgeTailscaleUrl";
    private static final String PREF_TOKEN = "bridgeToken";
    private static final int MAX_DOWNLOAD_BYTES = 18 * 1024 * 1024;
    private static final ConcurrentHashMap<String, BridgeEndpointPolicy> POLICIES = new ConcurrentHashMap<>();

    static final class FilesListing {
        String dir = "";
        final List<String> workspaces = new ArrayList<>();
        final List<Models.FileEntry> directories = new ArrayList<>();
        final List<Models.FileEntry> files = new ArrayList<>();
    }

    static final class WorkspacesListing {
        String defaultWorkspace = "";
        final List<Models.WorkspaceInfo> workspaces = new ArrayList<>();
    }

    interface UploadStreamOpener {
        InputStream open() throws Exception;
    }

    interface UploadProgressListener {
        void onProgress(long sentBytes, long totalBytes);
    }

    private final SharedPreferences prefs;
    private final ConnectivityManager connectivity;
    private final LruCache<String, Bitmap> bitmapCache;
    private final LruCache<String, Models.TranscriptPayload> transcriptCache = new LruCache<>(24);
    private final ConcurrentHashMap<String, String> transcriptEtags = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> listEtags = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Integer> bitmapEpochs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, List<Models.ConversationItem>> listCache = new ConcurrentHashMap<>();
    private final File diskCacheDir;
    private final ExecutorService diskCacheExec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "cybr-disk-cache");
        t.setDaemon(true);
        return t;
    });
    private volatile List<Models.ProviderModelCatalog> cachedProviderCatalogs = null;
    private volatile Map<String, Models.ProviderSetting> cachedProviderSettings = null;
    private volatile List<ProviderLimits.BankedReset> lastGeminiBankedResets = Collections.emptyList();
    private volatile String lanUrl;
    private volatile String tailscaleUrl;
    private volatile String token;
    private volatile BridgeEndpointPolicy policy;

    private volatile String activeLabel = "Offline";
    private volatile String activeBaseUrl = "";
    private volatile long lastLatencyMs = -1L;
    private volatile boolean lastLsConnected = false;
    private volatile boolean lastAgyInstalled = false;
    private volatile boolean lastAgyReady = false;
    private volatile boolean lastCodexEnabled = false;
    private volatile boolean lastClaudeEnabled = false;

    ApiClient(Context ctx) {
        this.prefs = ctx.getSharedPreferences("antigravity-native", Context.MODE_PRIVATE);
        File tmpCacheDir = null;
        try {
            File base = ctx.getCacheDir();
            if (base != null) tmpCacheDir = new File(base, "cybr_snap_v1");
        } catch (Throwable ignored) {}
        this.diskCacheDir = tmpCacheDir;
        ConnectivityManager cm = null;
        try { cm = ctx.getSystemService(ConnectivityManager.class); } catch (Throwable ignored) {}
        this.connectivity = cm;
        String defLan = ctx.getString(R.string.default_lan_url);
        String defTs = ctx.getString(R.string.default_tailscale_url);
        String defTok = ctx.getString(R.string.default_bridge_token);

        String cleanDefLan = cleanBase(defLan);
        String cleanDefTs = cleanBase(defTs);
        String syncedDefLan = prefs.getString("syncedDefaultLanUrl", "");
        String syncedDefTs = prefs.getString("syncedDefaultTailscaleUrl", "");
        String savedLan = cleanBase(prefs.getString(PREF_LAN_URL, ""));
        String savedTs = cleanBase(prefs.getString(PREF_TS_URL, ""));

        boolean migrateLan = savedLan.isEmpty()
            || (!cleanDefLan.isEmpty() && !cleanDefLan.equals(syncedDefLan) && savedLan.equals(syncedDefLan));
        boolean migrateTs = savedTs.isEmpty()
            || (!cleanDefTs.isEmpty() && !cleanDefTs.equals(syncedDefTs)
                && (savedTs.equals(syncedDefTs)
                    || "http://100.64.0.1:4420".equals(savedTs)
                    || "http://100.68.211.58:4420".equals(savedTs)));

        this.lanUrl = migrateLan ? cleanDefLan : savedLan;
        this.tailscaleUrl = migrateTs ? cleanDefTs : savedTs;
        String savedTok = prefs.getString(PREF_TOKEN, "");
        this.token = (savedTok == null || savedTok.isEmpty()) ? defTok : savedTok;
        if (migrateLan || migrateTs || savedTok == null || savedTok.isEmpty()
                || !cleanDefLan.equals(syncedDefLan) || !cleanDefTs.equals(syncedDefTs)) {
            prefs.edit()
                .putString(PREF_LAN_URL, this.lanUrl)
                .putString(PREF_TS_URL, this.tailscaleUrl)
                .putString("syncedDefaultLanUrl", cleanDefLan)
                .putString("syncedDefaultTailscaleUrl", cleanDefTs)
                .putString(PREF_TOKEN, this.token)
                .apply();
        }
        this.policy = policyFor(this.lanUrl, this.tailscaleUrl, false);

        long maxKb = Math.min(24 * 1024L, (Runtime.getRuntime().maxMemory() / 1024L) / 10L);
        int cacheSizeKb = (int) Math.max(4096L, maxKb);
        this.bitmapCache = new LruCache<String, Bitmap>(cacheSizeKb) {
            @Override
            protected int sizeOf(String key, Bitmap bmp) {
                return Math.max(1, bmp.getAllocationByteCount() / 1024);
            }
        };
    }

    private static BridgeEndpointPolicy policyFor(String lan, String ts, boolean reset) {
        String key = (lan != null ? lan : "") + "\n" + (ts != null ? ts : "");
        if (reset) {
            BridgeEndpointPolicy fresh = new BridgeEndpointPolicy(lan != null ? lan : "", ts != null ? ts : "");
            POLICIES.put(key, fresh);
            return fresh;
        }
        return POLICIES.computeIfAbsent(key, k -> new BridgeEndpointPolicy(lan != null ? lan : "", ts != null ? ts : ""));
    }

    private Object currentNetworkKey() {
        if (connectivity == null) return null;
        try { return connectivity.getActiveNetwork(); } catch (Throwable ignored) { return null; }
    }

    void onConnectivityChanged() {
        BridgeEndpointPolicy p = this.policy;
        if (p != null) {
            p.updateNetwork(currentNetworkKey());
        }
    }

    String getLanUrl() { return lanUrl; }
    String getTailscaleUrl() { return tailscaleUrl; }
    String getToken() { return token; }

    Map<String, String> getAuthHeaders() {
        Map<String, String> headers = new HashMap<>();
        if (token != null && !token.isEmpty()) {
            headers.put("Authorization", "Bearer " + token);
        }
        return headers;
    }
    String getActiveLabel() { return activeLabel; }
    String getActiveBaseUrl() { return activeBaseUrl; }
    long getLastLatencyMs() { return lastLatencyMs; }
    boolean isLastLsConnected() { return lastLsConnected; }
    boolean isLastAgyInstalled() { return lastAgyInstalled; }
    boolean isLastAgyReady() { return lastAgyReady; }
    boolean isLastCodexEnabled() { return lastCodexEnabled; }
    boolean isLastClaudeEnabled() { return lastClaudeEnabled; }

    void clearBitmapCache() {
        bitmapCache.evictAll();
    }

    void reloadFromPrefs() {
        String l = prefs.getString(PREF_LAN_URL, lanUrl);
        String t = prefs.getString(PREF_TS_URL, tailscaleUrl);
        String tk = prefs.getString(PREF_TOKEN, token);
        String cleanL = cleanBase(l);
        String cleanT = cleanBase(t);
        boolean endpointsChanged = !cleanL.equals(this.lanUrl) || !cleanT.equals(this.tailscaleUrl);
        this.lanUrl = cleanL;
        this.tailscaleUrl = cleanT;
        if (endpointsChanged || this.policy == null) {
            this.policy = policyFor(this.lanUrl, this.tailscaleUrl, false);
        }
        if (tk != null && !tk.isEmpty()) this.token = tk;
    }

    void invalidateBitmapUrl(String urlPrefix) {
        if (urlPrefix == null || urlPrefix.isEmpty()) return;
        Integer prev = bitmapEpochs.get(urlPrefix);
        bitmapEpochs.put(urlPrefix, (prev != null ? prev : 0) + 1);
    }

    private static String sha256Short(String raw) {
        try {
            byte[] dig = MessageDigest.getInstance("SHA-256")
                .digest((raw != null ? raw : "").getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(32);
            for (int i = 0; i < 16 && i < dig.length; i++) {
                int v = dig[i] & 0xFF;
                if (v < 16) sb.append('0');
                sb.append(Integer.toHexString(v));
            }
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(Math.abs((raw != null ? raw : "").hashCode()));
        }
    }

    private File transcriptDiskFile(String convId) {
        if (diskCacheDir == null || convId == null || convId.isEmpty()) return null;
        return new File(diskCacheDir, "tr_" + sha256Short(convId) + ".json");
    }

    private File feedDiskFile() {
        return diskCacheDir != null ? new File(diskCacheDir, "feed_home.json") : null;
    }

    private static String readDiskText(File file) {
        if (file == null || !file.isFile() || file.length() <= 0 || file.length() > 900_000L) return "";
        try (FileInputStream fis = new FileInputStream(file)) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream((int) Math.min(file.length(), 65536));
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) != -1) baos.write(buf, 0, n);
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private void writeDiskJsonAsync(final File file, final String jsonBody, final boolean pruneTranscripts) {
        if (file == null || diskCacheDir == null || jsonBody == null || jsonBody.isEmpty() || jsonBody.length() > 768_000) return;
        diskCacheExec.execute(() -> {
            try {
                if (!diskCacheDir.exists()) diskCacheDir.mkdirs();
                File tmp = new File(diskCacheDir, file.getName() + ".tmp");
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    fos.write(jsonBody.getBytes(StandardCharsets.UTF_8));
                }
                if (file.exists()) file.delete();
                if (!tmp.renameTo(file)) {
                    tmp.delete();
                }
                if (pruneTranscripts) {
                    File[] trs = diskCacheDir.listFiles((d, name) -> name.startsWith("tr_") && name.endsWith(".json"));
                    if (trs != null && trs.length > 30) {
                        Arrays.sort(trs, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
                        for (int i = 0; i < trs.length - 30; i++) {
                            trs[i].delete();
                        }
                    }
                }
            } catch (Throwable ignored) {}
        });
    }

    List<Models.ConversationItem> getCachedConversations() {
        List<Models.ConversationItem> mem = listCache.get("list:false");
        if (mem != null && !mem.isEmpty()) return new ArrayList<>(mem);
        String raw = readDiskText(feedDiskFile());
        if (!raw.isEmpty()) {
            try {
                JSONObject obj = new JSONObject(raw);
                List<Models.ConversationItem> parsed = parseConversationArray(obj.optJSONArray("conversations"));
                if (!parsed.isEmpty()) {
                    listCache.put("list:false", new ArrayList<>(parsed));
                    return parsed;
                }
            } catch (Throwable ignored) {}
        }
        return Collections.emptyList();
    }

    Models.TranscriptPayload getCachedTranscript(String convId) {
        if (convId == null || convId.isEmpty()) return null;
        synchronized (transcriptCache) {
            Models.TranscriptPayload hit = transcriptCache.get(convId);
            if (hit != null) return hit;
        }
        String raw = readDiskText(transcriptDiskFile(convId));
        if (!raw.isEmpty()) {
            try {
                Models.TranscriptPayload parsed = Models.parseTranscript(new JSONObject(raw));
                if (parsed != null) {
                    synchronized (transcriptCache) {
                        transcriptCache.put(convId, parsed);
                    }
                    return parsed;
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    String resolveUrl(String urlPath) {
        if (urlPath == null || urlPath.isEmpty()) return "";
        if (urlPath.startsWith("http://") || urlPath.startsWith("https://")) return urlPath;
        String base = activeBaseUrl;
        if (base == null || base.isEmpty()) {
            String[] urls = orderedUrls();
            for (String u : urls) {
                if (u != null && !u.isEmpty()) {
                    base = u;
                    break;
                }
            }
        }
        if (base == null || base.isEmpty()) return urlPath;
        return urlPath.startsWith("/") ? (base + urlPath) : (base + "/" + urlPath);
    }

    void saveConfig(String newLan, String newTs, String newToken) {
        this.lanUrl = cleanBase(newLan);
        this.tailscaleUrl = cleanBase(newTs);
        this.token = newToken != null ? newToken.trim() : "";
        this.activeBaseUrl = "";
        this.activeLabel = "Connecting";
        this.policy = policyFor(this.lanUrl, this.tailscaleUrl, true);
        clearBitmapCache();
        synchronized (transcriptCache) {
            transcriptCache.evictAll();
        }
        transcriptEtags.clear();
        listEtags.clear();
        listCache.clear();
        prefs.edit()
            .putString(PREF_LAN_URL, lanUrl)
            .putString(PREF_TS_URL, tailscaleUrl)
            .putString(PREF_TOKEN, token)
            .apply();
    }

    private static String cleanBase(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        while (t.endsWith("/")) t = t.substring(0, t.length() - 1);
        if (!t.isEmpty() && !t.startsWith("http://") && !t.startsWith("https://")) {
            t = "http://" + t;
        }
        return t;
    }

    Models.HealthInfo checkHealth() {
        Models.HealthInfo info = new Models.HealthInfo();
        BridgeEndpointPolicy p = this.policy;
        p.updateNetwork(currentNetworkKey());
        BridgeEndpointPolicy.Route[] routes = orderedRoutes(p);
        Exception lastErr = null;
        for (BridgeEndpointPolicy.Route route : routes) {
            long now = SystemClock.elapsedRealtime();
            BridgeEndpointPolicy.Attempt attempt = p.acquire(route, now);
            if (attempt == null) continue;
            long t0 = System.currentTimeMillis();
            boolean reachable = false;
            try {
                RawHttpResp raw = rawRequest(route.base + "/health", "GET", null, route.connectMs, 3500, null);
                JSONObject res = raw.json();
                if (!res.has("ok") || !res.optBoolean("ok", false)) {
                    throw new Exception("Invalid health payload");
                }
                long finishNow = SystemClock.elapsedRealtime();
                p.finish(attempt, true, finishNow);
                reachable = true;

                if (token != null && !token.isEmpty()
                        && res.has("authenticated") && !res.optBoolean("authenticated", true)) {
                    activeLabel = "Unauthorized";
                    lastLatencyMs = System.currentTimeMillis() - t0;
                    info.ok = false;
                    info.endpointLabel = route.label;
                    info.baseUrl = route.base;
                    info.error = "Unauthorized (check bridge token)";
                    return info;
                }

                long dt = System.currentTimeMillis() - t0;
                info.ok = true;
                info.lsConnected = res.optBoolean("lsConnected", false);
                info.agyInstalled = res.optBoolean("agyInstalled", false);
                info.agyReady = res.optBoolean("agyReady", false);
                info.codexEnabled = res.optBoolean("codexEnabled", false);
                info.claudeEnabled = res.optBoolean("claudeEnabled", false);
                info.codexRunningCount = res.optInt("codexRunningCount", 0);
                info.claudeRunningCount = res.optInt("claudeRunningCount", 0);
                info.endpointLabel = route.label;
                info.baseUrl = route.base;
                info.latencyMs = dt;
                if (p.shouldPublish(route, finishNow)) {
                    activeLabel = route.label;
                    activeBaseUrl = route.base;
                    lastLatencyMs = dt;
                } else if (!activeLabel.isEmpty()) {
                    info.endpointLabel = activeLabel;
                    info.baseUrl = activeBaseUrl;
                }
                lastLsConnected = info.lsConnected;
                lastAgyInstalled = info.agyInstalled;
                lastAgyReady = info.agyReady;
                lastCodexEnabled = info.codexEnabled;
                lastClaudeEnabled = info.claudeEnabled;
                return info;
            } catch (Exception e) {
                lastErr = e;
                if (!reachable) {
                    long failNow = SystemClock.elapsedRealtime();
                    if (e instanceof HttpStatusException) {
                        int st = ((HttpStatusException) e).status;
                        p.finish(attempt, st >= 300 && st < 500, failNow);
                        if (st >= 300 && st < 500) {
                            info.ok = false;
                            info.endpointLabel = route.label;
                            info.error = e.getMessage();
                            return info;
                        }
                    } else {
                        p.finish(attempt, Boolean.FALSE, failNow);
                    }
                }
            }
        }
        long nowEnd = SystemClock.elapsedRealtime();
        if (p.offline(nowEnd)) {
            activeLabel = "Offline";
            lastLatencyMs = -1L;
        }
        info.ok = false;
        info.endpointLabel = "Offline";
        info.error = lastErr != null ? lastErr.getMessage() : "Bridge unreachable";
        return info;
    }

    List<Models.ConversationItem> listConversations(boolean includeArchived) throws Exception {
        String key = "list:" + includeArchived;
        String cachedEtag = listCache.containsKey(key) ? listEtags.get(key) : null;
        RawHttpResp resp = requestApiWithEtag(
            "/api/conversations?pageSize=25&includeArchived=" + includeArchived,
            "GET", null, 16000, cachedEtag);
        if (resp.notModified) {
            List<Models.ConversationItem> cached = listCache.get(key);
            if (cached != null) return new ArrayList<>(cached);
        }
        JSONObject obj = resp.json();
        List<Models.ConversationItem> items = parseConversationArray(obj.optJSONArray("conversations"));
        listCache.put(key, new ArrayList<>(items));
        if (!includeArchived && resp.body != null && !resp.body.isEmpty()) {
            writeDiskJsonAsync(feedDiskFile(), resp.body, false);
        }
        if (resp.etag != null && !resp.etag.isEmpty()) {
            listEtags.put(key, resp.etag);
        }
        return items;
    }

    List<Models.ConversationItem> searchConversations(String query) throws Exception {
        String q = URLEncoder.encode(query != null ? query : "", "UTF-8");
        JSONObject obj = requestApi("/api/search?q=" + q, "GET", null);
        return parseConversationArray(obj.optJSONArray("results"));
    }

    Models.UsageSummary getUsage() throws Exception {
        JSONObject obj = requestApi("/api/usage", "GET", null, 20000);
        return Models.parseUsageSummary(obj);
    }

    List<ProviderLimits.BankedReset> getLastGeminiBankedResets() {
        return lastGeminiBankedResets;
    }

    List<ProviderLimits.Account> getProviderLimits() throws Exception {
        JSONObject obj = requestApi("/api/usage/providers", "GET", null, 15000);
        lastGeminiBankedResets = ProviderLimits.parseGeminiBankedResets(obj);
        return ProviderLimits.parse(obj);
    }

    List<ProviderLimits.Account> probeProviderLimits() throws Exception {
        JSONObject obj = requestApi("/api/usage/providers/probe", "POST", new JSONObject(), 22000);
        lastGeminiBankedResets = ProviderLimits.parseGeminiBankedResets(obj);
        return ProviderLimits.parse(obj);
    }

    List<ProviderLimits.Account> claimAntigravityReset(String resetId, String project) throws Exception {
        JSONObject body = new JSONObject();
        body.put("resetId", resetId != null ? resetId : "");
        if (project != null && !project.isEmpty()) body.put("project", project);
        JSONObject obj = requestApi("/api/usage/antigravity/claim-reset", "POST", body, 15000);
        lastGeminiBankedResets = ProviderLimits.parseGeminiBankedResets(obj);
        return ProviderLimits.parse(obj);
    }

    List<Models.ProviderModelCatalog> getProviderModels(boolean forceRefresh) throws Exception {
        if (!forceRefresh && cachedProviderCatalogs != null && !cachedProviderCatalogs.isEmpty()) {
            return cachedProviderCatalogs;
        }
        String path = forceRefresh ? "/api/models/providers?refresh=1" : "/api/models/providers";
        JSONObject obj = requestApi(path, "GET", null, 18000);
        List<Models.ProviderModelCatalog> cats = Models.parseProviderModelsResponse(obj);
        if (!cats.isEmpty()) cachedProviderCatalogs = cats;
        return cats;
    }

    List<Models.ProviderModelCatalog> getCachedProviderModels() {
        return cachedProviderCatalogs;
    }

    Map<String, Models.ProviderSetting> getProviderSettings() throws Exception {
        JSONObject obj = requestApi("/api/settings/providers", "GET", null, 12000);
        Map<String, Models.ProviderSetting> parsed = Models.parseProviderSettingsResponse(obj);
        if (!parsed.isEmpty()) cachedProviderSettings = parsed;
        return parsed;
    }

    Map<String, Models.ProviderSetting> getCachedProviderSettings() {
        return cachedProviderSettings;
    }

    Map<String, Models.ProviderSetting> updateProviderSettings(JSONObject body) throws Exception {
        JSONObject obj = requestApi("/api/settings/providers", "PATCH", body != null ? body : new JSONObject(), 12000);
        Map<String, Models.ProviderSetting> parsed = Models.parseProviderSettingsResponse(obj);
        if (!parsed.isEmpty()) cachedProviderSettings = parsed;
        return parsed;
    }

    WorkspacesListing getWorkspaces() throws Exception {
        JSONObject obj = requestApi("/api/workspaces", "GET", null, 12000);
        WorkspacesListing out = new WorkspacesListing();
        String[] defOut = new String[1];
        out.workspaces.addAll(Models.parseWorkspacesResponse(obj, defOut));
        out.defaultWorkspace = defOut[0] != null ? defOut[0] : "";
        return out;
    }

    Models.TranscriptPayload getTranscriptPage(String id, String cursor, int limit) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(id, "UTF-8")
            + "/transcript?limit=" + Math.max(10, limit)
            + (cursor != null && !cursor.isEmpty() ? ("&cursor=" + URLEncoder.encode(cursor, "UTF-8")) : "");
        JSONObject obj = requestApi(path, "GET", null, 18000);
        return Models.parseTranscript(obj);
    }

    Models.TranscriptPayload getTranscript(String id, int afterStep) throws Exception {
        int lim = (id != null && id.startsWith("provider:native:codex:")) ? 8 : 16;
        String path = "/api/conversations/" + URLEncoder.encode(id, "UTF-8")
            + "/transcript?afterStep=" + afterStep
            + (afterStep == -1 ? ("&limit=" + lim + "&compact=1") : "");
        String cachedEtag = null;
        Models.TranscriptPayload cached = null;
        if (afterStep == -1) {
            cached = getCachedTranscript(id);
            if (cached != null) cachedEtag = transcriptEtags.get(id);
        }
        RawHttpResp resp = requestApiWithEtag(path, "GET", null, 16000, cachedEtag);
        if (resp.notModified && cached != null) {
            return cached;
        }
        Models.TranscriptPayload payload = Models.parseTranscript(resp.json());
        if (afterStep == -1 && payload != null) {
            synchronized (transcriptCache) {
                transcriptCache.put(id, payload);
            }
            if (resp.body != null && !resp.body.isEmpty()) {
                writeDiskJsonAsync(transcriptDiskFile(id), resp.body, true);
            }
            if (resp.etag != null && !resp.etag.isEmpty()) {
                transcriptEtags.put(id, resp.etag);
            } else {
                transcriptEtags.remove(id);
            }
        }
        return payload;
    }

    String getArtifactContent(String convId, String filename) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8")
            + "/artifacts/" + URLEncoder.encode(filename, "UTF-8");
        JSONObject obj = requestApi(path, "GET", null);
        return obj.optString("content", "");
    }

    FilesListing listFiles(String convId, String query) throws Exception {
        return listFiles(convId, query, "", "", "all");
    }

    FilesListing listFiles(String convId, String query, String cwd, String dir, String scope) throws Exception {
        StringBuilder path = new StringBuilder();
        if (convId != null && !convId.isEmpty() && !"_workspace".equals(convId)) {
            path.append("/api/conversations/").append(URLEncoder.encode(convId, "UTF-8")).append("/files");
        } else {
            path.append("/api/files");
        }
        path.append("?q=").append(URLEncoder.encode(query != null ? query : "", "UTF-8"));
        if (cwd != null && !cwd.isEmpty()) path.append("&cwd=").append(URLEncoder.encode(cwd, "UTF-8"));
        if (dir != null && !dir.isEmpty()) path.append("&dir=").append(URLEncoder.encode(dir, "UTF-8"));
        if (scope != null && !scope.isEmpty()) path.append("&scope=").append(URLEncoder.encode(scope, "UTF-8"));
        JSONObject obj = requestApi(path.toString(), "GET", null);
        FilesListing out = new FilesListing();
        out.dir = obj.optString("dir", "");
        JSONArray ws = obj.optJSONArray("workspaces");
        if (ws != null) {
            for (int i = 0; i < ws.length(); i++) {
                String w = ws.optString(i, "");
                if (!w.isEmpty()) out.workspaces.add(w);
            }
        }
        JSONArray ds = obj.optJSONArray("directories");
        if (ds != null) {
            for (int i = 0; i < ds.length(); i++) {
                JSONObject dro = ds.optJSONObject(i);
                if (dro == null) continue;
                Models.FileEntry d = new Models.FileEntry();
                d.name = dro.optString("name", "");
                d.relPath = dro.optString("relPath", d.name);
                d.path = dro.optString("path", "");
                d.root = dro.optString("root", "");
                d.kind = "dir";
                if (!d.name.isEmpty()) out.directories.add(d);
            }
        }
        JSONArray fs = obj.optJSONArray("files");
        if (fs != null) {
            for (int i = 0; i < fs.length(); i++) {
                JSONObject fo = fs.optJSONObject(i);
                if (fo == null) continue;
                Models.FileEntry e = new Models.FileEntry();
                e.name = fo.optString("name", "");
                e.relPath = fo.optString("relPath", e.name);
                e.path = fo.optString("path", "");
                e.root = fo.optString("root", "");
                e.kind = fo.optString("kind", "file");
                e.mimeType = fo.optString("mimeType", "");
                e.sizeBytes = fo.optLong("sizeBytes", 0L);
                e.mtimeMs = fo.optLong("mtimeMs", 0L);
                e.isUpload = fo.optBoolean("isUpload", false);
                e.isArtifact = fo.optBoolean("isArtifact", false);
                e.canDelete = fo.optBoolean("canDelete", false);
                e.urlPath = fo.optString("urlPath", "");
                e.thumbUrlPath = fo.optString("thumbUrlPath", "");
                if (!e.path.isEmpty()) out.files.add(e);
            }
        }
        return out;
    }

    void deleteUploadedFile(String convId, String filePath) throws Exception {
        String scope = (convId != null && !convId.isEmpty()) ? convId : "_mobile_uploads";
        String path = "/api/conversations/" + URLEncoder.encode(scope, "UTF-8")
            + "/file?path=" + URLEncoder.encode(filePath != null ? filePath : "", "UTF-8");
        requestApi(path, "DELETE", null, 12000);
    }

    Models.FilePreview getFilePreview(String convId, String filePath) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8")
            + "/file?path=" + URLEncoder.encode(filePath != null ? filePath : "", "UTF-8");
        JSONObject obj = requestApi(path, "GET", null);
        Models.FilePreview fp = new Models.FilePreview();
        fp.name = obj.optString("name", "");
        fp.path = obj.optString("path", "");
        fp.mimeType = obj.optString("mimeType", "text/plain");
        fp.sizeBytes = obj.optLong("sizeBytes", 0L);
        fp.isImage = obj.optBoolean("isImage", false);
        fp.isPdf = obj.optBoolean("isPdf", false);
        fp.isVideo = obj.optBoolean("isVideo", false);
        fp.isAudio = obj.optBoolean("isAudio", false);
        fp.isBinary = obj.optBoolean("isBinary", false);
        fp.truncated = obj.optBoolean("truncated", false);
        fp.urlPath = obj.optString("urlPath", "");
        fp.thumbUrlPath = obj.optString("thumbUrlPath", "");
        fp.content = obj.optString("content", "");
        return fp;
    }

    private static List<Models.GitRepoChanges> parseGitReposArray(JSONArray repos) {
        List<Models.GitRepoChanges> out = new ArrayList<>();
        if (repos == null) return out;
        for (int i = 0; i < repos.length(); i++) {
            JSONObject ro = repos.optJSONObject(i);
            if (ro == null) continue;
            Models.GitRepoChanges rc = new Models.GitRepoChanges();
            rc.workspace = ro.optString("workspace", "");
            rc.workspaceName = ro.optString("workspaceName", "");
            rc.branch = ro.optString("branch", "");
            rc.ahead = ro.optInt("ahead", 0);
            rc.behind = ro.optInt("behind", 0);
            rc.stashCount = ro.optInt("stashCount", 0);
            JSONArray brs = ro.optJSONArray("branches");
            if (brs != null) {
                for (int b = 0; b < brs.length(); b++) {
                    String bn = brs.optString(b, "").trim();
                    if (!bn.isEmpty()) rc.branches.add(bn);
                }
            }
            rc.stagedCount = ro.optInt("stagedCount", 0);
            rc.unstagedCount = ro.optInt("unstagedCount", 0);
            JSONArray fs = ro.optJSONArray("files");
            if (fs != null) {
                for (int j = 0; j < fs.length(); j++) {
                    JSONObject fo = fs.optJSONObject(j);
                    if (fo == null) continue;
                    Models.GitFileChange gf = new Models.GitFileChange();
                    gf.status = fo.optString("status", "M");
                    gf.staged = fo.optBoolean("staged", false);
                    gf.unstaged = fo.optBoolean("unstaged", true);
                    gf.name = fo.optString("name", "");
                    gf.path = fo.optString("path", "");
                    gf.relPath = fo.optString("relPath", gf.name);
                    gf.added = fo.optInt("added", 0);
                    gf.removed = fo.optInt("removed", 0);
                    gf.diff = fo.optString("diff", "");
                    rc.files.add(gf);
                }
            }
            JSONArray commits = ro.optJSONArray("recentCommits");
            if (commits != null) {
                for (int k = 0; k < commits.length(); k++) {
                    JSONObject co = commits.optJSONObject(k);
                    if (co == null) continue;
                    Models.GitCommitItem ci = new Models.GitCommitItem();
                    ci.hash = co.optString("hash", "");
                    ci.message = co.optString("message", "");
                    ci.author = co.optString("author", "");
                    ci.relativeTime = co.optString("relativeTime", "");
                    if (!ci.hash.isEmpty() || !ci.message.isEmpty()) rc.recentCommits.add(ci);
                }
            }
            out.add(rc);
        }
        return out;
    }

    List<Models.GitRepoChanges> getGitDiff(String convId) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/git";
        JSONObject obj = requestApi(path, "GET", null);
        return parseGitReposArray(obj.optJSONArray("repos"));
    }

    List<Models.GitRepoChanges> runGitAction(String convId, String workspace, String action,
                                             String filePath, String message, boolean stageAll) throws Exception {
        return runGitAction(convId, workspace, action, filePath, message, stageAll, "", false);
    }

    List<Models.GitRepoChanges> runGitAction(String convId, String workspace, String action,
                                             String filePath, String message, boolean stageAll,
                                             String branch, boolean confirm) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/git/action";
        JSONObject body = new JSONObject();
        if (workspace != null && !workspace.isEmpty()) body.put("workspace", workspace);
        body.put("action", action != null ? action : "");
        if (filePath != null && !filePath.isEmpty()) body.put("filePath", filePath);
        if (message != null && !message.isEmpty()) body.put("message", message);
        if (branch != null && !branch.isEmpty()) body.put("branch", branch);
        if (confirm) body.put("confirm", true);
        body.put("stageAll", stageAll);
        JSONObject res = requestApi(path, "POST", body, 20000);
        return parseGitReposArray(res.optJSONArray("repos"));
    }

    Models.TranscriptPayload getSubagentTranscript(String convId, String subagentId) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8")
            + "/subagents/" + URLEncoder.encode(subagentId, "UTF-8") + "/transcript";
        JSONObject obj = requestApi(path, "GET", null, 20000);
        return Models.parseTranscript(obj);
    }

    List<Models.ConversationItem> getSubagents(String convId) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/subagents";
        JSONObject obj = requestApi(path, "GET", null);
        return parseConversationArray(obj.optJSONArray("subagents"));
    }

    Models.AttachmentDraft uploadAttachment(String convIdOrNull, String filename, String mimeType, byte[] data) throws Exception {
        final byte[] safe = data != null ? data : new byte[0];
        return uploadAttachmentStream(convIdOrNull, filename, mimeType, "", safe.length,
            () -> new ByteArrayInputStream(safe), null);
    }

    Models.AttachmentDraft uploadAttachmentStream(String convIdOrNull, String filename, String mimeType,
                                                  String workspaceDir, long knownSizeBytes,
                                                  UploadStreamOpener opener, UploadProgressListener progressCb) throws Exception {
        String safeName = (filename != null && !filename.isEmpty()) ? filename : "upload.bin";
        String safeMime = (mimeType != null && !mimeType.isEmpty()) ? mimeType : "application/octet-stream";
        String baseEndpoint = (convIdOrNull != null && !convIdOrNull.isEmpty() && !"_workspace".equals(convIdOrNull))
            ? ("/api/conversations/" + URLEncoder.encode(convIdOrNull, "UTF-8") + "/upload")
            : "/api/uploads";
        StringBuilder qs = new StringBuilder(baseEndpoint);
        qs.append("?filename=").append(URLEncoder.encode(safeName, "UTF-8"));
        qs.append("&mimeType=").append(URLEncoder.encode(safeMime, "UTF-8"));
        if (workspaceDir != null && !workspaceDir.isEmpty()) {
            qs.append("&workspace=").append(URLEncoder.encode(workspaceDir, "UTF-8"));
        }
        String path = qs.toString();

        BridgeEndpointPolicy p = this.policy;
        p.updateNetwork(currentNetworkKey());
        BridgeEndpointPolicy.Route[] routes = orderedRoutes(p);
        Exception lastErr = null;
        boolean attempted = false;
        for (BridgeEndpointPolicy.Route route : routes) {
            long now = SystemClock.elapsedRealtime();
            BridgeEndpointPolicy.Attempt attempt = p.acquire(route, now);
            if (attempt == null) continue;
            attempted = true;
            HttpURLConnection conn = null;
            boolean streamStarted = false;
            try {
                conn = (HttpURLConnection) URI.create(route.base + path).toURL().openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(route.connectMs);
                conn.setReadTimeout(90000);
                conn.setDoOutput(true);
                conn.setRequestProperty("Accept", "application/json");
                conn.setRequestProperty("Content-Type", "application/octet-stream");
                conn.setRequestProperty("X-Filename", safeName);
                conn.setRequestProperty("X-Mime-Type", safeMime);
                if (token != null && !token.isEmpty()) {
                    conn.setRequestProperty("Authorization", "Bearer " + token);
                }
                if (knownSizeBytes >= 0) {
                    conn.setFixedLengthStreamingMode(knownSizeBytes);
                } else {
                    conn.setChunkedStreamingMode(32768);
                }
                InputStream rawIn;
                try {
                    rawIn = opener.open();
                    if (rawIn == null) throw new Exception("Cannot open upload stream");
                } catch (Exception localErr) {
                    p.finish(attempt, null, SystemClock.elapsedRealtime());
                    throw localErr;
                }
                conn.connect();
                streamStarted = true;
                long sent = 0L;
                try (InputStream in = rawIn;
                     OutputStream os = conn.getOutputStream()) {
                    byte[] buf = new byte[32768];
                    int n;
                    long lastNotify = 0L;
                    while ((n = in.read(buf)) != -1) {
                        os.write(buf, 0, n);
                        sent += n;
                        if (progressCb != null && (sent - lastNotify >= 49152L || (knownSizeBytes > 0 && sent >= knownSizeBytes))) {
                            lastNotify = sent;
                            progressCb.onProgress(sent, knownSizeBytes);
                        }
                    }
                    os.flush();
                }
                if (progressCb != null) progressCb.onProgress(sent, knownSizeBytes > 0 ? knownSizeBytes : sent);

                int code = conn.getResponseCode();
                InputStream rawIs = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
                String respText = readTextStream(rawIs, conn.getContentEncoding());
                long fin = SystemClock.elapsedRealtime();
                if (code < 200 || code >= 300) {
                    p.finish(attempt, code < 500, fin);
                    String msg = parseErrorMessage(respText, code);
                    throw new HttpStatusException(code, msg);
                }
                p.finish(attempt, true, fin);
                if (p.shouldPublish(route, fin)) {
                    activeBaseUrl = route.base;
                    activeLabel = route.label;
                }
                JSONObject res = respText.isEmpty() ? new JSONObject() : new JSONObject(respText);
                Models.AttachmentDraft d = new Models.AttachmentDraft();
                d.name = res.optString("name", safeName);
                d.path = res.optString("path", "");
                d.mimeType = res.optString("mimeType", safeMime);
                d.sizeBytes = res.optLong("sizeBytes", Math.max(0L, sent));
                d.urlPath = res.optString("urlPath", "");
                d.thumbUrlPath = res.optString("thumbUrlPath", "");
                d.status = "ready";
                d.progressPct = 100;
                d.isQuote = false;
                return d;
            } catch (Exception e) {
                if (conn != null) {
                    try { conn.disconnect(); } catch (Exception ignored) {}
                }
                long fin = SystemClock.elapsedRealtime();
                if (e instanceof HttpStatusException) {
                    throw e;
                }
                p.finish(attempt, Boolean.FALSE, fin);
                lastErr = e;
                if (streamStarted && !isPreSendConnectFailure(e)) {
                    throw new Exception("Upload interrupted (" + (e.getMessage() != null ? e.getMessage() : "network error") + ")");
                }
            }
        }
        if (!attempted && p.offline(SystemClock.elapsedRealtime())) {
            activeLabel = "Offline";
            lastLatencyMs = -1L;
        }
        throw (lastErr != null ? lastErr : new Exception("Bridge unreachable"));
    }

    Models.ConversationItem createConversation(String title, String projectId, String model, String prompt) throws Exception {
        return createConversation(title, projectId, model, prompt, null, "");
    }

    Models.ConversationItem createConversation(String title, String projectId, String model, String prompt, List<Models.AttachmentDraft> attachments) throws Exception {
        return createConversation(title, projectId, model, prompt, attachments, "");
    }

    Models.ConversationItem createConversation(String title, String projectId, String model, String prompt, List<Models.AttachmentDraft> attachments, String mode) throws Exception {
        return createConversation(title, projectId, "", "", model, "", "", prompt, attachments, mode);
    }

    Models.ConversationItem createConversation(String title, String projectId, String cwd, String provider,
                                               String model, String effort, String approvalMode,
                                               String prompt, List<Models.AttachmentDraft> attachments, String mode) throws Exception {
        JSONObject body = new JSONObject();
        body.put("prompt", prompt != null ? prompt : "");
        if (provider != null && !provider.trim().isEmpty()) body.put("provider", provider.trim());
        body.put("model", model != null && !model.trim().isEmpty() ? model.trim() : "pro");
        if (effort != null && !effort.trim().isEmpty()) body.put("effort", effort.trim());
        if (approvalMode != null && !approvalMode.trim().isEmpty()) body.put("approvalMode", approvalMode.trim());
        if (mode != null && !mode.trim().isEmpty()) body.put("mode", mode.trim());
        if (title != null && !title.trim().isEmpty()) body.put("title", title.trim());
        if (cwd != null && !cwd.trim().isEmpty()) body.put("cwd", cwd.trim());
        if (projectId != null && !projectId.trim().isEmpty() && !"outside-of-project".equals(projectId)) {
            body.put("projectId", projectId.trim());
        }
        putAttachmentsJson(body, attachments);
        JSONObject res = requestApi("/api/conversations", "POST", body, 45000);
        listEtags.clear();
        Models.ConversationItem conv = Models.parseConversation(res.optJSONObject("conversation"));
        if (conv.id.isEmpty()) {
            conv.id = res.optString("conversationId", "");
        }
        return conv;
    }

    Models.BtwResult sendBtw(String convIdOrNull, String question) throws Exception {
        JSONObject body = new JSONObject();
        body.put("question", question != null ? question : "");
        String path = (convIdOrNull != null && !convIdOrNull.isEmpty())
            ? ("/api/conversations/" + URLEncoder.encode(convIdOrNull, "UTF-8") + "/btw")
            : "/api/btw";
        JSONObject res = requestApi(path, "POST", body, 95000);
        Models.BtwResult out = new Models.BtwResult();
        out.ok = res.optBoolean("ok", false);
        out.needsAgyLogin = res.optBoolean("needsAgyLogin", false);
        out.response = res.optString("response", "");
        out.error = res.optString("error", "");
        out.durationSeconds = res.optDouble("durationSeconds", 0.0);
        out.totalTokens = res.optLong("totalTokens", 0L);
        return out;
    }

    Models.PermissionResult resolvePermission(String convId, String requestId, String optionId, boolean cancelled) throws Exception {
        return resolvePermission(convId, requestId, optionId, cancelled, null, false, "");
    }

    Models.PermissionResult resolvePermission(String convId, String requestId, String optionId, boolean cancelled, Map<String, List<String>> answers) throws Exception {
        return resolvePermission(convId, requestId, optionId, cancelled, answers, false, "");
    }

    Models.PermissionResult resolvePermission(String convId, String requestId, String optionId, boolean cancelled,
                                              Map<String, List<String>> answers, boolean fallbackToMessage, String formattedAnswer) throws Exception {
        JSONObject body = new JSONObject();
        if (requestId != null && !requestId.isEmpty()) body.put("requestId", requestId);
        if (optionId != null && !optionId.isEmpty()) body.put("optionId", optionId);
        body.put("cancelled", cancelled);
        if (fallbackToMessage) body.put("fallbackToMessage", true);
        if (formattedAnswer != null && !formattedAnswer.isEmpty()) body.put("formattedAnswer", formattedAnswer);
        if (answers != null && !answers.isEmpty()) {
            JSONObject aObj = new JSONObject();
            for (Map.Entry<String, List<String>> e : answers.entrySet()) {
                List<String> vals = e.getValue();
                if (vals == null || vals.isEmpty()) continue;
                if (vals.size() == 1) {
                    aObj.put(e.getKey(), vals.get(0));
                } else {
                    JSONArray arr = new JSONArray();
                    for (String v : vals) arr.put(v);
                    aObj.put(e.getKey(), arr);
                }
            }
            body.put("answers", aObj);
        }
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/permission";
        JSONObject res = requestApi(path, "POST", body, 25000);
        transcriptEtags.remove(convId);
        synchronized (transcriptCache) {
            transcriptCache.evictAll();
        }
        listEtags.clear();
        Models.PermissionResult pr = new Models.PermissionResult();
        if (res != null) {
            pr.ok = res.optBoolean("ok", true);
            pr.resolvedPopup = res.optBoolean("resolvedPopup", true);
            pr.queuedMessage = res.optBoolean("queuedMessage", false);
            pr.notice = res.optString("notice", "");
        }
        return pr;
    }

    Models.ConversationItem sendFollowup(String convId, String prompt, String model) throws Exception {
        return sendFollowup(convId, prompt, model, "", "", null);
    }

    Models.ConversationItem sendFollowup(String convId, String prompt, String model, List<Models.AttachmentDraft> attachments) throws Exception {
        return sendFollowup(convId, prompt, model, "", "", attachments);
    }

    Models.ConversationItem sendFollowup(String convId, String prompt, String model, String effort, String approvalMode, List<Models.AttachmentDraft> attachments) throws Exception {
        JSONObject body = new JSONObject();
        body.put("prompt", prompt != null ? prompt : "");
        body.put("model", model != null && !model.trim().isEmpty() ? model.trim() : "pro");
        if (effort != null && !effort.trim().isEmpty()) body.put("effort", effort.trim());
        if (approvalMode != null && !approvalMode.trim().isEmpty()) body.put("approvalMode", approvalMode.trim());
        putAttachmentsJson(body, attachments);
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/followup";
        JSONObject res = requestApi(path, "POST", body, 35000);
        listEtags.clear();
        Models.ConversationItem conv = Models.parseConversation(res.optJSONObject("conversation"));
        if (conv.id.isEmpty()) {
            conv.id = res.optString("conversationId", "");
        }
        return conv;
    }

    void sendMessageInChat(String convId, String prompt, List<Models.AttachmentDraft> attachments) throws Exception {
        sendMessageInChat(convId, prompt, "", "", "", attachments, "send");
    }

    void sendMessageInChat(String convId, String prompt, String model, String effort, String approvalMode,
                           List<Models.AttachmentDraft> attachments, String mode) throws Exception {
        JSONObject body = new JSONObject();
        body.put("prompt", prompt != null ? prompt : "");
        if (model != null && !model.trim().isEmpty()) body.put("model", model.trim());
        if (effort != null && !effort.trim().isEmpty()) body.put("effort", effort.trim());
        if (approvalMode != null && !approvalMode.trim().isEmpty()) body.put("approvalMode", approvalMode.trim());
        if (mode != null && !mode.trim().isEmpty()) body.put("mode", mode.trim());
        putAttachmentsJson(body, attachments);
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/message";
        requestApi(path, "POST", body, 35000);
        transcriptEtags.remove(convId);
        listEtags.clear();
    }

    Models.QueueState enqueueMessage(String convId, String prompt, String model, String effort, String approvalMode,
                                     List<Models.AttachmentDraft> attachments, String mode) throws Exception {
        JSONObject body = new JSONObject();
        body.put("prompt", prompt != null ? prompt : "");
        if (model != null && !model.trim().isEmpty()) body.put("model", model.trim());
        if (effort != null && !effort.trim().isEmpty()) body.put("effort", effort.trim());
        if (approvalMode != null && !approvalMode.trim().isEmpty()) body.put("approvalMode", approvalMode.trim());
        if (mode != null && !mode.trim().isEmpty()) body.put("mode", mode.trim());
        putAttachmentsJson(body, attachments);
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/queue";
        JSONObject res = requestApi(path, "POST", body, 18000);
        return Models.parseQueueState(res.optJSONObject("queue"));
    }

    Models.QueueState setQueuePaused(String convId, boolean paused) throws Exception {
        JSONObject body = new JSONObject();
        body.put("paused", paused);
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/queue";
        JSONObject res = requestApi(path, "PATCH", body, 16000);
        return Models.parseQueueState(res.optJSONObject("queue"));
    }

    Models.QueueState updateQueuedItem(String convId, String qid, String newText, String direction) throws Exception {
        JSONObject body = new JSONObject();
        if (newText != null) body.put("text", newText);
        if (direction != null && !direction.isEmpty()) body.put("direction", direction);
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8")
            + "/queue/" + URLEncoder.encode(qid, "UTF-8");
        JSONObject res = requestApi(path, "PATCH", body, 16000);
        return Models.parseQueueState(res.optJSONObject("queue"));
    }

    Models.QueueState sendQueuedItemNow(String convId, String qid, String action) throws Exception {
        JSONObject body = new JSONObject();
        body.put("action", (action != null && !action.isEmpty()) ? action : "send_now");
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8")
            + "/queue/" + URLEncoder.encode(qid, "UTF-8");
        JSONObject res = requestApi(path, "PATCH", body, 35000);
        return Models.parseQueueState(res.optJSONObject("queue"));
    }

    Models.QueueState deleteQueuedItem(String convId, String qid) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8")
            + "/queue/" + URLEncoder.encode(qid, "UTF-8");
        JSONObject res = requestApi(path, "DELETE", null, 16000);
        return Models.parseQueueState(res.optJSONObject("queue"));
    }

    Models.QueueState clearQueue(String convId) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/queue";
        JSONObject res = requestApi(path, "DELETE", null, 16000);
        return Models.parseQueueState(res.optJSONObject("queue"));
    }

    JSONObject runChatCommand(String convId, String command, String args) throws Exception {
        return runChatCommand(convId, command, args, null);
    }

    JSONObject runChatCommand(String convId, String command, String args, JSONObject extra) throws Exception {
        JSONObject body = extra != null ? new JSONObject(extra.toString()) : new JSONObject();
        body.put("command", command != null ? command : "");
        if (args != null && !args.isEmpty()) body.put("args", args);
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/command";
        return requestApi(path, "POST", body, 35000);
    }

    Models.TaskLogChunk getTaskLog(String convId, String taskId, long offset) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8")
            + "/tasks/" + URLEncoder.encode(taskId, "UTF-8")
            + "/log?offset=" + offset;
        JSONObject res = requestApi(path, "GET", null, 12000);
        Models.TaskLogChunk chunk = new Models.TaskLogChunk();
        chunk.ok = res.optBoolean("ok", false);
        chunk.taskId = res.optString("taskId", taskId);
        chunk.exists = res.optBoolean("exists", false);
        chunk.sizeBytes = res.optLong("sizeBytes", 0L);
        chunk.nextOffset = res.optLong("nextOffset", 0L);
        chunk.mtimeMs = res.optLong("mtimeMs", 0L);
        chunk.running = res.optBoolean("running", false);
        chunk.content = res.optString("content", "");
        return chunk;
    }

    Models.ProviderCommandsResult getConversationCommands(String convId) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/commands";
        JSONObject res = requestApi(path, "GET", null, 12000);
        Models.ProviderCommandsResult out = new Models.ProviderCommandsResult();
        out.provider = res.optString("provider", "");
        JSONArray cmds = res.optJSONArray("commands");
        if (cmds != null) {
            for (int i = 0; i < cmds.length(); i++) {
                JSONObject co = cmds.optJSONObject(i);
                if (co == null) continue;
                Models.SlashCommand sc = new Models.SlashCommand();
                sc.name = co.optString("name", "");
                sc.slash = co.optString("slash", sc.name.isEmpty() ? "" : ("/" + sc.name));
                sc.description = co.optString("description", "");
                sc.argumentHint = co.optString("argumentHint", "");
                sc.scope = co.optString("scope", "provider");
                sc.interactive = co.optBoolean("interactive", false);
                if (!sc.slash.isEmpty()) out.commands.add(sc);
            }
        }
        JSONArray rps = res.optJSONArray("revertPoints");
        if (rps != null) {
            for (int i = 0; i < rps.length(); i++) {
                JSONObject ro = rps.optJSONObject(i);
                if (ro == null) continue;
                Models.RevertPoint rp = new Models.RevertPoint();
                rp.turnId = ro.optString("turnId", "");
                rp.index = ro.optInt("index", i + 1);
                rp.preview = ro.optString("preview", "Turn " + rp.index);
                rp.itemCount = ro.optInt("itemCount", 0);
                if (!rp.turnId.isEmpty()) out.revertPoints.add(rp);
            }
        }
        return out;
    }

    Models.ConversationItem handoffConversation(String sourceConvId, String targetProvider,
                                                String targetModel, String targetEngine,
                                                String cwd, String prompt) throws Exception {
        return handoffConversation(sourceConvId, targetProvider, targetModel, targetEngine, cwd, prompt, "", "");
    }

    Models.ConversationItem handoffConversation(String sourceConvId, String targetProvider,
                                                String targetModel, String targetEngine,
                                                String cwd, String prompt,
                                                String effort, String approvalMode) throws Exception {
        JSONObject body = new JSONObject();
        body.put("targetProvider", targetProvider != null ? targetProvider : "");
        if (targetModel != null && !targetModel.isEmpty()) body.put("targetModel", targetModel);
        if (targetEngine != null && !targetEngine.isEmpty()) body.put("targetEngine", targetEngine);
        if (cwd != null && !cwd.isEmpty()) body.put("cwd", cwd);
        if (prompt != null && !prompt.isEmpty()) body.put("prompt", prompt);
        if (effort != null && !effort.isEmpty()) body.put("effort", effort);
        if (approvalMode != null && !approvalMode.isEmpty()) body.put("approvalMode", approvalMode);
        String path = "/api/conversations/" + URLEncoder.encode(sourceConvId, "UTF-8") + "/handoff";
        JSONObject res = requestApi(path, "POST", body, 45000);
        Models.ConversationItem conv = Models.parseConversation(res.optJSONObject("conversation"));
        if (conv.id.isEmpty()) {
            conv.id = res.optString("conversationId", "");
        }
        return conv;
    }

    interface SseListener {
        void onEvent(String eventType, JSONObject data);
        void onDisconnected(Exception error);
    }

    static final class SseSubscription implements AutoCloseable {
        private volatile boolean closed = false;
        private volatile HttpURLConnection activeConn = null;
        private Thread thread;

        void attach(Thread t) { this.thread = t; }
        void setConn(HttpURLConnection c) { this.activeConn = c; }
        boolean isClosed() { return closed; }

        @Override
        public void close() {
            closed = true;
            HttpURLConnection c = activeConn;
            if (c != null) {
                try { c.disconnect(); } catch (Exception ignored) {}
            }
            if (thread != null) {
                thread.interrupt();
            }
        }
    }

    SseSubscription connectEventStream(final String convIdFilter, final SseListener listener) {
        final SseSubscription sub = new SseSubscription();
        Thread t = new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                String rel = "/api/events" + (convIdFilter != null && !convIdFilter.isEmpty()
                    ? ("?convId=" + URLEncoder.encode(convIdFilter, "UTF-8")) : "");
                BridgeEndpointPolicy p = this.policy;
                p.updateNetwork(currentNetworkKey());
                BridgeEndpointPolicy.Route[] routes = orderedRoutes(p);
                BridgeEndpointPolicy.Route connectedRoute = null;
                Exception lastErr = null;
                for (BridgeEndpointPolicy.Route route : routes) {
                    if (sub.isClosed()) break;
                    long now = SystemClock.elapsedRealtime();
                    BridgeEndpointPolicy.Attempt attempt = p.acquire(route, now);
                    if (attempt == null) continue;
                    HttpURLConnection tryConn = null;
                    try {
                        tryConn = (HttpURLConnection) URI.create(route.base + rel).toURL().openConnection();
                        tryConn.setInstanceFollowRedirects(false);
                        sub.setConn(tryConn);
                        tryConn.setRequestMethod("GET");
                        tryConn.setConnectTimeout(route.connectMs);
                        tryConn.setReadTimeout(35000);
                        tryConn.setRequestProperty("Accept", "text/event-stream");
                        if (token != null && !token.isEmpty()) {
                            tryConn.setRequestProperty("Authorization", "Bearer " + token);
                        }
                        int code = tryConn.getResponseCode();
                        long fin = SystemClock.elapsedRealtime();
                        if (code >= 200 && code < 300) {
                            p.finish(attempt, true, fin);
                            if (p.shouldPublish(route, fin)) {
                                activeBaseUrl = route.base;
                                activeLabel = route.label;
                            }
                            conn = tryConn;
                            connectedRoute = route;
                            break;
                        }
                        try { tryConn.disconnect(); } catch (Exception ignored) {}
                        p.finish(attempt, code < 500, fin);
                        throw new HttpStatusException(code, "SSE HTTP " + code);
                    } catch (Exception e) {
                        if (tryConn != null) {
                            try { tryConn.disconnect(); } catch (Exception ignored) {}
                        }
                        lastErr = e;
                        if (e instanceof HttpStatusException) {
                            throw e;
                        }
                        p.finish(attempt, Boolean.FALSE, SystemClock.elapsedRealtime());
                    }
                }
                if (conn == null || connectedRoute == null) {
                    throw (lastErr != null ? lastErr : new Exception("No reachable bridge route for SSE"));
                }
                try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8), 2048)) {
                    String curEvent = "message";
                    StringBuilder dataBuf = new StringBuilder();
                    String line;
                    while (!sub.isClosed() && (line = br.readLine()) != null) {
                        if (line.startsWith(":")) continue;
                        if (line.isEmpty()) {
                            if (dataBuf.length() > 0 && listener != null) {
                                JSONObject obj = new JSONObject();
                                try { obj = new JSONObject(dataBuf.toString()); } catch (Exception ignored) {}
                                listener.onEvent(curEvent, obj);
                            }
                            curEvent = "message";
                            dataBuf.setLength(0);
                            continue;
                        }
                        if (line.startsWith("event:")) {
                            curEvent = line.substring(6).trim();
                        } else if (line.startsWith("data:")) {
                            if (dataBuf.length() > 0) dataBuf.append('\n');
                            dataBuf.append(line.substring(5).trim());
                        }
                    }
                }
                if (!sub.isClosed() && listener != null) listener.onDisconnected(null);
            } catch (Exception e) {
                if (!sub.isClosed() && listener != null) listener.onDisconnected(e);
            } finally {
                if (conn != null) {
                    try { conn.disconnect(); } catch (Exception ignored) {}
                }
            }
        }, "cybr-sse");
        t.setDaemon(true);
        sub.attach(t);
        t.start();
        return sub;
    }

    void stopConversation(String convId) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/stop";
        requestApi(path, "POST", new JSONObject(), 18000);
    }

    Models.ConversationItem updateConversation(String convId, JSONObject annotations) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8");
        JSONObject res = requestApi(path, "PATCH", annotations);
        JSONObject conv = res.optJSONObject("conversation");
        return Models.parseConversation(conv != null ? conv : res);
    }

    void deleteConversation(String convId) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8");
        requestApi(path, "DELETE", null);
        synchronized (transcriptCache) {
            transcriptCache.evictAll();
        }
        transcriptEtags.remove(convId);
        File df = transcriptDiskFile(convId);
        if (df != null && df.exists()) df.delete();
    }

    static Bitmap decodeSampledBitmap(byte[] bytes, int maxDimPx) throws Exception {
        if (bytes == null || bytes.length == 0) {
            throw new Exception("Empty image payload");
        }
        int targetMax = Math.max(200, maxDimPx);
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw new Exception("Unsupported or invalid image data");
        }
        int sample = 1;
        int w = bounds.outWidth;
        int h = bounds.outHeight;
        while ((w / sample) > targetMax * 1.35 || (h / sample) > targetMax * 1.35) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = Math.max(1, sample);
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
        if (decoded == null) {
            throw new Exception("Failed to decode image");
        }
        return decoded;
    }

    Bitmap fetchBitmap(String urlPathOrUrl, int maxDimPx) throws Exception {
        if (urlPathOrUrl == null || urlPathOrUrl.trim().isEmpty()) {
            throw new Exception("Empty image URL");
        }
        int targetMax = Math.max(200, maxDimPx);
        Integer epoch = bitmapEpochs.get(urlPathOrUrl);
        String cacheKey = urlPathOrUrl + "#" + (epoch != null ? epoch : 0) + "#" + targetMax;
        Bitmap cached = bitmapCache.get(cacheKey);
        if (cached != null && !cached.isRecycled()) {
            return cached;
        }
        byte[] bytes = fetchRawBytes(urlPathOrUrl);
        Bitmap decoded = decodeSampledBitmap(bytes, targetMax);
        bitmapCache.put(cacheKey, decoded);
        return decoded;
    }

    byte[] fetchRawBytes(String urlPathOrUrl) throws Exception {
        if (urlPathOrUrl == null || urlPathOrUrl.trim().isEmpty()) {
            throw new Exception("Empty URL");
        }
        String clean = urlPathOrUrl.trim();
        if (clean.startsWith("http://") || clean.startsWith("https://")) {
            return rawBytes(clean, isOwnBridgeUrl(clean), 5000, 20000);
        }
        String rel = clean.startsWith("/") ? clean : ("/" + clean);
        BridgeEndpointPolicy p = this.policy;
        p.updateNetwork(currentNetworkKey());
        Exception lastErr = null;
        for (BridgeEndpointPolicy.Route route : orderedRoutes(p)) {
            long now = SystemClock.elapsedRealtime();
            BridgeEndpointPolicy.Attempt attempt = p.acquire(route, now);
            if (attempt == null) continue;
            try {
                byte[] bytes = rawBytes(route.base + rel, true, route.connectMs, 20000);
                long fin = SystemClock.elapsedRealtime();
                p.finish(attempt, true, fin);
                if (p.shouldPublish(route, fin)) {
                    activeBaseUrl = route.base;
                    activeLabel = route.label;
                }
                return bytes;
            } catch (Exception e) {
                lastErr = e;
                long fin = SystemClock.elapsedRealtime();
                if (e instanceof HttpStatusException) {
                    int st = ((HttpStatusException) e).status;
                    p.finish(attempt, st < 500, fin);
                    if (st >= 300) throw e;
                } else {
                    p.finish(attempt, Boolean.FALSE, fin);
                }
            }
        }
        throw (lastErr != null ? lastErr : new Exception("Bridge unreachable"));
    }

    void downloadStreamToOutput(String urlPathOrUrl, OutputStream out, long maxBytes) throws Exception {
        if (urlPathOrUrl == null || urlPathOrUrl.trim().isEmpty()) {
            throw new Exception("Empty URL");
        }
        String clean = urlPathOrUrl.trim();
        if (clean.startsWith("http://") || clean.startsWith("https://")) {
            streamUrlToOutput(clean, isOwnBridgeUrl(clean), 5000, 30000, out, maxBytes);
            return;
        }
        String rel = clean.startsWith("/") ? clean : ("/" + clean);
        BridgeEndpointPolicy p = this.policy;
        p.updateNetwork(currentNetworkKey());
        Exception lastErr = null;
        for (BridgeEndpointPolicy.Route route : orderedRoutes(p)) {
            long now = SystemClock.elapsedRealtime();
            BridgeEndpointPolicy.Attempt attempt = p.acquire(route, now);
            if (attempt == null) continue;
            try {
                streamUrlToOutput(route.base + rel, true, route.connectMs, 30000, out, maxBytes);
                long fin = SystemClock.elapsedRealtime();
                p.finish(attempt, true, fin);
                if (p.shouldPublish(route, fin)) {
                    activeBaseUrl = route.base;
                    activeLabel = route.label;
                }
                return;
            } catch (Exception e) {
                lastErr = e;
                long fin = SystemClock.elapsedRealtime();
                if (e instanceof HttpStatusException) {
                    int st = ((HttpStatusException) e).status;
                    p.finish(attempt, st < 500, fin);
                    if (st >= 300) throw e;
                } else {
                    p.finish(attempt, Boolean.FALSE, fin);
                }
            }
        }
        throw (lastErr != null ? lastErr : new Exception("Bridge unreachable"));
    }

    private void streamUrlToOutput(String fullUrl, boolean sendAuth, int connectTimeoutMs, int readTimeoutMs,
                                   OutputStream out, long maxBytes) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) URI.create(fullUrl).toURL().openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            if (sendAuth && token != null && !token.isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + token);
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new HttpStatusException(code, "HTTP " + code);
            }
            try (InputStream is = conn.getInputStream()) {
                byte[] buf = new byte[32768];
                int n;
                long total = 0L;
                while ((n = is.read(buf)) != -1) {
                    total += n;
                    if (maxBytes > 0 && total > maxBytes) {
                        throw new Exception("File exceeds download size limit");
                    }
                    out.write(buf, 0, n);
                }
                out.flush();
            }
        } catch (Exception e) {
            if (conn != null) {
                try { conn.disconnect(); } catch (Exception ignored) {}
            }
            throw e;
        }
    }

    File downloadToCacheFile(Context ctx, String urlPathOrUrl, String preferredName) throws Exception {
        byte[] bytes = fetchRawBytes(urlPathOrUrl);
        File dir = new File(ctx.getCacheDir(), "ag_media");
        if (!dir.exists()) dir.mkdirs();
        String safe = (preferredName != null ? preferredName : "file.bin").replaceAll("[^a-zA-Z0-9._-]", "_");
        if (safe.isEmpty()) safe = "file.bin";
        File out = new File(dir, safe);
        try (FileOutputStream fos = new FileOutputStream(out)) {
            fos.write(bytes);
        }
        return out;
    }

    private boolean isOwnBridgeUrl(String fullUrl) {
        if (fullUrl == null) return false;
        if (!lanUrl.isEmpty() && fullUrl.startsWith(lanUrl)) return true;
        return !tailscaleUrl.isEmpty() && fullUrl.startsWith(tailscaleUrl);
    }

    private static void putAttachmentsJson(JSONObject body, List<Models.AttachmentDraft> attachments) {
        if (attachments == null || attachments.isEmpty()) return;
        JSONArray arr = new JSONArray();
        for (Models.AttachmentDraft a : attachments) {
            if (a == null || a.isQuote || a.path == null || a.path.isEmpty()) continue;
            JSONObject ao = new JSONObject();
            try {
                ao.put("name", a.name != null ? a.name : "file");
                ao.put("path", a.path);
                arr.put(ao);
            } catch (Exception ignored) {}
        }
        if (arr.length() > 0) {
            try { body.put("attachments", arr); } catch (Exception ignored) {}
        }
    }

    private static List<Models.ConversationItem> parseConversationArray(JSONArray arr) {
        List<Models.ConversationItem> out = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                out.add(Models.parseConversation(arr.optJSONObject(i)));
            }
        }
        return out;
    }

    private BridgeEndpointPolicy.Route[] orderedRoutes(BridgeEndpointPolicy p) {
        return new BridgeEndpointPolicy.Route[]{p.lan, p.tailscale};
    }

    private String[] orderedUrls() {
        if (!activeBaseUrl.isEmpty() && activeBaseUrl.equals(tailscaleUrl) && !lanUrl.isEmpty()) {
            return new String[]{tailscaleUrl, lanUrl};
        }
        return new String[]{lanUrl, tailscaleUrl};
    }

    private JSONObject requestApi(String path, String method, JSONObject body) throws Exception {
        return requestApi(path, method, body, 16000);
    }

    private static final class RawHttpResp {
        final boolean notModified;
        final String etag;
        final String body;
        RawHttpResp(boolean notModified, String etag, String body) {
            this.notModified = notModified;
            this.etag = etag;
            this.body = body;
        }
        JSONObject json() throws Exception {
            return (body == null || body.isEmpty()) ? new JSONObject() : new JSONObject(body);
        }
    }

    private static boolean isMutatingMethod(String method) {
        return method != null && !"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method);
    }

    private static boolean isPreSendConnectFailure(Throwable e) {
        for (Throwable cur = e; cur != null; cur = cur.getCause()) {
            if (cur instanceof ConnectException
                    || cur instanceof UnknownHostException
                    || cur instanceof NoRouteToHostException) {
                return true;
            }
        }
        return false;
    }

    static final class AmbiguousDeliveryException extends Exception {
        AmbiguousDeliveryException(String msg) { super(msg); }
    }

    private static String readTextStream(InputStream rawIs, String enc) throws Exception {
        if (rawIs == null) return "";
        try (InputStream is = ("gzip".equalsIgnoreCase(enc)) ? new GZIPInputStream(rawIs, 8192) : rawIs) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(8192);
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) baos.write(buf, 0, n);
            return new String(baos.toByteArray(), StandardCharsets.UTF_8).trim();
        }
    }

    private static String parseErrorMessage(String respText, int code) {
        String msg = "HTTP " + code;
        try {
            JSONObject errObj = new JSONObject(respText);
            if (errObj.has("error")) msg = errObj.optString("error", msg);
        } catch (Exception ignored) {}
        return msg;
    }

    private RawHttpResp requestApiWithEtag(String path, String method, JSONObject body, int readTimeoutMs, String ifNoneMatch) throws Exception {
        BridgeEndpointPolicy p = this.policy;
        p.updateNetwork(currentNetworkKey());
        BridgeEndpointPolicy.Route[] routes = orderedRoutes(p);
        boolean mutating = isMutatingMethod(method);
        Exception lastErr = null;
        for (BridgeEndpointPolicy.Route route : routes) {
            long now = SystemClock.elapsedRealtime();
            BridgeEndpointPolicy.Attempt attempt = p.acquire(route, now);
            if (attempt == null) continue;
            long t0 = System.currentTimeMillis();
            try {
                RawHttpResp res = rawRequest(route.base + path, method, body, route.connectMs, readTimeoutMs, ifNoneMatch);
                long dt = System.currentTimeMillis() - t0;
                long fin = SystemClock.elapsedRealtime();
                p.finish(attempt, true, fin);
                if (p.shouldPublish(route, fin)) {
                    activeBaseUrl = route.base;
                    activeLabel = route.label;
                    lastLatencyMs = dt;
                }
                lastLsConnected = true;
                return res;
            } catch (Exception e) {
                lastErr = e;
                long fin = SystemClock.elapsedRealtime();
                if (e instanceof HttpStatusException) {
                    int st = ((HttpStatusException) e).status;
                    p.finish(attempt, st >= 300 && st < 500, fin);
                    if (mutating || (st >= 300 && st < 500)) {
                        throw e;
                    }
                } else if (e instanceof AmbiguousDeliveryException) {
                    p.finish(attempt, Boolean.FALSE, fin);
                    throw e;
                } else {
                    p.finish(attempt, Boolean.FALSE, fin);
                }
            }
        }
        long fin = SystemClock.elapsedRealtime();
        if (p.offline(fin)) {
            activeLabel = "Offline";
            lastLatencyMs = -1L;
        }
        throw (lastErr != null ? lastErr : new Exception("Bridge unreachable"));
    }

    private JSONObject requestApi(String path, String method, JSONObject body, int readTimeoutMs) throws Exception {
        return requestApiWithEtag(path, method, body, readTimeoutMs, null).json();
    }

    private static final class HttpStatusException extends Exception {
        final int status;
        HttpStatusException(int status, String msg) {
            super(msg);
            this.status = status;
        }
    }

    private RawHttpResp rawRequest(String fullUrl, String method, JSONObject body, int connectTimeoutMs, int readTimeoutMs, String ifNoneMatch) throws Exception {
        HttpURLConnection conn = null;
        boolean mutating = isMutatingMethod(method);
        boolean requestSent = false;
        try {
            conn = (HttpURLConnection) URI.create(fullUrl).toURL().openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod(method);
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("Accept-Encoding", "gzip");
            if (ifNoneMatch != null && !ifNoneMatch.isEmpty()) {
                conn.setRequestProperty("If-None-Match", ifNoneMatch);
            }
            if (token != null && !token.isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + token);
            }
            if (body != null) {
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                conn.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(bytes);
                    os.flush();
                }
                requestSent = true;
            } else {
                conn.connect();
                if (mutating) requestSent = true;
            }
            int code = conn.getResponseCode();
            String respEtag = conn.getHeaderField("ETag");
            if (code == 304) {
                InputStream es = conn.getErrorStream();
                if (es != null) try { es.close(); } catch (Exception ignored) {}
                return new RawHttpResp(true, respEtag != null ? respEtag : ifNoneMatch, "");
            }
            InputStream rawIs = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            String respText = readTextStream(rawIs, conn.getContentEncoding());
            if (code < 200 || code >= 300) {
                throw new HttpStatusException(code, parseErrorMessage(respText, code));
            }
            return new RawHttpResp(false, respEtag, respText);
        } catch (Exception e) {
            if (conn != null) {
                try { conn.disconnect(); } catch (Exception ignored) {}
            }
            if (mutating && requestSent && !(e instanceof HttpStatusException) && !isPreSendConnectFailure(e)) {
                throw new AmbiguousDeliveryException(
                    "Request reached bridge, but reply was lost (delivery is uncertain): " + e.getMessage());
            }
            throw e;
        }
    }

    private byte[] rawBytes(String fullUrl, boolean sendAuth, int connectTimeoutMs, int readTimeoutMs) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) URI.create(fullUrl).toURL().openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            if (sendAuth && token != null && !token.isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + token);
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new HttpStatusException(code, "HTTP " + code);
            }
            try (InputStream is = conn.getInputStream();
                 ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[16384];
                int n;
                int total = 0;
                while ((n = is.read(buf)) != -1) {
                    total += n;
                    if (total > MAX_DOWNLOAD_BYTES) {
                        throw new Exception("File exceeds 18 MB preview limit");
                    }
                    bos.write(buf, 0, n);
                }
                return bos.toByteArray();
            }
        } catch (Exception e) {
            if (conn != null) {
                try { conn.disconnect(); } catch (Exception ignored) {}
            }
            throw e;
        }
    }
}
